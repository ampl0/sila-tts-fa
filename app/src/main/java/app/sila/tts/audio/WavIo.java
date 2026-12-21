package app.sila.tts.audio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Minimal WAV read/write (PCM16 mono) + generic PCM decode to mono float [-1,1]. Pure Java. */
public final class WavIo {

    public static final int SAMPLE_RATE = 24000;

    public static final class Wav {
        public final float[] samples;
        public final int sampleRate;
        public Wav(float[] samples, int sampleRate) { this.samples = samples; this.sampleRate = sampleRate; }
        public double durationSec() { return sampleRate > 0 ? (double) samples.length / sampleRate : 0; }
    }

    private WavIo() {}

    public static Wav read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return read(in); }
    }

    public static Wav read(InputStream in) throws IOException {
        byte[] all = readAll(in);
        if (all.length < 44 || !"RIFF".equals(new String(all, 0, 4, StandardCharsets.US_ASCII))) {
            throw new IOException("not a WAV file");
        }
        int channels = 1, sampleRate = SAMPLE_RATE, bits = 16, format = 1;
        int dataOff = -1, dataLen = 0;
        int pos = 12;
        while (pos + 8 <= all.length) {
            String id = new String(all, pos, 4, StandardCharsets.US_ASCII);
            long size = u32(all, pos + 4);
            if ("fmt ".equals(id)) {
                format = u16(all, pos + 8);
                channels = u16(all, pos + 10);
                sampleRate = (int) u32(all, pos + 12);
                bits = u16(all, pos + 22);
            } else if ("data".equals(id)) {
                dataOff = pos + 8; dataLen = (int) Math.min(size, all.length - dataOff);
                break;
            }
            pos += 8 + size + (size & 1);
        }
        if (dataOff < 0) throw new IOException("no data chunk");
        int bytesPerSample = Math.max(1, bits / 8);
        int frames = dataLen / (bytesPerSample * Math.max(1, channels));
        float[] out = new float[frames];
        for (int i = 0; i < frames; i++) {
            double sum = 0;
            for (int ch = 0; ch < channels; ch++) {
                int off = dataOff + (i * channels + ch) * bytesPerSample;
                sum += decodeSample(all, off, format, bits);
            }
            out[i] = (float) (sum / Math.max(1, channels));
        }
        return new Wav(out, sampleRate);
    }

    private static double decodeSample(byte[] b, int off, int format, int bits) {
        if (format == 3 && bits == 32) {
            int v = (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8) | ((b[off + 2] & 0xff) << 16) | ((b[off + 3] & 0xff) << 24);
            return Float.intBitsToFloat(v);
        }
        if (bits == 16) {
            int v = (short) ((b[off] & 0xff) | ((b[off + 1] & 0xff) << 8));
            return v / 32768f;
        }
        if (bits == 8) return ((b[off] & 0xff) - 128) / 128f;
        if (bits == 32) {
            int v = (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8) | ((b[off + 2] & 0xff) << 16) | ((b[off + 3] & 0xff) << 24);
            return v / 2147483648f;
        }
        if (bits == 24 && off + 2 < b.length) {
            int v = (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8) | ((b[off + 2] & 0xff) << 16);
            if ((v & 0x800000) != 0) v -= 0x1000000;
            return v / 8388608f;
        }
        return 0;
    }

    public static void write(File f, float[] samples, int sampleRate) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) { write(out, samples, sampleRate); }
    }

    /** Write a WAV header with placeholder sizes (for streaming writes; call patchHeader at the end). */
    public static void writeHeader(OutputStream out, int sampleRate) throws IOException {
        out.write(headerBytes(sampleRate, 0));
        out.flush();
    }

    /** Patch RIFF/data sizes after streaming PCM16 chunks via writePcm16. */
    public static void patchHeader(File f, int sampleRate, long dataBytes) throws IOException {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "rw")) {
            raf.seek(4);
            raf.write(new byte[]{(byte) (36 + dataBytes), (byte) ((36 + dataBytes) >> 8), (byte) ((36 + dataBytes) >> 16), (byte) ((36 + dataBytes) >> 24)});
            raf.seek(40);
            raf.write(new byte[]{(byte) dataBytes, (byte) (dataBytes >> 8), (byte) (dataBytes >> 16), (byte) (dataBytes >> 24)});
        }
    }

    /** Append PCM16 samples (streaming export; bounded memory for long texts). */
    public static void writePcm16(OutputStream out, float[] samples) throws IOException {
        byte[] buf = new byte[8192];
        int n = 0;
        for (float s : samples) {
            float c = Math.max(-1f, Math.min(1f, s));
            int v = Math.round(c * 32767f);
            buf[n++] = (byte) v; buf[n++] = (byte) (v >> 8);
            if (n == buf.length) { out.write(buf); n = 0; }
        }
        if (n > 0) out.write(buf, 0, n);
    }

    private static byte[] headerBytes(int sampleRate, int dataBytes) {
        byte[] header = new byte[44];
        putStr(header, 0, "RIFF"); putU32(header, 4, 36 + dataBytes); putStr(header, 8, "WAVE");
        putStr(header, 12, "fmt "); putU32(header, 16, 16); putU16(header, 20, 1);
        putU16(header, 22, 1); putU32(header, 24, sampleRate); putU32(header, 28, sampleRate * 2);
        putU16(header, 32, 2); putU16(header, 34, 16); putStr(header, 36, "data"); putU32(header, 40, dataBytes);
        return header;
    }

    public static void write(OutputStream out, float[] samples, int sampleRate) throws IOException {
        int dataBytes = samples.length * 2;
        byte[] header = new byte[44];
        putStr(header, 0, "RIFF"); putU32(header, 4, 36 + dataBytes); putStr(header, 8, "WAVE");
        putStr(header, 12, "fmt "); putU32(header, 16, 16); putU16(header, 20, 1);
        putU16(header, 22, 1); putU32(header, 24, sampleRate); putU32(header, 28, sampleRate * 2);
        putU16(header, 32, 2); putU16(header, 34, 16); putStr(header, 36, "data"); putU32(header, 40, dataBytes);
        out.write(header);
        byte[] buf = new byte[8192];
        int n = 0;
        for (float s : samples) {
            float c = Math.max(-1f, Math.min(1f, s));
            int v = Math.round(c * 32767f);
            buf[n++] = (byte) v; buf[n++] = (byte) (v >> 8);
            if (n == buf.length) { out.write(buf); n = 0; }
        }
        if (n > 0) out.write(buf, 0, n);
        out.flush();
    }

    public static byte[] toBytes(float[] samples, int sampleRate) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(44 + samples.length * 2);
        write(b, samples, sampleRate);
        return b.toByteArray();
    }

    /** Linear-interpolation resample to target rate (voice prompts). */
    public static float[] resample(float[] in, int fromRate, int toRate) {
        if (fromRate == toRate || in.length == 0) return in;
        int outLen = (int) Math.max(1, Math.round((long) in.length * toRate / fromRate));
        float[] out = new float[outLen];
        double step = (double) fromRate / toRate;
        for (int i = 0; i < outLen; i++) {
            double p = i * step;
            int j = (int) p;
            double f = p - j;
            float a = in[j];
            float b2 = j + 1 < in.length ? in[j + 1] : a;
            out[i] = (float) (a + (b2 - a) * f);
        }
        return out;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int r;
        while ((r = in.read(buf)) > 0) b.write(buf, 0, r);
        return b.toByteArray();
    }

    private static int u16(byte[] b, int o) { return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8); }
    private static long u32(byte[] b, int o) { return (b[o] & 0xffL) | ((b[o + 1] & 0xffL) << 8) | ((b[o + 2] & 0xffL) << 16) | ((b[o + 3] & 0xffL) << 24); }
    private static void putStr(byte[] b, int o, String s) { byte[] x = s.getBytes(StandardCharsets.US_ASCII); System.arraycopy(x, 0, b, o, x.length); }
    private static void putU16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
    private static void putU32(byte[] b, int o, long v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24); }
}
