package app.sila.tts.audio;

import java.util.Arrays;

/**
 * Pure-Java prompt preparation for voice cloning (no Android / ONNX imports,
 * covered by the desktop host tests in tools/host-test/TestMain.java).
 *
 * <p>The ONNX {@code mimi_encoder.onnx} shipped in the model packs is exported
 * with a fixed 4 s window ({@value #WINDOW_SAMPLES} samples @ 24 kHz) and
 * always emits 50 latent frames. Pocket-TTS' reference implementation instead
 * encodes the full prompt (up to 30 s) and ends it on a pause relative to the
 * loudest frame. On a phone prompt (often 4-15 s, sometimes recorded quietly)
 * simply cropping to 4 s cuts speech mid-word and drops the trailing pause,
 * which corrupts the speaker embedding: the cloned voice comes out as a
 * different person / the wrong gender (real-device bug reported Dec 2025).
 *
 * <p>This class prepares the fixed window the way the precomputed voices were
 * made, so short and long prompts both end on a pause:
 * <ol>
 *   <li>measure 20 ms frame energy, find the loudest frame;</li>
 *   <li>trim leading/trailing silence (frames quieter than loudest − 35 dB,
 *       the same floor as pocket-tts' {@code end_on_pause});</li>
 *   <li>peak-normalise the speech to 0.9 (gain capped at 50x) — int8 encoders
 *       degrade badly on -34 dBFS phone recordings;</li>
 *   <li>keep at most 3.92 s of speech, apply a 20 ms fade-out and leave
 *       80 ms of zeros at the end (the pause the model expects).</li>
 * </ol>
 */
public final class VoicePrompt {
    /** Samples in the fixed 4 s encoder window (96000 @ 24 kHz). */
    public static final int WINDOW_SAMPLES = 96000;
    /** Speech part of the window (3.92 s), leaving 80 ms of silence. */
    public static final int MAX_SPEECH = WINDOW_SAMPLES - 1920;
    /** Reference end_on_pause floor: frames below (loudest − 35 dB) are silence. */
    public static final double SILENCE_FLOOR_DB = 35.0;
    /** Target peak after normalisation. */
    public static final float TARGET_PEAK = 0.9f;

    private VoicePrompt() { }

    /**
     * Turn a raw mono prompt at [sr] Hz into the fixed 4 s window.
     * @throws IllegalArgumentException if the prompt is empty, too short or
     *         has no audible speech.
     */
    public static float[] prepareWindow(float[] wav, int sr) {
        if (wav == null || wav.length == 0) throw new IllegalArgumentException("prompt is empty");
        int frame = Math.max(1, sr / 50); // 20 ms
        int nf = wav.length / frame;
        if (nf == 0) throw new IllegalArgumentException("prompt is too short");
        double[] ms = new double[nf];
        double maxE = 0;
        for (int i = 0; i < nf; i++) {
            double s = 0;
            for (int j = 0; j < frame; j++) {
                float v = wav[i * frame + j];
                s += (double) v * v;
            }
            ms[i] = s / frame;
            if (ms[i] > maxE) maxE = ms[i];
        }
        if (maxE < 1e-10) throw new IllegalArgumentException("prompt has no audible speech");
        double maxDb = 10 * Math.log10(maxE);
        int first = -1, last = -1;
        for (int i = 0; i < nf; i++) {
            double db = 10 * Math.log10(Math.max(1e-12, ms[i]));
            if (db > maxDb - SILENCE_FLOOR_DB) {
                if (first < 0) first = i;
                last = i;
            }
        }
        if (first < 0) throw new IllegalArgumentException("prompt has no audible speech");
        int s0 = first * frame;
        int s1 = Math.min(wav.length, (last + 1) * frame);
        float peak = 0;
        for (int i = s0; i < s1; i++) peak = Math.max(peak, Math.abs(wav[i]));
        float gain = peak > 1e-4f ? Math.min(TARGET_PEAK / peak, 50f) : 1f;
        int take = Math.min(s1 - s0, MAX_SPEECH);
        float[] out = new float[WINDOW_SAMPLES]; // zeros after "take" = 80 ms+ pause
        for (int i = 0; i < take; i++) out[i] = wav[s0 + i] * gain;
        int fade = Math.min(sr / 50, take); // 20 ms fade, like pocket-tts end_on_pause
        for (int i = 0; i < fade; i++) out[take - fade + i] *= 1f - (float) i / Math.max(1, fade);
        return out;
    }

    /** Largest absolute sample in [a]. */
    public static float peak(float[] a) {
        float p = 0;
        for (float v : a) p = Math.max(p, Math.abs(v));
        return p;
    }

    /** Number of trailing zero samples. */
    public static int trailingZeros(float[] a) {
        int n = 0;
        for (int i = a.length - 1; i >= 0 && a[i] == 0f; i--) n++;
        return n;
    }

    /** Index of the last non-zero sample, or -1. */
    public static int lastNonZero(float[] a) {
        for (int i = a.length - 1; i >= 0; i--) if (a[i] != 0f) return i;
        return -1;
    }

    /** Convenience for tests: number of audible 20 ms frames. */
    public static int audibleFrames(float[] wav, int sr) {
        int frame = Math.max(1, sr / 50);
        int nf = wav.length / frame;
        int n = 0;
        for (int i = 0; i < nf; i++) {
            double s = 0;
            for (int j = 0; j < frame; j++) s += (double) wav[i * frame + j] * wav[i * frame + j];
            if (s / frame > 1e-10) n++;
        }
        return n;
    }

    /** Copy of [a] with leading/trailing applied gain (test helper). */
    public static float[] withGain(float[] a, float g) {
        float[] o = Arrays.copyOf(a, a.length);
        for (int i = 0; i < o.length; i++) o[i] *= g;
        return o;
    }
}
