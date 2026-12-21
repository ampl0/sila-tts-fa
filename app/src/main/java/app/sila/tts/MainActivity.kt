package app.sila.tts

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.*
import app.sila.tts.audio.WavIo
import app.sila.tts.debug.SilaLog
import app.sila.tts.engine.ChunkSink
import app.sila.tts.engine.EngineManager
import app.sila.tts.engine.SynthPipeline
import app.sila.tts.model.PackCatalog
import app.sila.tts.server.ServerState
import app.sila.tts.service.ServerService
import app.sila.tts.ui.Ui
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var app: SilaApp
    private val bg = Executors.newSingleThreadExecutor { r -> Thread(r, "sila-synth").apply { isDaemon = true } }

    private lateinit var input: EditText
    private lateinit var voiceChips: LinearLayout
    private lateinit var speedBar: SeekBar
    private lateinit var pitchBar: SeekBar
    private lateinit var speedLbl: TextView
    private lateinit var pitchLbl: TextView
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var modelStatus: TextView
    private lateinit var modelInfo: TextView
    private lateinit var dlStatus: TextView
    private lateinit var historyList: LinearLayout
    private lateinit var btnSpeak: Button

    private var track: AudioTrack? = null
    @Volatile private var speaking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = applicationContext as SilaApp
        setContentView(R.layout.activity_main)
        bind()
        restoreUi()
        // Resume the local server if the user left it enabled (process may have been killed).
        if (app.settings.serverEnabled && !ServerState.running) {
            try { ServerService.start(this) } catch (_: Exception) { }
        }
        wire()
        refreshModelUi()
        refreshVoices()
        refreshHistory()
    }

    override fun onResume() {
        super.onResume()
        refreshModelUi()
        refreshVoices()
        refreshHistory()
    }

    override fun onDestroy() {
        app.pipeline?.stop()
        stopTrack()
        super.onDestroy()
    }

    private fun bind() {
        input = findViewById(R.id.inputText)
        voiceChips = findViewById(R.id.voiceChips)
        speedBar = findViewById(R.id.speedBar)
        pitchBar = findViewById(R.id.pitchBar)
        speedLbl = findViewById(R.id.speedLbl)
        pitchLbl = findViewById(R.id.pitchLbl)
        statusText = findViewById(R.id.statusText)
        progress = findViewById(R.id.progress)
        modelStatus = findViewById(R.id.modelStatus)
        modelInfo = findViewById(R.id.modelInfo)
        dlStatus = findViewById(R.id.dlStatus)
        historyList = findViewById(R.id.historyList)
        btnSpeak = findViewById(R.id.btnSpeak)
    }

    private fun restoreUi() {
        input.setText(app.settings.lastText)
        val speed = app.settings.speed.coerceIn(0.5f, 2.0f)
        speedBar.progress = ((speed - 0.5f) / 1.5f * 150f).toInt().coerceIn(0, 150)
        val pitch = app.settings.pitch.coerceIn(0.5f, 1.5f)
        pitchBar.progress = ((pitch - 0.5f) * 100f).toInt().coerceIn(0, 100)
        speedLbl.text = Ui.faNum(speed.toDouble(), 1) + "×"
        pitchLbl.text = Ui.faNum(pitch.toDouble(), 1) + "×"
    }

    private fun wire() {
        speedBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                val v = 0.5f + p / 150f * 1.5f
                speedLbl.text = Ui.faNum(v.toDouble(), 1) + "×"
                if (fromUser) app.settings.speed = v
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        pitchBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                val v = 0.5f + p / 100f
                pitchLbl.text = Ui.faNum(v.toDouble(), 1) + "×"
                if (fromUser) app.settings.pitch = v
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        btnSpeak.setOnClickListener { speak() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stopSpeaking() }
        findViewById<Button>(R.id.btnSave).setOnClickListener { saveWav() }
        findViewById<Button>(R.id.btnDownloadModel).setOnClickListener { showPackDialog() }
        findViewById<Button>(R.id.btnImportModel).setOnClickListener { showImportDialog() }
        findViewById<Button>(R.id.btnVoices).setOnClickListener { startActivity(Intent(this, VoicesActivity::class.java)) }
        findViewById<Button>(R.id.btnLexicon).setOnClickListener { startActivity(Intent(this, LexiconActivity::class.java)) }
        findViewById<Button>(R.id.btnSettings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<Button>(R.id.btnSystemTts).setOnClickListener {
            if (!app.settings.featureSystemTts) {
                app.settings.featureSystemTts = true
                Ui.setSystemTtsComponentEnabled(this, true)
                SilaLog.i(TAG, "system TTS component enabled from main button")
            }
            Ui.openSystemTtsSettings(this)
        }
        findViewById<Button>(R.id.btnServer).setOnClickListener {
            if (app.settings.serverEnabled || ServerState.running) {
                startActivity(Intent(this, SettingsActivity::class.java).putExtra("focus_server", true))
            } else {
                AlertDialog.Builder(this)
                    .setTitle("سرور محلی")
                    .setMessage("سرور گفتار روی شبکه محلی اجرا شود؟\nنشانی: http://IP گوشی:${app.settings.serverPort}")
                    .setPositiveButton("روشن کردن") { _, _ ->
                        app.settings.serverEnabled = true
                        ServerService.start(this)
                        ui { statusText.text = "سرور روشن شد — در تنظیمات نشانی را ببینید" }
                    }
                    .setNegativeButton("انصراف", null)
                    .show()
            }
        }
    }

    private fun ui(block: () -> Unit) { runOnUiThread(block) }

    private fun speedValue(): Float = 0.5f + speedBar.progress / 150f * 1.5f
    private fun pitchValue(): Float = 0.5f + pitchBar.progress / 100f

    private fun setBusy(busy: Boolean, msg: String) {
        ui {
            speaking = busy
            btnSpeak.isEnabled = !busy
            progress.visibility = if (busy) View.VISIBLE else View.GONE
            if (!busy) progress.progress = 0
            statusText.text = msg
        }
    }

    private fun speak() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) { Ui.toast(this, "متنی وارد نشده است"); return }
        if (speaking) return
        app.settings.lastText = text
        app.settings.voice = currentVoice() ?: app.settings.voice
        setBusy(true, "در حال آماده‌سازی صدا…")
        bg.execute {
            val pipe = app.freshPipeline()
            var localTrack: AudioTrack? = null
            try {
                localTrack = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(24000 * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                try { localTrack.playbackParams = PlaybackParams().setPitch(pitchValue()) } catch (_: Exception) { }
                localTrack.play()
                track = localTrack
                var firstShown = false
                val result = pipe.synthesizeStreaming(text, currentVoice(), speedValue(), ChunkSink { pcm ->
                    if (!firstShown) {
                        firstShown = true
                    }
                    val w = localTrack.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                    w >= 0 && !pipe.stopped
                }) { idx, total, ttfa ->
                    ui {
                        progress.progress = if (total > 0) idx * 100 / total else 0
                        statusText.text = "جمله $idx از $total • اولین صدا: ${Ui.faLong(ttfa)} میلی‌ثانیه"
                    }
                }
                ui {
                    statusText.text = "تمام شد • زمان گفتار ${Ui.faNum(result.audioSec, 1)} ثانیه • سرعت ساخت ${Ui.faNum(result.rtf, 2)}× بلادرنگ • اولین صدا ${Ui.faLong(result.firstAudioMs)} میلی‌ثانیه"
                    progress.progress = 100
                }
            } catch (e: SynthPipeline.SynthError.NoModel) {
                ui { statusText.text = "مدلی نصب نشده است — مدل را دانلود یا وارد کنید" }
            } catch (e: SynthPipeline.SynthError.EmptyText) {
                ui { statusText.text = "متن پس از آماده‌سازی خالی شد" }
            } catch (e: Exception) {
                SilaLog.e(TAG, "speak failed", e)
                ui { statusText.text = "خطا: ${e.message} — جزئیات در تنظیمات > اشکال‌زدایی" }
            } finally {
                try { localTrack?.stop() } catch (_: Exception) { }
                try { localTrack?.release() } catch (_: Exception) { }
                if (track === localTrack) track = null
                setBusy(false, statusText.text.toString())
                speaking = false
            }
        }
    }

    private fun stopSpeaking() {
        app.pipeline?.stop()
        stopTrack()
        setBusy(false, "متوقف شد")
    }

    private fun stopTrack() {
        try { track?.pause(); track?.flush() } catch (_: Exception) { }
    }

    private fun saveWav() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) { Ui.toast(this, "متنی وارد نشده است"); return }
        if (speaking) { Ui.toast(this, "در حال ساخت گفتار… صبر کنید"); return }
        setBusy(true, "در حال ذخیره WAV…")
        bg.execute {
            val pipe = app.freshPipeline()
            try {
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val out = File(app.models.historyDir, "sila-$stamp.wav")
                val result = pipe.synthesizeToWav(text, currentVoice(), speedValue(), out) { idx, total, _ ->
                    ui { progress.progress = if (total > 0) idx * 100 / total else 0; statusText.text = "جمله $idx از $total" }
                }
                if (pipe.stopped) {
                    out.delete()
                    ui { statusText.text = "ذخیره متوقف شد (فایل ناقص حذف شد)" }
                    return@execute
                }
                if (app.settings.featureHistory) addHistory(out.name, text.take(80), result.audioSec)
                ui {
                    Ui.toast(this@MainActivity, "ذخیره شد: ${out.name}")
                    statusText.text = "WAV ذخیره شد (${Ui.faNum(result.audioSec, 1)} ثانیه، RTF ${Ui.faNum(result.rtf, 2)}×) در پوشه تاریخچه"
                    refreshHistory()
                }
            } catch (e: SynthPipeline.SynthError.NoModel) {
                ui { statusText.text = "مدلی نصب نشده است" }
            } catch (e: Exception) {
                SilaLog.e(TAG, "save WAV failed", e)
                ui { statusText.text = "خطا در ذخیره: ${e.message}" }
            } finally {
                setBusy(false, statusText.text.toString())
            }
        }
    }

    // --- voices ---

    private var voiceOptions: List<app.sila.tts.engine.VoiceOption> = emptyList()

    private fun currentVoice(): String? = voiceOptions.firstOrNull { it.name == app.settings.voice }?.name
        ?: voiceOptions.firstOrNull()?.name

    private fun refreshVoices() {
        voiceOptions = EngineManager.allVoices(this, app.settings, app.models)
        voiceChips.removeAllViews()
        if (voiceOptions.isEmpty()) {
            val tv = TextView(this)
            tv.text = "صدایی نیست — اول مدل را نصب کنید"
            tv.setTextColor(Ui.MUTED)
            voiceChips.addView(tv)
            return
        }
        for (opt in voiceOptions) {
            val selected = opt.name == app.settings.voice && voiceOptions.count { it.name == opt.name } == 1
            voiceChips.addView(Ui.chip(this, opt.labelFa, opt.name == app.settings.voice) {
                app.settings.voice = opt.name
                refreshVoices()
            })
        }
    }

    // --- model packs ---

    private fun refreshModelUi() {
        val phonon = app.models.isPhononInstalled()
        val onnx = app.models.isOnnxInstalled(app.settings.onnxVariant, app.settings.onnxPrecision)
        val phonMb = app.models.dirSizeMb(app.models.phononDir)
        val onnxMb = app.models.dirSizeMb(app.models.onnxDir(app.settings.onnxVariant))
        when {
            phonon && onnx -> {
                modelStatus.text = "✓ مدل آماده است — فونون مینی (${Ui.faLong(phonMb)} مگابایت) + ONNX ${app.settings.onnxVariant} (${Ui.faLong(onnxMb)} مگابایت)"
                modelStatus.setBackgroundResource(R.drawable.bg_status_ok)
            }
            phonon -> {
                modelStatus.text = "✓ Cilla Mini (فونون) آماده است • ${Ui.faLong(phonMb)} مگابایت • صداهای: ${app.models.phononVoices().joinToString("، ")}"
                modelStatus.setBackgroundResource(R.drawable.bg_status_ok)
            }
            onnx -> {
                modelStatus.text = "✓ مدل ONNX آماده است • ${Ui.faLong(onnxMb)} مگابایت"
                modelStatus.setBackgroundResource(R.drawable.bg_status_ok)
            }
            else -> {
                modelStatus.text = "⚠ مدلی نصب نیست — برای شروع، «دانلود مدل مینی (فونون)» را بزنید (حدود ۱۰۸ مگابایت)"
                modelStatus.setBackgroundResource(R.drawable.bg_status_warn)
            }
        }
        modelInfo.text = buildString {
            append("فونون مینی: "); append(if (phonon) "نصب (${Ui.faLong(phonMb)} MB)" else "نصب نشده")
            append("\nONNX مینی: "); append(if (app.models.isOnnxInstalled("mini", app.settings.onnxPrecision)) "نصب" else "نصب نشده")
            append("\nONNX لایت: "); append(if (app.models.isOnnxInstalled("lite", app.settings.onnxPrecision)) "نصب" else "نصب نشده")
            append("\nموتور فعال: "); append(app.settings.engine)
            if (ServerState.running) append("\nسرور محلی: ${ServerState.url}")
        }
    }

    private fun hasOnnxEngine(): Boolean = try {
        Class.forName("app.sila.tts.engine.OnnxEngine"); true
    } catch (_: Exception) { false }

    /**
     * Model manager: every pack listed with size + installed state, download /
     * re-download / delete / export-ZIP actions per pack, and the storage
     * locations. ONNX packs need the full flavor to run (mini flavor can
     * still download/store them).
     */
    private fun showPackDialog() {
        lateinit var dialog: AlertDialog
        val dlg = AlertDialog.Builder(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 8), Ui.dp(context, 16), Ui.dp(context, 8))
        }
        val scroll = ScrollView(this)
        scroll.addView(column)
        val onnxAvailable = hasOnnxEngine()
        for (pack in PackCatalog.ALL) {
            val installed = app.models.isPackInstalled(pack)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = getDrawable(R.drawable.bg_card)
                setPadding(Ui.dp(context, 12), Ui.dp(context, 10), Ui.dp(context, 12), Ui.dp(context, 10))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = Ui.dp(context, 10)
                }
            }
            val stateText = when {
                installed -> "✓ نصب است (${Ui.faLong(app.models.dirSizeMb(app.models.packDirFor(pack)))} مگابایت روی گوشی)"
                pack.kind == "onnx" && !onnxAvailable -> "نصب نیست — اجرا نیازمند نسخه کامل (full) است؛ دانلود و ذخیره‌سازی ممکن است"
                else -> "نصب نیست"
            }
            row.addView(Ui.body(this@MainActivity, "${pack.titleFa} (~${Ui.faInt(pack.sizeMbApprox)} MB)", 15))
            row.addView(Ui.body(this@MainActivity, stateText, 12, Ui.MUTED))
            val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun actBtn(label: String, block: () -> Unit): Button {
                val b = Ui.button(this@MainActivity, label) { block() }
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                lp.marginEnd = Ui.dp(this@MainActivity, 6)
                b.layoutParams = lp
                return b
            }
            btns.addView(actBtn(if (installed) "دانلود مجدد" else "⬇ دانلود") {
                dialog.dismiss()
                downloadPack(pack)
            })
            if (installed) {
                btns.addView(actBtn("اشتراک ZIP") {
                    dlStatus.text = "در حال ساخت ZIP خروجی ${pack.fileName}…"
                    bg.execute {
                        try {
                            val z = app.models.exportPackZip(pack)
                            ui {
                                if (z != null && z.isFile) shareFileGeneric(z, "application/zip", "خروجی مدل سیلا")
                                else dlStatus.text = "خروجی ساخته نشد (پک روی گوشی نیست)"
                            }
                        } catch (e: Exception) {
                            ui { dlStatus.text = "خطا در ساخت ZIP: ${e.message}" }
                        }
                    }
                })
                btns.addView(actBtn("🗑 حذف") {
                    bg.execute {
                        app.models.deletePack(pack)
                        EngineManager.invalidate()
                        ui {
                            Ui.toast(this@MainActivity, "پک حذف شد: ${pack.titleFa}")
                            refreshModelUi(); refreshVoices()
                            dialog.dismiss()
                        }
                    }
                })
            }
            row.addView(btns)
            column.addView(row)
        }
        column.addView(Ui.body(this, "محل ذخیره مدل‌های دانلودشده (حافظه داخلی برنامه؛ با «اشتراک ZIP» به هرجا کپی می‌شود):\n${app.models.storageInfoText()}", 12, Ui.MUTED))
        dialog = dlg.setTitle("مدیریت مدل‌ها — دانلود / حذف / خروجی")
            .setView(scroll)
            .setNegativeButton("بستن", null)
            .create()
        dialog.show()
    }

    private fun shareFileGeneric(file: File, mime: String, chooser: String) {
        val uri = Uri.parse("content://${packageName}.share/${file.name}")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, chooser))
    }

    private fun downloadPack(pack: app.sila.tts.model.Pack) {
        if (!app.settings.featureDownloads) {
            Ui.toast(this, "دانلود از تنظیمات > قابلیت‌های اضافی خاموش است — وارد کردن مدل محلی ممکن است")
            dlStatus.text = "دانلود غیرفعال است (تنظیمات > قابلیت‌های اضافی)"
            return
        }
        dlStatus.text = "در حال دانلود ${pack.titleFa}…"
        bg.execute {
            try {
                val ok = app.models.downloadPack(pack) { done, total ->
                    ui {
                        val pct = if (total > 0) (done * 100 / total).toInt() else 0
                        dlStatus.text = "دانلود ${pack.fileName}: ${Ui.faLong(pct.toLong())}٪ (${Ui.faLong(done / 1048576)} MB)"
                        progress.visibility = View.VISIBLE; progress.progress = pct
                    }
                }
                EngineManager.invalidate()
                ui {
                    progress.visibility = View.GONE; progress.progress = 0
                    dlStatus.text = if (ok) "✓ ${pack.titleFa} نصب شد" else "✗ دانلود/بررسی ناموفق بود (اتصال یا SHA256)"
                    refreshModelUi(); refreshVoices()
                }
            } catch (e: Exception) {
                SilaLog.e(TAG, "download failed", e)
                ui { dlStatus.text = "خطای دانلود: ${e.message}" }
            }
        }
    }

    private fun showImportDialog() {
        AlertDialog.Builder(this)
            .setTitle("وارد کردن مدل از دستگاه")
            .setItems(arrayOf("پوشه مدل فونون (config.json + model…)", "فایل ZIP پک مدل (فونون / ONNX مینی/لایت / صداهای اضافه)")) { _, which ->
                try {
                    if (which == 0) {
                        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        startActivityForResult(i, REQ_IMPORT_TREE)
                    } else {
                        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/zip"
                        }
                        startActivityForResult(i, REQ_IMPORT_ZIP)
                    }
                } catch (e: Exception) {
                    Ui.toast(this, "برنامه انتخاب فایل روی این دستگاه در دسترس نیست: ${e.message}")
                    dlStatus.text = "انتخاب‌گر فایل در دسترس نیست — مدل را با دانلود داخلی بگیرید"
                }
            }
            .setNegativeButton("انصراف", null)
            .show()
    }

    @Deprecated("framework result API (no AndroidX)")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        dlStatus.text = "در حال وارد کردن…"
        bg.execute {
            try {
                var importMsg: String? = null
                when (requestCode) {
                    REQ_IMPORT_TREE -> {
                        try {
                            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        } catch (_: Exception) { }
                        app.models.importFolder(
                            uri, app.models.phononDir,
                            keepNames = setOf("config.json", "tokenizer.json", "model.safetensors", "model.q8.gguf", "default-voice.safetensors"),
                            keepFolders = setOf("voices"),
                        ) { name -> ui { dlStatus.text = "کپی: $name" } }
                    }
                    REQ_IMPORT_ZIP -> {
                        val tmp = File(cacheDir, "import-pack.zip")
                        contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                        // Detect pack kind from contents: Phonon / ONNX mini|lite / voices.
                        val imp = app.models.installPackZip(tmp)
                        tmp.delete()
                        when (imp.kind) {
                            "phonon" -> importMsg = if (imp.missing == null) {
                                "✓ مدل مینی فونون وارد شد"
                            } else "مدل ناقص است — این فایل دیده نشد: ${imp.missing}"
                            "onnx" -> {
                                app.settings.onnxVariant = imp.variant
                                app.settings.onnxPrecision = imp.precision
                                importMsg = if (imp.missing == null) {
                                    "✓ مدل ONNX ${if (imp.variant == "lite") "لایت" else "مینی"} (${imp.precision}) وارد شد و فعال شد"
                                } else "مدل ONNX ناقص است — این فایل دیده نشد: ${imp.missing}"
                            }
                            "voices" -> importMsg = if (imp.missing == null) {
                                "✓ صداهای اضافه وارد شد"
                            } else "صداها وارد شد، ولی پک ONNX مینی نصب نیست (اول مدل مینی ONNX را وارد کنید)"
                            else -> importMsg = "این ZIP پک مدل سیلا نیست — فایل‌های لازم: config.json+model.safetensors (فونون) یا onnx/flow_lm_kv.onnx (ONNX)"
                        }
                    }
                }
                EngineManager.invalidate()
                ui {
                    val missing = if (requestCode == REQ_IMPORT_ZIP) null else app.models.phononMissing()
                    dlStatus.text = importMsg ?: if (missing == null) "✓ مدل وارد شد" else "مدل ناقص است — این فایل دیده نشد: $missing"
                    refreshModelUi(); refreshVoices()
                }
            } catch (e: Exception) {
                SilaLog.e(TAG, "import failed", e)
                ui { dlStatus.text = "خطا در وارد کردن: ${e.message}" }
            }
        }
    }

    // --- history ---

    private fun historyFile(): File = File(app.models.historyDir, "history.json")

    private fun loadHistory(): JSONArray {
        val f = historyFile()
        if (!f.isFile) return JSONArray()
        return try { JSONArray(f.readText()) } catch (_: Exception) { JSONArray() }
    }

    private fun saveHistory(arr: JSONArray) {
        try { historyFile().writeText(arr.toString()) } catch (_: Exception) { }
    }

    private fun addHistory(fileName: String, preview: String, sec: Double) {
        val arr = loadHistory()
        val obj = JSONObject().put("file", fileName).put("preview", preview).put("sec", sec)
            .put("ts", System.currentTimeMillis())
        val next = JSONArray().put(obj)
        for (i in 0 until arr.length()) next.put(arr.get(i))
        saveHistory(next)
    }

    private fun refreshHistory() {
        historyList.removeAllViews()
        if (!app.settings.featureHistory) {
            val tv = TextView(this)
            tv.text = "تاریخچه خاموش است — از تنظیمات > قابلیت‌های اضافی روشنش کنید"
            tv.setTextColor(Ui.MUTED); tv.textSize = 13f
            historyList.addView(tv)
            return
        }
        val arr = loadHistory()
        if (arr.length() == 0) {
            val tv = TextView(this)
            tv.text = "هنوز گفتاری ذخیره نشده است."
            tv.setTextColor(Ui.MUTED); tv.textSize = 13f
            historyList.addView(tv)
            return
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val fileName = o.optString("file")
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = getDrawable(R.drawable.bg_card)
                setPadding(Ui.dp(context, 12), Ui.dp(context, 10), Ui.dp(context, 12), Ui.dp(context, 10))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = Ui.dp(context, 8)
                }
            }
            val title = TextView(this).apply {
                text = o.optString("preview").ifBlank { fileName }
                setTextColor(Ui.INK); textSize = 14f
            }
            val sub = TextView(this).apply {
                text = "$fileName • ${Ui.faNum(o.optDouble("sec"), 1)} ثانیه"
                setTextColor(Ui.MUTED); textSize = 12f
            }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun rowBtn(label: String, block: () -> Unit): Button {
                val b = Ui.button(this@MainActivity, label) { block() }
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                lp.marginEnd = Ui.dp(this@MainActivity, 6)
                b.layoutParams = lp
                return b
            }
            row.addView(rowBtn("▶ پخش") { playFile(File(app.models.historyDir, fileName)) })
            row.addView(rowBtn("اشتراک") { shareFile(File(app.models.historyDir, fileName)) })
            row.addView(rowBtn("🗑 حذف") {
                File(app.models.historyDir, fileName).delete()
                val keep = JSONArray()
                for (j in 0 until arr.length()) {
                    val oo = arr.optJSONObject(j)
                    if (oo != null && oo.optString("file") != fileName) keep.put(oo)
                }
                saveHistory(keep)
                refreshHistory()
            })
            card.addView(title); card.addView(sub); card.addView(row)
            historyList.addView(card)
        }
    }

    private fun playFile(file: File) {
        if (!file.isFile) { Ui.toast(this, "فایل یافت نشد"); return }
        input.setText("")
        bg.execute {
            try {
                val w = WavIo.read(file)
                val at = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(w.sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(w.samples.size * 4 + 4096)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                at.write(w.samples, 0, w.samples.size, AudioTrack.WRITE_BLOCKING)
                at.play()
                ui { statusText.text = "پخش ${file.name}" }
            } catch (e: Exception) {
                ui { Ui.toast(this@MainActivity, "خطا در پخش: ${e.message}") }
            }
        }
    }

    private fun shareFile(file: File) {
        if (!file.isFile) { Ui.toast(this, "فایل یافت نشد"); return }
        val uri = Uri.parse("content://${packageName}.share/${file.name}")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "اشتراک گفتار"))
    }

    companion object {
        private const val TAG = "SilaMain"
        private const val REQ_IMPORT_TREE = 1001
        private const val REQ_IMPORT_ZIP = 1002
    }
}
