package app.sila.tts.engine

import android.content.Context
import app.sila.tts.Settings
import app.sila.tts.debug.SilaLog
import app.sila.tts.model.ModelManager
import java.io.File

/** A selectable voice: name as the engine knows it + which engine owns it + Persian label. */
data class VoiceOption(val name: String, val engineId: String, val labelFa: String)

/**
 * Loads and caches the active TtsEngine (one at a time — phones are memory-tight).
 * Phonon is preferred in "auto" (fastest, streaming). ONNX (full flavor only) is
 * created reflectively so the tiny "mini" flavor needs no ORT dependency.
 * Call [invalidate] after installing/removing a model pack.
 */
object EngineManager {

    @Volatile private var cached: TtsEngine? = null
    @Volatile private var cachedKey: String = ""

    @Synchronized
    fun invalidate() {
        try { cached?.close() } catch (_: Exception) { }
        cached = null
        cachedKey = ""
    }

    /** Returns the active engine, loading from disk if needed. Null when no model is installed. */
    @Synchronized
    fun engine(context: Context, settings: Settings, models: ModelManager): TtsEngine? {
        val want = settings.engine
        val hw = Hw.get(context)
        val threads = settings.resolvedThreads(hw)
        // "auto" only uses NNAPI where the device actually exposes NNAPI; some
        // ROMs/emulators have a broken NNAPI that crashes in createSession.
        val ep = if (settings.epMode == "auto" && !hw.nnapi) "off" else settings.epMode
        val key = "$want|${settings.onnxVariant}|${settings.onnxPrecision}|$threads|$ep|${settings.cacheGraphs}"
        cached?.let { if (cachedKey == key) return it }
        invalidate()
        val engine: TtsEngine? = when (want) {
            "phonon" -> loadPhonon(settings, models, threads)
            "onnx" -> loadOnnx(settings, models, threads, ep)
            else -> loadPhonon(settings, models, threads) ?: loadOnnx(settings, models, threads, ep)
        }
        if (engine != null) { cached = engine; cachedKey = key }
        return engine
    }

    private fun loadPhonon(settings: Settings, models: ModelManager, threads: Int): TtsEngine? {
        if (!models.isPhononInstalled()) return null
        return try {
            PhononEngine.load(models.phononDir, threads)
        } catch (t: Throwable) {
            android.util.Log.e("SilaEngine", "phonon load failed", t)
            SilaLog.e("SilaEngine", "phonon load failed", t)
            null
        }
    }

    private fun loadOnnx(settings: Settings, models: ModelManager, threads: Int, ep: String): TtsEngine? {
        val variant = settings.onnxVariant
        val precision = settings.onnxPrecision
        if (!models.isOnnxInstalled(variant, precision)) return null
        return try {
            val cls = Class.forName("app.sila.tts.engine.OnnxEngine")
            // Robust lookup: exact public constructor first, then any declared
            // 3-arg (File, String, int) constructor (survives R8 variations).
            // Preferred: (File, String, int, String, boolean) with EP + graph-cache tuning.
            val tuned = cls.declaredConstructors.firstOrNull { c ->
                c.parameterCount == 5 &&
                    c.parameterTypes[0] == File::class.java &&
                    c.parameterTypes[1] == String::class.java &&
                    (c.parameterTypes[2] == java.lang.Integer.TYPE || c.parameterTypes[2] == java.lang.Integer::class.java) &&
                    c.parameterTypes[3] == String::class.java &&
                    (c.parameterTypes[4] == java.lang.Boolean.TYPE || c.parameterTypes[4] == java.lang.Boolean::class.java)
            }
            val ctor = tuned ?: try {
                cls.getConstructor(File::class.java, String::class.java, java.lang.Integer.TYPE)
            } catch (_: NoSuchMethodException) {
                cls.declaredConstructors.firstOrNull { c ->
                    c.parameterCount == 3 &&
                        c.parameterTypes[0] == File::class.java &&
                        c.parameterTypes[1] == String::class.java &&
                        (c.parameterTypes[2] == java.lang.Integer.TYPE || c.parameterTypes[2] == java.lang.Integer::class.java)
                } ?: throw NoSuchMethodException("OnnxEngine(File,String,int) not found")
            }
            ctor.isAccessible = true
            val args = if (tuned != null)
                arrayOf<Any>(models.onnxDir(variant), precision, threads, ep, settings.cacheGraphs)
            else
                arrayOf<Any>(models.onnxDir(variant), precision, threads)
            ctor.newInstance(*args) as TtsEngine
        } catch (t: Throwable) {
            android.util.Log.e("SilaEngine", "onnx load failed (full flavor required)", t)
            SilaLog.e("SilaEngine", "onnx load failed (full flavor required)", t)
            null
        }
    }

    /** All voices across installed packs, for pickers. Custom ONNX clones included. */
    fun allVoices(context: Context, settings: Settings, models: ModelManager): List<VoiceOption> {
        val out = mutableListOf<VoiceOption>()
        if (models.isPhononInstalled()) {
            for (v in models.phononVoices()) out += VoiceOption(v, "phonon", VoiceLabels.label(v))
        }
        for (variant in listOf("mini", "lite")) {
            if (models.isOnnxInstalled(variant, settings.onnxPrecision)) {
                for (v in models.onnxVoices(variant)) out += VoiceOption(v, "onnx-$variant", VoiceLabels.label(v))
                // user-cloned voices (recorded/imported prompts encoded to emb.bin live in voices-custom)
                val custom = File(models.onnxDir(variant), "voices")
                if (custom.isDirectory) {
                    custom.listFiles { f -> f.name.endsWith(".emb.bin") }
                        ?.map { it.name.removeSuffix(".emb.bin") }
                        ?.filter { v -> out.none { it.name == v } }
                        ?.forEach { v -> out += VoiceOption(v, "onnx-$variant", VoiceLabels.label(v)) }
                }
            }
        }
        return out
    }
}

object VoiceLabels {
    private val faNames = mapOf(
        "parisa" to "پریسا",
        "voice1" to "صدای زن ۱",
        "voice2" to "صدای مرد ۲",
        "spk_1" to "گوینده ۱", "spk_2" to "گوینده ۲", "spk_3" to "گوینده ۳", "spk_4" to "گوینده ۴",
        "spk_5" to "گوینده ۵", "spk_7" to "گوینده ۷", "spk_8" to "گوینده ۸", "spk_9" to "گوینده ۹",
        "spk_a" to "گوینده الف",
    )
    private val femaleFa = mapOf(
        "baran" to "باران", "delaram" to "دلارام", "mahsa" to "مهسا", "melisa" to "ملیسا",
        "mina" to "مینا", "nava" to "نوا", "nika" to "نیکا", "niloufar" to "نیلوفر",
        "parisa" to "پریسا", "roya" to "رویا", "setareh" to "ستاره", "shirin" to "شیرین",
    )
    private val maleFa = mapOf(
        "aren" to "آرن", "arman" to "آرمان", "bahram" to "بهرام", "dariush" to "داریوش",
        "kian" to "کیان", "parsa" to "پارسا", "rostam" to "رستم", "sohrab" to "سهراب",
    )

    fun label(name: String): String {
        faNames[name]?.let { return it }
        if (name.startsWith("f_")) femaleFa[name.removePrefix("f_")]?.let { return "زن — $it" }
        if (name.startsWith("m_")) maleFa[name.removePrefix("m_")]?.let { return "مرد — $it" }
        if (name.startsWith("user_")) return "صدای من — " + name.removePrefix("user_")
        return name
    }
}
