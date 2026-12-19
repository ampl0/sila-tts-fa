package app.sila.tts.engine

import android.system.Os
import java.io.File

/**
 * TtsEngine over the native Phonon runtime (libptts_ffi.so via JNA).
 * Fastest path: Rust kernels, streaming frame callback, model RSS ~230 MB desktop.
 * Voices are the checkpoint's precomputed .safetensors voices (wav cloning is
 * not supported by the runtime for Cilla — see docs/VOICE-CLONING.md).
 */
class PhononEngine(
    private val handle: PhononHandle,
    override val id: String = "phonon",
) : TtsEngine {

    companion object {
        /** Set RAYON_NUM_THREADS once (before first load), then load. Mirrors upstream engine. */
        @Synchronized
        fun load(modelDir: File, threadsSetting: Int): PhononEngine {
            val n = if (threadsSetting > 0) threadsSetting.toString() else "2"
            try { Os.setenv("RAYON_NUM_THREADS", n, false) } catch (_: Exception) { }
            val h = PhononHandle(modelDir.absolutePath, "none")
            return PhononEngine(h, "phonon")
        }
    }

    override fun voices(): List<String> = handle.voices

    override fun speakPiece(
        text: String,
        voice: String?,
        temperature: Float,
        seed: Long,
        onChunk: (FloatArray) -> Boolean,
    ): TtsEngine.SpeakTiming {
        synchronized(handle) {
            if (temperature >= 0f) try { handle.setTemperature(temperature) } catch (_: Exception) { }
            if (seed > 0) handle.setSeed(seed)
            if (!voice.isNullOrBlank() && voice in handle.voices) handle.setVoice(voice)
            val r = handle.speak(text) { pcm ->
                // Copy: native reuses buffers across frames on some backends.
                onChunk(pcm.copyOf())
            }
            return TtsEngine.SpeakTiming(r.frames, r.samples, r.ttfaMs, r.totalMs)
        }
    }

    /** Add a precomputed Phonon voice file (.safetensors) under [name]. */
    fun addVoiceFile(name: String, path: String) {
        synchronized(handle) { handle.addVoice(name, path) }
    }

    override fun close() = synchronized(handle) { handle.close() }
}
