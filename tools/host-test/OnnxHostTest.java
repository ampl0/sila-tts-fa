import app.sila.tts.engine.OnnxPocketCore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Host test: run the Java ONNX pocket-tts loop on desktop ORT. Args: packDir precisionDir embBin tokenIdsCsv outWav */
public class OnnxHostTest {
    public static void main(String[] args) throws Exception {
        File pack = new File(args[0]);
        File prec = new File(args[1]);
        File emb = new File(args[2]);
        String[] idStrs = args[3].split(",");
        long[] ids = new long[idStrs.length];
        for (int i = 0; i < ids.length; i++) ids[i] = Long.parseLong(idStrs[i].trim());
        long seed = args.length > 4 ? Long.parseLong(args[4]) : 42L;

        long t0 = System.nanoTime();
        try (OnnxPocketCore core = new OnnxPocketCore(pack, prec, 2)) {
            core.setVoiceEmb(OnnxPocketCore.readEmbBin(emb));
            List<float[]> chunks = new ArrayList<>();
            long g0 = System.nanoTime();
            int n = core.generate(ids, 0.3, seed, (pcm, off, len) -> {
                float[] c = new float[len];
                System.arraycopy(pcm, off, c, 0, len);
                chunks.add(c);
            });
            double genSec = (System.nanoTime() - g0) / 1e9;
            int total = chunks.stream().mapToInt(c -> c.length).sum();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            for (float[] c : chunks) for (float v : c) {
                int s = Math.round(Math.max(-1f, Math.min(1f, v)) * 32767f);
                baos.write(s & 0xff); baos.write((s >> 8) & 0xff);
            }
            byte[] pcm = baos.toByteArray();
            // write wav via simple header
            File out = new File(args.length > 5 ? args[5] : "/tmp/opencode/cilla/onnx-host.wav");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                byte[] h = new byte[44];
                putStr(h, 0, "RIFF"); putU32(h, 4, 36 + pcm.length); putStr(h, 8, "WAVE");
                putStr(h, 12, "fmt "); putU32(h, 16, 16); putU16(h, 20, 1); putU16(h, 22, 1);
                putU32(h, 24, 24000); putU32(h, 28, 48000); putU16(h, 32, 2); putU16(h, 34, 16);
                putStr(h, 36, "data"); putU32(h, 40, pcm.length);
                fos.write(h); fos.write(pcm);
            }
            double rms = 0; float peak = 0;
            for (float[] c : chunks) for (float v : c) { rms += (double) v * v; peak = Math.max(peak, Math.abs(v)); }
            rms = total > 0 ? Math.sqrt(rms / total) : 0;
            double audioSec = total / 24000.0;
            System.out.printf("samples=%d audio=%.2fs genWall=%.2fs RTF=%.3f rms=%.4f peak=%.3f totalWall=%.2fs%n",
                    n, audioSec, genSec, audioSec > 0 ? genSec / audioSec : 0, rms, peak, (System.nanoTime() - t0) / 1e9);
            boolean ok = total > 24000 && rms > 0.01 && rms < 0.5 && peak <= 1.05 && audioSec < 30;
            System.out.println(ok ? "ONNX_HOST_PASS" : "ONNX_HOST_FAIL");
            if (!ok) System.exit(1);
        }
    }

    private static void putStr(byte[] b, int o, String s) { byte[] x = s.getBytes(java.nio.charset.StandardCharsets.US_ASCII); System.arraycopy(x, 0, b, o, x.length); }
    private static void putU16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
    private static void putU32(byte[] b, int o, long v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24); }
}
