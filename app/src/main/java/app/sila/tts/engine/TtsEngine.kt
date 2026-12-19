package app.sila.tts.engine

/**
 * One synthesis backend. Implementations stream 24 kHz mono float32 chunks
 * to [onChunk]; returning false from the callback stops generation early.
 * All calls are blocking and must run off the main thread; the native
 * Phonon handle accepts one call at a time (callers synchronize).
 */
interface TtsEngine : AutoCloseable {
    /** Display name for diagnostics, e.g. "phonon-mini" / "onnx-mini-int8". */
    val id: String

    /** Voice names this engine can speak right now (built-in + added). */
    fun voices(): List<String>

    /** Speak one already-normalized sentence piece. */
    fun speakPiece(
        text: String,
        voice: String?,
        temperature: Float,
        seed: Long,
        onChunk: (FloatArray) -> Boolean,
    ): SpeakTiming

    /** Timings mirroring ptts.h PttsResult (milliseconds). */
    data class SpeakTiming(val frames: Int, val samples: Long, val ttfaMs: Double, val totalMs: Double) {
        val audioSec: Double get() = samples / 24000.0
        val rtf: Double get() = if (audioSec > 0) (totalMs / 1000.0) / audioSec else 0.0
    }

    override fun close()
}

/** Stream consumer used by the pipeline (preview playback, WAV save, system TTS, HTTP server). */
fun interface ChunkSink {
    /** @return false to stop synthesis. */
    fun onChunk(pcm: FloatArray): Boolean
}
