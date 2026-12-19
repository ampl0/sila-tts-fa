package app.sila.tts.service

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import app.sila.tts.SilaApp
import app.sila.tts.engine.ChunkSink
import app.sila.tts.engine.SynthPipeline
import java.util.Locale
import kotlin.math.roundToInt

/**
 * System TTS engine (fa-IR) selectable in Android Settings:
 * Settings > Accessibility > Text-to-speech output > Sila (سیلا).
 * Voices are named `fa-<voice>` (e.g. fa-parisa). Speech rate comes from the
 * system slider (applied with pitch-preserving WSOLA in the pipeline);
 * pitch has no model control and is ignored (documented limitation).
 */
class SilaTtsService : TextToSpeechService() {

    private var pipeline: SynthPipeline? = null

    override fun onCreate() {
        super.onCreate()
        pipeline = (applicationContext as SilaApp).freshPipeline()
    }

    override fun onDestroy() {
        pipeline?.stop()
        super.onDestroy()
    }

    private fun isFa(lang: String?): Boolean {
        if (lang.isNullOrEmpty()) return false
        val l = Locale.forLanguageTag(lang).language.lowercase()
        return l == "fa" || l == "fas" || l == "per"
    }

    private fun modelInstalled(): Boolean {
        val app = applicationContext as SilaApp
        return app.models.isPhononInstalled() ||
            app.models.isOnnxInstalled(app.settings.onnxVariant, app.settings.onnxPrecision)
    }

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        if (!isFa(lang)) return TextToSpeech.LANG_NOT_SUPPORTED
        if (!modelInstalled()) return TextToSpeech.LANG_MISSING_DATA
        return if (country.isNullOrEmpty() || country.equals("IR", true) || country.equals("IRN", true)) {
            TextToSpeech.LANG_COUNTRY_AVAILABLE
        } else {
            TextToSpeech.LANG_AVAILABLE
        }
    }

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int =
        onIsLanguageAvailable(lang, country, variant)

    override fun onGetLanguage(): Array<String> = arrayOf("fas", "IRN", "")

    private fun voiceNamesFromFiles(): List<String> {
        val app = applicationContext as SilaApp
        val out = mutableListOf<String>()
        out += app.models.phononVoices()
        out += app.models.onnxVoices("mini")
        out += app.models.onnxVoices("lite")
        return out.distinct()
    }

    override fun onGetVoices(): List<Voice> {
        // File-based list first (fast, no native load); engine voices are the same stems.
        val names = voiceNamesFromFiles().ifEmpty { listOf("parisa") }
        val locale = Locale.forLanguageTag("fa-IR")
        return names.map { v ->
            Voice("fa-$v", locale, Voice.QUALITY_HIGH, Voice.LATENCY_LOW, false, emptySet())
        }
    }

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String {
        val app = applicationContext as SilaApp
        val def = app.settings.voice
        val known = voiceNamesFromFiles()
        val pick = if (def in known) def else known.firstOrNull() ?: "parisa"
        return "fa-$pick"
    }

    override fun onIsValidVoiceName(voiceName: String?): Int {
        val v = parseVoice(voiceName)
        return if (v != null) TextToSpeech.SUCCESS else TextToSpeech.ERROR
    }

    override fun onLoadVoice(voiceName: String?): Int = onIsValidVoiceName(voiceName)

    private fun parseVoice(voiceName: String?): String? {
        if (voiceName.isNullOrEmpty()) return null
        val bare = voiceName.removePrefix("fa-")
        val known = voiceNamesFromFiles()
        return if (bare in known || known.isEmpty()) bare else null
    }

    override fun onStop() {
        pipeline?.stop()
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val app = applicationContext as SilaApp
        val pipe = pipeline ?: app.freshPipeline().also { pipeline = it }
        val text = request.charSequenceText?.toString().orEmpty()
        val voice = parseVoice(request.voiceName) ?: app.settings.voice
        val speed = (request.speechRate.coerceIn(25, 400) / 100f)
        if (callback.start(24000, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) return
        if (text.isBlank()) { callback.done(); return }
        try {
            val max = callback.maxBufferSize.coerceAtLeast(4096)
            var stopped = false
            pipe.synthesizeStreaming(text, voice, speed, ChunkSink { pcm ->
                if (stopped) return@ChunkSink false
                val bytes = pcm16(pcm)
                var at = 0
                while (at < bytes.size) {
                    val n = minOf(max, bytes.size - at)
                    if (callback.audioAvailable(bytes, at, n) != TextToSpeech.SUCCESS) { stopped = true; break }
                    at += n
                }
                !stopped
            })
            callback.done()
        } catch (e: SynthPipeline.SynthError.NoModel) {
            Log.e(TAG, "no model installed")
            callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET); callback.done()
        } catch (e: SynthPipeline.SynthError.EmptyText) {
            callback.done()
        } catch (e: Exception) {
            Log.e(TAG, "synthesis failed", e)
            try { callback.error(TextToSpeech.ERROR_SYNTHESIS) } catch (_: Exception) { }
            try { callback.done() } catch (_: Exception) { }
        }
    }

    private fun pcm16(pcm: FloatArray): ByteArray {
        val out = ByteArray(pcm.size * 2)
        for (i in pcm.indices) {
            val s = (pcm[i].coerceIn(-1f, 1f) * 32767f).roundToInt()
            out[2 * i] = s.toByte(); out[2 * i + 1] = (s shr 8).toByte()
        }
        return out
    }

    companion object { private const val TAG = "SilaTtsService" }
}
