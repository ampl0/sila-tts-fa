package app.sila.tts

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.*
import app.sila.tts.debug.SilaLog
import app.sila.tts.engine.EngineManager
import app.sila.tts.engine.Hw
import app.sila.tts.engine.SynthPipeline
import app.sila.tts.server.ServerState
import app.sila.tts.service.ServerService
import app.sila.tts.ui.Ui
import java.util.concurrent.Executors

/** Every setting, grouped: engine, voice, pronunciation, server, about. Built in code (framework Views only). */
class SettingsActivity : Activity() {

    private lateinit var app: SilaApp
    private val bg = Executors.newSingleThreadExecutor { r -> Thread(r, "sila-settings").apply { isDaemon = true } }
    private lateinit var serverUrlLbl: TextView
    private lateinit var modelInfoLbl: TextView
    private lateinit var serverSwitchHolder: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = applicationContext as SilaApp
        val root = Ui.pageColumn(this)
        val scroll = Ui.scrollRoot(this)
        scroll.addView(root)
        setContentView(scroll)

        root.addView(Ui.title(this, "تنظیمات سیلا", 24))
        root.addView(Ui.body(this, "همه تنظیمات روی گوشی ذخیره می‌شوند و مدل روی سرور ابری ارسال نمی‌شود.", 13, Ui.MUTED))


        // ---- Optional features (enable / disable) ----
        root.addView(Ui.title(this, "قابلیت‌های اضافی"))
        val featCard = Ui.card(this)
        featCard.addView(Ui.body(this, "هر قابلیت را مستقل خاموش/روشن کنید — تغییرات فوراً اعمال می‌شوند مگر جایی که نوشته شده است.", 12, Ui.MUTED))
        featCard.addView(Ui.switchRow(this, "موتور گفتار سیستم اندروید", "نمایش سیلا در تنظیمات «متن به گفتار» اندروید (TalkBack، کتاب‌خوان و…).", app.settings.featureSystemTts) { on ->
            app.settings.featureSystemTts = on
            try {
                packageManager.setComponentEnabledSetting(
                    ComponentName(packageName, "app.sila.tts.service.SilaTtsService"),
                    if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
                Ui.toast(this, if (on) "موتور سیستم روشن شد — در تنظیمات اندروید سیلا را انتخاب کنید" else "موتور سیستم خاموش شد — سیلا از فهرست موتورهای اندروید حذف می‌شود")
            } catch (e: Exception) {
                Ui.toast(this, "تغییر موتور سیستم ناموفق: ${e.message}")
            }
        })
        featCard.addView(Ui.switchRow(this, "شبیه‌سازی صدا (Voice Cloning)", "ضبط و وارد کردن نمونه صدا در صفحه «صداها»؛ نیازمند پک ONNX در نسخه کامل.", app.settings.featureCloning) { app.settings.featureCloning = it })
        featCard.addView(Ui.switchRow(this, "دانلود پک مدل از اینترنت", "دانلود از انتشارهای GitHub پروژه (با بررسی SHA-256). وارد کردن مدل محلی همیشه ممکن است.", app.settings.featureDownloads) { app.settings.featureDownloads = it })
        featCard.addView(Ui.switchRow(this, "تاریخچه گفتارها", "فهرست گفتارهای ذخیره‌شده در صفحه اصلی.", app.settings.featureHistory) { v ->
            app.settings.featureHistory = v
            Ui.toast(this, if (v) "تاریخچه روشن شد" else "تاریخچه پنهان شد (فایل‌های ذخیره‌شده قبلی پاک نمی‌شوند)")
        })
        featCard.addView(Ui.switchRow(this, "اعمال سرعت در خروجی WAV", "کشیدن زمانی (WSOLA) با حفظ زیر و بمی هنگام ذخیره WAV.", app.settings.featureExportSpeed) { app.settings.featureExportSpeed = it })
        featCard.addView(Ui.switchRow(this, "مدل G2P سفارشی (ONNX)", "پوشه files/g2p با قرارداد docs/G2P-AND-LEXICON.md — پیش‌فرض خاموش.", app.settings.featureCustomG2p) { app.settings.featureCustomG2p = it })
        featCard.addView(Ui.switchRow(this, "سرور محلی و رابط وب", "همان کلید بخش «سرور و API محلی» در پایین (میان‌بُر).", app.settings.serverEnabled) { on ->
            app.settings.serverEnabled = on
            if (on) ServerService.start(this) else ServerService.stop(this)
            refreshServerLabels()
        })
        root.addView(featCard)

        // ---- Performance & hardware (CPU big cores / NPU via NNAPI / graph cache) ----
        root.addView(Ui.title(this, "کارایی و سخت‌افزار"))
        val hwInfo = Hw.get(this)
        val hwCard = Ui.card(this)
        hwCard.addView(Ui.body(this, hwInfo.summaryFa(), 12, Ui.MUTED))
        hwCard.addView(Ui.body(this, "پروفایل:", 14))
        val profLabels = listOf("خودکار", "حداکثر سرعت", "کم‌مصرف/خنک")
        val profValues = listOf("auto", "speed", "eco")
        hwCard.addView(Ui.chipRow(this, profLabels, profValues.indexOf(app.settings.perfProfile).coerceAtLeast(0)) { idx ->
            app.settings.perfProfile = profValues[idx]
            EngineManager.invalidate()
            Ui.toast(this, "پروفایل: ${profLabels[idx]} — مدل دوباره بارگیری می‌شود")
            recreate()
        })
        hwCard.addView(Ui.body(this, "شتاب‌دهنده (NPU/GPU روی اسنپدراگون و اگزینوس با NNAPI):", 14))
        val epLabels = listOf("خودکار", "فقط CPU", "NNAPI", "NNAPI همه", "XNNPACK")
        val epValues = listOf("auto", "off", "nnapi", "nnapi_all", "xnnpack")
        fun pickEp(idx: Int) {
            app.settings.epMode = epValues[idx]
            EngineManager.invalidate()
            Ui.toast(this, "شتاب‌دهنده: ${epLabels[idx]} — برای ONNX؛ در صورت پشتیبانی‌نشدن خودکار به CPU برمی‌گردد")
            recreate()
        }
        hwCard.addView(Ui.chipRow(this, epLabels.subList(0, 3), epValues.indexOf(app.settings.epMode).let { if (it in 0..2) it else -1 }) { idx -> pickEp(idx) })
        hwCard.addView(Ui.chipRow(this, epLabels.subList(3, 5), epValues.indexOf(app.settings.epMode).let { if (it in 3..4) it - 3 else -1 }) { idx -> pickEp(idx + 3) })
        hwCard.addView(Ui.body(this, "خودکار = NNAPI فقط برای انکودر (شکل ثابت) و CPU بهینه برای گراف‌های تکراری. اگر دستگاه پشتیبانی نکند، بی‌صدا روی CPU اجرا می‌شود.", 12, Ui.MUTED))
        hwCard.addView(Ui.switchRow(this, "کش گراف بهینه‌شده ONNX", "گراف‌های فیوزشده روی حافظه ذخیره می‌شوند؛ بارگیری دفعات بعد سریع‌تر است (مینی ~۲۰، لایت تا ~۱۵۰ مگابایت).", app.settings.cacheGraphs) { on ->
            app.settings.cacheGraphs = on
            EngineManager.invalidate()
        })
        val benchLbl = Ui.body(this, "برای مقایسه پروفایل‌ها/شتاب‌دهنده‌ها، تست سرعت را بزنید (یک جمله کوتاه، دو بار).", 12, Ui.MUTED)
        val benchBtn = Ui.button(this, "⏱ تست سرعت (RTF)") { runBenchmark(benchLbl) }
        hwCard.addView(benchBtn)
        hwCard.addView(benchLbl)
        root.addView(hwCard)

        // ---- Engine ----
        root.addView(Ui.title(this, "موتور گفتار"))
        val engineCard = Ui.card(this)
        engineCard.addView(Ui.body(this, "موتور:", 14))
        val engineLabels = listOf("خودکار", "فونون (سریع‌ترین)", "ONNX (کامل + شبیه‌سازی صدا)")
        val engineValues = listOf("auto", "phonon", "onnx")
        val engineIdx = engineValues.indexOf(app.settings.engine).coerceAtLeast(0)
        engineCard.addView(Ui.chipRow(this, engineLabels, engineIdx) { idx ->
            app.settings.engine = engineValues[idx]
            EngineManager.invalidate()
            Ui.toast(this, "موتور: ${engineLabels[idx]} — دفعه بعد که صدا ساخته شود اعمال می‌شود")
            recreate()
        })
        engineCard.addView(Ui.body(this, "تعداد نُخ پردازش (سرعت در برابر داغ‌شدن):", 14))
        val autoThreads = app.settings.resolvedThreads(hwInfo)
        val threadLabels = listOf("خودکار ($autoThreads)", "۱", "۲", "۳", "۴", "۶")
        val threadValues = listOf(0, 1, 2, 3, 4, 6)
        fun pickThreads(idx: Int) {
            app.settings.threads = threadValues[idx]
            EngineManager.invalidate()
            Ui.toast(this, "تعداد نُخ: ${threadLabels[idx]} (مدل دوباره بارگیری می‌شود)")
            recreate()
        }
        engineCard.addView(Ui.chipRow(this, threadLabels.subList(0, 3), threadValues.indexOf(app.settings.threads).let { if (it in 0..2) it else -1 }) { idx -> pickThreads(idx) })
        engineCard.addView(Ui.chipRow(this, threadLabels.subList(3, 6), threadValues.indexOf(app.settings.threads).let { if (it in 3..5) it - 3 else -1 }) { idx -> pickThreads(idx + 3) })
        engineCard.addView(Ui.body(this, "دقت ONNX:", 14))
        val precLabels = listOf("INT8", "INT4", "FP32")
        val precValues = listOf("int8", "int4", "fp32")
        val precIdx = precValues.indexOf(app.settings.onnxPrecision).coerceAtLeast(0)
        engineCard.addView(Ui.chipRow(this, precLabels, precIdx) { idx ->
            app.settings.onnxPrecision = precValues[idx]
            EngineManager.invalidate()
            recreate()
        })
        engineCard.addView(Ui.body(this, "مدل ONNX:", 14))
        val varLabels = listOf("مینی (18M)", "لایت (100M)")
        val varValues = listOf("mini", "lite")
        engineCard.addView(Ui.chipRow(this, varLabels, varValues.indexOf(app.settings.onnxVariant).coerceAtLeast(0)) { idx ->
            app.settings.onnxVariant = varValues[idx]
            EngineManager.invalidate()
            recreate()
        })
        run {
            val (row, _) = Ui.sliderRow(this, "تنوع صدا (Temperature)", (app.settings.temperature * 100).toInt(), 100,
                { Ui.faNum(it / 100.0, 2) }) { v ->
                app.settings.temperature = v / 100f
            }
            engineCard.addView(row)
            engineCard.addView(Ui.body(this, "۰ = ثابت‌ترین خوانش • ۰٫۳ پیش‌فرض مدل • بالاتر = تنوع بیشتر", 12, Ui.MUTED))
        }
        val seedInput = EditText(this).apply {
            hint = "بذر ثابت (۰ = تصادفی هر بار)"
            setText(if (app.settings.seed == 0L) "" else app.settings.seed.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        engineCard.addView(seedInput)
        engineCard.addView(Ui.button(this, "ثبت بذر") {
            app.settings.seed = seedInput.text.toString().toLongOrNull() ?: 0L
            Ui.toast(this, if (app.settings.seed == 0L) "بذر تصادفی شد" else "بذر ثابت: ${app.settings.seed}")
        })
        engineCard.addView(Ui.switchRow(this, "مدل در حافظه بماند", "بارگیری مدل چند ثانیه طول می‌کشد؛ روشن نگه‌داشتنش گفتار را فوری می‌کند (مصرف رم بیشتر).", app.settings.keepModelLoaded) { v ->
            app.settings.keepModelLoaded = v
        })
        engineCard.addView(Ui.button(this, "بارگذاری مجدد مدل") {
            EngineManager.invalidate()
            Ui.toast(this, "مدل دفعه بعد که صدا ساخته شود دوباره بارگیری می‌شود")
        })
        root.addView(engineCard)

        // ---- Voice / pronunciation ----
        root.addView(Ui.title(this, "صدا و تلفظ"))
        val voiceCard = Ui.card(this)
        run {
            val (row, _) = Ui.sliderRow(this, "مکث بین جمله‌ها (ms)", app.settings.sentencePauseMs, 600,
                { Ui.faInt(it) + " میلی‌ثانیه" }) { v -> app.settings.sentencePauseMs = v }
            voiceCard.addView(row)
        }
        run {
            val (row, _) = Ui.sliderRow(this, "حداکثر واحدهای هر جمله برای مدل", app.settings.maxTokensPerPiece, 120,
                { Ui.faInt(it) }) { v -> app.settings.maxTokensPerPiece = v.coerceIn(20, 160) }
            voiceCard.addView(row)
            voiceCard.addView(Ui.body(this, "پیش‌فرض رسمی ۸۰ است؛ جمله‌های بلندتر تکه‌تکه می‌شوند تا واژه‌ای تکرار نشود.", 12, Ui.MUTED))
        }
        voiceCard.addView(Ui.switchRow(this, "حذف سکوت اول و آخر هر جمله", "Trim Silence — فاصله‌های خالی را کوتاه می‌کند.", app.settings.trimSilence) { app.settings.trimSilence = it })
        voiceCard.addView(Ui.switchRow(this, "بی‌صدا کردن ۷۰ میلی‌ثانیه اول", "جلوگیری از صدای اضافی ابتدای هر جمله (تنظیم رسمی speak_fa).", app.settings.cleanStart) { app.settings.cleanStart = it })
        voiceCard.addView(Ui.switchRow(this, "نرمال‌سازی بلندی صدا", "رساندن اوج صدا به ۰٫۸۹ بدون برش (clipping).", app.settings.peakNormalize) { app.settings.peakNormalize = it })
        voiceCard.addView(Ui.switchRow(this, "خواندن عددها به حروف", "۱۲۳۴۵ ←→ «هزار و دویست…» — مثل نمونه رسمی.", app.settings.spellNumbers) { app.settings.spellNumbers = it })
        voiceCard.addView(Ui.switchRow(this, "اعمال بانک واژه (تلفظ‌های شخصی)", "واژه‌هایی که در بخش «بانک واژه» تعریف کرده‌اید.", app.settings.applyLexicon) { app.settings.applyLexicon = it })
        voiceCard.addView(Ui.switchRow(this, "کسره اضافه خودکار (Ezafe)", "خانه دوست ← خانه‌ی دوست — خوانش کسره را صریح می‌کند. مدل معمولاً خودش از بافت می‌فهمد؛ این کلید برای موارد مبهم است.", app.settings.g2pEzafe) { app.settings.g2pEzafe = it })
        voiceCard.addView(Ui.switchRow(this, "قواعد G2P (اصلاحات نوشتاری)", "واتساپ ← واتس اپ و اصلاحات مشابه در تلفظ‌های روشن.", app.settings.ruleG2p) { app.settings.ruleG2p = it })
        voiceCard.addView(Ui.switchRow(this, "پخش جریانی", "صدا هم‌زمان با ساخته‌شدن پخش می‌شود (اولین صدا سریع‌تر).", app.settings.streamingPlayback) { app.settings.streamingPlayback = it })
        voiceCard.addView(Ui.button(this, "تنظیم سیلا به‌عنوان صدای سیستم") { openTtsSettings() })
        voiceCard.addView(Ui.body(this, "پس از انتخاب سیلا در تنظیمات دسترسی‌پذیری اندروید، همه برنامه‌ها (کتاب‌خوان، TalkBack و…) با صدای فارسی سیلا می‌خوانند.", 12, Ui.MUTED))
        root.addView(voiceCard)

        // ---- Server ----
        root.addView(Ui.title(this, "سرور و API محلی"))
        val serverCard = Ui.card(this)
        serverSwitchHolder = LinearLayout(this)
        serverCard.addView(Ui.switchRow(this, "روشن بودن سرور", "آدرس در شبکه محلی (LAN) + رابط وب. همه پاسخ‌ها CORS دارند.", app.settings.serverEnabled) { on ->
            app.settings.serverEnabled = on
            if (on) ServerService.start(this) else ServerService.stop(this)
            refreshServerLabels()
            Ui.toast(this, if (on) "سرور روشن شد" else "سرور خاموش شد")
        })
        serverCard.addView(Ui.body(this, "پورت:", 14))
        val portInput = EditText(this).apply {
            setText(app.settings.serverPort.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        serverCard.addView(portInput)
        serverCard.addView(Ui.button(this, "ثبت پورت و راه‌اندازی مجدد سرور") {
            val p = portInput.text.toString().toIntOrNull()?.coerceIn(1024, 65535) ?: 8765
            app.settings.serverPort = p
            if (app.settings.serverEnabled) {
                ServerService.stop(this)
                Thread.sleep(300)
                ServerService.start(this)
            }
            Ui.toast(this, "پورت: ${Ui.faInt(p)}")
        })
        serverCard.addView(Ui.switchRow(this, "دسترسی از شبکه محلی (LAN)", "خاموش = فقط روی خود گوشی (127.0.0.1). روشن = همه دستگاه‌های وای‌فای.", app.settings.serverLan) { v ->
            app.settings.serverLan = v
            Ui.toast(this, "برای اعمال، سرور را خاموش/روشن کنید")
        })
        serverUrlLbl = Ui.body(this, serverUrlText(), 14, Ui.TEALD)
        serverCard.addView(serverUrlLbl)
        serverCard.addView(Ui.button(this, "باز کردن رابط وب سیلا") {
            val url = ServerState.url.ifBlank { "http://127.0.0.1:${app.settings.serverPort}" }
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: Exception) {
                Ui.toast(this, "مرورگری برای باز کردن نشانی نیست: $url")
            }
        })
        serverCard.addView(Ui.button(this, "راهنمای API") {
            val url = (ServerState.url.ifBlank { "http://127.0.0.1:${app.settings.serverPort}" }) + "/docs"
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { Ui.toast(this, url) }
        })
        root.addView(serverCard)


        // ---- Debug log (internal logcat) ----
        root.addView(Ui.title(this, "اشکال‌زدایی و لاگ داخلی"))
        val debugCard = Ui.card(this)
        debugCard.addView(Ui.body(this, "همه خطاها و کرش‌ها با جزئیات اینجا ثبت می‌شوند (حافظه حلقه‌ای + فایل files/logs/sila.log). هنگام گزارش مشکل، لاگ را کپی یا به‌صورت فایل ارسال کنید.", 12, Ui.MUTED))
        val dbgRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dbgRow1.addView(Ui.button(this, "مشاهده لاگ داخلی") { showLogDialog() })
        dbgRow1.addView(Ui.button(this, "کپی لاگ") {
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("sila-log", SilaLog.snapshot()))
            Ui.toast(this, "لاگ کپی شد (${Ui.faInt(SilaLog.snapshot().lines().size)} خط)")
        })
        debugCard.addView(dbgRow1)
        val dbgRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dbgRow2.addView(Ui.button(this, "اشتراک فایل لاگ") {
            val f = SilaLog.file()
            if (f != null && f.isFile) {
                val uri = Uri.parse("content://${packageName}.share/${f.name}")
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "لاگ سیلا (SilaTTS)")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try { startActivity(Intent.createChooser(intent, "اشتراک لاگ سیلا")) }
                catch (e: Exception) { Ui.toast(this, "اشتراک ممکن نیست: ${e.message}") }
            } else Ui.toast(this, "فایل لاگی نیست")
        })
        dbgRow2.addView(Ui.button(this, "پاک کردن لاگ") {
            SilaLog.clear()
            Ui.toast(this, "لاگ پاک شد")
        })
        debugCard.addView(dbgRow2)
        root.addView(debugCard)

        // ---- About / models ----
        root.addView(Ui.title(this, "مدل و مجوزها"))
        val aboutCard = Ui.card(this)
        modelInfoLbl = Ui.body(this, modelInfoText(), 13)
        aboutCard.addView(modelInfoLbl)
        aboutCard.addView(Ui.body(this,
            "کد سیلا: MIT • وزن‌های Cilla: CC BY-NC 4.0 (غیرتجاری) از mehdi-hf/cilla-mini و cilla-lite • موتور فونون: MIT/Apache-2.0 (Gradium) • برای استفاده تجاری از مدل‌ها مجوز رسمی oncillaai.com لازم است.", 12, Ui.MUTED))
        aboutCard.addView(Ui.button(this, "حذف همه مدل‌ها") {
            AlertDialog.Builder(this)
                .setTitle("حذف مدل‌ها؟")
                .setMessage("هر دو پک فونون و ONNX از روی گوشی حذف می‌شوند (صداهای شخصی و بانک واژه می‌مانند).")
                .setPositiveButton("حذف") { _, _ ->
                    EngineManager.invalidate()
                    bg.execute {
                        app.models.phononDir.deleteRecursively()
                        app.models.onnxDir("mini").deleteRecursively()
                        app.models.onnxDir("lite").deleteRecursively()
                        runOnUiThread { modelInfoLbl.text = modelInfoText(); Ui.toast(this, "مدل‌ها حذف شدند") }
                    }
                }
                .setNegativeButton("انصراف", null)
                .show()
        })
        aboutCard.addView(Ui.body(this, "سیلا ۱٫۰٫۰ — صدای فارسی، آفلاین روی گوشی.", 12, Ui.MUTED))
        root.addView(aboutCard)

        if (intent?.getBooleanExtra("focus_server", false) == true) {
            scroll.post { scroll.smoothScrollTo(0, serverCard.top) }
        }
        refreshServerLabels()
    }

    override fun onResume() {
        super.onResume()
        if (::modelInfoLbl.isInitialized) modelInfoLbl.text = modelInfoText()
        refreshServerLabels()
    }

    private fun serverUrlText(): String {
        return if (ServerState.running) "● در حال اجرا: ${ServerState.url}"
        else if (app.settings.serverEnabled) "سرور روشن است ولی هنوز نشانی آماده نیست…"
        else "سرور خاموش است — نشانی پس از روشن‌شدن این‌جا دیده می‌شود"
    }

    private fun refreshServerLabels() {
        if (::serverUrlLbl.isInitialized) serverUrlLbl.text = serverUrlText()
    }

    private fun modelInfoText(): String {
        val m = app.models
        return buildString {
            append("فونون مینی: "); append(if (m.isPhononInstalled()) "نصب (${Ui.faLong(m.dirSizeMb(m.phononDir))} MB) — صداها: ${m.phononVoices().joinToString("، ")}" else "نصب نیست")
            append("\nONNX مینی (${app.settings.onnxPrecision}): "); append(if (m.isOnnxInstalled("mini", app.settings.onnxPrecision)) "نصب (${Ui.faLong(m.dirSizeMb(m.onnxDir("mini")))} MB)" else "نصب نیست")
            append("\nONNX لایت (${app.settings.onnxPrecision}): "); append(if (m.isOnnxInstalled("lite", app.settings.onnxPrecision)) "نصب" else "نصب نیست")
            append("\nصداهای ONNX: ${m.onnxVoices("mini").size + m.onnxVoices("lite").size} عدد")
            append("\nبانک واژه: ${Ui.faInt(app.lexicon.size())} واژه")
        }
    }

    private fun showLogDialog() {
        val text = TextView(this).apply {
            this.text = SilaLog.snapshot()
            textSize = 10f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Ui.INK)
            setPadding(Ui.dp(context, 12), Ui.dp(context, 10), Ui.dp(context, 12), Ui.dp(context, 10))
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this)
        scroll.addView(text)
        AlertDialog.Builder(this)
            .setTitle("لاگ داخلی سیلا (آخرین خطوط)")
            .setView(scroll)
            .setNegativeButton("بستن", null)
            .show()
    }

    private fun runBenchmark(out: TextView) {
        out.text = "در حال اجرای تست سرعت…"
        bg.execute {
            val hw = Hw.get(this)
            val text = "سلام، این یک آزمایش سرعت گفتار فارسی است."
            val msg = try {
                EngineManager.invalidate()
                val pipe = SynthPipeline(this, app.settings, app.models, app.lexicon)
                val first = pipe.synthesizeToMemory(text, null, 1f).second
                val second = pipe.synthesizeToMemory(text, null, 1f).second
                val eng = EngineManager.engine(this, app.settings, app.models)
                val backends = try {
                    eng?.javaClass?.methods?.firstOrNull { it.name == "backendSummary" }?.invoke(eng) as? String ?: ""
                } catch (_: Throwable) { "" }
                val threads = app.settings.resolvedThreads(hw)
                "موتور: ${second.engineId} • نخ: $threads • شتاب‌دهنده: ${app.settings.epMode}\n" +
                    (if (backends.isNotBlank()) "گراف‌ها: $backends\n" else "") +
                    "بار اول (با بارگیری مدل): ${"%.2f".format(first.wallSec)} ثانیه\n" +
                    "اجرای دوم: RTF=${"%.2f".format(second.rtf)} — ${"%.2f".format(second.wallSec)} ثانیه برای ${"%.2f".format(second.audioSec)} ثانیه صدا\n" +
                    "تأخیر اولین صدا: ${second.firstAudioMs} میلی‌ثانیه"
            } catch (t: Throwable) {
                SilaLog.e("SilaBench", "benchmark failed", t)
                "تست ناموفق: ${t.javaClass.simpleName}: ${t.message} (مدل نصب است؟)"
            }
            SilaLog.i("SilaBench", msg)
            runOnUiThread {
                out.text = msg
                Ui.toast(this, "تست سرعت تمام شد")
            }
        }
    }

    private fun openTtsSettings() {
        Ui.openSystemTtsSettings(this)
    }
}
