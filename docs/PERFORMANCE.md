# Performance & hardware acceleration (CPU / GPU / NPU)

Sila is built for low-end and flagship phones alike. Speed comes from four layers,
all local and offline. Everything is visible under **تنظیمات ← کارایی و سخت‌افزار**
with a built-in **⏱ تست سرعت (RTF)** button so you can compare profiles on your
own Samsung/Xiaomi/other device.

## 1. Pick the fastest engine first

| Engine | What it is | When to use |
|---|---|---|
| **Phonon** (mini & full) | Rust kernels over precomputed voices, streaming frames | **Fastest** — default for `auto` when the Phonon pack is installed |
| **ONNX Mini INT8** (~18M) | Pocket-TTS Mini graphs via ONNX Runtime | Full flavor, voice cloning on-device, small RAM |
| **ONNX Lite INT8** (~100M) | Pocket-TTS Lite graphs (LSD 1-step) | Full flavor, highest quality + cloning |

The engine is loaded once and kept in memory (`مدل در حافظه بماند`), shared by the
UI, the system TTS service and the local HTTP API.

## 2. Hardware detection (`HwProfile`)

`app/src/main/java/app/sila/tts/engine/HwProfile.kt` reads what stock Android exposes:

- per-core max frequency (`/sys/devices/system/cpu/cpuN/cpufreq/cpuinfo_max_freq`)
  → **big cores** = cores within 75% of the fastest core;
- `Build.SOC_MANUFACTURER` / `Build.SOC_MODEL` (API 31+) with `/proc/cpuinfo` and
  `Build.HARDWARE` fallbacks → Snapdragon / Exynos label;
- total RAM (`ActivityManager.MemoryInfo`);
- **NNAPI presence** = a vendor `android.hardware.neuralnetworks*` service binary in
  `/vendor/bin/hw`, `/vendor/lib64/hw` or `/vendor/lib/hw`. The system APEX/library
  alone is **not** enough: emulators and some ROMs ship the client library without a
  working service, and registering NNAPI there crashes ORT natively (observed on the
  test guest, Dec 21). In that case Sila stays on CPU.

Defaults are derived from this profile:

- **threads** = number of big cores (clamped 2..6) — instead of the old hard-coded 2,
  so a 1+4+3 Snapdragon or 1+3+4 Exynos actually uses its performance cores;
- **profile**: `خودکار` (recommended threads), `حداکثر سرعت` (recommended threads +
  ORT busy-spin), `کم‌مصرف/خنک` (big cores − 1, spinning off);
- manual thread override 1..6 is still available.

## 3. ONNX Runtime tuning (`OnnxPocketCore.Config`)

Per-graph `SessionOptions` built in `OnnxPocketCore.baseOptions/createSession`:

- `intra_op_num_threads = resolved threads`, `inter_op = 1`, `SEQUENTIAL` execution
  (the graph is a chain of small ops; inter-op parallelism only adds overhead);
- `ALL_OPT` graph optimization, **memory pattern** + **CPU arena** on;
- `session.intra_op.allow_spinning = 0` by default → noticeably cooler/less battery
  burn between the per-frame calls (turn on via `حداکثر سرعت` if you want the last ms);
- **on-disk optimized-graph cache** (`files/ort-cache/<pack>-<precision>-<N>t-<graph>.onnx`,
  on by default, toggle in settings). Second launch skips graph fusion:
  measured on the guest x86_64 Android runtime, Lite load dropped **5.5 s → 2.5 s**
  (≈20 MB for Mini, ≈150 MB for Lite on disk; the cache is invalidated automatically
  when the source graph file changes);
- **warm-up** on a low-priority thread right after load (one tiny text-conditioner
  and flow step) so the first sentence does not pay arena allocation.

### NPU / GPU: NNAPI execution provider

`epMode` (settings: `خودکار` / `فقط CPU` / `NNAPI` / `NNAPI همه` / `XNNPACK`):

- **`خودکار` (default)**: NNAPI is registered **only for `mimi_encoder`** — the one
  graph with a fixed `[1,1,96000]` shape. It runs once per voice clone, so NPU/GPU
  compilation cost is amortized and there is no per-frame dispatch overhead.
  Requires the vendor NNAPI service probe above; otherwise CPU.
- **`NNAPI`**: encoder + decoder. **`NNAPI همه`**: every graph.
- Why not everything by default: NNAPI compiles a subgraph per input shape.
  `flow_lm_kv` runs **once per 80 ms audio frame** with a growing KV cache and
  `flow_net` runs on tiny `[1,64]`/`[1,32]` tensors — recompilation + per-call
  overhead would make them slower than tuned CPU. INT8 (QDQ) graphs are also only
  partially supported by NNAPI and typically fall back to CPU.
- On Snapdragon (Xiaomi, Galaxy S with Snapdragon) the vendor NNAPI backend is
  Qualcomm's QNN/HTP stack → Hexagon NPU/DSP; on Exynos (Galaxy S/Note Exynos) it
  is Samsung's NNAPI driver → NPU/GPU. Both are reached through the same standard
  NNAPI EP — no extra 100 MB QNN libraries in the APK.
- **Safety**: registering an EP that fails throws; session creation is retried on
  pure CPU and logged (`SilaOnnxTune`), so a device with a broken driver still speaks.
  Use `فقط CPU` if you suspect a driver.
- **XNNPACK**: available when the ORT build includes it; falls back to CPU otherwise.

## 4. Pipeline / Android-level tuning

- Synthesis worker runs at `THREAD_PRIORITY_AUDIO` (restored afterwards) so the
  scheduler prefers big cores and it is not preempted by UI work;
- streaming playback (`streaming=true`) starts audio after the first sentence piece;
- WAV export is streamed piece-by-piece to disk (bounded RAM for long paragraphs);
- `android:largeHeap="true"` for the Lite graph + ORT arenas on 4 GB phones;
- the same engine instance is reused for cloning (no second Lite copy → no OOM);
- Phonon threads are exported as `RAYON_NUM_THREADS` before the first native load.

## 5. Measured numbers

Host JVM (2 vCPU, ONNX Runtime desktop 1.20, INT8 packs, one Persian sentence
→ 3.36 s of audio; RTF = wall / audio, lower is faster):

| Pack | threads | RTF |
|---|---|---|
| Lite INT8 | 1 | 0.69 |
| Lite INT8 | 2 | 0.85 |
| Lite INT8 | 4 | 0.74 |
| Lite INT8 | 6 | 0.92 (oversubscribed on 2 vCPU) |

This host has only 2 cores, so >2 threads oversubscribe — the point of the table is
that **the right thread count is the big-core count**, which is what `HwProfile`
computes on a phone (4–6). Host ORT desktop has no NNAPI/XNNPACK; the benchmark also
proved the fallback path logs `unavailable … -> CPU` and keeps working.

Guest (PenguDroid x86_64 Android 17 runtime, 2 cores, CPU-only):

| Scenario | Result |
|---|---|
| Phonon, short sentence, 2 threads | RTF **0.58**, first audio 1.91 s, load+run 2.07 s |
| ONNX Lite INT8, short sentence, 2 threads | RTF **0.84**, load 4.10 s (cold) / **2.5 s** (graph cache) |
| Phonon, 2 paragraphs (643 chars → 12 pieces) | 50.41 s WAV saved in ~20 s wall, no crash |
| Clone from 14 s WAV prompt → Lite | embedding 204,800 bytes, cloned voice spoke a 4.3 s WAV (RMS 0.05) |

On a real Snapdragon/Exynos phone the CPU path additionally gets 4–6 big-core
threads; NNAPI benefits for the encoder (and decoder if you enable `NNAPI`) depend
on the vendor driver — use the built-in benchmark button to compare profiles.

## 6. Known limits / honest notes

- No Vulkan/OpenCL or QNN-EP direct path: ORT's Android AAR only ships CPU (+ NNAPI
  when the vendor service exists) and XNNPACK; a dedicated QNN EP would add tens of
  MB and only works on Snapdragon.
- The int8 graphs are CPU-optimized; NNAPI mostly accelerates fp32/fp16 graphs, so
  `auto` keeps them on CPU. FP32 packs (if you import one) are the best NNAPI
  candidates.
- RTF on phones is dominated by the flow-LM loop (one sequential step per frame);
  batching is not possible with this architecture.
