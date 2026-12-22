import app.sila.tts.engine.OnnxPocketCore;
import app.sila.tts.audio.WavIo;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Host voice-clone quality regression test (Dec 2025).
 *
 * Reproduces the real-device bug "cloned male voice comes out female / very
 * different from source": the ONNX mimi_encoder is fixed to a 4 s window, so
 * the old code cropped prompts longer than 4 s mid-word (dropping the trailing
 * pause) and trimmed with an absolute -35 dBFS threshold. Male 8-14 s and
 * quiet prompts then produced garbage/high-pitched speech.
 *
 * This test clones a male prompt as-is, repeated to 12 s and 12 s scaled to
 * ~-30 dBFS, plus a female prompt, generates one sentence per clone and checks
 * median F0 (autocorrelation) and RMS.
 *
 * Args: packDir precisionDir maleWav femaleWav tokenIdsCsv
 * Exit 0 = PASS.
 */
public class OnnxCloneQualityHostTest {
    static final int SR = 24000;

    static double medianF0(float[] a) {
        List<Double> f0 = new ArrayList<>();
        int win = 960; // 40 ms
        for (int s = 0; s + win < a.length; s += 480) {
            double rms = 0;
            for (int i = 0; i < win; i++) rms += a[s + i] * a[s + i];
            if (Math.sqrt(rms / win) < 0.01) continue;
            double best = 0; int bl = 0;
            for (int lag = 60; lag <= 400; lag++) { // 400 Hz .. 60 Hz
                double c = 0, e1 = 0, e2 = 0;
                for (int i = 0; i < win - lag; i++) {
                    c += a[s + i] * a[s + i + lag];
                    e1 += a[s + i] * a[s + i];
                    e2 += a[s + i + lag] * a[s + i + lag];
                }
                double r = c / Math.sqrt(e1 * e2 + 1e-12);
                if (r > best) { best = r; bl = lag; }
            }
            if (best > 0.5 && bl > 0) f0.add((double) SR / bl);
        }
        if (f0.isEmpty()) return 0;
        Collections.sort(f0);
        return f0.get(f0.size() / 2);
    }

    static float[] concat(float[]... parts) {
        int n = 0;
        for (float[] p : parts) n += p.length;
        float[] o = new float[n];
        int k = 0;
        for (float[] p : parts) { System.arraycopy(p, 0, o, k, p.length); k += p.length; }
        return o;
    }

    public static void main(String[] args) throws Exception {
        File pack = new File(args[0]);
        File prec = new File(args[1]);
        WavIo.Wav mw = WavIo.read(new File(args[2]));
        WavIo.Wav fw = WavIo.read(new File(args[3]));
        float[] male = mw.sampleRate == SR ? mw.samples : WavIo.resample(mw.samples, mw.sampleRate, SR);
        float[] female = fw.sampleRate == SR ? fw.samples : WavIo.resample(fw.samples, fw.sampleRate, SR);
        String[] idStrs = args[4].split(",");
        long[] ids = new long[idStrs.length];
        for (int i = 0; i < ids.length; i++) ids[i] = Long.parseLong(idStrs[i].trim());

        float[] sil = new float[(int) (0.3 * SR)];
        float[] male8 = concat(male, sil, Arrays.copyOf(male, (int) (3.2 * SR)));
        float[] male12 = concat(male, sil, male, sil, Arrays.copyOf(male, (int) (3.2 * SR)));
        float[] male12quiet = new float[male12.length];
        for (int i = 0; i < male12.length; i++) male12quiet[i] = male12[i] * 0.03f; // ~-30 dBFS

        Map<String, float[]> prompts = new LinkedHashMap<>();
        prompts.put("male(original)", male);
        prompts.put("male_8s", male8);
        prompts.put("male_12s", male12);
        prompts.put("male_12s_quiet", male12quiet);
        prompts.put("female(original)", female);

        boolean ok = true;
        double maleF0 = 0;
        try (OnnxPocketCore core = new OnnxPocketCore(pack, prec, 2)) {
            if (!core.hasEncoder()) { System.out.println("CLONE_QUALITY_FAIL no encoder in pack"); System.exit(1); }
            for (Map.Entry<String, float[]> e : prompts.entrySet()) {
                float[] emb = core.encodePromptToEmb(e.getValue());
                core.setVoiceEmb(emb);
                List<float[]> chunks = new ArrayList<>();
                core.generate(ids, 0.3, 42L, (pcm, off, len) -> chunks.add(Arrays.copyOfRange(pcm, off, off + len)));
                int total = 0;
                for (float[] c : chunks) total += c.length;
                float[] all = new float[total];
                int o = 0;
                for (float[] c : chunks) { System.arraycopy(c, 0, all, o, c.length); o += c.length; }
                double rms = 0;
                for (float v : all) rms += (double) v * v;
                rms = total > 0 ? Math.sqrt(rms / total) : 0;
                double f0 = medianF0(all);
                boolean isMale = e.getKey().startsWith("male");
                boolean voiceOk;
                if (isMale) {
                    if (maleF0 == 0) maleF0 = f0;
                    voiceOk = f0 > 60 && f0 < 160 && Math.abs(f0 - maleF0) <= 0.20 * maleF0;
                } else {
                    voiceOk = f0 > 140 && f0 < 300;
                }
                boolean audioOk = total > SR && rms > 0.02 && rms < 0.35;
                boolean pass = voiceOk && audioOk;
                if (!pass) ok = false;
                System.out.printf("  %-18s prompt=%.2fs T=%d dur=%.2fs rms=%.4f F0=%.0fHz %s%n",
                        e.getKey(), e.getValue().length / 24000.0, emb.length / core.condDim(),
                        total / 24000.0, rms, f0, pass ? "PASS" : "FAIL");
            }
        }
        System.out.println(ok ? "CLONE_QUALITY_PASS" : "CLONE_QUALITY_FAIL");
        System.exit(ok ? 0 : 1);
    }
}
