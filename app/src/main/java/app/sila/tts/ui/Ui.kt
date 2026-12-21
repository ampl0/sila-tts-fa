package app.sila.tts.ui

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import app.sila.tts.R

/** Small framework-only UI helpers (no AndroidX) shared by the screens. */
object Ui {
    val TEAL: Int = Color.parseColor("#0D7377")
    val TEALD: Int = Color.parseColor("#085457")
    val INK: Int = Color.parseColor("#12212B")
    val MUTED: Int = Color.parseColor("#6B7686")
    val CREAM: Int = Color.parseColor("#FAF7F2")

    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun toast(ctx: Context, msg: String) {
        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
    }

    fun title(ctx: Context, text: String, size: Int = 18): TextView = TextView(ctx).apply {
        this.text = text; textSize = size.toFloat(); setTextColor(INK); setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(ctx, 14), 0, dp(ctx, 6))
    }

    fun body(ctx: Context, text: String, size: Int = 13, color: Int = INK): TextView = TextView(ctx).apply {
        this.text = text; textSize = size.toFloat(); setTextColor(color)
    }

    fun card(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = ctx.getDrawable(R.drawable.bg_card)
        setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(ctx, 10)
        }
        elevation = dp(ctx, 2).toFloat()
    }

    fun chip(ctx: Context, text: String, selected: Boolean, onClick: () -> Unit): TextView {
        val tv = TextView(ctx)
        tv.text = text
        tv.textSize = 13f
        tv.setTextColor(if (selected) Color.WHITE else INK)
        tv.background = ctx.getDrawable(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
        tv.setPadding(dp(ctx, 16), dp(ctx, 9), dp(ctx, 16), dp(ctx, 9))
        tv.gravity = Gravity.CENTER
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.marginEnd = dp(ctx, 8)
        tv.layoutParams = lp
        tv.setOnClickListener { onClick() }
        return tv
    }

    fun chipRow(ctx: Context, items: List<String>, selectedIndex: Int, onPick: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        items.forEachIndexed { i, label ->
            row.addView(chip(ctx, label, i == selectedIndex) { onPick(i) })
        }
        return row
    }

    fun button(ctx: Context, text: String, primary: Boolean = false, onClick: () -> Unit): Button {
        val b = Button(ctx)
        b.text = text
        b.textSize = 14f
        b.background = ctx.getDrawable(if (primary) R.drawable.bg_btn_primary else R.drawable.bg_btn_soft)
        b.setTextColor(if (primary) Color.WHITE else TEALD)
        b.isAllCaps = false
        b.setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        b.layoutParams = lp
        b.setOnClickListener { onClick() }
        return b
    }

    /** Label + seekbar + value label row. [format] renders the value text (in Persian digits). */
    fun sliderRow(
        ctx: Context, label: String, initial: Int, max: Int,
        format: (Int) -> String, onChange: (Int) -> Unit,
    ): Pair<View, TextView> {
        val wrap = LinearLayout(ctx)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        val head = LinearLayout(ctx)
        head.orientation = LinearLayout.HORIZONTAL
        val lab = body(ctx, label, 14)
        val valLbl = body(ctx, format(initial), 14, TEALD)
        valLbl.setTypeface(valLbl.typeface, android.graphics.Typeface.BOLD)
        val spacer = Space(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        head.addView(lab); head.addView(spacer); head.addView(valLbl)
        val bar = SeekBar(ctx)
        bar.max = max; bar.progress = initial
        bar.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                valLbl.text = format(progress)
                if (fromUser) onChange(progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        wrap.addView(head); wrap.addView(bar)
        val pairLbl = valLbl
        wrap.tag = bar
        return wrap to pairLbl
    }

    fun seekBarOf(row: View): SeekBar = row.tag as SeekBar

    fun switchRow(ctx: Context, label: String, desc: String, initial: Boolean, onChange: (Boolean) -> Unit): View {
        val wrap = LinearLayout(ctx)
        wrap.orientation = LinearLayout.HORIZONTAL
        wrap.gravity = Gravity.CENTER_VERTICAL
        wrap.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(ctx, 4); bottomMargin = dp(ctx, 4)
        }
        val texts = LinearLayout(ctx)
        texts.orientation = LinearLayout.VERTICAL
        texts.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        texts.addView(body(ctx, label, 15))
        if (desc.isNotBlank()) texts.addView(body(ctx, desc, 12, MUTED))
        val sw = Switch(ctx)
        sw.isChecked = initial
        sw.setOnCheckedChangeListener { _, checked -> onChange(checked) }
        wrap.addView(texts); wrap.addView(sw)
        return wrap
    }

    fun divider(ctx: Context): View {
        val v = View(ctx)
        v.setBackgroundColor(Color.parseColor("#E8E0D2"))
        v.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 1)).apply {
            topMargin = dp(ctx, 8); bottomMargin = dp(ctx, 8)
        }
        return v
    }

    fun rounded(ctx: Context, color: Int, radiusDp: Int = 12): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setColor(color)
        }
    }

    /** Latin digits → Persian digits for display. */
    fun faDigits(s: String): String {
        val sb = StringBuilder(s.length)
        val fa = "۰۱۲۳۴۵۶۷۸۹"
        for (c in s) sb.append(if (c.isDigit()) fa[c.digitToInt()] else c)
        return sb.toString()
    }

    fun faNum(v: Double, decimals: Int = 1): String =
        faDigits(String.format("%.${decimals}f", v)).replace(".", "٫")

    fun faInt(v: Int): String = faDigits(v.toString())
    fun faLong(v: Long): String = faDigits(v.toString())

    /** Enable/disable Sila's system TTS service component (as in Settings > قابلیت‌های اضافی). */
    fun setSystemTtsComponentEnabled(ctx: Context, on: Boolean) {
        try {
            ctx.packageManager.setComponentEnabledSetting(
                ComponentName(ctx.packageName, "app.sila.tts.service.SilaTtsService"),
                if (on) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.DONT_KILL_APP,
            )
        } catch (e: Exception) {
            app.sila.tts.debug.SilaLog.w("SilaUi", "setSystemTtsComponentEnabled($on) failed", e)
        }
    }

    /**
     * Open the system Text-to-Speech settings directly (engine picker),
     * trying in order: ACTION_TTS_SETTINGS -> AOSP component -> Accessibility.
     * Used by the "set Sila as system voice" buttons.
     */
    fun openSystemTtsSettings(activity: Activity) {
        val candidates: List<Pair<String, Intent>> = listOf(
            "tts_settings_intent" to Intent("android.settings.TTS_SETTINGS"),
            "aosp_tts_component" to Intent().setComponent(
                ComponentName("com.android.settings", "com.android.settings.tts.TextToSpeechSettings")
            ),
            "accessibility_settings" to Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
        )
        for ((name, intent) in candidates) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                activity.startActivity(intent)
                app.sila.tts.debug.SilaLog.i("SilaUi", "opened system TTS settings via $name")
                return
            } catch (e: Exception) {
                app.sila.tts.debug.SilaLog.w("SilaUi", "TTS settings route $name failed: ${e.message}")
            }
        }
        toast(activity, "تنظیمات گفتار سیستم یافت نشد — تنظیمات اندروید > دسترسی‌پذیری > خروجی صدا > سیلا را انتخاب کنید")
    }

    fun scrollRoot(ctx: Context): ScrollView {
        val sv = ScrollView(ctx)
        sv.setBackgroundColor(CREAM)
        sv.isFillViewport = true
        return sv
    }

    fun pageColumn(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(ctx, 16), dp(ctx, 16), dp(ctx, 16), dp(ctx, 24))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }
}
