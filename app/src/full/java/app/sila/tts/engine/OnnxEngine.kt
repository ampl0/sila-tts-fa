package app.sila.tts.engine

import android.util.Log
import app.sila.tts.Settings
import app.sila.tts.debug.SilaLog
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * TtsEngine over the exported Pocket-TTS ONNX graphs (Cilla Mini/Lite INT8/INT4/FP32 packs).
 * This is the full-featured engine: any WAV prompt can be cloned on-device
 * (mimi_encoder -> speaker projection -> .emb.bin) because the encoder graph
 * ships in the pack. See docs/VOICE-CLONING.md.
 *
 * Constructed reflectively by EngineManager (full flavor only).
 */
class OnnxEngine @JvmOverloads constructor(
    private val packDir: File,
    private val precision: String,
    threads: Int,
    epMode: String = "auto",
    cacheGraphs: Boolean = true,
) : TtsEngine {

    override val id: String = "onnx-${packDir.name.removePrefix("model-onnx-")}-$precision"

    private val precisionDir: File = File(packDir, "onnx-$precision").takeIf { it.isDirectory } ?: packDir
    private val core: OnnxPocketCore
    private val tokenizer: BpeTokenizer
    private val voiceCache = ConcurrentHashMap<String, FloatArray>()

    @Volatile private var currentVoice: String? = null

    init {
        val cfg = OnnxPocketCore.Config.withThreads(threads).apply {
            this.epMode = epMode
            this.verbose = false
            this.logger = OnnxPocketCore.Logger { msg -> SilaLog.i("SilaOnnxTune", msg) }
            if (cacheGraphs) {
                cacheDir = File(packDir.parentFile ?: packDir, "ort-cache")
                cacheKey = "${packDir.name}-$precision-${threads}t"
            }
        }
        core = OnnxPocketCore(packDir, precisionDir, cfg)
        SilaLog.i("SilaOnnx", "loaded $id threads=$threads ep=$epMode backends=${core.backendSummary()}")
        val tokFile = listOf(
            File(packDir, "tokenizer.json"),
            File(packDir, "tokenizer-config/tokenizer.json"),
        ).firstOrNull { it.isFile } ?: error("tokenizer.json missing in ONNX pack")
        tokenizer = BpeTokenizer(tokFile)
        // Warm the graphs + arenas off the UI thread's critical path.
        Thread({ try { core.warmup() } catch (_: Throwable) { } }, "sila-warmup").apply {
            isDaemon = true; priority = Thread.MIN_PRIORITY + 1; start()
        }
    }

    /** Effective execution providers per graph, e.g. "ENCODER=NNAPI+CPU(4t)". */
    fun backendSummary(): String = core.backendSummary()

    override fun voices(): List<String> {
        val vd = File(packDir, "voices")
        if (!vd.isDirectory) return listOf("parisa")
        val pre = vd.listFiles { f -> f.name.endsWith(".emb.bin") }
            ?.map { it.name.removeSuffix(".emb.bin") } ?: emptyList()
        return if (pre.isEmpty()) listOf("parisa") else pre.sorted()
    }

    private fun embFor(voice: String): FloatArray {
        voiceCache[voice]?.let { return it }
        val candidates = listOf(
            File(packDir, "voices/$voice.emb.bin"),
            File(packDir, "voices-custom/$voice.emb.bin"),
            File(packDir, "voices/parisa.emb.bin"),
            File(packDir, "voices/voice1.emb.bin"),
        )
        val f = candidates.firstOrNull { it.isFile } ?: error("no voice embedding for $voice")
        val emb = OnnxPocketCore.readEmbBin(f)
        voiceCache[voice] = emb
        return emb
    }

    override fun speakPiece(
        text: String,
        voice: String?,
        temperature: Float,
        seed: Long,
        onChunk: (FloatArray) -> Boolean,
    ): TtsEngine.SpeakTiming {
        synchronized(core) {
            val v = voice?.takeIf { it.isNotBlank() } ?: "parisa"
            if (v != currentVoice) {
                core.setVoiceEmb(embFor(v))
                currentVoice = v
            }
            val ids = tokenizer.encode(text)
            val t0 = System.nanoTime()
            var firstAt = 0L
            var samples = 0L
            var n = 0
            try {
                n = core.generate(ids, temperature.toDouble().coerceAtLeast(0.0), seed) { pcm, off, len ->
                    if (firstAt == 0L) firstAt = System.nanoTime()
                    val chunk = FloatArray(len) { pcm[off + it] }
                    samples += len
                    if (!onChunk(chunk)) throw StopGeneration
                }
            } catch (_: StopGeneration) {
                // caller asked to stop; samples already streamed
            }
            val totalMs = (System.nanoTime() - t0) / 1e6
            val ttfa = if (firstAt > 0) (firstAt - t0) / 1e6 else totalMs
            return TtsEngine.SpeakTiming(n / 1920, samples, ttfa.toDouble(), totalMs.toDouble())
        }
    }

    /**
     * Clone a voice from 24 kHz mono samples; writes the embedding into the pack's
     * voices folder (so it is speakable immediately) and, when [outEmb] is a
     * different path, copies it there too.
     *
     * NOTE: callers usually pass outEmb = pack/voices/<name>.emb.bin. Kotlin's
     * File.copyTo(overwrite=true) deletes the destination BEFORE reading the
     * source, so copying a file onto itself deleted the embedding and threw
     * FileNotFoundException (the real-device "ساخت صدا ناموفق" bug, Dec 21).
     * Always write the target first and skip the copy when paths match.
     */
    fun cloneVoice(samples24k: FloatArray, voiceName: String, outEmb: File): String {
        require(core.hasEncoder()) { "pack has no mimi_encoder.onnx — cloning unavailable for this precision" }
        val emb = core.encodePromptToEmb(samples24k)
        val packVoices = File(packDir, "voices").apply { mkdirs() }
        val target = File(packVoices, "$voiceName.emb.bin")
        OnnxPocketCore.writeEmbBin(target, emb)
        if (outEmb.canonicalPath != target.canonicalPath) {
            outEmb.parentFile?.mkdirs()
            target.copyTo(outEmb, overwrite = true)
        }
        voiceCache.remove(voiceName)
        return voiceName
    }

    private object StopGeneration : RuntimeException()

    override fun close() {
        try { core.close() } catch (t: Throwable) { Log.w(TAG, "close failed", t) }
    }

    companion object { private const val TAG = "SilaOnnx" }
}

/** SentencePiece/BPE ids from tokenizer.json (same ids as tokenizer.model). Unknown pieces fuse to one <unk>(0). */
class BpeTokenizer(file: File) {
    private val vocab: Map<String, Int>
    private val rank: Map<String, Int>

    init {
        val model = JSONObject(file.readText()).getJSONObject("model")
        val v = model.getJSONObject("vocab")
        val vm = HashMap<String, Int>()
        val keys = v.keys()
        while (keys.hasNext()) { val k = keys.next(); vm[k] = v.getInt(k) }
        vocab = vm
        val merges = model.getJSONArray("merges")
        val rm = HashMap<String, Int>()
        for (i in 0 until merges.length()) {
            val m = merges.get(i)
            if (m is org.json.JSONArray && m.length() >= 2) rm[m.getString(0) + "\u0001" + m.getString(1)] = i
            else if (m is String) {
                val p = m.split(" ")
                if (p.size >= 2) rm[p[0] + "\u0001" + p[1]] = i
            }
        }
        rank = rm
    }

    fun encode(text: String): LongArray {
        val out = ArrayList<Long>()
        for (word in text.replace("‌", " ").split(" ")) {
            if (word.isEmpty()) continue
            val ids = encodeWord(word)
            out.addAll(ids)
        }
        return LongArray(out.size) { out[it] }
    }

    private fun encodeWord(word: String): List<Long> {
        var parts = ("▁" + word).codePoints().toArray().map { String(Character.toChars(it)) }.toMutableList()
        while (parts.size > 1) {
            var best = -1; var bestRank = Int.MAX_VALUE
            for (i in 0 until parts.size - 1) {
                val r = rank[parts[i] + "\u0001" + parts[i + 1]]
                if (r != null && r < bestRank) { bestRank = r; best = i }
            }
            if (best < 0) break
            parts[best] = parts[best] + parts[best + 1]
            parts.removeAt(best + 1)
        }
        val ids = ArrayList<Long>()
        var prevUnknown = false
        for (p in parts) {
            val id = vocab[p]
            if (id != null) { ids += id.toLong(); prevUnknown = false }
            else { if (!prevUnknown) ids += 0L; prevUnknown = true }
        }
        return ids
    }
}
