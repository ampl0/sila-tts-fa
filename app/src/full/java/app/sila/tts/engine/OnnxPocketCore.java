package app.sila.tts.engine;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import ai.onnxruntime.providers.NNAPIFlags;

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
 *  text_conditioner: token_ids int64[1,N]        -> text_embeddings f32[1,N,COND]
 *  flow_lm_kv:       sequence f32[1,T,32], text_embeddings f32[1,W,COND],
 *                    past_keys/values f32[L,1,P,H,D]
 *                  -> hidden f32[1,1,HID], eos f32[1,1,1], present_keys/values
 *  flow_net:         Mini (drifting): c[1,64], x[1,32] -> out (latent as-is)
 *                    Lite (LSD, steps=1): c[1,1024], s=0, t=1, x=noise -> dir;
 *                    latent = noise + dir  (pocket-tts lsd_decode, DEFAULT steps=1)
 *  mimi_decoder:     latent f32[1,F,32]          -> audio f32[1,1,F*1920] @24kHz
 *  mimi_encoder:     audio f32[1,1,S]            -> latent f32[1,50,32] (always 50 frames)
 *
 * Dimensions (COND, HID, L, H, D, flow kind) are read from the graphs/constants of
 * the pack itself: Mini = 512/64/8x8, drifting; Lite = 1024/1024/6x16, LSD.
 * Constants file layout (f32 LE): bos_emb[32], emb_mean[32], emb_std[32],
 * bos_before_voice[COND], speaker_proj_weight[COND x 32]; hence
 * COND = (numFloats - 96) / 33.
 *
 * Generation is the upstream pocket-tts loop: voice prefill -> snapshot KV ->
 * text prefill -> one latent frame per step until the raw EOS logit exceeds
 * -2.0 (ignored for the first 6 steps; frames_after_eos=0 as in speak_fa.py),
 * then one stateless mimi decode of the whole utterance.
 */
public final class OnnxPocketCore implements AutoCloseable {

    /** Sink for decoded float chunks. */
    public interface AudioSink { void onAudio(float[] pcm, int offset, int length); }

    private static final int LDIM = 32;
    private static final float EOS_THRESHOLD = -2.0f;
    private static final int MIN_FRAMES_BEFORE_EOS = 6;

    /** Graph roles: EP choice differs per role (NNAPI hates tiny dynamic-shape graphs). */
    public enum Role { TEXT, LM, FLOW, DECODER, ENCODER }

    /** Pluggable log sink so the Android side can route tuning messages to SilaLog. */
    public interface Logger { void log(String message); }

    /**
     * Runtime tuning knobs (all optional, all safe defaults):
     *  - threads: ORT intra-op pool size (use HwProfile.recommendedThreads on Android),
     *  - epMode: "off" (CPU), "auto" (NNAPI for the fixed-shape encoder only),
     *            "nnapi" (encoder+decoder), "nnapi_all" (every graph), "xnnpack",
     *  - cacheDir/cacheKey: on-disk ORT optimized-graph cache (skips graph fusion on
     *    later launches; ~100-400 ms saved per graph on phones),
     *  - allowSpinning: ORT's default busy-wait between parallel ops. Off = cooler
     *    and better battery, tiny latency cost.
     */
    public static final class Config {
        public int threads = 2;
        public String epMode = "off";
        public java.io.File cacheDir;
        public String cacheKey = "";
        public boolean allowSpinning = false;
        public boolean verbose = false;
        public Logger logger;

        public static Config withThreads(int threads) {
            Config c = new Config();
            c.threads = Math.max(1, threads);
            return c;
        }
    }

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final Config cfg;
    private final java.util.List<OrtSession.SessionOptions> optsToClose = new ArrayList<>();
    private final Map<String, String> backendByRole = new java.util.LinkedHashMap<>();
    private OrtSession textConditioner, flowLmKv, flowNet, mimiDecoder, mimiEncoder;

    private final int condDim;
    private final int hiddenDim;
    private final int kvLayers, kvHeads, kvHeadDim;
    private final boolean lsdFlow;

    private final float[] bosEmb = new float[LDIM];
    private final float[] embMean = new float[LDIM];
    private final float[] embStd = new float[LDIM];
    private float[] bosBeforeVoice;
    private float[] speakerProj;

    private float[] voiceSnapK, voiceSnapV;
    private long[] voiceSnapShape;

    public OnnxPocketCore(File packDir, File precisionDir, int threads) throws OrtException, IOException {
        this(packDir, precisionDir, Config.withThreads(threads));
    }

    public OnnxPocketCore(File packDir, File precisionDir, Config config) throws OrtException, IOException {
        cfg = config == null ? Config.withThreads(2) : config;
        log("tuning: threads=" + cfg.threads + " ep=" + cfg.epMode + " spinning=" + cfg.allowSpinning
                + " cache=" + (cfg.cacheDir == null ? "off" : cfg.cacheKey));

        float[][] loaded = loadConstants(new File(packDir, "tts_constants.bin")); // [bosEmb,embMean,embStd,bosBeforeVoice,speakerProj] partial
        System.arraycopy(loaded[0], 0, bosEmb, 0, LDIM);
        System.arraycopy(loaded[1], 0, embMean, 0, LDIM);
        System.arraycopy(loaded[2], 0, embStd, 0, LDIM);
        bosBeforeVoice = loaded[3];
        speakerProj = loaded[4];
        condDim = bosBeforeVoice.length;

        textConditioner = createSession(new File(precisionDir, "text_conditioner.onnx"), Role.TEXT);
        flowLmKv = createSession(new File(precisionDir, "flow_lm_kv.onnx"), Role.LM);
        flowNet = createSession(new File(precisionDir, "flow_net.onnx"), Role.FLOW);
        mimiDecoder = createSession(new File(precisionDir, "mimi_decoder.onnx"), Role.DECODER);
        File enc = new File(precisionDir, "mimi_encoder.onnx");
        if (enc.isFile()) mimiEncoder = createSession(enc, Role.ENCODER);
        log("backends: " + backendSummary());

        // KV shape from graph: past_keys [L,1,past,H,D]
        long[] kvShape = shapeOf(flowLmKv.getInputInfo().get("past_keys"));
        kvLayers = (int) kvShape[0];
        kvHeads = (int) kvShape[3];
        kvHeadDim = (int) kvShape[4];
        // hidden dim from flow_net input "c" [1,HID]
        hiddenDim = (int) shapeOf(flowNet.getInputInfo().get("c"))[1];
        lsdFlow = flowNet.getInputInfo().containsKey("t");
    }

    private void log(String msg) {
        if (cfg.logger != null) cfg.logger.log("SilaOnnxTune: " + msg);
        else if (cfg.verbose) System.out.println("[ort] " + msg);
    }

    /** "CPU(4t)" / "NNAPI+CPU(4t)" / "XNNPACK(4t)" per graph, for the UI + benchmarks. */
    public String backendSummary() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : backendByRole.entrySet()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    public String epMode() { return cfg.epMode; }

    /**
     * Build SessionOptions for one graph role.
     *
     * NNAPI note (why not "everything on the NPU"): NNAPI compiles a subgraph per
     * input shape. flow_lm_kv runs once per 80 ms audio frame with a growing KV
     * cache and flow_net runs on tiny [1,64]/[1,32] tensors — both would trigger
     * constant recompilation and be slower than CPU. The encoder is fixed
     * [1,1,96000] and the decoder has one shape per sentence, so those are the
     * graphs that actually benefit from NPU/GPU delegation.
     */
    private OrtSession createSession(File model, Role role) throws OrtException, IOException {
        if (!model.isFile()) throw new IOException("missing graph: " + model.getName());
        String mode = cfg.epMode == null ? "off" : cfg.epMode;
        boolean tryNnapi = false, tryXnnpack = false;
        switch (mode) {
            case "nnapi_all": tryNnapi = true; break;
            case "nnapi": tryNnapi = role == Role.ENCODER || role == Role.DECODER; break;
            case "xnnpack": tryXnnpack = true; break;
            case "auto": tryNnapi = role == Role.ENCODER; break;
            default: break;
        }

        OrtSession.SessionOptions opts = baseOptions(role, tryNnapi || tryXnnpack ? null : model);
        String backend = "CPU(" + cfg.threads + "t)";
        if (tryNnapi) {
            try {
                java.util.EnumSet<NNAPIFlags> flags = java.util.EnumSet.of(NNAPIFlags.USE_FP16);
                opts.addNnapi(flags);
                backend = "NNAPI+CPU(" + cfg.threads + "t)";
            } catch (Throwable t) {
                log("NNAPI unavailable for " + role + ": " + t.getMessage());
            }
        } else if (tryXnnpack) {
            try {
                Map<String, String> o = new HashMap<>();
                o.put("intra_op_num_threads", String.valueOf(cfg.threads));
                opts.addXnnpack(o);
                backend = "XNNPACK(" + cfg.threads + "t)";
            } catch (Throwable t) {
                log("XNNPACK unavailable for " + role + ": " + t.getMessage());
            }
        }
        try {
            OrtSession s = env.createSession(model.getAbsolutePath(), opts);
            optsToClose.add(opts);
            backendByRole.put(role.name(), backend);
            return s;
        } catch (Throwable t) {
            // A registered-but-unsupported EP fails at session creation (common for
            // INT8 graphs on NNAPI). Retry cleanly on the CPU path instead of
            // surfacing "engine failed" to the user.
            log("session " + model.getName() + " failed with " + backend + ": " + t.getMessage() + " -> CPU retry");
            try { opts.close(); } catch (Throwable ignored) { }
            OrtSession.SessionOptions cpu = baseOptions(role, model);
            OrtSession s = env.createSession(model.getAbsolutePath(), cpu);
            optsToClose.add(cpu);
            backendByRole.put(role.name(), "CPU(" + cfg.threads + "t)");
            return s;
        }
    }

    private OrtSession.SessionOptions baseOptions(Role role, File cacheFor) throws OrtException {
        OrtSession.SessionOptions o = new OrtSession.SessionOptions();
        o.setIntraOpNumThreads(Math.max(1, cfg.threads));
        o.setInterOpNumThreads(1);
        o.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL);
        o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        o.setMemoryPatternOptimization(true);
        o.setCPUArenaAllocator(true);
        try {
            // No busy-wait: measurably cooler on phones, and these graphs are
            // latency-bound (single sequential frame) rather than throughput-bound.
            o.addConfigEntry("session.intra_op.allow_spinning", cfg.allowSpinning ? "1" : "0");
        } catch (Throwable ignored) { }
        if (cacheFor != null && cfg.cacheDir != null && !cfg.cacheKey.isEmpty()) {
            try {
                if (!cfg.cacheDir.isDirectory() && !cfg.cacheDir.mkdirs()) throw new IOException("mkdirs");
                File cache = new File(cfg.cacheDir, cfg.cacheKey + "-" + role.name().toLowerCase() + ".onnx");
                // Invalidate when the source graph is newer than the cache.
                if (cache.isFile() && cache.lastModified() < cacheFor.lastModified()) cache.delete();
                o.setOptimizedModelFilePath(cache.getAbsolutePath());
            } catch (Throwable t) {
                log("graph cache disabled for " + role + ": " + t.getMessage());
            }
        }
        return o;
    }

    /** Run one tiny inference per graph so ORT allocates arenas before the first real sentence. */
    public void warmup() {
        try {
            runTextConditioner(new long[]{0L, 1L, 2L, 3L});
        } catch (Throwable t) { log("warmup text skipped: " + t.getMessage()); }
        try {
            if (lsdFlow) {
                float[] c = new float[hiddenDim];
                runFlowStep(c, new float[LDIM]);
            }
        } catch (Throwable t) { log("warmup flow skipped: " + t.getMessage()); }
    }

    private static long[] shapeOf(ai.onnxruntime.NodeInfo info) throws OrtException {
        return ((TensorInfo) info.getInfo()).getShape();
    }

    private static float[][] loadConstants(File f) throws IOException {
        byte[] all = Files.readAllBytes(f.toPath());
        int n = all.length / 4;
        int cond = (n - 96) / 33;
        if (cond <= 0 || 96 + 33 * cond != n) throw new IOException("unexpected tts_constants.bin size: " + all.length);
        FloatBuffer fb = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        float[] bos = new float[LDIM]; fb.get(bos);
        float[] mean = new float[LDIM]; fb.get(mean);
        float[] std = new float[LDIM]; fb.get(std);
        float[] bosVoice = new float[cond]; fb.get(bosVoice);
        float[] proj = new float[cond * LDIM]; fb.get(proj);
        return new float[][]{bos, mean, std, bosVoice, proj};
    }

    public int condDim() { return condDim; }
    public boolean isLsd() { return lsdFlow; }
    public boolean hasEncoder() { return mimiEncoder != null; }

    /** Set the voice from a precomputed embedding ([T,COND] rows, no BOS row) and snapshot its KV. */
    public void setVoiceEmb(float[] embFlat) throws OrtException {
        int t = embFlat.length / condDim;
        float[] prefix = new float[(t + 1) * condDim];
        System.arraycopy(bosBeforeVoice, 0, prefix, 0, condDim);
        System.arraycopy(embFlat, 0, prefix, condDim, embFlat.length);
        KvOut out = runKv(new float[0], new long[]{1, 0, LDIM}, prefix, new long[]{1, t + 1, condDim},
                new float[0], new float[0], new long[]{kvLayers, 1, 0, kvHeads, kvHeadDim});
        voiceSnapK = out.keys; voiceSnapV = out.values; voiceSnapShape = out.shape;
    }

    private static final class KvOut {
        float[] hidden, eos, keys, values; long[] shape;
    }

    private KvOut runKv(float[] seq, long[] seqShape, float[] textEmb, long[] textShape,
                        float[] pastK, float[] pastV, long[] pastShape) throws OrtException {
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
                o.shape = ((TensorInfo) k.getInfo()).getShape().clone();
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
             OrtSession.Result r = textConditioner.run(java.util.Collections.singletonMap("token_ids", ids))) {
            return floatArray((OnnxTensor) r.get(0));
        }
    }

    /** One flow step. Mini: latent = out. Lite (LSD, 1 step): latent = noise + out(c, s=0, t=1, noise). */
    private float[] runFlowStep(float[] hidden, float[] noise) throws OrtException {
        try (OnnxTensor ct = OnnxTensor.createTensor(env, FloatBuffer.wrap(hidden), new long[]{1, hiddenDim});
             OnnxTensor xt = OnnxTensor.createTensor(env, FloatBuffer.wrap(noise), new long[]{1, LDIM})) {
            Map<String, OnnxTensor> in = new HashMap<>();
            in.put("c", ct);
            in.put("x", xt);
            OnnxTensor st = null, tt = null;
            if (lsdFlow) {
                st = OnnxTensor.createTensor(env, FloatBuffer.wrap(new float[]{0f}), new long[]{1, 1});
                tt = OnnxTensor.createTensor(env, FloatBuffer.wrap(new float[]{1f}), new long[]{1, 1});
                in.put("s", st);
                in.put("t", tt);
            }
            try {
                try (OrtSession.Result r = flowNet.run(in)) {
                    float[] out = floatArray((OnnxTensor) r.get(0));
                    if (!lsdFlow) return out;
                    float[] latent = new float[LDIM];
                    for (int i = 0; i < LDIM; i++) latent[i] = noise[i] + out[i];
                    return latent;
                }
            } finally {
                if (st != null) st.close();
                if (tt != null) tt.close();
            }
        }
    }

    private float[] runMimiDecoder(float[] latentsFlat, int frames) throws OrtException {
        try (OnnxTensor lt = OnnxTensor.createTensor(env, FloatBuffer.wrap(latentsFlat), new long[]{1, frames, LDIM});
             OrtSession.Result r = mimiDecoder.run(java.util.Collections.singletonMap("latent", lt))) {
            return floatArray((OnnxTensor) r.get(0));
        }
    }

    /**
     * Generate audio for one tokenized sentence piece in the current voice.
     * @return number of audio samples emitted.
     */
    public int generate(long[] tokenIds, double temperature, long seed, AudioSink sink) throws OrtException {
        if (voiceSnapK == null) throw new IllegalStateException("voice not set");
        float[] textEmb = runTextConditioner(tokenIds);
        KvOut pre = runKv(new float[0], new long[]{1, 0, LDIM}, textEmb, new long[]{1, tokenIds.length, condDim},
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
            KvOut out = runKv(seq, new long[]{1, 1, LDIM}, new float[0], new long[]{1, 0, condDim},
                    pastK, pastV, pastShape);
            pastK = out.keys; pastV = out.values; pastShape = out.shape;
            float eos = out.eos.length > 0 ? out.eos[0] : -100f;
            if (step >= MIN_FRAMES_BEFORE_EOS && eos > EOS_THRESHOLD && eosStep < 0) eosStep = step;
            if (eosStep >= 0 && step >= eosStep) break; // frames_after_eos = 0 (speak_fa.py)
            float[] noise = new float[LDIM];
            if (noiseScale > 0) for (int i = 0; i < LDIM; i++) noise[i] = (float) rnd.nextGaussian() * noiseScale;
            float[] latent = runFlowStep(out.hidden, noise);
            latents.add(latent);
            seq = latent;
        }
        if (latents.isEmpty()) return 0;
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
     * @return [50*COND] floats (no BOS row), ready to save as .emb.bin LE float32.
     */
    public float[] encodePromptToEmb(float[] wav24k) throws OrtException {
        if (mimiEncoder == null) throw new IllegalStateException("mimi_encoder.onnx missing in pack");
        float[] trimmed = endOnPause(wav24k, 24000);
        float[] input = new float[96000];
        System.arraycopy(trimmed, 0, input, 0, Math.min(trimmed.length, 96000));
        float[] latent;
        try (OnnxTensor at = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), new long[]{1, 1, 96000});
             OrtSession.Result r = mimiEncoder.run(java.util.Collections.singletonMap("audio_pcm", at))) {
            latent = floatArray((OnnxTensor) r.get(0)); // [1,50,32]
        }
        int frames = latent.length / LDIM;
        float[] emb = new float[frames * condDim];
        for (int t = 0; t < frames; t++) {
            for (int o = 0; o < condDim; o++) {
                double s = 0;
                int wBase = o * LDIM;
                for (int i2 = 0; i2 < LDIM; i2++) s += latent[t * LDIM + i2] * speakerProj[wBase + i2];
                emb[t * condDim + o] = (float) s;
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
        for (OrtSession.SessionOptions o : optsToClose) {
            try { o.close(); } catch (Throwable ignored) { }
        }
        optsToClose.clear();
    }
}
