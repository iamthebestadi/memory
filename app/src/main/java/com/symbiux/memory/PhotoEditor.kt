package com.symbiux.memory

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** One text on a photo or video. Position and size are parts of the picture's width and height, from 0 to 1. */
data class Words(val text: String, val x: Float = .5f, val y: Float = .3f, val size: Float = .09f, val style: String = "Hand", val colour: Int = -1, val box: Boolean = false)

object WordArt {
    val colours = linkedMapOf("White" to -1, "Black" to 0xFF101820.toInt(), "Yellow" to 0xFFFFC53D.toInt(), "Blue" to 0xFF1F4BFF.toInt(), "Green" to 0xFF0B7A4B.toInt())
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun bounds(w: Words, area: RectF): RectF { setup(w, area); val lines = w.text.split("\n"); val wide = lines.maxOf { p.measureText(it) }; val h = p.textSize * 1.2f * lines.size; val cx = area.left + w.x * area.width(); val cy = area.top + w.y * area.height(); val pad = p.textSize * .3f; return RectF(cx - wide / 2 - pad, cy - h / 2 - pad * .4f, cx + wide / 2 + pad, cy + h / 2 + pad * .4f) }
    private fun setup(w: Words, area: RectF) { p.typeface = Font.get(Font.styles[w.style] ?: "manrope800"); p.textSize = w.size * area.width(); p.textAlign = Paint.Align.CENTER }
    fun draw(k: Canvas, w: Words, area: RectF) {
        val b = bounds(w, area); setup(w, area)
        if (w.box) { p.color = if (w.colour == -1 || w.colour == 0xFFFFC53D.toInt()) 0xFF101820.toInt() else -1; k.drawRoundRect(b, p.textSize * .25f, p.textSize * .25f, p); p.clearShadowLayer() } else p.setShadowLayer(p.textSize * .08f, 0f, p.textSize * .03f, if (w.colour == 0xFF101820.toInt()) 0x66FFFFFF else 0x99000000.toInt())
        p.color = w.colour; w.text.split("\n").forEachIndexed { n, s -> k.drawText(s, b.centerX(), b.top + p.textSize * .12f + p.textSize * (.95f + 1.2f * n), p) }; p.clearShadowLayer()
    }
}

/** Everything done to a photo. The original is never changed: this list is applied to a copy when saving. */
data class Edits(val auto: String = "", val strength: Int = 70, val autoLook: Smart.Look = Smart.Look(), val said: String = "", val look: Smart.Look = Smart.Look(), val filter: String = "None", val turn: Int = 0, val flip: Boolean = false, val crop: List<Float> = listOf(0f, 0f, 1f, 1f), val words: List<Words> = emptyList(), val erased: Int = 0) {
    fun total(): Smart.Look { val a = autoLook.scaled(strength); val f = Filters.all[filter] ?: Smart.Look(); return Smart.Look((a.light + look.light + f.light).coerceIn(-100, 100), (a.contrast + look.contrast + f.contrast).coerceIn(-100, 100), (a.colour + look.colour + f.colour).coerceIn(-100, 100), (a.warmth + look.warmth + f.warmth).coerceIn(-100, 100), (a.sharp + look.sharp + f.sharp).coerceIn(0, 100)) }
}
object Filters { val all = linkedMapOf("None" to Smart.Look(), "Bright" to Smart.Look(24, 6, 10, 0, 0), "Warm" to Smart.Look(6, 4, 8, 38, 0), "Cool" to Smart.Look(4, 6, 2, -34, 0), "Vivid" to Smart.Look(4, 22, 40, 4, 10), "Soft" to Smart.Look(14, -22, -12, 8, 0), "Black and white" to Smart.Look(4, 20, -100, 0, 10)) }

/** The picture in the editors: shows the result, and the original while a finger is held on it. */
@SuppressLint("ViewConstructor")
class EditStage(c: Context) : View(c) {
    var picture: Bitmap? = null; set(v) { field = v; invalidate() }
    var original: Bitmap? = null; var words = emptyList<Words>(); set(v) { field = v; invalidate() }
    var chosen = -1; set(v) { field = v; invalidate() }
    var crop: RectF? = null; var ratio = 0f // crop frame in parts of the picture
    var onWords: (List<Words>, Boolean) -> Unit = { _, _ -> }; var onChoose: (Int) -> Unit = {}; var onCrop: (Boolean) -> Unit = {}
    /** Eraser: called with positions from 0 to 1. */
    var paint: ((Float, Float, Boolean) -> Unit)? = null; var tapObject: ((Float, Float) -> Unit)? = null; var mask: Bitmap? = null; var zoom = 1f; set(v) { field = v; px = 0f; py = 0f; invalidate() }
    private var px = 0f; private var py = 0f; private var showOld = false
    private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG); private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = -1 }
    val area = RectF()
    /** Used by the video editor, where the picture itself is a playing video. */
    var onHold: ((Boolean) -> Unit)? = null

    private fun fit(b: Bitmap) { val f = min(width.toFloat() / b.width, height.toFloat() / b.height) * zoom; val w = b.width * f; val h = b.height * f; val mx = max(0f, (w - width) / 2); val my = max(0f, (h - height) / 2); px = px.coerceIn(-mx, mx); py = py.coerceIn(-my, my); area.set((width - w) / 2 + px, (height - h) / 2 + py, (width + w) / 2 + px, (height + h) / 2 + py) }
    override fun onDraw(k: Canvas) {
        val b = (if (showOld) original else null) ?: picture ?: return
        fit(b); k.drawBitmap(b, null, area, p); if (showOld) return
        mask?.let { p.alpha = 150; k.drawBitmap(it, null, area, p); p.alpha = 255 }
        words.forEachIndexed { n, w -> WordArt.draw(k, w, area); if (n == chosen) { line.strokeWidth = 2 * density; line.pathEffect = android.graphics.DashPathEffect(floatArrayOf(6 * density, 5 * density), 0f); k.drawRoundRect(WordArt.bounds(w, area), 8 * density, 8 * density, line); line.pathEffect = null } }
        crop?.let { c -> val r = RectF(area.left + c.left * area.width(), area.top + c.top * area.height(), area.left + c.right * area.width(), area.top + c.bottom * area.height())
            k.save(); k.clipOutRect(r); k.drawColor(0xA60B1016.toInt()); k.restore(); line.strokeWidth = 3 * density; k.drawRect(r, line); line.strokeWidth = density; line.alpha = 130
            for (n in 1..2) { k.drawLine(r.left + r.width() * n / 3, r.top, r.left + r.width() * n / 3, r.bottom, line); k.drawLine(r.left, r.top + r.height() * n / 3, r.right, r.top + r.height() * n / 3, line) }
            line.alpha = 255; line.strokeWidth = 6 * density; val s = 18 * density; for ((x, dx) in listOf(r.left to s, r.right to -s)) for ((y, dy) in listOf(r.top to s, r.bottom to -s)) { k.drawLine(x, y, x + dx, y, line); k.drawLine(x, y, x, y + dy, line) } }
    }

    private var x0 = 0f; private var y0 = 0f; private var lx = 0f; private var ly = 0f; private var moved = false; private var grip = 0; private var painting = false
    private val hold = Runnable { if (!moved && (original != null || onHold != null)) { showOld = true; onHold?.invoke(true); performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); invalidate() } }
    private val pinch = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() { override fun onScale(d: ScaleGestureDetector): Boolean { val w = words.getOrNull(chosen) ?: return true; moved = true; removeCallbacks(hold); onWords(words.toMutableList().also { it[chosen] = w.copy(size = (w.size * d.scaleFactor).coerceIn(.03f, .4f)) }, false); return true } })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e); val fx = (e.x - area.left) / area.width().coerceAtLeast(1f); val fy = (e.y - area.top) / area.height().coerceAtLeast(1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; lx = e.x; ly = e.y; moved = false; painting = false; parent.requestDisallowInterceptTouchEvent(true); postDelayed(hold, 380); grip = 0
                crop?.let { c -> val t = 32 * density; val l = area.left + c.left * area.width(); val r = area.left + c.right * area.width(); val u = area.top + c.top * area.height(); val b = area.top + c.bottom * area.height()
                    if (abs(e.x - l) < t && e.y in u - t..b + t) grip = grip or 1; if (abs(e.x - r) < t && grip and 1 == 0 && e.y in u - t..b + t) grip = grip or 2; if (abs(e.y - u) < t && e.x in l - t..r + t) grip = grip or 4; if (abs(e.y - b) < t && grip and 4 == 0 && e.x in l - t..r + t) grip = grip or 8 }
                if (words.isNotEmpty()) { val n = words.indices.lastOrNull { WordArt.bounds(words[it], area).contains(e.x, e.y) } ?: -1; if (n != chosen && n >= 0) { chosen = n; onChoose(n) } } }
            MotionEvent.ACTION_POINTER_DOWN -> { moved = true; removeCallbacks(hold); if (painting) { paint?.invoke(-1f, -1f, true); painting = false } }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - lx; val dy = e.y - ly
                if (!moved && hypot(e.x - x0, e.y - y0) > 7 * density && !showOld) { moved = true; removeCallbacks(hold) }
                if (moved && !showOld) when {
                    e.pointerCount > 1 -> if (zoom > 1f) { px += dx; py += dy; invalidate() }
                    paint != null && tapObject == null -> { if (!painting) { painting = true; paint!!((x0 - area.left) / area.width(), (y0 - area.top) / area.height(), false) }; paint!!(fx, fy, false) }
                    crop != null -> { drag(dx / area.width(), dy / area.height()); onCrop(false); invalidate() }
                    chosen in words.indices -> { val w = words[chosen]; onWords(words.toMutableList().also { it[chosen] = w.copy(x = (w.x + dx / area.width()).coerceIn(.02f, .98f), y = (w.y + dy / area.height()).coerceIn(.02f, .98f)) }, false) }
                    zoom > 1f -> { px += dx; py += dy; invalidate() }
                }
                if (moved) { lx = e.x; ly = e.y }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { removeCallbacks(hold); if (showOld) { showOld = false; onHold?.invoke(false); invalidate() } else if (moved) { if (painting) paint?.invoke(-1f, -1f, true) else if (crop != null) onCrop(true) else if (chosen in words.indices) onWords(words, true) } else if (tapObject != null && fx in 0f..1f && fy in 0f..1f) tapObject!!(fx, fy) else if (paint != null) { paint!!(fx, fy, false); paint!!(-1f, -1f, true) }; painting = false }
        }
        return true
    }
    private fun drag(dx: Float, dy: Float) { val c = crop!!; val least = .08f
        if (grip == 0) { val x = dx.coerceIn(-c.left, 1 - c.right); val y = dy.coerceIn(-c.top, 1 - c.bottom); c.offset(x, y); return }
        if (grip and 1 != 0) c.left = (c.left + dx).coerceIn(0f, c.right - least); if (grip and 2 != 0) c.right = (c.right + dx).coerceIn(c.left + least, 1f)
        if (grip and 4 != 0) c.top = (c.top + dy).coerceIn(0f, c.bottom - least); if (grip and 8 != 0) c.bottom = (c.bottom + dy).coerceIn(c.top + least, 1f)
        if (ratio > 0) { val q = ratio * area.height() / area.width() // keep the chosen shape
            if (grip and 3 != 0) { var h = c.width() / q; if (grip and 4 != 0) { h = min(h, c.bottom); c.top = c.bottom - h } else { h = min(h, 1 - c.top); c.bottom = c.top + h }; if (grip and 1 != 0) c.left = c.right - h * q else c.right = c.left + h * q }
            else { var w = c.height() * q; w = min(w, 1 - c.left); c.right = c.left + w; if (grip and 4 != 0) c.top = c.bottom - w / q else c.bottom = c.top + w / q } } }
    /** The largest frame of this shape, in the middle. 0 means free. */
    fun frame(r: Float, scale: Float = 1f) { ratio = r; if (r <= 0) { crop = RectF(0f, 0f, 1f, 1f); invalidate(); return }; val b = picture ?: return; val q = r * b.height / b.width; val w = min(1f, q) * scale; val h = w / q; crop = RectF(.5f - w / 2, .5f - h / 2, .5f + w / 2, .5f + h / 2); invalidate() }
}

/** Panel for editing texts, shared by the photo and video editors. */
fun Screen.wordsPanel(list: List<Words>, at: Int, set: (List<Words>, Int, Boolean) -> Unit): View {
    val w = list.getOrNull(at)
    val add = k.round(R.drawable.ic_plus, "Add text", 0xFF1C2530.toInt()) { app.input("Add text", "", "Your text", "Add") { t -> set(list + Words(t, y = (.25f + .15f * list.size).coerceAtMost(.8f)), list.size, true) } }
    if (w == null) return k.row(12, k.wide(k.note(if (list.isEmpty()) "Tap + to add text" else "Tap a text to change it")), add)
    fun change(done: Boolean = true, f: (Words) -> Words) = set(list.toMutableList().also { it[at] = f(w) }, at, done)
    return k.col(6, k.row(8, k.wide(k.button(w.text.replace("\n", " ").take(28), 0xFF1C2530.toInt(), height = 48) { app.input("Change text", w.text, "Your text", "Save") { t -> change { it.copy(text = t) } } }), add, k.round(R.drawable.ic_trash, "Remove text", 0xFF1C2530.toInt()) { set(list.filterIndexed { n, _ -> n != at }, -1, true); app.toast("Text removed. Undo brings it back.") }),
        k.choose(Font.styles.keys.toList(), w.style, 0xFF1C2530.toInt(), -1, 0xFF101820.toInt()) { s -> change { it.copy(style = s) } },
        k.side(k.row(10, *(WordArt.colours.map { (n, c) -> View(app).apply { background = shape(c, 22f, if (c == w.colour) 0xFF8FA6FF.toInt() else 0xFF6B7885.toInt(), if (c == w.colour) 4f else 1f); layoutParams = LinearLayout.LayoutParams(44.dp(), 44.dp()); contentDescription = n; setOnClickListener { change { it.copy(colour = c) } } } } + k.chip("Box", w.box) { change { it.copy(box = !it.box) } }).toTypedArray())),
        k.slider("Size", (w.size * 100).toInt(), 3, 30) { v, done -> set(list.toMutableList().also { it[at] = w.copy(size = v / 100f) }, at, done) })
}

class PhotoEditor(app: MainActivity, private val i: Item, override val secret: Boolean) : Screen(app, true) {
    private var now = Edits(); private val past = ArrayList<Edits>(); private val future = ArrayList<Edits>()
    private var tab = "Auto"; private var cropShape = "Free"; private var word = -1
    private lateinit var stage: EditStage; private lateinit var panel: LinearLayout; private lateinit var tabs: FrameLayout; private lateinit var top: FrameLayout
    private var small: Bitmap? = null // screen-sized copy used while editing
    private val layers = ArrayList<Bitmap?>().apply { add(null) } // small copies after each erase
    private val patches = ArrayList<Patch>() // the full-size pixels each erase produced
    class Patch(val x: Int, val y: Int, val b: Bitmap)
    private var painting = false; private var brush = 26; private var tapping = false; private var zoom = 1; private val marks = ArrayList<FloatArray>(); private var mask: Bitmap? = null
    private var version = 0

    override fun build(): View {
        stage = EditStage(app); panel = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL }; tabs = FrameLayout(app); top = FrameLayout(app)
        val f = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(ink.back) }
        f.addView(top, LinearLayout.LayoutParams(FILL, WRAP)); f.addView(stage, LinearLayout.LayoutParams(FILL, 0, 1f)); f.addView(panel, LinearLayout.LayoutParams(FILL, WRAP)); f.addView(tabs, LinearLayout.LayoutParams(FILL, WRAP))
        newer.edges(f) { l, t, r, b -> top.setPadding(16.dp() + l, 10.dp() + t, 16.dp() + r, 10.dp()); panel.setPadding(16.dp() + l, 12.dp(), 16.dp() + r, 8.dp()); tabs.setPadding(16.dp() + l, 4.dp(), 16.dp() + r, 14.dp() + b) }
        stage.onWords = { l, done -> if (done) set(now.copy(words = l), fromStage = true) else { stage.words = l; live = l } }
        stage.onChoose = { word = it; if (tab == "Text") controls() }; stage.onCrop = { }
        stage.contentDescription = "Photo being edited. Hold to see the original."
        app.work("Opening", { lib.picture(i, 1600).let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) } }, { b -> small = b; render(); auto("Natural"); past.clear() }, { app.pop() })
        controls(); return f
    }
    private var live: List<Words>? = null

    private fun set(e: Edits, fromStage: Boolean = false) { past.add(now); future.clear(); now = e; live = null; render(); if (!fromStage || tab == "Text") controls() }
    private fun undo() { if (past.isEmpty()) return; future.add(now); now = past.removeAt(past.size - 1); word = -1; render(); controls() }
    private fun redo() { if (future.isEmpty()) return; past.add(now); now = future.removeAt(future.size - 1); word = -1; render(); controls() }

    private fun shape(src: Bitmap, e: Edits, cropToo: Boolean): Bitmap {
        val m = Matrix().apply { postRotate(e.turn * 90f); if (e.flip) postScale(-1f, 1f) }
        val b = if (m.isIdentity) src else Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true); val c = e.crop
        if (!cropToo || c == listOf(0f, 0f, 1f, 1f)) return b
        val x = (c[0] * b.width).toInt().coerceIn(0, b.width - 1); val y = (c[1] * b.height).toInt().coerceIn(0, b.height - 1)
        return Bitmap.createBitmap(b, x, y, ((c[2] - c[0]) * b.width).toInt().coerceIn(1, b.width - x), ((c[3] - c[1]) * b.height).toInt().coerceIn(1, b.height - y))
    }
    private fun colour(b: Bitmap, look: Smart.Look): Bitmap {
        if (look.plain) return b
        val out = b.copy(Bitmap.Config.ARGB_8888, true); val w = out.width; val h = out.height; val rows = 256; var y = 0; val px = IntArray(w * (rows + 2))
        // In strips, so a very large photo does not run out of memory
        while (y < h) { val n = min(rows, h - y); val a = max(0, y - 1); val z = min(h, y + n + 1); b.getPixels(px, 0, w, 0, a, w, z - a); val part = if (z - a == rows + 2) px else px.copyOf(w * (z - a)); Smart.apply(part, look); Smart.sharpen(part, w, z - a, look.sharp); out.setPixels(part, (y - a) * w, w, 0, y, w, n); y += n }
        return out
    }

    private fun render() {
        val s = small ?: return; val e = now; val v = ++version; val cropping = tab == "Crop"
        bg { val base = layers.getOrNull(e.erased) ?: s; val b = colour(shape(base, e, !cropping && !painting), e.total()); val o = shape(s, e, !cropping && !painting)
            ui { if (v == version) { stage.original = o; stage.picture = b; stage.words = if (cropping || painting) emptyList() else e.words; stage.chosen = if (tab == "Text") word else -1; stage.crop = if (cropping) (stage.crop ?: RectF(e.crop[0], e.crop[1], e.crop[2], e.crop[3])) else null } } }
    }

    private fun auto(style: String) { val s = small ?: return; bg { val b = Bitmap.createScaledBitmap(s, min(200, s.width), max(1, s.height * min(200, s.width) / s.width), true); val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height); val (l, t) = Smart.improve(px, style); ui { set(now.copy(auto = style, autoLook = l, said = t)) } } }

    private fun controls() {
        top.removeAllViews()
        if (painting) { eraser(); return }
        top.addView(k.row(8, k.round(R.drawable.ic_close, "Close editor") { close() }, k.wide(k.text("Photo", 18f, Font.heavy)), k.round(R.drawable.ic_undo, "Undo", color = if (past.isEmpty()) 0xFF55626F.toInt() else -1) { undo() }, k.round(R.drawable.ic_redo, "Redo", color = if (future.isEmpty()) 0xFF55626F.toInt() else -1) { redo() }, k.button("Save copy", height = 48) { save() }))
        panel.removeAllViews(); val dark = 0xFF1C2530.toInt()
        if (tab != "Crop") panel.addView(k.row(8, k.button("Eraser", dark, height = 48) { startEraser() }, k.wide(k.note("Hold photo to see original").apply { gravity = Gravity.CENTER }), k.link("Reset") { set(Edits()); word = -1; app.toast("Back to the original. Undo brings your edits back.") }))
        val gap = LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = 8.dp() }
        when (tab) {
            "Auto" -> { panel.addView(k.choose(Smart.STYLES, now.auto, dark, scrolls = true) { auto(it) }, gap); panel.addView(k.slider("Strength", now.strength, 0, 100) { v, done -> if (done) set(now.copy(strength = v)) else preview(now.copy(strength = v)) }); panel.addView(k.note(if (now.auto.isEmpty()) "Choose a style" else now.said)) }
            "Adjust" -> { val l = now.look; fun s(n: String, v: Int, lo: Int, f: (Int) -> Smart.Look) = panel.addView(k.slider(n, v, lo, 100) { x, done -> if (done) set(now.copy(look = f(x))) else preview(now.copy(look = f(x))) })
                s("Light", l.light, -100) { l.copy(light = it) }; s("Contrast", l.contrast, -100) { l.copy(contrast = it) }; s("Colour", l.colour, -100) { l.copy(colour = it) }; s("Warmth", l.warmth, -100) { l.copy(warmth = it) }; s("Sharpness", l.sharp, 0) { l.copy(sharp = it) } }
            "Filters" -> panel.addView(k.choose(Filters.all.keys.toList(), now.filter, dark, scrolls = true) { set(now.copy(filter = it)) }, gap)
            "Crop" -> { panel.addView(k.choose(listOf("Free", "1:1", "4:5", "3:4", "9:16", "16:9"), cropShape, dark) { cropShape = it; stage.frame(when (it) { "1:1" -> 1f; "4:5" -> .8f; "3:4" -> .75f; "9:16" -> 9 / 16f; "16:9" -> 16 / 9f; else -> 0f }); controls() })
                panel.addView(k.row(8, k.wide(k.button("Rotate", dark, height = 48) { stage.crop = null; set(now.copy(turn = (now.turn + 1) % 4, crop = listOf(0f, 0f, 1f, 1f))) }), k.wide(k.button("Flip", dark, height = 48) { stage.crop = null; set(now.copy(flip = !now.flip, crop = listOf(0f, 0f, 1f, 1f))) }), k.wide(k.button("Apply", height = 48) { keepCrop(); open("Auto") })), gap) }
            else -> panel.addView(wordsPanel(live ?: now.words, word) { l, at, done -> word = at; if (done) set(now.copy(words = l)) else { live = l; stage.words = l } }, gap)
        }
        tabs.removeAllViews(); tabs.addView(k.choose(listOf("Auto", "Adjust", "Filters", "Crop", "Text"), tab, dark, -1, 0xFF101820.toInt()) { if (tab == "Crop") keepCrop(); open(it) })
    }
    private fun open(t: String) { tab = t; stage.crop = null; cropShape = "Free"; stage.ratio = 0f; if (t != "Text") word = -1; render(); controls() }
    private fun keepCrop() { stage.crop?.let { c -> val l = listOf(c.left, c.top, c.right, c.bottom); if (l != now.crop) { past.add(now); future.clear(); now = now.copy(crop = l) } } }
    private var waiting = false
    private fun preview(e: Edits) { if (waiting) return; waiting = true; val s = small ?: return; bg { val b = colour(shape(layers.getOrNull(e.erased) ?: s, e, true), e.total().copy(sharp = 0)); ui { stage.picture = b; waiting = false } } }

    // ---- Eraser ----

    private fun startEraser() { painting = true; marks.clear(); mask = null; zoom = 1; render(); controls() }
    private fun eraser() {
        val dark = 0xFF1C2530.toInt(); stage.chosen = -1
        top.addView(k.row(8, k.round(R.drawable.ic_close, "Close eraser") { stopEraser() }, k.wide(k.text("Eraser", 18f, Font.heavy)), k.round(R.drawable.ic_undo, "Undo last mark") { if (marks.isNotEmpty()) { marks.removeAt(marks.size - 1); while (marks.isNotEmpty() && marks[marks.size - 1][0] >= 0) marks.removeAt(marks.size - 1) } else picked = null; drawMask() }, k.button("Done", height = 48) { stopEraser() }))
        panel.removeAllViews(); panel.addView(k.note("Mark what you want to remove. Two fingers move the photo."))
        panel.addView(k.choose(listOf("Brush", "Tap object"), if (tapping) "Tap object" else "Brush", dark, -1, 0xFF101820.toInt()) { tapping = it != "Brush"; controls() }, LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = 8.dp() })
        panel.addView(k.slider("Size", brush, 6, 80) { v, _ -> brush = v }); panel.addView(k.choose(listOf("1x", "2x", "4x"), "${zoom}x", dark, -1, 0xFF101820.toInt()) { zoom = it.removeSuffix("x").toInt(); stage.zoom = zoom.toFloat(); controls() })
        tabs.removeAllViews(); tabs.addView(k.button("Erase") { erase() })
        stage.paint = { x, y, end -> marks.add(if (end) floatArrayOf(-1f, -1f, 0f) else floatArrayOf(x, y, brush / 2f * density / stage.area.width())); drawMask() }
        stage.tapObject = if (tapping) ({ x, y -> pick(x, y) }) else null
    }
    private fun stopEraser() { painting = false; stage.paint = null; stage.tapObject = null; stage.mask = null; stage.zoom = 1f; marks.clear(); picked = null; render(); controls() }
    private var picked: BooleanArray? = null
    /** Marks are kept on a small sheet with the same shape as the photo. */
    private fun sheet(): Bitmap { val b = stage.picture!!; val f = min(1f, 900f / max(b.width, b.height)); return Bitmap.createBitmap(max(1, (b.width * f).toInt()), max(1, (b.height * f).toInt()), Bitmap.Config.ARGB_8888) }
    private fun drawMask() {
        stage.picture ?: return; val m = sheet(); val c = Canvas(m); val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFC53D.toInt(); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }; var a: FloatArray? = null
        picked?.let { k -> val px = IntArray(k.size) { if (k[it]) 0xFFFFC53D.toInt() else 0 }; m.setPixels(px, 0, m.width, 0, 0, m.width, m.height) }
        for (q in marks) { if (q[0] < 0) { a = null; continue }; val r = q[2] * m.width; val b = a; if (b == null) c.drawCircle(q[0] * m.width, q[1] * m.height, r, p) else { p.strokeWidth = r * 2; c.drawLine(b[0] * m.width, b[1] * m.height, q[0] * m.width, q[1] * m.height, p) }; a = q }
        mask = m; stage.mask = m; stage.invalidate()
    }
    private fun pick(x: Float, y: Float) { val m = sheet(); val s = Bitmap.createScaledBitmap(stage.picture!!, m.width, m.height, true); val px = IntArray(m.width * m.height); s.getPixels(px, 0, m.width, 0, 0, m.width, m.height); val k = picked ?: BooleanArray(px.size); Eraser.pick(px, m.width, m.height, (x * m.width).toInt(), (y * m.height).toInt(), k); picked = k; drawMask() }

    private fun erase() {
        val m = mask ?: return app.toast("Mark something first"); val e = now
        app.work("Erasing", { t ->
            // Find the marked area on the full-size, unturned photo
            val back = Matrix().apply { if (e.flip) postScale(-1f, 1f); postRotate(-e.turn * 90f) }; val um = if (back.isIdentity) m else Bitmap.createBitmap(m, 0, 0, m.width, m.height, back, false)
            val full = lib.picture(i, 12000).let { it.copy(Bitmap.Config.ARGB_8888, true) }; val c = Canvas(full); for (q in patches.take(e.erased)) c.drawBitmap(q.b, q.x.toFloat(), q.y.toFloat(), null)
            val mp = IntArray(um.width * um.height); um.getPixels(mp, 0, um.width, 0, 0, um.width, um.height); var l = um.width; var r = -1; var u = um.height; var b = -1
            for (n in mp.indices) if (mp[n] ushr 24 > 60) { l = min(l, n % um.width); r = max(r, n % um.width); u = min(u, n / um.width); b = max(b, n / um.width) }
            if (r < 0) throw java.io.IOException("Mark something first")
            val sx = full.width.toFloat() / um.width; val sy = full.height.toFloat() / um.height; val pad = max(r - l, b - u) * 3 / 2 + 24
            // Work on the area around the mark. The rest of the photo is not touched and keeps its quality
            val x = max(0, ((l - pad) * sx).toInt()); val y = max(0, ((u - pad) * sy).toInt()); val w = min(full.width, ((r + pad) * sx).toInt()) - x; val h = min(full.height, ((b + pad) * sy).toInt()) - y
            val f = min(1f, 900f / max(w, h)); val tw = max(8, (w * f).toInt()); val th = max(8, (h * f).toInt()); val cut = Bitmap.createBitmap(full, x, y, w, h); val work = if (f < 1f) Bitmap.createScaledBitmap(cut, tw, th, true) else cut
            val ww = work.width; val wh = work.height; val px = IntArray(ww * wh); work.getPixels(px, 0, ww, 0, 0, ww, wh)
            val hole = BooleanArray(ww * wh) { n -> val mx = ((x + (n % ww + .5f) * w / ww) / sx).toInt().coerceIn(0, um.width - 1); val my = ((y + (n / ww + .5f) * h / wh) / sy).toInt().coerceIn(0, um.height - 1); mp[my * um.width + mx] ushr 24 > 60 }
            val done = Eraser.fill(px, ww, wh, hole) { p -> t.check(); t.show(p, "Rebuilding the background") }
            for (n in done.indices) if (!hole[n]) done[n] = 0 // only the erased pixels are replaced
            val patch = Bitmap.createBitmap(done, ww, wh, Bitmap.Config.ARGB_8888).let { if (f < 1f) Bitmap.createScaledBitmap(it, w, h, true) else it }
            // Lay the patch over the photo, so soft edges mix with the real picture
            val piece = cut.copy(Bitmap.Config.ARGB_8888, true).also { Canvas(it).drawBitmap(patch, 0f, 0f, null) }
            val s = (layers[e.erased] ?: small!!).copy(Bitmap.Config.ARGB_8888, true); val q = s.width.toFloat() / full.width; Canvas(s).drawBitmap(piece, null, RectF(x * q, y * q, (x + w) * q, (y + h) * q), Paint(Paint.FILTER_BITMAP_FLAG)); Patch(x, y, piece) to s
        }, { (p, s) -> while (patches.size > e.erased) patches.removeAt(patches.size - 1); while (layers.size > e.erased + 1) layers.removeAt(layers.size - 1); patches.add(p); layers.add(s); marks.clear(); picked = null; mask = null; stage.mask = null; set(now.copy(erased = e.erased + 1)); app.toast("Erased. Undo in the editor brings it back.") })
    }

    private fun save() {
        if (tab == "Crop") keepCrop(); val e = now.copy(words = live ?: now.words)
        app.work("Saving copy", { t ->
            t.show(10, i.name); var b = lib.picture(i, 12000)
            if (e.erased > 0) { b = b.copy(Bitmap.Config.ARGB_8888, true); val c = Canvas(b); patches.take(e.erased).forEach { c.drawBitmap(it.b, it.x.toFloat(), it.y.toFloat(), null) } }
            t.check(); t.show(40, i.name); b = colour(shape(b, e, true), e.total()); t.check()
            if (e.words.isNotEmpty()) { if (!b.isMutable || b.config != Bitmap.Config.ARGB_8888) b = b.copy(Bitmap.Config.ARGB_8888, true); val c = Canvas(b); val a = RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()); e.words.forEach { WordArt.draw(c, it, a) } }
            t.show(75, i.name); val name = i.name.substringBeforeLast('.') + "_edit.jpg"; val taken = i.taken + 1000
            Copies.photo(lib, i, b, name, taken, t)
        }, { app.pop(); app.refresh(); app.toast("Copy saved. The original is unchanged.") })
    }
    private fun close() { if (past.isEmpty()) app.pop() else app.confirm("Leave without saving?", "Your edits will be lost. The original photo is safe.", "Leave", true) { app.pop() } }
    override fun back(): Boolean { if (painting) stopEraser() else close(); return true }
}

/** Saves edited copies. Copies of encrypted items stay encrypted. */
object Copies {
    fun photo(lib: Library, from: Item, b: Bitmap, name: String, taken: Long, t: Task) {
        if (from.row != null) {
            val o = ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.JPEG, 95, o); val bytes = o.toByteArray()
            val s = min(1f, 384f / max(b.width, b.height)); val small = Bitmap.createScaledBitmap(b, max(1, (b.width * s).toInt()), max(1, (b.height * s).toInt()), true)
            val m = from.meta!!.copy(favourite = false)
            lib.sealed.write(Item("", false, name, taken, System.currentTimeMillis(), bytes.size.toLong(), b.width, b.height, 0, from.path, "image/jpeg", null, null, m), from.row.space, 0, "", 2, t, small) { ByteArrayInputStream(bytes) }
            return
        }
        val uri = lib.save(name, "image/jpeg", false, from.path, taken) { o -> if (!b.compress(Bitmap.CompressFormat.JPEG, 95, o)) throw java.io.IOException("The picture could not be saved") }
        // Copy the date and place from the original. The picture itself is already upright
        try { val old = lib.original(from.uri!!).use { newer.exif(it) }
            lib.ctx.contentResolver.openFileDescriptor(uri, "rw")!!.use { fd -> val e = newer.exif(fd.fileDescriptor)
                for (k in listOf("DateTime", "DateTimeOriginal", "DateTimeDigitized", "OffsetTime", "OffsetTimeOriginal", "Make", "Model", "GPSLatitude", "GPSLatitudeRef", "GPSLongitude", "GPSLongitudeRef", "GPSAltitude", "GPSAltitudeRef", "GPSDateStamp", "GPSTimeStamp")) old.getAttribute(k)?.let { e.setAttribute(k, it) }
                e.setAttribute("Orientation", "1"); e.saveAttributes() } } catch (e: Exception) { }
        lib.publish(uri, taken)
    }
}
