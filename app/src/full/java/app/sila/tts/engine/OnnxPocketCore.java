package app.sila.tts.engine;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Pocket-TTS (Cilla Mini/Lite) ONNX generation loop — pure Java over the ONNX
 * Runtime Java API, so it is host-testable on a desktop JVM.
 *
 * Graph contract (verified against nativelda int8 exports):
 *  text_conditioner: token_ids int64[1,N]        -> text_embeddings f32[1,N,512]
 *  flow_lm_kv:       sequence f32[1,T,32], text_embeddings f32[1,W,512],
 *                    past_keys/values f32[8,1,P,8,64]
 *                  -> hidden f32[1,1,64], eos f32[1,1,1], present_keys/values
 *  flow_net:         c f32[1,64], x f32[1,32]    -> out f32[1,32] (drifting, 1 step, output as-is)
 *  mimi_decoder:     latent f32[1,F,32]          -> audio f32[1,1,F*1920] @24kHz
 *  mimi_encoder:     audio f32[1,1,S]            -> latent f32[1,50,32] (always 50 frames)
 *
 * Constants (tts_constants.bin, f32 LE): bos_emb[32], emb_mean[32], emb_std[32],
 * bos_before_voice[512], speaker_proj_weight[512x32].
 *
 * Generation is the upstream pocket-tts loop: voice prefill -> snapshot KV ->
 * text prefill -> one latent frame per step until the raw EOS logit exceeds
 * -2.0 (ignored for the first 6 steps; frames_after_eos=0 as in speak_fa.py),
 * then one stateless mimi decode of the whole utterance.
 */
public final class OnnxPocketCore implements AutoCloseable {

    /** Sink for decoded float chunks (1920*K samples). Return value ignored. */
    public interface AudioSink { void onAudio(float[] pcm, int offset, int length); }

    private static final int LDIM = 32;
    private static final int COND_DIM = 512;
    private static final float EOS_THRESHOLD = -2.0f;
    private static final int MIN_FRAMES_BEFORE_EOS = 6;

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession.SessionOptions opts;
    private OrtSession textConditioner, flowLmKv, flowNet, mimiDecoder, mimiEncoder;

    private final float[] bosEmb = new float[LDIM];
    private final float[] embMean = new float[LDIM];
    private final float[] embStd = new float[LDIM];
    private final float[] bosBeforeVoice = new float[COND_DIM];
    private final float[] speakerProj = new float[COND_DIM * LDIM]; // [512,32] row-major

    private float[] voiceEmb; // [T,512] without bos row (precomputed .emb.bin layout)
    private float[] voiceSnapK, voiceSnapV;
    private long[] voiceSnapShape;

    public OnnxPocketCore(File packDir, File precisionDir, int threads) throws OrtException, IOException {
        opts = new OrtSession.SessionOptions();
        opts.setIntraOpNumThreads(Math.max(1, threads));
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        loadConstants(new File(packDir, "tts_constants.bin"));
        textConditioner = env.createSession(new File(precisionDir, "text_conditioner.onnx").getAbsolutePath(), opts);
        flowLmKv = env.createSession(new File(precisionDir, "flow_lm_kv.onnx").getAbsolutePath(), opts);
        flowNet = env.createSession(new File(precisionDir, "flow_net.onnx").getAbsolutePath(), opts);
        mimiDecoder = env.createSession(new File(precisionDir, "mimi_decoder.onnx").getAbsolutePath(), opts);
        File enc = new File(precisionDir, "mimi_encoder.onnx");
        if (enc.isFile()) mimiEncoder = env.createSession(enc.getAbsolutePath(), opts);
    }

    private void loadConstants(File f) throws IOException {
        byte[] all = Files.readAllBytes(f.toPath());
        if (all.length < 2432 + COND_DIM * LDIM * 4) throw new IOException("tts_constants.bin too small: " + all.length);
        FloatBuffer fb = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        fb.get(bosEmb); fb.get(embMean); fb.get(embStd); fb.get(bosBeforeVoice); fb.get(speakerProj);
    }

    public boolean hasEncoder() { return mimiEncoder != null; }

    /** Set the voice from a precomputed embedding ([T,512] rows, no BOS row) and snapshot its KV. */
    public void setVoiceEmb(float[] embFlat) throws OrtException {
        voiceEmb = embFlat;
        // voice prefix = [bos_before_voice] ++ emb  -> prefill with empty seq
        int t = embFlat.length / COND_DIM;
        float[] prefix = new float[(t + 1) * COND_DIM];
        System.arraycopy(bosBeforeVoice, 0, prefix, 0, COND_DIM);
        System.arraycopy(embFlat, 0, prefix, COND_DIM, embFlat.length);
        long[] prefixShape = {1, t + 1, COND_DIM};
        float[] emptySeq = new float[0];
        // layer count from session input shape (dim0 may be dynamic -> assume 8, verified via output)
        KvOut out = runKv(emptySeq, new long[]{1, 0, LDIM}, prefix, prefixShape, new float[0], new float[0], new long[]{8, 1, 0, 8, 64});
        voiceSnapK = out.keys; voiceSnapV = out.values; voiceSnapShape = out.shape;
    }

    private static final class KvOut {
        float[] hidden, eos, keys, values; long[] shape;
    }

    private KvOut runKv(float[] seq, long[] seqShape, float[] textEmb, long[] textShape,
                        float[] pastK, float[] pastV, long[] pastShape) throws OrtException {
        // ORT Java: plain tensors
        try (OnnxTensor seqT = OnnxTensor.createTensor(env, FloatBuffer.wrap(seq), seqShape);
             OnnxTensor embT = OnnxTensor.createTensor(env, FloatBuffer.wrap(textEmb), textShape);
             OnnxTensor pkT = OnnxTensor.createTensor(env, FloatBuffer.wrap(pastK), pastShape);
             OnnxTensor pvT = OnnxTensor.createTensor(env, FloatBuffer.wrap(pastV), pastShape)) {
            Map<String, OnnxTensor> in = new HashMap<>();
            in.put("sequence", seqT);
            in.put("text_embeddings", embT);
            in.put("past_keys", pkT);
            in.put("past_values", pvT);
            try (OrtSession.Result r = flowLmKv.run(in)) {
                KvOut o = new KvOut();
                o.hidden = floatArray((OnnxTensor) r.get(0));
                o.eos = floatArray((OnnxTensor) r.get(1));
                OnnxTensor k = (OnnxTensor) r.get(2);
                OnnxTensor v = (OnnxTensor) r.get(3);
                long[] ks = ((TensorInfo) k.getInfo()).getShape();
                o.shape = ks.clone();
                o.keys = floatArray(k);
                o.values = floatArray(v);
                return o;
            }
        }
    }


    private static float[] floatArray(OnnxTensor t) throws OrtException {
        FloatBuffer fb = t.getFloatBuffer();
        float[] out = new float[fb.remaining()];
        fb.get(out);
        return out;
    }

    private float[] runTextConditioner(long[] tokenIds) throws OrtException {
        try (OnnxTensor ids = OnnxTensor.createTensor(env, LongBuffer.wrap(tokenIds), new long[]{1, tokenIds.length});
             OrtSession.Result r = textConditioner.run(Map.of("token_ids", ids))) {
            return floatArray((OnnxTensor) r.get(0));
        }
    }

    private float[] runFlowNet(float[] c64, float[] x32) throws OrtException {
        try (OnnxTensor ct = OnnxTensor.createTensor(env, FloatBuffer.wrap(c64), new long[]{1, 64});
             OnnxTensor xt = OnnxTensor.createTensor(env, FloatBuffer.wrap(x32), new long[]{1, 32});
             OrtSession.Result r = flowNet.run(Map.of("c", ct, "x", xt))) {
            return floatArray((OnnxTensor) r.get(0));
        }
    }

    private float[] runMimiDecoder(float[] latentsFlat, int frames) throws OrtException {
        try (OnnxTensor lt = OnnxTensor.createTensor(env, FloatBuffer.wrap(latentsFlat), new long[]{1, frames, LDIM});
             OrtSession.Result r = mimiDecoder.run(Map.of("latent", lt))) {
            return floatArray((OnnxTensor) r.get(0));
        }
    }

    /**
     * Generate audio for one tokenized sentence piece in [voiceEmb]'s voice.
     * @return number of audio samples emitted.
     */
    public int generate(long[] tokenIds, double temperature, long seed, AudioSink sink) throws OrtException {
        if (voiceSnapK == null) throw new IllegalStateException("voice not set");
        float[] textEmb = runTextConditioner(tokenIds);
        long[] textShape = {1, tokenIds.length, COND_DIM};
        // text prefill from voice snapshot (seq empty, discard outputs)
        KvOut pre = runKv(new float[0], new long[]{1, 0, LDIM}, textEmb, textShape,
                voiceSnapK.clone(), voiceSnapV.clone(), voiceSnapShape.clone());
        float[] pastK = pre.keys, pastV = pre.values;
        long[] pastShape = pre.shape;

        int maxGen = (int) Math.ceil((tokenIds.length / 3.0 + 2.0) * 12.5);
        List<float[]> latents = new ArrayList<>();
        float[] seq = bosEmb.clone();
        Random rnd = new Random(seed);
        float noiseScale = (float) Math.sqrt(Math.max(0.0, temperature));
        int eosStep = -1;
        for (int step = 0; step < maxGen; step++) {
            KvOut out = runKv(seq, new long[]{1, 1, LDIM}, new float[0], new long[]{1, 0, COND_DIM},
                    pastK, pastV, pastShape);
            pastK = out.keys; pastV = out.values; pastShape = out.shape;
            float eos = out.eos.length > 0 ? out.eos[0] : -100f;
            if (step >= MIN_FRAMES_BEFORE_EOS && eos > EOS_THRESHOLD && eosStep < 0) eosStep = step;
            if (eosStep >= 0 && step >= eosStep) break; // frames_after_eos = 0 (speak_fa.py)
            float[] hidden = out.hidden; // [64]
            float[] noise = new float[LDIM];
            if (noiseScale > 0) for (int i = 0; i < LDIM; i++) noise[i] = (float) rnd.nextGaussian() * noiseScale;
            float[] latent = runFlowNet(hidden, noise);
            latents.add(latent);
            seq = latent;
        }
        if (latents.isEmpty()) return 0;
        // denormalize + a single stateless decode
        float[] frames = new float[latents.size() * LDIM];
        for (int t = 0; t < latents.size(); t++) {
            float[] l = latents.get(t);
            for (int i = 0; i < LDIM; i++) frames[t * LDIM + i] = l[i] * embStd[i] + embMean[i];
        }
        float[] audio = runMimiDecoder(frames, latents.size());
        sink.onAudio(audio, 0, audio.length);
        return audio.length;
    }

    /**
     * Encode a 24 kHz mono prompt into a precomputed voice embedding.
     * The exported encoder always emits 50 frames (first 4 s window); the prompt
     * is end-on-pause trimmed, then sliced/padded to 96000 samples.
     * @return [50*512] floats (no BOS row), ready to save as .emb.bin LE float32.
     */
    public float[] encodePromptToEmb(float[] wav24k) throws OrtException {
        if (mimiEncoder == null) throw new IllegalStateException("mimi_encoder.onnx missing in pack");
        float[] trimmed = endOnPause(wav24k, 24000);
        float[] input = new float[96000];
        System.arraycopy(trimmed, 0, input, 0, Math.min(trimmed.length, 96000));
        float[] latent;
        try (OnnxTensor at = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), new long[]{1, 1, 96000});
             OrtSession.Result r = mimiEncoder.run(Map.of("audio_pcm", at))) {
            latent = floatArray((OnnxTensor) r.get(0)); // [1,50,32]
        }
        int frames = latent.length / LDIM;
        float[] emb = new float[frames * COND_DIM];
        for (int t = 0; t < frames; t++) {
            for (int o = 0; o < COND_DIM; o++) {
                double s = 0;
                int wBase = o * LDIM;
                for (int i2 = 0; i2 < LDIM; i2++) s += latent[t * LDIM + i2] * speakerProj[wBase + i2];
                emb[t * COND_DIM + o] = (float) s;
            }
        }
        return emb;
    }

    /** Cut trailing silence beyond -35 dBFS (20 ms frames), fade last 20 ms, append 80 ms zeros. */
    static float[] endOnPause(float[] a, int sr) {
        int win = sr / 50;
        int lastLoud = -1;
        for (int i = 0; i + win <= a.length; i += win) {
            double s = 0;
            for (int j = i; j < i + win; j++) s += (double) a[j] * a[j];
            double rmsDb = 10 * Math.log10(Math.max(1e-12, s / win));
            if (rmsDb > -35.0) lastLoud = i;
        }
        int end = lastLoud < 0 ? a.length : Math.min(a.length, lastLoud + win);
        float[] out = new float[end + (int) (0.08 * sr)];
        System.arraycopy(a, 0, out, 0, end);
        int fade = Math.min(sr / 50, end);
        for (int i = 0; i < fade; i++) {
            float g = 1f - (float) i / Math.max(1, fade);
            out[end - fade + i] *= g;
        }
        return out;
    }

    public static float[] readEmbBin(File f) throws IOException {
        byte[] all = Files.readAllBytes(f.toPath());
        int n = all.length / 4;
        float[] out = new float[n];
        ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out);
        return out;
    }

    public static void writeEmbBin(File f, float[] emb) throws IOException {
        ByteBuffer bb = ByteBuffer.allocate(emb.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        bb.asFloatBuffer().put(emb);
        Files.write(f.toPath(), bb.array());
    }

    @Override public void close() throws OrtException {
        if (textConditioner != null) textConditioner.close();
        if (flowLmKv != null) flowLmKv.close();
        if (flowNet != null) flowNet.close();
        if (mimiDecoder != null) mimiDecoder.close();
        if (mimiEncoder != null) mimiEncoder.close();
        opts.close();
    }
}
