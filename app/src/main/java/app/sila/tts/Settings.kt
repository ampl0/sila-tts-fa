package app.sila.tts

import android.content.Context
import android.content.SharedPreferences

/**
 * All user settings in one place (many menus requested). Plain SharedPreferences,
 * no AndroidX. Keys are stable strings; defaults chosen for small phones:
 * 2 threads, streaming on, model stays loaded while the app process lives.
 */
class Settings(context: Context) {
    val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("sila_settings", Context.MODE_PRIVATE)

    // --- Engine ---
    /** "phonon" | "onnx" | "auto" (auto = phonon if installed else onnx). */
    var engine: String
        get() = prefs.getString("engine", "auto") ?: "auto"
        set(v) = prefs.edit().putString("engine", v).apply()

    /** ORT/Rayon threads: 0 = auto (big-core count from HwProfile), else 1..6. */
    var threads: Int
        get() = prefs.getInt("threads", 0)
        set(v) = prefs.edit().putInt("threads", v).apply()

    /** Performance profile: "auto" | "speed" (all big cores) | "eco" (fewer threads, no spinning). */
    var perfProfile: String
        get() = prefs.getString("perf_profile", "auto") ?: "auto"
        set(v) = prefs.edit().putString("perf_profile", v).apply()

    /**
     * Execution providers: "auto" (NNAPI for the fixed-shape encoder when available,
     * CPU otherwise) | "off" | "nnapi" (encoder+decoder) | "nnapi_all" | "xnnpack".
     */
    var epMode: String
        get() = prefs.getString("ep_mode", "auto") ?: "auto"
        set(v) = prefs.edit().putString("ep_mode", v).apply()

    /** Cache ORT's fused/optimized graphs on disk (faster second launch; ~10-40 MB). */
    var cacheGraphs: Boolean
        get() = prefs.getBoolean("cache_graphs", true)
        set(v) = prefs.edit().putBoolean("cache_graphs", v).apply()

    /** Concrete thread count for the current hardware + profile (0 in prefs = auto). */
    fun resolvedThreads(hw: app.sila.tts.engine.HwProfile): Int {
        val t = threads
        if (t > 0) return t
        return when (perfProfile) {
            "eco" -> hw.ecoThreads
            else -> hw.recommendedThreads
        }
    }

    /** ORT's busy-wait between parallel ops: on for "speed", off for auto/eco (heat). */
    fun allowSpinning(): Boolean = perfProfile == "speed"

    /** Sampling temperature for the flow LM; model default is 0.3. 0 = deterministic-ish. */
    var temperature: Float
        get() = prefs.getFloat("temperature", 0.3f)
        set(v) = prefs.edit().putFloat("temperature", v).apply()

    /** 0 = random seed per utterance; >0 = fixed seed (same seed+text = same take). */
    var seed: Long
        get() = prefs.getLong("seed", 0L)
        set(v) = prefs.edit().putLong("seed", v).apply()

    var keepModelLoaded: Boolean
        get() = prefs.getBoolean("keep_loaded", true)
        set(v) = prefs.edit().putBoolean("keep_loaded", v).apply()

    // --- Voice / pronunciation ---
    var voice: String
        get() = prefs.getString("voice", "parisa") ?: "parisa"
        set(v) = prefs.edit().putString("voice", v).apply()

    var speed: Float
        get() = prefs.getFloat("speed", 1f)
        set(v) = prefs.edit().putFloat("speed", v).apply()

    var pitch: Float
        get() = prefs.getFloat("pitch", 1f)
        set(v) = prefs.edit().putFloat("pitch", v).apply()

    /** Pause inserted between sentence pieces in saved/streamed audio (ms). */
    var sentencePauseMs: Int
        get() = prefs.getInt("pause_ms", 150)
        set(v) = prefs.edit().putInt("pause_ms", v).apply()

    var trimSilence: Boolean
        get() = prefs.getBoolean("trim", true)
        set(v) = prefs.edit().putBoolean("trim", v).apply()

    /** Mute the first 70 ms burst of each piece (speak_fa.py cleanStart). */
    var cleanStart: Boolean
        get() = prefs.getBoolean("clean_start", true)
        set(v) = prefs.edit().putBoolean("clean_start", v).apply()

    var peakNormalize: Boolean
        get() = prefs.getBoolean("peak_norm", true)
        set(v) = prefs.edit().putBoolean("peak_norm", v).apply()

    var spellNumbers: Boolean
        get() = prefs.getBoolean("spell_numbers", true)
        set(v) = prefs.edit().putBoolean("spell_numbers", v).apply()

    var applyLexicon: Boolean
        get() = prefs.getBoolean("apply_lexicon", true)
        set(v) = prefs.edit().putBoolean("apply_lexicon", v).apply()

    /** Rule-based G2P hints (ezafe marking, homograph defaults) before normalization. */
    var ruleG2p: Boolean
        get() = prefs.getBoolean("rule_g2p", false)
        set(v) = prefs.edit().putBoolean("rule_g2p", v).apply()


    /** Ezafe (کسره اضافه) hints: خانه دوست -> خانه‌ی دوست. Independent of Rule G2P fixes. */
    var g2pEzafe: Boolean
        get() = prefs.getBoolean("g2p_ezafe", false)
        set(v) = prefs.edit().putBoolean("g2p_ezafe", v).apply()

    /** Max BPE tokens per sentence piece (official speak_fa.py uses 80). */
    var maxTokensPerPiece: Int
        get() = prefs.getInt("max_tokens", 80)
        set(v) = prefs.edit().putInt("max_tokens", v).apply()

    /** Stream audio to the speakers sample-by-sample instead of sentence-buffered. */
    var streamingPlayback: Boolean
        get() = prefs.getBoolean("streaming", true)
        set(v) = prefs.edit().putBoolean("streaming", v).apply()

    // --- ONNX (full flavor) ---
    /** ONNX pack subfolder: int8 | int4 | fp16 | fp32. */
    var onnxPrecision: String
        get() = prefs.getString("onnx_precision", "int8") ?: "int8"
        set(v) = prefs.edit().putString("onnx_precision", v).apply()

    var onnxVariant: String
        get() = prefs.getString("onnx_variant", "mini") ?: "mini"
        set(v) = prefs.edit().putString("onnx_variant", v).apply()

    // --- Local API server ---
    var serverEnabled: Boolean
        get() = prefs.getBoolean("server_enabled", false)
        set(v) = prefs.edit().putBoolean("server_enabled", v).apply()

    var serverPort: Int
        get() = prefs.getInt("server_port", 8765)
        set(v) = prefs.edit().putInt("server_port", v).apply()

    /** true = bind 0.0.0.0 (LAN), false = 127.0.0.1 only. */
    var serverLan: Boolean
        get() = prefs.getBoolean("server_lan", true)
        set(v) = prefs.edit().putBoolean("server_lan", v).apply()

    // --- Misc ---
    var lastText: String
        get() = prefs.getString("last_text", "سلام، حال شما چطور است؟") ?: ""
        set(v) = prefs.edit().putString("last_text", v).apply()

    var customVoicesHintSeen: Boolean
        get() = prefs.getBoolean("voices_hint_seen", false)
        set(v) = prefs.edit().putBoolean("voices_hint_seen", v).apply()


    // --- Optional features (enable/disable switches in Settings > قابلیت‌های اضافی) ---
    /** Register as a selectable system TTS engine (component enable/disable). */
    var featureSystemTts: Boolean
        get() = prefs.getBoolean("feature_system_tts", true)
        set(v) = prefs.edit().putBoolean("feature_system_tts", v).apply()

    /** Voice cloning UI + on-device encoding (record/import in Voices screen). */
    var featureCloning: Boolean
        get() = prefs.getBoolean("feature_cloning", true)
        set(v) = prefs.edit().putBoolean("feature_cloning", v).apply()

    /** Keep a history list of saved utterances on the home screen. */
    var featureHistory: Boolean
        get() = prefs.getBoolean("feature_history", true)
        set(v) = prefs.edit().putBoolean("feature_history", v).apply()

    /** Allow in-app model pack downloads from GitHub Releases. */
    var featureDownloads: Boolean
        get() = prefs.getBoolean("feature_downloads", true)
        set(v) = prefs.edit().putBoolean("feature_downloads", v).apply()

    /** Apply the speed slider to exported WAV files (WSOLA); off = exports always 1.0x. */
    var featureExportSpeed: Boolean
        get() = prefs.getBoolean("feature_export_speed", true)
        set(v) = prefs.edit().putBoolean("feature_export_speed", v).apply()

    /** Custom ONNX G2P model folder (files/g2p) applied per word before normalization. */
    var featureCustomG2p: Boolean
        get() = prefs.getBoolean("feature_custom_g2p", false)
        set(v) = prefs.edit().putBoolean("feature_custom_g2p", v).apply()

    /** RAYON threads value to export before the first native load (process-wide, once). */
    fun rayonThreads(): String = threads.toString()
}
