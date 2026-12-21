package app.sila.tts

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.*
import app.sila.tts.ui.Ui
import java.io.File
import java.util.concurrent.Executors

/**
 * Custom word bank (واژه‌نامه تلفظ شخصی): word -> how it should be read.
 * Import CSV/TSV/JSON/txt, export/share CSV, add/edit/delete entries.
 * Entries are applied before normalization (see engine/SynthPipeline).
 */
class LexiconActivity : Activity() {

    private lateinit var app: SilaApp
    private val bg = Executors.newSingleThreadExecutor { r -> Thread(r, "sila-lex").apply { isDaemon = true } }
    private lateinit var listHolder: LinearLayout
    private lateinit var countLbl: TextView
    private lateinit var searchInput: EditText
    private var filter: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = applicationContext as SilaApp
        val scroll = Ui.scrollRoot(this)
        val root = Ui.pageColumn(this)
        scroll.addView(root)
        setContentView(scroll)

        root.addView(Ui.title(this, "بانک واژه و تلفظ شخصی", 24))
        root.addView(Ui.body(this, "برای هر واژه بنویسید دقیقاً چطور خوانده شود (فارسی). مثال: «گوگل» ← «گوگل» یا نام‌های خارجی و واژه‌های دشوار. عبارت‌های چندواژه‌ای هم پشتیبانی می‌شوند.", 13, Ui.MUTED))
        countLbl = Ui.body(this, "", 14, Ui.TEALD)
        root.addView(countLbl)

        val addCard = Ui.card(this)
        addCard.addView(Ui.body(this, "افزودن / ویرایش واژه:", 15))
        val wordInput = EditText(this).apply {
            hint = "واژه (مثلاً: تهران یا نیویورک)"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val repInput = EditText(this).apply {
            hint = "چطور خوانده شود؟ (مثلاً: نیویورک سیتی)"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        addCard.addView(wordInput); addCard.addView(repInput)
        addCard.addView(Ui.button(this, "＋ ذخیره واژه", primary = true) {
            val w = wordInput.text.toString().trim()
            val r = repInput.text.toString().trim()
            if (w.isEmpty() || r.isEmpty()) { Ui.toast(this, "واژه و تلفظ هر دو لازم‌اند"); return@button }
            app.lexicon.put(w, r)
            app.saveLexicon()
            wordInput.text.clear(); repInput.text.clear()
            Ui.toast(this, "ذخیره شد: $w ← $r")
            refreshList()
        })
        root.addView(addCard)

        searchInput = EditText(this).apply {
            hint = "جست‌وجو در واژه‌ها…"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { filter = s?.toString()?.trim() ?: ""; refreshList() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        root.addView(searchInput)

        listHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listHolder)
        root.addView(Ui.divider(this))

        val fileCard = Ui.card(this)
        fileCard.addView(Ui.body(this, "فایل واژه‌نامه:", 15))
        fileCard.addView(Ui.body(this, "قالب‌ها: CSV (word,replacement) • TSV • خط‌های «واژه = تلفظ» • JSON ({\"واژه\":\"تلفظ\"}).", 12, Ui.MUTED))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Ui.button(this, "📁 وارد کردن فایل") {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }
            try { startActivityForResult(i, REQ_IMPORT) }
            catch (e: Exception) { Ui.toast(this, "برنامه انتخاب فایل روی این دستگاه در دسترس نیست: ${e.message}") }
        })
        row.addView(Ui.button(this, "⬆ اشتراک / خروجی CSV") { exportCsv() })
        fileCard.addView(row)
        fileCard.addView(Ui.button(this, "🗑 حذف همه واژه‌ها") {
            AlertDialog.Builder(this)
                .setTitle("حذف همه؟")
                .setMessage("همه ${app.lexicon.size()} واژه حذف می‌شود.")
                .setPositiveButton("حذف همه") { _, _ ->
                    app.lexicon.clear(); app.saveLexicon(); refreshList()
                }
                .setNegativeButton("انصراف", null)
                .show()
        })
        fileCard.addView(Ui.body(this, "مدل G2P سفارشی: فایل مدل ONNX تبدیل حرف‌به‌صدا را می‌توان در پوشه files/g2p گذاشت؛ قرارداد آن در docs/G2P-AND-LEXICON.md است. بانک واژه همیشه قوی‌ترین و سریع‌ترین راه تلفظ دلخواه است.", 12, Ui.MUTED))
        root.addView(fileCard)
        refreshList()
    }

    private fun refreshList() {
        countLbl.text = "تعداد واژه‌ها: ${Ui.faInt(app.lexicon.size())}"
        listHolder.removeAllViews()
        val entries = app.lexicon.entries().filter {
            filter.isBlank() || it.word.contains(filter) || it.replacement.contains(filter)
        }.sortedBy { it.word }
        if (entries.isEmpty()) {
            listHolder.addView(Ui.body(this, "واژه‌ای نیست. با فرم بالا اضافه کنید یا فایل وارد کنید.", 14, Ui.MUTED))
            return
        }
        for (e in entries) {
            val card = Ui.card(this)
            card.addView(Ui.body(this, "${e.word}  ←  ${e.replacement}", 15))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Ui.button(this, "📋 کپی تلفظ") {
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("sila", e.replacement))
                Ui.toast(this, "کپی شد")
            })
            row.addView(Ui.button(this, "🗑 حذف") {
                app.lexicon.remove(e.word); app.saveLexicon(); refreshList()
            })
            card.addView(row)
            listHolder.addView(card)
        }
    }

    private fun exportCsv() {
        bg.execute {
            try {
                val f = File(app.models.customVoicesDir, "sila-lexicon.csv")
                f.writeText(app.lexicon.toCsv())
                runOnUiThread {
                    val uri = Uri.parse("content://${packageName}.share/${f.name}")
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "واژه‌نامه سیلا")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "اشتراک واژه‌نامه"))
                }
            } catch (e: Exception) {
                runOnUiThread { Ui.toast(this, "خطا: ${e.message}") }
            }
        }
    }

    @Deprecated("framework result API (no AndroidX)")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        bg.execute {
            try {
                val text = contentResolver.openInputStream(uri)?.readBytes()?.decodeToString()
                    ?: error("خواندن فایل ممکن نبود")
                val n = app.lexicon.loadFromText(text)
                app.saveLexicon()
                runOnUiThread {
                    Ui.toast(this, "وارد شد: ${Ui.faInt(n)} واژه (مجموع ${Ui.faInt(app.lexicon.size())})")
                    refreshList()
                }
            } catch (e: Exception) {
                runOnUiThread { Ui.toast(this, "خطا در وارد کردن: ${e.message}") }
            }
        }
    }

    companion object { private const val REQ_IMPORT = 3001 }
}
