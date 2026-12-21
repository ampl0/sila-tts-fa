import app.sila.tts.engine.OnnxPocketCore;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Host clone test: encode a WAV prompt to a voice embedding with the pack's
 * mimi_encoder (the exact OnnxPocketCore path the Android clone button uses),
 * then generate speech in the cloned voice and check it is real audio.
 * Args: packDir precisionDir promptWav tokenIdsCsv outWav
 */
public class OnnxCloneHostTest {
    public static void main(String[] args) throws Exception {
        File pack = new File(args[0]);
        File prec = new File(args[1]);
        File prompt = new File(args[2]);
        String[] idStrs = args[3].split(",");
        long[] ids = new long[idStrs.length];
        for (int i = 0; i < ids.length; i++) ids[i] = Long.parseLong(idStrs[i].trim());
        File out = new File(args[4]);

        float[] wav = readWav24kMono(prompt);
        System.out.println("prompt samples=" + wav.length + " (" + (wav.length / 24000.0) + "s)");
        try (OnnxPocketCore core = new OnnxPocketCore(pack, prec, 2)) {
            System.out.println("condDim=" + core.condDim() + " lsd=" + core.isLsd() + " encoder=" + core.hasEncoder());
            long t0 = System.nanoTime();
            float[] emb = core.encodePromptToEmb(wav);
            double encSec = (System.nanoTime() - t0) / 1e9;
            System.out.printf("emb floats=%d frames=%d encodeWall=%.2fs%n", emb.length, emb.length / core.condDim(), encSec);
            boolean embOk = emb.length >= 32 * core.condDim();
            for (float v : emb) if (Float.isNaN(v) || Float.isInfinite(v)) embOk = false;
            if (!embOk) { System.out.println("CLONE_HOST_FAIL bad embedding"); System.exit(1); }

            core.setVoiceEmb(emb);
            List<float[]> chunks = new ArrayList<>();
            int n = core.generate(ids, 0.3, 42L, (pcm, off, len) -> {
                float[] c = new float[len];
                System.arraycopy(pcm, off, c, 0, len);
                chunks.add(c);
            });
            int total = chunks.stream().mapToInt(c -> c.length).sum();
            double rms = 0; float peak = 0;
            for (float[] c : chunks) for (float v : c) { rms += (double) v * v; peak = Math.max(peak, Math.abs(v)); }
            rms = total > 0 ? Math.sqrt(rms / total) : 0;
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                int dataBytes = total * 2;
                byte[] h = new byte[44];
                putStr(h, 0, "RIFF"); putU32(h, 4, 36 + dataBytes); putStr(h, 8, "WAVE");
                putStr(h, 12, "fmt "); putU32(h, 16, 16); putU16(h, 20, 1); putU16(h, 22, 1);
                putU32(h, 24, 24000); putU32(h, 28, 48000); putU16(h, 32, 2); putU16(h, 34, 16);
                putStr(h, 36, "data"); putU32(h, 40, dataBytes);
                fos.write(h);
                for (float[] c : chunks) for (float v : c) {
                    int s = Math.round(Math.max(-1f, Math.min(1f, v)) * 32767f);
                    fos.write(s & 0xff); fos.write((s >> 8) & 0xff);
                }
            }
            double audioSec = total / 24000.0;
            System.out.printf("cloned-voice samples=%d audio=%.2fs rms=%.4f peak=%.3f%n", n, audioSec, rms, peak);
            boolean ok = total > 24000 && rms > 0.008 && rms < 0.5 && peak <= 1.05 && audioSec < 30;
            System.out.println(ok ? "CLONE_HOST_PASS" : "CLONE_HOST_FAIL");
            if (!ok) System.exit(1);
        }
    }

    static float[] readWav24kMono(File f) throws Exception {
        byte[] all = Files.readAllBytes(f.toPath());
        int dataOff = -1;
        for (int i = 12; i + 8 < all.length; ) {
            String id = new String(all, i, 4, java.nio.charset.StandardCharsets.US_ASCII);
            long size = (all[i + 4] & 0xffL) | ((all[i + 5] & 0xffL) << 8) | ((all[i + 6] & 0xffL) << 16) | ((all[i + 7] & 0xffL) << 24);
            if (id.equals("data")) { dataOff = i + 8; break; }
            i += 8 + (int) size + (int) (size & 1);
        }
        if (dataOff < 0) throw new IllegalArgumentException("no data chunk");
        int frames = (all.length - dataOff) / 2;
        float[] out = new float[frames];
        for (int i = 0; i < frames; i++) {
            int v = (short) ((all[dataOff + 2 * i] & 0xff) | ((all[dataOff + 2 * i + 1] & 0xff) << 8));
            out[i] = v / 32768f;
        }
        return out;
    }

    private static void putStr(byte[] b, int o, String s) { byte[] x = s.getBytes(java.nio.charset.StandardCharsets.US_ASCII); System.arraycopy(x, 0, b, o, x.length); }
    private static void putU16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
    private static void putU32(byte[] b, int o, long v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24); }
}
