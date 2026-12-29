package com.symbiux.memory

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Colours, corners and sizes chosen in Customize. Nothing private is kept here. */
object Look {
    lateinit var ctx: Context
    private val p get() = ctx.getSharedPreferences("look", 0)
    var theme: String get() = p.getString("theme", "Light")!!; set(v) = p.edit().putString("theme", v).apply()
    var accentName: String get() = p.getString("accent", "Blue")!!; set(v) = p.edit().putString("accent", v).apply()
    var columns: Int get() = p.getInt("columns", 3); set(v) = p.edit().putInt("columns", v).apply()
    var corners: String get() = p.getString("corners", "Round")!!; set(v) = p.edit().putString("corners", v).apply()
    var places: Boolean get() = p.getBoolean("places", true); set(v) = p.edit().putBoolean("places", v).apply()
    var lengths: Boolean get() = p.getBoolean("lengths", true); set(v) = p.edit().putBoolean("lengths", v).apply()
    /** The step of the first-time guide, or -1 when it is finished. */
    var guide: Int get() = p.getInt("guide", 0); set(v) = p.edit().putInt("guide", v).apply()

    val accents = linkedMapOf("Blue" to 0xFF1F4BFF.toInt(), "Green" to 0xFF0B7A4B.toInt(), "Orange" to 0xFFB84A00.toInt(), "Violet" to 0xFF6A3DE8.toInt())
    val accent get() = accents[accentName] ?: accents["Blue"]!!
    val radius get() = when (corners) { "Square" -> 0f; "Soft" -> 8f; else -> 16f }
    val dark get() = theme == "Dark" || theme == "Auto" && (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}

/** The colours of one screen. The vault, viewer and editors are always dark. */
class Ink(val dark: Boolean) {
    val back = if (dark) 0xFF0B1016.toInt() else 0xFFF3F5F8.toInt()
    val card = if (dark) 0xFF1A2430.toInt() else 0xFFFFFFFF.toInt()
    val text = if (dark) 0xFFFFFFFF.toInt() else 0xFF101820.toInt()
    val soft = if (dark) 0xFFAEBAC7.toInt() else 0xFF566270.toInt()
    val line = if (dark) 0xFF33404F.toInt() else 0xFFE3E8EF.toInt()
    val link = if (dark) 0xFFB9C6FF.toInt() else Look.accent
    val bar = if (dark) 0xFF26313E.toInt() else 0xFF101820.toInt()
}
const val RED = 0xFFB3203A.toInt()

object Font {
    private val made = HashMap<String, Typeface>()
    fun get(name: String): Typeface = made.getOrPut(name) { try { Typeface.createFromAsset(Look.ctx.assets, "fonts/$name.ttf") } catch (e: Exception) { Typeface.DEFAULT } }
    val medium get() = get("manrope600"); val bold get() = get("manrope700"); val heavy get() = get("manrope800")
    /** The four styles for text on photos and videos. */
    val styles = linkedMapOf("Clean" to "manrope800", "Classic" to "lora", "Hand" to "caveat", "Poster" to "anton")
}

val density get() = Look.ctx.resources.displayMetrics.density
fun Number.dp() = (toFloat() * density + 0.5f).toInt()
val glide = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
/** Follows the phone's "Remove animations" setting. */
fun calm() = android.provider.Settings.Global.getFloat(Look.ctx.contentResolver, "animator_duration_scale", 1f) == 0f

fun animate(ms: Long, end: () -> Unit = {}, step: (Float) -> Unit): ValueAnimator? {
    if (calm()) { step(1f); end(); return null }
    return ValueAnimator.ofFloat(0f, 1f).apply {
        duration = ms; interpolator = glide
        addUpdateListener { step(it.animatedValue as Float) }
        addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) = end() })
        start()
    }
}

fun shape(color: Int, radius: Float, stroke: Int = 0, width: Float = 0f) = GradientDrawable().apply { setColor(color); cornerRadius = radius * density; if (width > 0) setStroke((width * density).toInt(), stroke) }
fun press(color: Int, radius: Float, stroke: Int = 0, width: Float = 0f) = RippleDrawable(ColorStateList.valueOf(0x33808A96), shape(color, radius, stroke, width), shape(-1, radius))

/** Building blocks shared by every screen, so they all look the same. */
class Kit(val c: Context, val ink: Ink) {
    fun text(s: String, size: Float = 16f, face: Typeface = Font.medium, color: Int = ink.text) = TextView(c).apply {
        text = s; textSize = size; typeface = face; setTextColor(color); includeFontPadding = false; setLineSpacing(0f, 1.15f)
    }
    fun title(s: String) = text(s, 32f, Font.heavy).apply { letterSpacing = -0.03f; heading() }
    fun head(s: String) = text(s, 18f, Font.heavy).apply { heading() }
    private fun View.heading() { accessibilityHeadingSafe(this) }
    fun note(s: String) = text(s, 14f, Font.medium, ink.soft)

    fun col(gap: Int = 0, vararg v: View?) = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; v.filterNotNull().forEachIndexed { i, x -> val l = x.layoutParams as? LinearLayout.LayoutParams; addView(x, LinearLayout.LayoutParams(if (l != null && l.width > 0) l.width else FILL, if (l != null && l.height > 0) l.height else WRAP).apply { if (i > 0) topMargin = gap.dp() }) } }
    fun row(gap: Int = 0, vararg v: View?) = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; v.filterNotNull().forEachIndexed { i, x -> addView(x, (x.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(x.layoutParams?.width ?: WRAP, x.layoutParams?.height ?: WRAP)).apply { if (i > 0) leftMargin = gap.dp() }) } }
    fun <V : View> wide(v: V): V = v.apply { layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f) }
    fun <V : View> sized(v: V, w: Int, h: Int): V = v.apply { layoutParams = LinearLayout.LayoutParams(if (w > 0) w.dp() else w, if (h > 0) h.dp() else h) }
    fun gap() = wide(View(c))
    fun card(gap: Int = 0, vararg v: View?) = col(gap, *v).apply { background = shape(ink.card, 26f); setPadding(16.dp(), 14.dp(), 16.dp(), 14.dp()) }
    fun scroll(v: View) = ScrollView(c).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; addView(v, FILL, WRAP) }
    fun side(v: View) = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false; addView(v, WRAP, WRAP) }

    fun icon(id: Int, color: Int = ink.text, size: Int = 22) = ImageView(c).apply { setImageResource(id); imageTintList = ColorStateList.valueOf(color); layoutParams = LinearLayout.LayoutParams(size.dp(), size.dp()) }
    fun round(id: Int, label: String, back: Int = ink.card, color: Int = ink.text, f: () -> Unit) = ImageView(c).apply {
        setImageResource(id); imageTintList = ColorStateList.valueOf(color); background = press(back, 24f); scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(13.dp(), 13.dp(), 13.dp(), 13.dp()); contentDescription = label; layoutParams = LinearLayout.LayoutParams(48.dp(), 48.dp()); setOnClickListener { f() }
    }
    fun button(s: String, back: Int = Look.accent, color: Int = Color.WHITE, height: Int = 56, stroke: Int = 0, f: () -> Unit) = text(s, if (height < 50) 14f else 16f, Font.heavy, color).apply {
        gravity = Gravity.CENTER; minHeight = height.dp(); setPadding(18.dp(), 6.dp(), 18.dp(), 6.dp()); background = press(back, height / 2f, stroke, if (stroke != 0) 2f else 0f); setOnClickListener { f() }; role(this, "android.widget.Button")
    }
    fun link(s: String, f: () -> Unit) = text(s, 14f, Font.heavy, ink.link).apply { minHeight = 48.dp(); gravity = Gravity.CENTER; setPadding(12.dp(), 0, 4.dp(), 0); setOnClickListener { f() }; role(this, "android.widget.Button") }
    fun top(title: String, vararg end: View?, back: () -> Unit) = row(12, round(R.drawable.ic_back, "Back", f = back), wide(text(title, 28f, Font.heavy).apply { letterSpacing = -0.03f; heading() }), *end)

    fun line(icon: Int, title: String, sub: String?, end: View? = null, f: (() -> Unit)?) = row(16, icon(icon), wide(col(2, text(title, 16f, Font.bold), sub?.takeIf { it.isNotEmpty() }?.let { text(it, 13f, Font.medium, ink.soft) })), end ?: if (f != null) icon(R.drawable.ic_next, ink.soft, 18) else null).apply {
        minimumHeight = 56.dp(); if (f != null) { background = press(0, 14f); setOnClickListener { f() }; role(this, "android.widget.Button") }
    }
    fun pair(a: String, b: String) = row(12, wide(text(a, 15f, Font.bold)), text(b, 15f, Font.medium, ink.soft)).apply { minimumHeight = 44.dp() }

    fun toggle(on: Boolean, label: String, f: (Boolean) -> Unit) = Toggle(c, on, label, f).apply { layoutParams = LinearLayout.LayoutParams(56.dp(), 48.dp()) }
    fun switchLine(title: String, sub: String?, on: Boolean, f: (Boolean) -> Unit): View { val t = toggle(on, title, f); return row(12, wide(col(2, text(title, 15f, Font.bold), sub?.let { text(it, 13f, Font.medium, ink.soft) })), t).apply { minimumHeight = 52.dp(); setOnClickListener { t.performClick() } } }

    /** A row of choices with one selected. */
    fun choose(options: List<String>, now: String, back: Int = ink.card, on: Int = Look.accent, onText: Int = Color.WHITE, scrolls: Boolean = false, f: (String) -> Unit): View {
        val r = LinearLayout(c).apply { background = shape(back, 26f); setPadding(4.dp(), 4.dp(), 4.dp(), 4.dp()) }
        options.forEach { o ->
            r.addView(text(o, 14f, Font.bold, if (o == now) onText else ink.text).apply {
                gravity = Gravity.CENTER; minHeight = 44.dp(); setPadding(if (scrolls) 18.dp() else 4.dp(), 0, if (scrolls) 18.dp() else 4.dp(), 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                background = press(if (o == now) on else 0, 22f); isSelected = o == now; setOnClickListener { f(o) }; role(this, "android.widget.RadioButton")
            }, if (scrolls) LinearLayout.LayoutParams(WRAP, WRAP) else LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        return if (scrolls) side(r) else r
    }
    fun chip(s: String, on: Boolean, f: () -> Unit) = text(s, 14f, Font.bold, if (on) ink.back else ink.text).apply { gravity = Gravity.CENTER; minHeight = 48.dp(); setPadding(18.dp(), 0, 18.dp(), 0); background = press(if (on) ink.text else ink.line, 24f); isSelected = on; setOnClickListener { f() } }

    fun slider(label: String, value: Int, min: Int, max: Int, change: (Int, Boolean) -> Unit): View {
        val n = text("$value", 14f, Font.bold, ink.soft).apply { gravity = Gravity.END; minWidth = 40.dp() }
        val s = SeekBar(c).apply {
            this.max = max - min; progress = value - min; contentDescription = label
            progressTintList = ColorStateList.valueOf(0xFF8FA6FF.toInt()); thumbTintList = ColorStateList.valueOf(0xFF8FA6FF.toInt()); progressBackgroundTintList = ColorStateList.valueOf(ink.soft)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) { n.text = "${p + min}"; if (user) change(p + min, false) }
                override fun onStartTrackingTouch(b: SeekBar) = Unit
                override fun onStopTrackingTouch(b: SeekBar) = change(b.progress + min, true)
            })
        }
        return row(4, text(label, 14f, Font.bold).apply { minWidth = 74.dp() }, wide(s), n).apply { minimumHeight = 48.dp() }
    }

    fun field(value: String, hint: String, type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) = EditText(c).apply {
        setText(value); this.hint = hint; inputType = type; textSize = 16f; typeface = Font.bold; setTextColor(ink.text); setHintTextColor(ink.soft); isSingleLine = true
        background = shape(ink.card, 24f, ink.line, 2f); setPadding(18.dp(), 0, 18.dp(), 0); minHeight = 50.dp(); importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    fun photo(radius: Float = Look.radius) = RoundImage(c, radius)
    fun cover(i: Item?, lib: Library, radius: Float = Look.radius) = photo(radius).apply { background = shape(ink.line, radius); if (i != null) lib.thumbs.get(i) { b -> if (b != null) setImageBitmap(b) } }
    fun progress() = Bar(c, ink.line, 0xFF8FA6FF.toInt())
}

fun role(v: View, name: String) { v.accessibilityDelegate = object : View.AccessibilityDelegate() { override fun onInitializeAccessibilityNodeInfo(h: View, i: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(h, i); i.className = name; if (name.endsWith("RadioButton")) { i.isCheckable = true; i.isChecked = h.isSelected } } } }
fun accessibilityHeadingSafe(v: View) { v.isAccessibilityHeading = true }

class RoundImage(c: Context, radius: Float) : ImageView(c) {
    init {
        scaleType = ScaleType.CENTER_CROP; clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, radius * density) }
    }
}

/** Keeps its children square, for album covers. */
class Square(c: Context, private val ratio: Float = 1f) : FrameLayout(c) {
    override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec((MeasureSpec.getSize(w) * ratio).toInt(), MeasureSpec.EXACTLY))
}

class Bar(c: Context, private val back: Int, private val front: Int) : View(c) {
    var value = 0; set(v) { field = v.coerceIn(0, 100); contentDescription = "$field percent"; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 10.dp())
    override fun onDraw(k: Canvas) { val r = height / 2f; p.color = back; k.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p); p.color = front; if (value > 0) k.drawRoundRect(0f, 0f, (width * value / 100f).coerceAtLeast(height.toFloat()), height.toFloat(), r, r, p) }
}

class Toggle(c: Context, on: Boolean, label: String, private val f: (Boolean) -> Unit) : View(c) {
    var on = on; set(v) { field = v; invalidate() }
    private var at = if (on) 1f else 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    init {
        contentDescription = label; setOnClickListener { this.on = !this.on; val from = at; val to = if (this.on) 1f else 0f; animate(160) { t -> at = from + (to - from) * t; invalidate() }; f(this.on) }
        accessibilityDelegate = object : AccessibilityDelegate() { override fun onInitializeAccessibilityNodeInfo(h: View, i: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(h, i); i.className = "android.widget.Switch"; i.isCheckable = true; i.isChecked = this@Toggle.on } }
    }
    fun set(v: Boolean) { on = v; at = if (v) 1f else 0f; invalidate() }
    override fun onDraw(k: Canvas) {
        val h = 32.dp().toFloat(); val t = (height - h) / 2
        p.color = if (at > .5f) Look.accent else 0xFF8A96A3.toInt(); k.drawRoundRect(0f, t, width.toFloat(), t + h, h / 2, h / 2, p)
        p.color = -1; k.drawCircle(h / 2 + (width - h) * at, height / 2f, h / 2 - 4.dp(), p)
    }
}

fun megabytes(b: Long) = when { b >= 1L shl 30 -> "%.1f GB".format(b / 1073741824.0); b >= 1 shl 20 -> "${b shr 20} MB"; else -> "${(b shr 10).coerceAtLeast(1)} KB" }
fun clockText(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
fun count(n: Int, one: String, many: String = one + "s") = "%,d ".format(n) + if (n == 1) one else many
