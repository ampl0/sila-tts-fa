package app.sila.tts.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer

/**
 * Record voice prompts (24 kHz mono PCM → WAV) and decode picked audio files
 * (WAV directly; MP3/M4A/OGG via MediaCodec) to mono float samples at 24 kHz
 * for voice cloning.
 */
object AudioDecode {

    const val RATE = 24000

    /** Blocking record (call off the main thread) for [seconds]; returns float samples.
     *  Caller must hold RECORD_AUDIO (VoicesActivity checks before calling). */
    @SuppressLint("MissingPermission")
    fun record(seconds: Float, cancel: () -> Boolean = { false }): FloatArray {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC, RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, minBuf * 2,
        )
        val out = ArrayList<FloatArray>()
        val buf = FloatArray(1024)
        rec.startRecording()
        val deadline = System.nanoTime() + (seconds * 1e9).toLong()
        try {
            while (System.nanoTime() < deadline && !cancel()) {
                val n = rec.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                if (n > 0) out += buf.copyOf(n)
            }
        } finally {
            rec.stop(); rec.release()
        }
        val total = out.sumOf { it.size }
        val all = FloatArray(total)
        var off = 0
        for (c in out) { System.arraycopy(c, 0, all, off, c.size); off += c.size }
        return all
    }

    /** Decode any picked audio Uri to mono float at 24 kHz. WAV uses WavIo (exact); others via MediaCodec. */
    fun decodeToFloat24k(context: Context, uri: Uri): FloatArray {
        val name = uri.lastPathSegment?.lowercase() ?: ""
        val bytes = context.contentResolver.openInputStream(uri)?.readBytes() ?: error("خواندن فایل ممکن نبود")
        if (bytes.size >= 12 && bytes.decodeToString(0, 4) == "RIFF") {
            val w = WavIo.read(bytes.inputStream())
            return if (w.sampleRate == RATE) w.samples else WavIo.resample(w.samples, w.sampleRate, RATE)
        }
        val tmp = File.createTempFile("decode-", extOr(name), context.cacheDir)
        try {
            tmp.writeBytes(bytes)
            return decodeWithMediaCodec(tmp)
        } finally {
            tmp.delete()
        }
    }

    private fun extOr(name: String): String {
        val ext = name.substringAfterLast('.', "")
        return if (ext.isNotBlank() && ext.length <= 5) ".$ext" else ".bin"
    }

    fun decodeWithMediaCodec(file: File): FloatArray {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        var track = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) { track = i; format = f; break }
        }
        require(track >= 0 && format != null) { "no audio track" }
        extractor.selectTrack(track)
        val mime = format!!.getString(MediaFormat.KEY_MIME)!!
        val srcRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else RATE
        val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()
        val out = ArrayList<FloatArray>()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        val startNs = System.nanoTime()
        while (!outputDone) {
            if (!inputDone) {
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)!!
                    val size = extractor.readSampleData(buf, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIdx = codec.dequeueOutputBuffer(info, 10_000)
            if (outIdx >= 0) {
                val buf: ByteBuffer = codec.getOutputBuffer(outIdx)!!
                val data = ByteArray(info.size)
                buf.position(info.offset); buf.get(data)
                // PCM16 planar/interleaved decode
                val frames = data.size / 2
                val mono = FloatArray(frames)
                var fi = 0
                for (f in 0 until frames / channels) {
                    var sum = 0f
                    for (ch in 0 until channels) {
                        val idx = (f * channels + ch) * 2
                        if (idx + 1 < data.size) {
                            val v = (data[idx].toInt() and 0xff) or ((data[idx + 1].toInt()) shl 8)
                            sum += (v.toShort()) / 32768f
                        }
                    }
                    mono[fi++] = sum / channels
                }
                out += mono.copyOf(fi)
                codec.releaseOutputBuffer(outIdx, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            }
            if (System.nanoTime() - startNs > 120_000_000_000L) break // 2 min guard
        }
        try { codec.stop() } catch (_: Exception) { }
        codec.release(); extractor.release()
        val total = out.sumOf { it.size }
        val all = FloatArray(total)
        var off = 0
        for (c in out) { System.arraycopy(c, 0, all, off, c.size); off += c.size }
        return if (srcRate == RATE) all else WavIo.resample(all, srcRate, RATE)
    }
}
