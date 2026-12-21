import app.sila.tts.engine.OnnxPocketCore;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Host benchmark: load + warmup + generate a sentence at several thread counts
 * and EP modes, printing RTF (wall seconds per second of audio) and per-stage
 * wall time. Used to pick defaults and to prove EP fallback is safe.
 *
 * Args: packDir precisionDir tokenIdsCsv outDir
 */
public class OnnxBenchHostTest {
    public static void main(String[] args) throws Exception {
        File pack = new File(args[0]);
        File prec = new File(args[1]);
        String[] idStrs = args[2].split(",");
        long[] ids = new long[idStrs.length];
        for (int i = 0; i < ids.length; i++) ids[i] = Long.parseLong(idStrs[i].trim());
        File outDir = new File(args[3]);
        outDir.mkdirs();

        String label = pack.getName();
        for (int threads : new int[]{1, 2, 4, 6}) {
            for (String ep : new String[]{"off", "auto", "xnnpack"}) {
                if (threads != 4 && !ep.equals("off")) continue;
                OnnxPocketCore.Config cfg = OnnxPocketCore.Config.withThreads(threads);
                cfg.epMode = ep;
                cfg.logger = m -> { if (m.contains("unavailable") || m.contains("failed") || m.contains("tuning") || m.contains("backends")) System.out.println("    " + m); };
                long t0 = System.nanoTime();
                OnnxPocketCore core = new OnnxPocketCore(pack, prec, cfg);
                long loadMs = (System.nanoTime() - t0) / 1_000_000;
                long w0 = System.nanoTime();
                core.warmup();
                long warmMs = (System.nanoTime() - w0) / 1_000_000;
                float[] emb = OnnxPocketCore.readEmbBin(new File(pack, "voices/parisa.emb.bin"));
                long v0 = System.nanoTime();
                core.setVoiceEmb(emb);
                long voiceMs = (System.nanoTime() - v0) / 1_000_000;

                // two takes: first may include lazy arena growth
                double bestRtf = 9; double bestWall = 0; double audioSec = 0; double bestTtfa = 0;
                for (int take = 0; take < 2; take++) {
                    long g0 = System.nanoTime();
                    long firstAt = 0;
                    final long[] first = {0};
                    int n = core.generate(ids, 0.3, 42L + take, (pcm, off, len) -> {
                        if (first[0] == 0) first[0] = System.nanoTime();
                    });
                    long wall = System.nanoTime() - g0;
                    audioSec = n / 24000.0;
                    double rtf = (wall / 1e9) / audioSec;
                    if (rtf < bestRtf) { bestRtf = rtf; bestWall = wall / 1e9; bestTtfa = (first[0] - g0) / 1e6; }
                }
                System.out.printf("%s threads=%d ep=%s backends=[%s] load=%dms warmup=%dms voiceKV=%dms | audio=%.2fs wall=%.2fs RTF=%.3f ttfa=%.0fms%n",
                        label, threads, ep, core.backendSummary(), loadMs, warmMs, voiceMs, audioSec, bestWall, bestRtf, bestTtfa);
                core.close();
            }
        }
    }
}
