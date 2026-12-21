package app.sila.tts.engine

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File

/**
 * Detected hardware facts used to pick the fastest safe runtime settings.
 *
 * Android exposes almost nothing about the SoC, so this reads what is actually
 * readable on stock Samsung/Xiaomi/stock-AOSP devices:
 *  - per-core max frequencies (`/sys/devices/system/cpu/cpuN/cpufreq/cpuinfo_max_freq`)
 *    to tell big cores from LITTLE cores (a phone scheduler already prefers big
 *    cores, but ORT spawns a fixed-size pool and 2 threads leaves 3-5 big cores idle),
 *  - `Build.SOC_MANUFACTURER` / `Build.SOC_MODEL` (API 31+) with `/proc/cpuinfo`
 *    and `Build.HARDWARE` fallbacks,
 *  - total RAM (ORT arenas + the Lite graph need headroom),
 *  - the NNAPI feature flag (NPU/GPU path on Snapdragon Hexagon and Exynos NPU).
 *
 * Nothing here is required for correctness: every value has a conservative
 * fallback, so unknown devices simply get 2-4 threads and the CPU path.
 */
/** Process-wide cached detection (sysfs reads are cheap but not free). */
object Hw {
    @Volatile private var cached: HwProfile? = null
    fun get(context: Context): HwProfile =
        cached ?: synchronized(this) { cached ?: HwProfile.detect(context).also { cached = it } }
    fun reset() { cached = null }
}

data class HwProfile(
    val socManufacturer: String,
    val socModel: String,
    val hardware: String,
    val cores: Int,
    /** Cores whose max frequency is within 75% of the fastest core. */
    val bigCores: Int,
    val maxFreqMhz: Int,
    val ramMb: Int,
    val nnapi: Boolean,
    val abi: String,
) {
    /** Threads to hand to ORT/Rayon: the big cores, clamped to a sane 2..6. */
    val recommendedThreads: Int
        get() = bigCores.coerceIn(2, 6)

    /** Eco profile: fewer threads (less heat) but still more than the old hard-coded 2 on 8-core phones. */
    val ecoThreads: Int
        get() = (bigCores - 1).coerceIn(2, 4)

    val isSamsung: Boolean
        get() = socManufacturer.contains("samsung", true) || hardware.contains("exynos", true) ||
            socModel.contains("exynos", true)

    val isQualcomm: Boolean
        get() = socManufacturer.contains("qualcomm", true) || hardware.contains("qcom", true) ||
            socModel.contains("snapdragon", true) || socModel.startsWith("SM", true) ||
            File("/sys/class/kgsl").exists()

    fun socLabel(): String {
        val model = socModel.ifBlank { hardware }.ifBlank { "نامشخص" }
        return if (socManufacturer.isBlank()) model else "$socManufacturer $model"
    }

    /** One-line Persian summary for Settings. */
    fun summaryFa(): String {
        val vendor = when {
            isQualcomm -> "کوالکام (اسنپدراگون)"
            isSamsung -> "سامسونگ (اگزینوس)"
            socManufacturer.isNotBlank() -> socManufacturer
            else -> "نامشخص"
        }
        val npu = if (nnapi) "NNAPI فعال (NPU/GPU در دسترس)" else "NNAPI در دسترس نیست (CPU)"
        return "$vendor • ${socLabel()}\n" +
            "هسته‌ها: $cores (بزرگ: $bigCores • بیشترین فرکانس: ${maxFreqMhz}MHz)\n" +
            "رم: ${if (ramMb > 0) "${ramMb}MB" else "نامشخص"} • ABI: $abi • $npu\n" +
            "پیشنهاد: ${recommendedThreads} نُخ پردازش"
    }

    companion object {
        fun detect(context: Context): HwProfile {
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            val freqs = (0 until cores).map { coreMaxFreqMhz(it) }
            val maxFreq = freqs.maxOrNull() ?: 0
            val big = if (maxFreq > 0) freqs.count { it >= maxFreq * 0.75 } else (cores + 1) / 2
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val ramMb = am?.let {
                val mi = ActivityManager.MemoryInfo()
                it.getMemoryInfo(mi)
                (mi.totalMem / (1024 * 1024)).toInt()
            } ?: 0
            // A vendor NNAPI service binary is the reliable signal that the NPU/GPU
            // driver stack is actually present. The system APEX/lib alone is not
            // enough: emulators and some ROMs ship the client library but no
            // working service, and registering NNAPI there can crash ORT natively.
            val nnapi = try {
                listOf("/vendor/bin/hw", "/vendor/lib64/hw", "/vendor/lib/hw").any { dir ->
                    File(dir).listFiles()?.any { it.name.startsWith("android.hardware.neuralnetworks") } == true
                }
            } catch (_: Throwable) { false }

            val socMfr = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER.orEmpty() else ""
            val socModel = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.orEmpty() else ""
            val hardware = Build.HARDWARE.orEmpty()
            return HwProfile(
                socManufacturer = socMfr.ifBlank { cpuInfoValue("Hardware") },
                socModel = socModel.ifBlank { cpuInfoValue("model name") },
                hardware = hardware,
                cores = cores,
                bigCores = big,
                maxFreqMhz = maxFreq,
                ramMb = ramMb,
                nnapi = nnapi,
                abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
            )
        }

        private fun coreMaxFreqMhz(i: Int): Int = try {
            val f = File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
            if (f.canRead()) (f.readText().trim().toLong() / 1000).toInt() else 0
        } catch (_: Throwable) { 0 }

        private fun cpuInfoValue(key: String): String = try {
            File("/proc/cpuinfo").readLines()
                .firstOrNull { it.substringBefore(':').trim().equals(key, ignoreCase = true) }
                ?.substringAfter(':')?.trim().orEmpty()
        } catch (_: Throwable) { "" }
    }
}
