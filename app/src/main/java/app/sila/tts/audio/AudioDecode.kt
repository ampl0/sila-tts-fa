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
        // Ask for 16-bit PCM explicitly. Some decoders otherwise hand back
        // float PCM (high-res FLAC/WAV), which used to be misread as int16 and
        // turned the prompt into noise -> garbage / wrong-gender clone.
        try { format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) } catch (_: Exception) { }
        var outRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else RATE
        var outChannels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
        var pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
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
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                // The decoder's real output format can differ from the container
                // (rate, channel count, PCM encoding) - always trust this one.
                val of = codec.outputFormat
                if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) outRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) outChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) pcmEncoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                continue
            }
            if (outIdx >= 0) {
                val buf: ByteBuffer = codec.getOutputBuffer(outIdx)!!
                val data = ByteArray(info.size)
                buf.position(info.offset); buf.get(data)
                val ch = if (outChannels > 0) outChannels else 1
                val mono = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                    val frames = data.size / 4
                    val bb = ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    FloatArray(frames / ch) { f ->
                        var sum = 0f
                        for (c in 0 until ch) sum += bb.getFloat((f * ch + c) * 4)
                        sum / ch
                    }
                } else {
                    val frames = data.size / 2
                    FloatArray(frames / ch) { f ->
                        var sum = 0f
                        for (c in 0 until ch) {
                            val idx = (f * ch + c) * 2
                            val v = (data[idx].toInt() and 0xff) or (data[idx + 1].toInt() shl 8)
                            sum += v.toShort() / 32768f
                        }
                        sum / ch
                    }
                }
                out += mono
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
        return if (outRate == RATE) all else WavIo.resample(all, outRate, RATE)
    }
}
