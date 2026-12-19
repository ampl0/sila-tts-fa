package app.sila.tts.audio;

import java.util.Arrays;

/** Audio cleanup ported from web/persian.js (trimSilence, cleanStart, joinPieces) + extras. Pure Java. */
public final class AudioDsp {

    private AudioDsp() {}

    public static float[] trimSilence(float[] a, int sr, int keepMs) {
        if (a.length == 0) return a;
        double sum = 0;
        for (float v : a) sum += (double) v * v;
        double rms = Math.sqrt(sum / a.length);
        if (rms <= 0) return a;
        int win = Math.max(1, (int) (0.02 * sr));
        double thr = 0.04 * rms;
        int first = -1, last = -1;
        for (int i = 0; i < Math.max(a.length - win, 1); i += win) {
            int end = Math.min(i + win, a.length);
            double s = 0;
            for (int j = i; j < end; j++) s += (double) a[j] * a[j];
            if (Math.sqrt(s / (end - i)) > thr) { if (first < 0) first = i; last = i; }
        }
        if (first < 0) return a;
        int margin = keepMs * sr / 1000;
        int from = Math.max(0, first - margin);
        int to = Math.min(a.length, last + win + margin);
        return Arrays.copyOfRange(a, from, to);
    }

    /** Mute the model opening burst (first 70 ms) with a 20 ms fade-in — as in speak_fa.py. */
    public static float[] cleanStart(float[] a, int sr, int muteMs, int fadeMs) {
        float[] out = a.clone();
        int m = muteMs * sr / 1000, f = fadeMs * sr / 1000;
        int upto = Math.min(m, out.length);
        Arrays.fill(out, 0, upto, 0f);
        int n = Math.max(0, Math.min(out.length, m + f) - m);
        for (int k = 0; k < n; k++) out[m + k] *= n > 1 ? (float) k / (n - 1) : 0f;
        return out;
    }

    public static float[] joinPieces(java.util.List<float[]> pieces, int sr, double pauseSec) {
        int gap = (int) Math.floor(pauseSec * sr);
        int total = 0;
        for (float[] p : pieces) total += p.length;
        total += gap * Math.max(0, pieces.size() - 1);
        float[] out = new float[total];
        int pos = 0;
        for (int i = 0; i < pieces.size(); i++) {
            System.arraycopy(pieces.get(i), 0, out, pos, pieces.get(i).length);
            pos += pieces.get(i).length + (i < pieces.size() - 1 ? gap : 0);
        }
        return out;
    }

    /** Peak-normalize to target peak (loudness guard, no clipping). */
    public static float[] peakNormalize(float[] a, float targetPeak) {
        float peak = 0;
        for (float v : a) peak = Math.max(peak, Math.abs(v));
        if (peak <= 1e-6f || peak >= targetPeak) return a;
        float g = targetPeak / peak;
        if (g > 4f) g = 4f;
        float[] out = new float[a.length];
        for (int i = 0; i < a.length; i++) out[i] = a[i] * g;
        return out;
    }

    /**
     * WSOLA time-stretch by {@code rate} (1.25 = 25% faster, pitch preserved).
     * Window 20 ms, synthesis hop = window/rate, analysis hop = window/2 with
     * correlation alignment in a small search range. Good enough for TTS rate
     * control from the system sliders; identity at rate 1.
     */
    public static float[] timeStretch(float[] in, int sr, double rate) {
        if (Math.abs(rate - 1.0) < 0.01 || in.length < sr / 20) return in;
        int win = Math.max(16, sr / 50); // 20 ms
        int synHop = Math.max(1, (int) Math.round(win / rate));
        int anaHop = win / 2;
        int outLen = (int) Math.round((double) in.length / rate) + win;
        float[] out = new float[outLen];
        float[] norm = new float[outLen];
        java.util.function.DoubleUnaryOperator hann = i -> 0.5 - 0.5 * Math.cos(2 * Math.PI * i / Math.max(1, win - 1));
        int outPos = 0, anaPos = 0;
        while (anaPos + win < in.length && outPos + win < outLen) {
            int best = anaPos;
            if (outPos > 0) {
                int search = win / 4;
                double bestScore = -1;
                for (int cand = Math.max(0, anaPos - search); cand <= Math.min(in.length - win, anaPos + search); cand++) {
                    double score = 0;
                    for (int i = 0; i < Math.min(win, 64); i++) {
                        double a = out[outPos + i] * norm[outPos + i] > 0 ? out[outPos + i] : 0;
                        double b = in[cand + i];
                        score += a * b;
                    }
                    if (score > bestScore) { bestScore = score; best = cand; }
                }
            }
            for (int i = 0; i < win; i++) {
                double w = hann.applyAsDouble(i);
                out[outPos + i] += (float) (in[best + i] * w);
                norm[outPos + i] += (float) w;
            }
            outPos += synHop;
            anaPos += anaHop;
            anaPos = Math.min(anaPos, Math.max(0, best + anaHop));
        }
        for (int i = 0; i < outLen; i++) if (norm[i] > 1e-4f) out[i] /= norm[i];
        int used = Math.min(outPos, outLen);
        return used < outLen ? Arrays.copyOf(out, used) : out;
    }

    /** RMS loudness in dBFS (diagnostics). */
    public static double rmsDb(float[] a) {
        if (a.length == 0) return -120;
        double s = 0;
        for (float v : a) s += (double) v * v;
        double rms = Math.sqrt(s / a.length);
        return rms <= 1e-9 ? -120 : 20 * Math.log10(rms);
    }

    public static float peak(float[] a) {
        float p = 0;
        for (float v : a) p = Math.max(p, Math.abs(v));
        return p;
    }
}
