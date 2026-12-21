package app.sila.tts

import android.app.Application
import app.sila.tts.debug.SilaLog
import app.sila.tts.engine.SynthPipeline
import app.sila.tts.model.ModelManager
import app.sila.tts.persian.Lexicon
import java.io.File

/** App-wide singletons (single process: UI + TTS service + server share the loaded model). */
class SilaApp : Application() {

    lateinit var settings: Settings
        private set
    lateinit var models: ModelManager
        private set
    lateinit var lexicon: Lexicon
        private set

    @Volatile
    var pipeline: SynthPipeline? = null
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        SilaLog.init(filesDir)
        SilaLog.installCrashHandler()
        settings = Settings(this)
        models = ModelManager(this)
        lexicon = Lexicon()
        loadLexiconFromDiskOrSeed()
        pipeline = SynthPipeline(this, settings, models, lexicon)
        SilaLog.i("SilaApp", "started (engine=${settings.engine})")
    }

    private fun loadLexiconFromDiskOrSeed() {
        val f = models.lexiconFile
        if (f.isFile) {
            try {
                lexicon.loadFromText(f.readText())
            } catch (_: Exception) { }
        } else {
            try {
                val seed = assets.open("lexicon_seed.csv").readBytes().decodeToString()
                lexicon.loadFromText(seed)
                saveLexicon()
            } catch (_: Exception) { }
        }
    }

    fun saveLexicon() {
        try {
            models.lexiconFile.writeText(lexicon.toCsv())
        } catch (_: Exception) { }
    }

    fun freshPipeline(): SynthPipeline {
        val p = SynthPipeline(this, settings, models, lexicon)
        pipeline = p
        return p
    }

    /** Copy a WAV from history into cache for sharing (ShareProvider only serves app files roots). */
    fun shareableFile(src: File): File = src

    companion object {
        @Volatile
        lateinit var instance: SilaApp
            private set
    }
}
