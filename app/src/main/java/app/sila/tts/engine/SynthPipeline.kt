package app.sila.tts.engine

import android.content.Context
import app.sila.tts.Settings
import app.sila.tts.debug.SilaLog
import app.sila.tts.audio.AudioDsp
import app.sila.tts.audio.WavIo
import app.sila.tts.model.ModelManager
import app.sila.tts.persian.BpeTokenCounter
import app.sila.tts.persian.Lexicon
import app.sila.tts.persian.PersianText
import app.sila.tts.persian.RuleG2p
import app.sila.tts.persian.SentenceSplitter
import org.json.JSONObject
import java.io.File

/**
 * Full text-to-speech pipeline shared by the UI preview, WAV export,
 * the system TTS service and the local HTTP server:
 *
 *   raw text ─ lexicon (word bank) ─ rule G2P (opt) ─ PersianText.normalize
 *            ─ sentence pieces (BPE-sized) ─ engine per piece
 *            ─ cleanStart/trim ─ timeStretch(rate) ─ sink (AudioTrack/WAV/callback)
 *
 * Pieces are synthesized sentence by sentence (the models repeat/lose words
 * on long inputs — upstream speak_fa.py does the same). Each piece is
 * post-processed before streaming onwards, so first audio stays fast while
 * the opening burst and edge silence are removed.
 */
class SynthPipeline(
    private val context: Context,
    private val settings: Settings,
    private val models: ModelManager,
    val lexicon: Lexicon,
) {
    @Volatile var stopped: Boolean = false
        private set

    fun stop() { stopped = true }

    data class Result(
        val pieces: Int,
        val audioSec: Double,
        val wallSec: Double,
        val firstAudioMs: Long,
        val engineId: String,
    ) {
        val rtf: Double get() = if (audioSec > 0) wallSec / audioSec else 0.0
    }

    sealed class SynthError(message: String) : Exception(message) {
        class NoModel : SynthError("no-model")
        class EmptyText : SynthError("empty-text")
        class EngineFailed(cause: Throwable) : SynthError("engine: ${cause.message}")
    }


    @Volatile private var customG2p: Any? = null
    @Volatile private var customG2pTried = false

    /** Per-word pronunciation via a user ONNX G2P (files/g2p) — see docs/G2P-AND-LEXICON.md. No-op when absent. */
    fun applyCustomG2p(text: String): String {
        val dir = File(context.filesDir, "g2p")
        if (!dir.isDirectory) return text
        if (!customG2pTried) {
            customG2pTried = true
            customG2p = try {
                val cls = Class.forName("app.sila.tts.engine.OnnxG2p")
                cls.getConstructor(File::class.java).newInstance(dir)
            } catch (t: Throwable) {
                android.util.Log.w("SilaG2P", "custom G2P unavailable (${t.message}) — full flavor + valid g2p folder required")
                null
            }
        }
        val g = customG2p ?: return text
        val method = try { g.javaClass.getMethod("pronounceText", String::class.java) } catch (_: Exception) { return text }
        return try { method.invoke(g, text) as? String ?: text } catch (_: Exception) { text }
    }

    /** BPE token counter from the installed model's tokenizer.json; char fallback otherwise. */
    @Volatile private var cachedCounter: SentenceSplitter.TokenCounter? = null
    @Volatile private var cachedCounterKey: String = ""

    fun tokenCounter(): SentenceSplitter.TokenCounter {
        val file = when {
            models.isPhononInstalled() -> models.tokenizerJsonPhonon()
            else -> models.tokenizerJsonOnnx(settings.onnxVariant)
        }
        val key = file.absolutePath + "|" + if (file.exists()) file.lastModified().toString() else "none"
        cachedCounter?.let { if (cachedCounterKey == key) return it }
        val counter = try {
            if (file.isFile) bpeCounterFrom(file) else SentenceSplitter.CHAR_COUNTER
        } catch (_: Exception) {
            SentenceSplitter.CHAR_COUNTER
        }
        cachedCounter = counter; cachedCounterKey = key
        return counter
    }

    private fun bpeCounterFrom(file: File): SentenceSplitter.TokenCounter {
        val model = JSONObject(file.readText()).optJSONObject("model") ?: return SentenceSplitter.CHAR_COUNTER
        val vocab = model.optJSONObject("vocab") ?: return SentenceSplitter.CHAR_COUNTER
        val vocabSet = HashSet<String>()
        val keys = vocab.keys()
        while (keys.hasNext()) vocabSet.add(keys.next())
        val merges = model.optJSONArray("merges") ?: return SentenceSplitter.CHAR_COUNTER
        val mergeList = ArrayList<Array<String>>()
        for (i in 0 until merges.length()) {
            val m = merges.get(i)
            if (m is org.json.JSONArray && m.length() >= 2) {
                mergeList += arrayOf(m.getString(0), m.getString(1))
            } else if (m is String) {
                val p = m.split(" ")
                if (p.size >= 2) mergeList += arrayOf(p[0], p[1])
            }
        }
        return BpeTokenCounter(vocabSet, mergeList)
    }

    /** Lexicon + optional rule G2P + normalization + sentence pieces. Exposed for tests/preview. */
    fun preparePieces(rawText: String): List<String> {
        var t = rawText
        if (settings.featureCustomG2p) t = applyCustomG2p(t)
        if (settings.applyLexicon) t = lexicon.apply(t)
        if (settings.ruleG2p || settings.g2pEzafe) {
            t = RuleG2p.apply(t, settings.g2pEzafe, settings.ruleG2p)
        }
        val normalized = PersianText.normalize(PersianText.withEnd(t), settings.spellNumbers)
        if (normalized.isBlank()) return emptyList()
        return SentenceSplitter.splitSentences(normalized, tokenCounter(), settings.maxTokensPerPiece, 8)
    }

    private fun processPiece(raw: FloatArray, speed: Float): FloatArray {
        var pcm = raw
        if (settings.cleanStart) pcm = AudioDsp.cleanStart(pcm, WavIo.SAMPLE_RATE, 70, 20)
        if (settings.trimSilence) pcm = AudioDsp.trimSilence(pcm, WavIo.SAMPLE_RATE, 120)
        if (speed != 1f && speed > 0f) pcm = AudioDsp.timeStretch(pcm, WavIo.SAMPLE_RATE, speed.toDouble())
        return pcm
    }

    /**
     * Synthesize [rawText] streaming processed chunks to [sink].
     * [onPiece] fires per sentence with (index, total, firstChunkAgoMs).
     */
    fun synthesizeStreaming(
        rawText: String,
        voice: String?,
        speed: Float,
        sink: ChunkSink,
        onPiece: ((index: Int, total: Int, pieceTtfaMs: Long) -> Unit)? = null,
    ): Result {
        stopped = false
        // Synthesis is latency-critical: raise this worker above UI/background
        // priority (restored in finally) so the scheduler prefers it on big cores.
        val prevPrio = try { android.os.Process.getThreadPriority(android.os.Process.myTid()) } catch (_: Throwable) { 0 }
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) } catch (_: Throwable) { }
        try {
        val pieces = preparePieces(rawText)
        if (pieces.isEmpty()) throw SynthError.EmptyText()
        val engine = EngineManager.engine(context, settings, models) ?: throw SynthError.NoModel()
        val effectiveVoice = voice ?: settings.voice
        val seed = if (settings.seed > 0) settings.seed else (System.nanoTime() and Long.MAX_VALUE)
        val wallStart = System.nanoTime()
        var firstAudioMs = -1L
        var totalSamples = 0L
        val pauseSamples = FloatArray((settings.sentencePauseMs * WavIo.SAMPLE_RATE) / 1000)
        pieces.forEachIndexed { idx, piece ->
            if (stopped) return@forEachIndexed
            val buf = ArrayList<FloatArray>()
            val t0 = System.nanoTime()
            try {
                synchronized(engine) {
                    engine.speakPiece(piece, effectiveVoice, settings.temperature, seed + idx) { chunk ->
                        if (!stopped) buf += chunk
                        !stopped
                    }
                }
            } catch (t: Throwable) {
                SilaLog.e("SilaPipeline", "engine failed on piece ${idx + 1}: ${piece.take(60)}", t)
                throw SynthError.EngineFailed(t)
            }
            val pieceTtfa = (System.nanoTime() - t0) / 1_000_000
            onPiece?.invoke(idx + 1, pieces.size, pieceTtfa)
            // Join this piece's frames, post-process, stream on.
            val merged = FloatArray(buf.sumOf { it.size })
            var off = 0
            for (c in buf) { System.arraycopy(c, 0, merged, off, c.size); off += c.size }
            val processed = processPiece(merged, speed)
            if (settings.peakNormalize) {
                // per-piece gentle peak guard (target 0.89) without pumping loudness
                val p = AudioDsp.peak(processed)
                if (p > 0.99f) {
                    val g = 0.89f / p
                    for (i2 in processed.indices) processed[i2] *= g
                }
            }
            if (firstAudioMs < 0 && processed.isNotEmpty()) firstAudioMs = (System.nanoTime() - wallStart) / 1_000_000
            totalSamples += processed.size
            if (!sink.onChunk(processed)) stopped = true
            if (idx < pieces.size - 1 && !stopped && pauseSamples.isNotEmpty()) {
                totalSamples += pauseSamples.size
                if (!sink.onChunk(pauseSamples)) stopped = true
            }
        }
        val wallSec = (System.nanoTime() - wallStart) / 1e9
        return Result(pieces.size, totalSamples / 24000.0, wallSec, if (firstAudioMs < 0) 0 else firstAudioMs, engine.id)
        } finally {
            try { android.os.Process.setThreadPriority(prevPrio) } catch (_: Throwable) { }
        }
    }

    /**
     * Stream a 24 kHz PCM16 WAV to disk piece by piece (bounded memory — a
     * whole book chapter does not sit in RAM). Per-piece peak guard inside
     * synthesizeStreaming still applies; the header is patched at the end,
     * so even a stopped export leaves a valid (partial) WAV. Deletes nothing:
     * callers check [stopped] and may discard the partial file.
     */
    fun synthesizeToWav(rawText: String, voice: String?, speed: Float, outWav: File, onPiece: ((Int, Int, Long) -> Unit)? = null): Result {
        val effectiveSpeed = if (settings.featureExportSpeed) speed else 1f
        var dataBytes = 0L
        val fos = java.io.FileOutputStream(outWav)
        try {
            WavIo.writeHeader(fos, WavIo.SAMPLE_RATE)
            val result = synthesizeStreaming(rawText, voice, effectiveSpeed, ChunkSink { chunk ->
                WavIo.writePcm16(fos, chunk)
                dataBytes += chunk.size * 2L
                !stopped
            }, onPiece)
            fos.flush()
            WavIo.patchHeader(outWav, WavIo.SAMPLE_RATE, dataBytes)
            return result
        } catch (t: Throwable) {
            try { fos.flush() } catch (_: Exception) { }
            try { if (dataBytes > 0) WavIo.patchHeader(outWav, WavIo.SAMPLE_RATE, dataBytes) } catch (_: Exception) { }
            throw t
        } finally {
            fos.close()
        }
    }

    /** Synthesize fully in memory (for the HTTP server). */
    fun synthesizeToMemory(rawText: String, voice: String?, speed: Float): Pair<FloatArray, Result> {
        val collected = ArrayList<FloatArray>()
        val result = synthesizeStreaming(rawText, voice, speed, ChunkSink { chunk ->
            collected += chunk.copyOf(); !stopped
        })
        var audio = AudioDsp.joinPieces(collected, WavIo.SAMPLE_RATE, 0.0)
        if (settings.peakNormalize) audio = AudioDsp.peakNormalize(audio, 0.89f)
        return audio to result
    }
}
