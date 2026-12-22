package app.sila.tts

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Bundle
import android.widget.*
import app.sila.tts.audio.AudioDecode
import app.sila.tts.audio.WavIo
import app.sila.tts.debug.SilaLog
import app.sila.tts.engine.Hw
import app.sila.tts.engine.ChunkSink
import app.sila.tts.engine.EngineManager
import app.sila.tts.engine.SynthPipeline
import app.sila.tts.ui.Ui
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Voices screen: built-in voices, custom cloned voices (record or import audio),
 * voice personalities (name/gender/note/default speed), and Phonon .safetensors
 * voice import. WAV cloning runs on-device through the ONNX pack's mimi encoder
 * (full flavor); in the tiny flavor the prompt is saved and the desktop converter
 * in docs/VOICE-CLONING.md produces the embedding file to import.
 */
class VoicesActivity : Activity() {

    private lateinit var app: SilaApp
    private val bg = Executors.newSingleThreadExecutor { r -> Thread(r, "sila-voices").apply { isDaemon = true } }
    private lateinit var listHolder: LinearLayout
    private lateinit var statusLbl: TextView
    private lateinit var nameInput: EditText
    private var personality = "خنثی"
    private var pendingRecordName: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = applicationContext as SilaApp
        val scroll = Ui.scrollRoot(this)
        val root = Ui.pageColumn(this)
        scroll.addView(root)
        setContentView(scroll)

        root.addView(Ui.title(this, "صداها و شخصیت‌ها", 24))
        root.addView(Ui.body(this, "صدای خودتان را با یک ضبط کوتاه شبیه‌سازی کنید، از فایل صوتی وارد کنید، یا فایل صدای آماده (.safetensors) بیاورید. فقط با اجازه گوینده شبیه‌سازی کنید.", 13, Ui.MUTED))
        root.addView(Ui.divider(this))

        listHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listHolder)

        root.addView(Ui.title(this, "ساخت صدای جدید"))
        val addCard = Ui.card(this)
        nameInput = EditText(this).apply {
            hint = "نام صدا (مثلاً: صدای مادرم)"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        addCard.addView(nameInput)
        addCard.addView(Ui.body(this, "شخصیت صدا:", 14))
        addCard.addView(Ui.chipRow(this, listOf("زن", "مرد", "خنثی"), 2) { idx ->
            personality = listOf("زن", "مرد", "خنثی")[idx]
        })
        val consent = CheckBox(this).apply {
            text = "من اجازه گوینده را دارم و می‌دانم خروجی صدای مصنوعی است و باید برچسب بخورد."
            textSize = 13f
        }
        addCard.addView(consent)
        addCard.addView(Ui.body(this, "ضبط: ۸ ثانیه در جای ساکت، با صدای طبیعی و واضح؛ جمله را در انتها با مکث تمام کنید.", 12, Ui.MUTED))
        statusLbl = Ui.body(this, "", 13, Ui.TEALD)
        addCard.addView(statusLbl)
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(Ui.button(this, "🎙 ضبط صدا") {
            if (!consent.isChecked) { Ui.toast(this, "ابتدا تیک اجازه را بزنید"); return@button }
            val name = voiceNameFromInput()
            pendingRecordName = name
            ensureMicPermission { recordPrompt(name) }
        })
        btnRow.addView(Ui.button(this, "📁 وارد کردن فایل صوتی") {
            if (!consent.isChecked) { Ui.toast(this, "ابتدا تیک اجازه را بزنید"); return@button }
            pendingRecordName = voiceNameFromInput()
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*"
            }
            try { startActivityForResult(i, REQ_AUDIO) }
            catch (e: Exception) { Ui.toast(this, "برنامه انتخاب فایل صوتی در دسترس نیست: ${e.message}") }
        })
        addCard.addView(btnRow)
        run {
            // Prompt audio already placed in files/voices-custom (adb push, file manager
            // export, or a previous recording): one tap clones without a file picker.
            // WAV is read directly; MP3/M4A/OGG/FLAC go through MediaCodec (same path
            // as the system file picker).
            val localPrompts = app.models.customVoicesDir.listFiles { f ->
                f.isFile && (f.extension.lowercase() in setOf("wav", "mp3", "m4a", "aac", "ogg", "opus", "flac"))
            }?.sortedBy { it.name } ?: emptyList()
            if (localPrompts.isNotEmpty()) {
                addCard.addView(Ui.body(this, "فایل‌های صوتی موجود در پوشه صداهای سفارشی:", 12, Ui.MUTED))
                for (f in localPrompts.take(6)) {
                    addCard.addView(Ui.button(this, "🎧 ساخت صدا از ${f.name}") {
                        if (!consent.isChecked) { Ui.toast(this, "ابتدا تیک اجازه را بزنید"); return@button }
                        val raw = nameInput.text.toString().trim()
                        val base = raw.ifEmpty { f.nameWithoutExtension }
                        val name = if (base.startsWith("user_")) base else "user_$base"
                        statusLbl.text = "در حال خواندن ${f.name}…"
                        bg.execute {
                            try {
                                val samples = if (f.extension.lowercase() == "wav") {
                                    val w = WavIo.read(f)
                                    if (w.sampleRate == 24000) w.samples else WavIo.resample(w.samples, w.sampleRate, 24000)
                                } else {
                                    AudioDecode.decodeWithMediaCodec(f)
                                }
                                val wavFile = File(app.models.customVoicesDir, "$name.wav")
                                WavIo.write(wavFile, samples, 24000)
                                runOnUiThread { statusLbl.text = "فایل خوانده شد (${Ui.faNum(samples.size / 24000.0, 1)} ثانیه) — در حال ساخت صدا…" }
                                cloneFromSamples(name, samples, wavFile)
                            } catch (e: Throwable) {
                                val cause = unwrap(e)
                                SilaLog.e(TAG, "local audio read failed: ${f.name}", cause)
                                runOnUiThread { statusLbl.text = "خطا در خواندن فایل: ${cause.javaClass.simpleName}: ${cause.message}" }
                            }
                        }
                    })
                }
            }
        }
        addCard.addView(Ui.button(this, "وارد کردن صدای آماده فونون (.safetensors)") {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }
            try { startActivityForResult(i, REQ_SAFETENSORS) }
            catch (e: Exception) { Ui.toast(this, "برنامه انتخاب فایل در دسترس نیست: ${e.message}") }
        })
        addCard.addView(Ui.body(this, "برای شبیه‌سازی صدا، پک ONNX لازم است (نسخه کامل برنامه). در نسخه کوچک، نمونه ضبط‌شده ذخیره می‌شود و تبدیل آن با ابزار دسکتاپ راهنما انجام می‌شود.", 12, Ui.MUTED))
        root.addView(addCard)
        if (!app.settings.featureCloning) {
            addCard.visibility = android.view.View.GONE
            root.addView(Ui.body(this, "شبیه‌سازی صدا از تنظیمات > قابلیت‌های اضافی خاموش است.", 13, Ui.MUTED))
        }
        refreshList()
    }

    override fun onResume() { super.onResume(); if (::listHolder.isInitialized) refreshList() }

    private fun voiceNameFromInput(): String {
        val raw = nameInput.text.toString().trim()
        if (raw.isEmpty()) return "user_voice${System.currentTimeMillis() % 100000}"
        val slug = raw.filter { it.isLetterOrDigit() || it == '_' || it == ' ' }.trim().replace(' ', '_')
        return if (slug.startsWith("user_")) slug else "user_$slug"
    }

    private fun ensureMicPermission(granted: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            granted(); return
        }
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        pendingMicAction = granted
    }

    private var pendingMicAction: (() -> Unit)? = null

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) pendingMicAction?.invoke()
            else Ui.toast(this, "دسترسی میکروفون داده نشد")
            pendingMicAction = null
        }
    }

    private fun recordPrompt(name: String) {
        statusLbl.text = "در حال ضبط ۸ ثانیه… آرام و واضح صحبت کنید"
        bg.execute {
            try {
                val samples = AudioDecode.record(8f)
                val wavFile = File(app.models.customVoicesDir, "$name.wav")
                WavIo.write(wavFile, samples, 24000)
                runOnUiThread { statusLbl.text = "ضبط ذخیره شد (${Ui.faNum(samples.size / 24000.0, 1)} ثانیه) — در حال ساخت صدا…" }
                cloneFromSamples(name, samples, wavFile)
            } catch (e: Throwable) {
                val cause = unwrap(e)
                SilaLog.e(TAG, "record failed", cause)
                runOnUiThread { statusLbl.text = "خطا در ضبط: ${cause.javaClass.simpleName}: ${cause.message}" }
            }
        }
    }

    private fun cloneFromSamples(name: String, samples: FloatArray, promptWav: File) {
        val variant = app.settings.onnxVariant
        val precision = app.settings.onnxPrecision
        if (!app.models.isOnnxInstalled(variant, precision)) {
            runOnUiThread {
                statusLbl.text = "نمونه صدا ذخیره شد. برای شبیه‌سازی روی گوشی، پک ONNX $variant را دانلود کنید (نسخه کامل) یا راهنمای تبدیل دسکتاپ را ببینید."
                saveMeta(name, promptWav)
                refreshList()
            }
            return
        }
        bg.execute {
            try {
                SilaLog.i(TAG, "clone start: $name variant=$variant precision=$precision samples=${samples.size}")
                cloneWithOnnx(name, samples)
                SilaLog.i(TAG, "clone done: $name")
                runOnUiThread {
                    statusLbl.text = "✓ صدای «$name» ساخته شد (آماده استفاده — «فعال کردن» را بزنید)"
                    saveMeta(name, promptWav)
                    // NOTE: do NOT invalidate EngineManager here. The cached ONNX engine
                    // already dropped voiceCache[name] in cloneVoice; invalidating forced
                    // a full 1-2 s model reload on the next sentence for no reason.
                    refreshList()
                }
            } catch (e: Throwable) {
                val cause = unwrap(e)
                SilaLog.e(TAG, "clone failed for $name (variant=$variant precision=$precision)", cause)
                val msg = when {
                    cause.message?.contains("no audible speech", true) == true ->
                        "صدای گفتار در فایل پیدا نشد — فایل خیلی آرام یا کوتاه است (۲ تا ۱۰ ثانیه صحبت واضح لازم است)"
                    cause.message?.contains("too short", true) == true ->
                        "فایل صوتی خیلی کوتاه است (حداقل ۱ ثانیه)"
                    else -> "${cause.javaClass.simpleName}: ${cause.message}"
                }
                runOnUiThread {
                    statusLbl.text = "ساخت صدا ناموفق: $msg — جزئیات در تنظیمات > اشکال‌زدایی"
                }
            }
        }
    }

    /** Unwrap reflection InvocationTargetException so the real cause is shown/logged. */
    private fun unwrap(t: Throwable): Throwable {
        var cur = t
        while (true) {
            val cause = when (cur) {
                is java.lang.reflect.InvocationTargetException -> cur.cause
                is java.util.concurrent.ExecutionException -> cur.cause
                else -> null
            } ?: return cur
            cur = cause
        }
    }

    /** Reflective call into the full-flavor OnnxEngine (absent in the tiny flavor).
     *  Reuses the cached engine when it already is the ONNX one (Lite graphs are
     *  ~270MB in RAM — loading a second copy can OOM); otherwise frees the cached
     *  engine first, then creates the ONNX engine. */
    private fun cloneWithOnnx(name: String, samples: FloatArray) {
        val packDir = app.models.onnxDir(app.settings.onnxVariant)
        val cls = Class.forName("app.sila.tts.engine.OnnxEngine")
        val outEmb = File(packDir, "voices/$name.emb.bin")
        val cached = try { EngineManager.engine(this, app.settings, app.models) } catch (_: Throwable) { null }
        val cachedClone = cached?.javaClass?.methods?.firstOrNull { it.name == "cloneVoice" }
        if (cached != null && cachedClone != null) {
            SilaLog.i(TAG, "clone reusing cached ${cached.javaClass.simpleName}")
            cachedClone.invoke(cached, samples, name, outEmb)
            return
        }
        if (cached != null) EngineManager.invalidate()
        val hw = Hw.get(applicationContext)
        val threads = app.settings.resolvedThreads(hw)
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
                c.parameterCount == 3 && c.parameterTypes[0] == File::class.java && c.parameterTypes[1] == String::class.java
            }?.apply { isAccessible = true } ?: throw NoSuchMethodException("OnnxEngine(File,String,int) not found")
        }
        ctor.isAccessible = true
        val engine = if (tuned != null)
            ctor.newInstance(packDir, app.settings.onnxPrecision, threads,
                if (app.settings.epMode == "auto" && !hw.nnapi) "off" else app.settings.epMode, app.settings.cacheGraphs)
        else
            ctor.newInstance(packDir, app.settings.onnxPrecision, threads)
        try {
            val cloneMethod = cls.methods.firstOrNull { it.name == "cloneVoice" }
                ?: cls.declaredMethods.firstOrNull { it.name == "cloneVoice" }?.apply { isAccessible = true }
                ?: throw NoSuchMethodException("cloneVoice not found")
            cloneMethod.invoke(engine, samples, name, outEmb)
        } finally {
            (engine as? AutoCloseable)?.close()
        }
    }

    private fun saveMeta(name: String, prompt: File) {
        try {
            val meta = JSONObject()
                .put("name", name)
                .put("personality", personality)
                .put("prompt", prompt.name)
                .put("created", System.currentTimeMillis())
                .put("consent", true)
            File(app.models.customVoicesDir, "$name.json").writeText(meta.toString(2))
        } catch (_: Exception) { }
    }

    private fun refreshList() {
        listHolder.removeAllViews()
        val voices = EngineManager.allVoices(this, app.settings, app.models)
        if (voices.isEmpty()) {
            listHolder.addView(Ui.body(this, "صدایی نصب نیست — از صفحه اصلی مدل را دانلود کنید.", 14, Ui.MUTED))
            return
        }
        for (opt in voices) {
            val card = Ui.card(this)
            val isCustom = opt.name.startsWith("user_")
            val metaText = if (isCustom) {
                val mf = File(app.models.customVoicesDir, "${opt.name}.json")
                if (mf.isFile) {
                    try {
                        val m = JSONObject(mf.readText())
                        " • شخصیت: ${m.optString("personality", "")}"
                    } catch (_: Exception) { "" }
                } else ""
            } else ""
            card.addView(Ui.body(this, "${opt.labelFa}  (${opt.name}) — ${opt.engineId}$metaText", 15))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Ui.button(this, "▶ تست صدا") { testVoice(opt.name) })
            row.addView(Ui.button(this, if (app.settings.voice == opt.name) "✓ صدای فعال" else "فعال کردن") {
                app.settings.voice = opt.name
                Ui.toast(this, "صدای فعال: ${opt.labelFa}")
                refreshList()
            })
            if (isCustom) {
                row.addView(Ui.button(this, "🗑 حذف") { confirmDelete(opt.name) })
            }
            card.addView(row)
            listHolder.addView(card)
        }
    }

    private fun testVoice(voice: String) {
        statusLbl.text = "در حال تست «$voice»…"
        bg.execute {
            val pipe = app.freshPipeline()
            var track: AudioTrack? = null
            try {
                track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(24000 * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                track.play()
                val t = track
                pipe.synthesizeStreaming("سلام، این صدای آزمایشی سیلا است. حال شما چطور است؟", voice, app.settings.speed, ChunkSink { pcm ->
                    val w = t.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                    w >= 0 && !pipe.stopped
                })
                runOnUiThread { statusLbl.text = "تمام شد" }
            } catch (e: Exception) {
                runOnUiThread { statusLbl.text = "خطا: ${e.message}" }
            } finally {
                try { track?.stop(); track?.release() } catch (_: Exception) { }
            }
        }
    }

    private fun confirmDelete(name: String) {
        AlertDialog.Builder(this)
            .setTitle("حذف صدا؟")
            .setMessage("صدای «$name» و نمونه صوتی آن حذف می‌شود.")
            .setPositiveButton("حذف") { _, _ ->
                bg.execute {
                    val packDirs = listOf(app.models.onnxDir("mini"), app.models.onnxDir("lite"))
                    for (d in packDirs) File(d, "voices/$name.emb.bin").delete()
                    File(app.models.phononDir, "voices/$name.safetensors").delete()
                    File(app.models.customVoicesDir, "$name.wav").delete()
                    File(app.models.customVoicesDir, "$name.json").delete()
                    EngineManager.invalidate()
                    runOnUiThread { refreshList(); Ui.toast(this, "حذف شد") }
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
        when (requestCode) {
            REQ_AUDIO -> {
                val name = pendingRecordName.ifBlank { voiceNameFromInput() }
                statusLbl.text = "در حال خواندن فایل صوتی…"
                bg.execute {
                    try {
                        val samples = AudioDecode.decodeToFloat24k(this, uri)
                        val wavFile = File(app.models.customVoicesDir, "$name.wav")
                        WavIo.write(wavFile, samples, 24000)
                        runOnUiThread { statusLbl.text = "فایل خوانده شد (${Ui.faNum(samples.size / 24000.0, 1)} ثانیه) — در حال ساخت صدا…" }
                        cloneFromSamples(name, samples, wavFile)
                    } catch (e: Throwable) {
                        val cause = unwrap(e)
                        SilaLog.e(TAG, "audio decode failed", cause)
                        runOnUiThread { statusLbl.text = "خطا در خواندن/تبدیل صدا: ${cause.javaClass.simpleName}: ${cause.message}" }
                    }
                }
            }
            REQ_SAFETENSORS -> {
                val name = voiceNameFromInput()
                bg.execute {
                    try {
                        val vd = File(app.models.phononDir, "voices").apply { mkdirs() }
                        val out = File(vd, "$name.safetensors")
                        contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
                            ?: error("خواندن فایل ممکن نبود")
                        EngineManager.invalidate()
                        runOnUiThread {
                            statusLbl.text = "✓ صدای فونون «$name» وارد شد"
                            refreshList()
                        }
                    } catch (e: Throwable) {
                        val cause = unwrap(e)
                        SilaLog.e(TAG, "phonon voice import failed", cause)
                        runOnUiThread { statusLbl.text = "وارد کردن صدا ناموفق: ${cause.javaClass.simpleName}: ${cause.message}" }
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "SilaClone"
        private const val REQ_MIC = 2001
        private const val REQ_AUDIO = 2002
        private const val REQ_SAFETENSORS = 2003
    }
}
