package dev.jigar.buddeck

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/** Small building blocks so every screen looks the same. */
class Kit(val c: Context) {
    val bg = c.getColor(R.color.bg); val card = c.getColor(R.color.card); val raised = c.getColor(R.color.raised)
    val text = c.getColor(R.color.text); val muted = c.getColor(R.color.muted); val accent = c.getColor(R.color.accent)
    val onAccent = c.getColor(R.color.on_accent); val warn = c.getColor(R.color.warn)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun dp(v: Number) = (v.toFloat() * c.resources.displayMetrics.density).toInt()
    fun round(color: Int, r: Int = 20) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }
    private fun tap(color: Int, r: Int) = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), round(color, r), round(-1, r))

    fun label(s: String, size: Float = 16f, color: Int = text, bold: Boolean = false) = TextView(c).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = medium
        setLineSpacing(dp(2).toFloat(), 1f)
    }
    fun column(vararg kids: View) = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; kids.forEach { addView(it, wide()) } }
    fun wide(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    fun card(title: String?, hint: String? = null, build: LinearLayout.() -> Unit = {}) = column().apply {
        background = round(card); setPadding(dp(18), dp(16), dp(18), dp(16))
        if (title != null) addView(label(title, 18f, bold = true).apply { isAccessibilityHeading = true }, wide())
        if (hint != null) addView(label(hint, 14f, muted), wide(4))
        build()
    }
    fun LinearLayout.put(v: View, top: Int = 12) { addView(v, wide(top)) }

    fun button(s: String, filled: Boolean = false, go: (View) -> Unit) = label(s, 15f, if (filled) onAccent else text, bold = true).apply {
        background = tap(if (filled) accent else raised, 14); gravity = Gravity.CENTER; minHeight = dp(48)
        setPadding(dp(8), dp(10), dp(8), dp(10)); setOnClickListener(go); accessibilityDelegate = asButton
    }
    private val asButton = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(v: View, i: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(v, i); i.className = "android.widget.Button"; i.isSelected = v.isSelected
        }
    }
    fun choose(b: TextView, on: Boolean) { b.isSelected = on; b.background = tap(if (on) accent else raised, 14); b.setTextColor(if (on) onAccent else text) }

    fun row(vararg kids: View) = LinearLayout(c).apply {
        kids.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = dp(8) }) }
    }
    /** Equal-width buttons, a few per line. */
    fun grid(kids: List<View>, most: Int = 3) = column().apply {
        val res = c.resources
        // Fewer per line on narrow screens or with large text, so words are never split.
        val per = if (res.configuration.screenWidthDp / res.configuration.fontScale < 330) 2 else most
        kids.chunked(per).forEachIndexed { i, r ->
            addView(row(*(r + List(per - r.size) { View(c) }).toTypedArray()), wide(if (i == 0) 0 else 8))
        }
    }

    /** The returned function moves the switch without firing the listener. */
    fun switch(title: String, hint: String?, on: Boolean, change: (Boolean) -> Unit): Pair<View, (Boolean) -> Unit> {
        var quiet = false
        val s = Switch(c).apply {
            isChecked = on; contentDescription = title
            thumbTintList = states(accent, muted); trackTintList = states((accent and 0xFFFFFF) or 0x66000000, raised)
            setOnCheckedChangeListener { _, v -> if (!quiet) change(v) }
        }
        val words = column(label(title, 16f)).apply { if (hint != null) addView(label(hint, 14f, muted), wide(2)) }
        val r = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(48)
            addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(12) }); addView(s)
            setOnClickListener { s.toggle() }
        }
        return r to { v: Boolean -> quiet = true; s.isChecked = v; quiet = false }
    }
    private fun states(on: Int, off: Int) = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(on, off))

    fun slider(name: String, min: Int, max: Int, value: Int, show: (Int) -> String, change: (Int) -> Unit): Pair<View, (Int) -> Unit> {
        val out = label(show(value), 14f, text).apply { gravity = Gravity.END; maxLines = 1 }
        val bar = SeekBar(c).apply {
            this.max = max - min; progress = value - min; contentDescription = name
            progressTintList = ColorStateList.valueOf(accent); thumbTintList = ColorStateList.valueOf(accent); progressBackgroundTintList = ColorStateList.valueOf(muted)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { out.text = show(p + min); if (user) change(p + min) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        val r = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(44)
            addView(label(name, 14f, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(bar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(out, LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return r to { v: Int -> bar.progress = v - min; out.text = show(v) }
    }
}

/** Left bud, case and right bud (or one battery for headphones), as tiles that fill with their charge. */
class BatteryView(c: Context, private val k: Kit) : View(c) {
    var state = BudsState()
        set(v) {
            field = v; invalidate()
            contentDescription = parts().joinToString { (n, b) -> "$n ${b?.let { "${it.percent} percent" + if (it.charging) ", charging" else "" } ?: "unknown"}" }
        }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private fun parts() = if (state.model == Model.JBL || state.model == Model.OTHER || state.nothing?.single == true) listOf("Battery" to state.left) else listOf("Left" to state.left, "Case" to state.case, "Right" to state.right)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), k.dp(148))

    override fun onDraw(cv: Canvas) {
        val gap = k.dp(10).toFloat(); val n = parts().size; val w = (width - (n - 1) * gap) / n; val h = height.toFloat(); val r = k.dp(26).toFloat()
        parts().forEachIndexed { i, (name, b) ->
            val x = i * (w + gap)
            clip.reset(); clip.addRoundRect(x, 0f, x + w, h, r, r, Path.Direction.CW)
            cv.save(); cv.clipPath(clip)
            cv.drawColor(k.raised)
            val low = b != null && b.percent <= 20 && !b.charging
            val top = h * (1 - (b?.percent ?: 0) / 100f)
            p.color = if (low) k.warn else k.accent
            if (b != null) cv.drawRect(x, top, x + w, h, p)
            cv.restore()
            // Text sits near the bottom, so it is over the fill unless the charge is low.
            p.textAlign = Paint.Align.LEFT; p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fun words(color: Int) {
                p.color = color; p.textSize = k.dp(28).toFloat()
                cv.drawText(b?.let { "${it.percent}%" } ?: "--", x + k.dp(14), h - k.dp(36), p)
                p.textSize = k.dp(14).toFloat()
                val line = if (b?.charging == true) "$name, charging" else name
                p.textSize *= minOf(1f, (w - k.dp(22)) / p.measureText(line))
                cv.drawText(line, x + k.dp(14), h - k.dp(15), p)
            }
            cv.save(); cv.clipRect(x, 0f, x + w, if (b == null) h else top); words(k.text); cv.restore()
            if (b != null) { cv.save(); cv.clipRect(x, top, x + w, h); words(k.onAccent); cv.restore() }
        }
    }
}

/** The equalizer's shape. */
class CurveView(c: Context, private val k: Kit) : View(c) {
    var gains = FloatArray(10); set(v) { field = v; invalidate() }
    var active = true; set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), k.dp(110))
    override fun onDraw(cv: Canvas) {
        fun y(g: Float) = height / 2f - g / 19f * (height / 2f)
        p.style = Paint.Style.STROKE; p.strokeWidth = k.dp(1).toFloat(); p.color = k.raised
        for (g in listOf(-12f, 0f, 12f)) cv.drawLine(0f, y(g), width.toFloat(), y(g), p)
        val step = width / (gains.size - 1f)
        val path = Path().apply {
            moveTo(0f, y(gains[0]))
            for (i in 1 until gains.size) cubicTo((i - .5f) * step, y(gains[i - 1]), (i - .5f) * step, y(gains[i]), i * step, y(gains[i]))
        }
        p.color = if (active) k.accent else k.muted; p.strokeWidth = k.dp(3).toFloat()
        cv.drawPath(path, p)
    }
}
