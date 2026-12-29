package com.symbiux.memory

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Shows one photo at a time: swipe, pinch, double tap, drag down to close. */
@SuppressLint("ViewConstructor")
class PhotoStage(c: Context) : View(c) {
    var current: Bitmap? = null; set(v) { field = v; if (v == null || scale == 1f) reset(); invalidate() }
    var before: Bitmap? = null; var after: Bitmap? = null
    var moving: Drawable? = null; set(v) { field = v; v?.callback = this; invalidate() }
    var onTap: () -> Unit = {}; var onStep: (Int) -> Unit = {}; var onClose: () -> Unit = {}
    var hasBefore = false; var hasAfter = false
    private var scale = 1f; private var px = 0f; private var py = 0f // zoom and position
    private var slide = 0f; var drop = 0f; private var mode = 0 // 1 slide, 2 drag down, 3 move a zoomed photo
    /** While opening: the photo grows from [from] (its tile) to its full place. */
    var from: RectF? = null; var grow = 1f; set(v) { field = v; invalidate() }
    private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG); private val m = Matrix(); private val clip = Path()
    private val r = RectF()

    fun reset() { scale = 1f; px = 0f; py = 0f }
    override fun verifyDrawable(who: Drawable) = who === moving || super.verifyDrawable(who)

    /** Where the whole photo sits when it fits the screen. */
    fun fit(b: Bitmap, o: RectF = RectF()): RectF { val f = min(width.toFloat() / b.width, height.toFloat() / b.height); val w = b.width * f; val h = b.height * f; o.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2); return o }

    override fun onDraw(k: Canvas) {
        k.drawColor(((255 * (if (from != null) grow else 1f) * (1 - min(.7f, max(0f, drop) / (400 * density)))).toInt() shl 24) or 0x0B1016)
        val b = current
        if (b != null) {
            fit(b, r)
            val f = from
            if (f != null && grow < 1f) { // cover the tile first, then open up to the full photo
                val cw = f.left + (r.left - f.left) * grow; val ct = f.top + (r.top - f.top) * grow; val cr = f.right + (r.right - f.right) * grow; val cb = f.bottom + (r.bottom - f.bottom) * grow
                val round = Look.radius * density * (1 - grow); clip.reset(); clip.addRoundRect(cw, ct, cr, cb, round, round, Path.Direction.CW)
                k.save(); k.clipPath(clip); val s = max((cr - cw) / b.width, (cb - ct) / b.height); m.setScale(s, s); m.postTranslate((cw + cr) / 2 - b.width * s / 2, (ct + cb) / 2 - b.height * s / 2); k.drawBitmap(b, m, p); k.restore(); return
            }
            val s = r.width() / b.width * scale * (1 - min(.25f, max(0f, drop) / (900 * density)))
            m.setScale(s, s); m.postTranslate(width / 2f - b.width * s / 2 + px + slide, height / 2f - b.height * s / 2 + py + drop)
            val g = moving
            if (g != null) { k.save(); k.concat(m); g.setBounds(0, 0, b.width, b.height); g.draw(k); k.restore() } else k.drawBitmap(b, m, p)
        }
        if (slide > 0) before?.let { fit(it, r); r.offset(slide - width - 20 * density, 0f); k.drawBitmap(it, null, r, p) }
        if (slide < 0) after?.let { fit(it, r); r.offset(slide + width + 20 * density, 0f); k.drawBitmap(it, null, r, p) }
    }

    private fun keepInside() { val b = current ?: return; fit(b, r); val mx = max(0f, (r.width() * scale - width) / 2); val my = max(0f, (r.height() * scale - height) / 2); px = px.coerceIn(-mx, mx); py = py.coerceIn(-my, my) }
    private fun zoom(to: Float, x: Float, y: Float) { val n = to.coerceIn(1f, 8f); val f = n / scale; px = (px - (x - width / 2f)) * f + (x - width / 2f); py = (py - (y - height / 2f)) * f + (y - height / 2f); scale = n; keepInside(); invalidate() }

    private val pinch = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() { override fun onScale(d: ScaleGestureDetector): Boolean { mode = 3; zoom(scale * d.scaleFactor, d.focusX, d.focusY); return true } })
    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { val a = scale; val b = if (scale > 1.05f) 1f else 2.5f; animate(220) { zoom(a + (b - a) * it, e.x, e.y) }; return true }
        override fun onScroll(a: MotionEvent?, e: MotionEvent, dx: Float, dy: Float): Boolean {
            if (e.pointerCount > 1) return true
            if (mode == 0) mode = if (scale > 1.02f) 3 else if (abs(dx) > abs(dy)) 1 else 2
            when (mode) { 1 -> slide = (slide - dx).let { if (it > 0 && !hasBefore || it < 0 && !hasAfter) it * .4f else it }; 2 -> drop = max(0f, drop - dy); 3 -> { px -= dx; py -= dy; keepInside() } }
            invalidate(); return true
        }
        override fun onFling(a: MotionEvent?, e: MotionEvent, vx: Float, vy: Float): Boolean { if (mode == 1 && abs(vx) > 800 * density) flung = if (vx > 0) -1 else 1; if (mode == 2 && vy > 1200 * density) flung = 2; return true }
    })
    private var flung = 0

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (from != null) return true
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { mode = 0; flung = 0 }
        pinch.onTouchEvent(e); taps.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (mode == 1) { val d = if (flung in -1..1 && flung != 0) flung else if (slide > width * .3f) -1 else if (slide < -width * .3f) 1 else 0; step(if (d == -1 && !hasBefore || d == 1 && !hasAfter) 0 else d) }
            if (mode == 2) { if (drop > 90 * density || flung == 2) onClose() else { val a = drop; animate(200) { drop = a * (1 - it); invalidate() } } }
            mode = 0
        }
        return true
    }
    fun step(d: Int) { val a = slide; val b = -d * (width + 20 * density); animate(220, { slide = 0f; reset(); if (d != 0) onStep(d) else invalidate() }) { slide = a + (b - a) * it; invalidate() } }
    /** Where the photo is now, used when it flies back to its tile. */
    fun now(): RectF? = current?.let { b -> fit(b).apply { val s = 1 - min(.25f, max(0f, drop) / (900 * density)); val cx = centerX(); val cy = centerY() + drop; set(cx - width() * s / 2, cy - height() * s / 2, cx + width() * s / 2, cy + height() * s / 2) } }
    override fun performAccessibilityAction(action: Int, b: android.os.Bundle?): Boolean { if (action == 4096 && hasAfter) { step(1); return true }; if (action == 8192 && hasBefore) { step(-1); return true }; return super.performAccessibilityAction(action, b) }
}

/** Plays normal and encrypted videos. Encrypted ones are decrypted piece by piece in memory. */
@SuppressLint("ViewConstructor")
class Player(private val app: MainActivity, private val lib: Library, private val i: Item) : FrameLayout(app) {
    private val tex = TextureView(app); var mp: MediaPlayer? = null; private set
    private var surface: Surface? = null; private var bytes: VideoBytes? = null
    var ready: (MediaPlayer) -> Unit = {}; var tick: (Int, Int) -> Unit = { _, _ -> }; var ended: () -> Unit = {}; var failed: () -> Unit = {}
    var loops = false; var speed = 1f; set(v) { field = v; mp?.let { m -> if (prepared && m.isPlaying) m.playbackParams = m.playbackParams.setSpeed(v) } }
    var muted = false; set(v) { field = v; val x = if (v) 0f else 1f; mp?.setVolume(x, x) }
    var prepared = false; private set
    /** Quarter turns, for the video editor. */
    var turn = 0; set(v) { field = v; shape() }
    private val clock = object : Runnable { override fun run() { mp?.let { if (prepared) tick(it.currentPosition, it.duration) }; postDelayed(this, 60) } }

    init {
        addView(tex, LayoutParams(FILL, FILL, Gravity.CENTER))
        tex.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) { surface = Surface(s); start() }
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { close(); return true }
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) = Unit
        }
    }
    private fun start() { try {
        mp = MediaPlayer().apply {
            if (i.uri != null) setDataSource(app, i.uri) else { val v = VideoBytes(lib.sealed.channel(i.row!!.id, i.meta!!)); bytes = v; setDataSource(v) }
            surface?.let { setSurface(it) }; isLooping = loops
            setOnPreparedListener { prepared = true; shape(); ready(it); post(clock) }
            setOnVideoSizeChangedListener { _, _, _ -> shape() }
            setOnCompletionListener { ended() }; setOnErrorListener { _, _, _ -> failed(); true }
            prepareAsync()
        } } catch (e: Exception) { failed() } }
    private fun shape() { val m = mp ?: return; if (m.videoWidth == 0 || width == 0) return; val side = turn % 2 == 1; val f = if (side) min(width.toFloat() / m.videoHeight, height.toFloat() / m.videoWidth) else min(width.toFloat() / m.videoWidth, height.toFloat() / m.videoHeight); tex.rotation = turn * 90f; tex.layoutParams = LayoutParams((m.videoWidth * f).toInt(), (m.videoHeight * f).toInt(), Gravity.CENTER) }
    override fun onSizeChanged(w: Int, h: Int, a: Int, b: Int) { super.onSizeChanged(w, h, a, b); post { shape() } }
    val playing get() = prepared && mp?.isPlaying == true
    fun play(on: Boolean) { val m = mp ?: return; if (!prepared) return; if (on) { m.start(); if (speed != 1f) m.playbackParams = m.playbackParams.setSpeed(speed); muted = muted } else if (m.isPlaying) m.pause() }
    fun seek(ms: Int) { if (prepared) mp?.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST) }
    fun close() { removeCallbacks(clock); prepared = false; mp?.release(); mp = null; surface?.release(); surface = null; try { bytes?.close() } catch (e: Exception) { } }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); close() }
}

class ViewerScreen(app: MainActivity, private val source: () -> List<Item>, private var item: Item, private val grid: GridView?, override val secret: Boolean) : Screen(app, true) {
    override val plain = true
    private lateinit var stage: PhotoStage; private lateinit var box: FrameLayout; private lateinit var top: LinearLayout; private lateinit var low: LinearLayout; private lateinit var film: LinearLayout
    private var player: Player? = null; private var bars = true; private var leaving = false
    private var list = source()
    private val full = HashMap<String, Bitmap>()

    override fun build(): View {
        box = FrameLayout(app); stage = PhotoStage(app); box.addView(stage, FILL, FILL)
        top = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL; background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xCC0B1016.toInt(), 0)) }
        low = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL }; film = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL }
        box.addView(top, FrameLayout.LayoutParams(FILL, WRAP, Gravity.TOP)); box.addView(low, FrameLayout.LayoutParams(FILL, WRAP, Gravity.BOTTOM))
        newer.edges(box) { l, t, r, b -> top.setPadding(16.dp() + l, 10.dp() + t, 16.dp() + r, 24.dp()); low.setPadding(16.dp() + l, 0, 16.dp() + r, 14.dp() + b) }
        stage.onTap = { bars = !bars; val a = top.alpha; val b = if (bars) 1f else 0f; animate(160) { top.alpha = a + (b - a) * it; low.alpha = top.alpha }; low.visibility = if (bars) View.VISIBLE else View.INVISIBLE; top.visibility = low.visibility }
        stage.onStep = { d -> list.indexOfFirst { it.key == item.key }.let { n -> list.getOrNull(n + d)?.let { item = it; open() } } }
        stage.onClose = { close() }
        val from = grid?.place(item.key)
        open()
        if (from != null && !calm()) { stage.from = from; stage.grow = 0f; top.alpha = 0f; low.alpha = 0f; grid?.hidden = item.key
            stage.post { animate(320, { stage.from = null; stage.invalidate() }) { stage.grow = it; top.alpha = it; low.alpha = it } } }
        return box
    }

    private fun open() {
        player?.let { box.removeView(it) }; player = null; stage.moving = null; stage.reset(); grid?.hidden = null
        val n = list.indexOfFirst { it.key == item.key }; val i = item
        stage.hasBefore = n > 0; stage.hasAfter = n in 0 until list.size - 1
        fun best(x: Item?) = x?.let { full[it.key] ?: lib.thumbs.ready(it) }
        val prev = list.getOrNull(n - 1); val next = list.getOrNull(n + 1)
        stage.current = best(i); stage.before = best(prev); stage.after = best(next)
        stage.contentDescription = (if (i.video) "Video, " else "Photo, ") + Days.full(i.taken)
        full.keys.retainAll(setOfNotNull(i.key, prev?.key, next?.key))
        fun fetch(x: Item, f: (Bitmap) -> Unit) { full[x.key]?.let { return f(it) }; bg { val b = try { lib.picture(x, max(1600, max(app.resources.displayMetrics.widthPixels, app.resources.displayMetrics.heightPixels))) } catch (e: Throwable) { null }; ui { if (b != null && !leaving) { full[x.key] = b; f(b) } else if (x === item && stage.current == null) app.toast("This file is damaged or cannot be shown") } } }
        fetch(i) { if (item === i) { stage.current = it; if (i.gif) bg { val d = newer.moving(ByteBuffer.wrap(lib.input(i).use { s -> s.readBytes() })); ui { if (item === i) stage.moving = d } } } }
        prev?.let { p -> fetch(p) { if (item === i) stage.before = it } }; next?.let { p -> fetch(p) { if (item === i) stage.after = it } }
        controls()
    }

    private fun controls() {
        val i = item; top.removeAllViews(); low.removeAllViews()
        val city = lib.city(i)
        top.addView(k.row(12, k.round(R.drawable.ic_back, "Back", 0xFF1C2530.toInt()) { close() }, k.wide(k.col(2, k.text(Days.full(i.taken), 16f, Font.heavy), if (city.isNotEmpty() && Look.places) k.note(city) else null))))
        if (i.video) low.addView(videoBar(), LinearLayout.LayoutParams(FILL, WRAP).apply { bottomMargin = 10.dp() })
        val bar = LinearLayout(app).apply { background = shape(0xFF1C2530.toInt(), 30f); setPadding(6.dp(), 6.dp(), 6.dp(), 6.dp()) }
        fun act(icon: Int, label: String, tint: Int = -1, f: (View) -> Unit) = bar.addView(LinearLayout(app).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; minimumHeight = 60.dp(); background = press(0, 24f); contentDescription = label
            addView(k.icon(icon, tint)); addView(k.text(label, 12f, Font.bold, -1).apply { maxLines = 1 }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = 5.dp() }); setOnClickListener { f(this) } }, LinearLayout.LayoutParams(0, WRAP, 1f))
        val fav = i.key in lib.favourites
        act(if (fav) R.drawable.ic_heart_full else R.drawable.ic_heart, "Favourite", if (fav) 0xFFFF6B86.toInt() else -1) { lib.setFavourite(listOf(i), !fav); controls(); app.toast(if (fav) "Removed from Favourites" else "Added to Favourites") }
        act(R.drawable.ic_share, "Share") { app.share(listOf(i), it) }
        act(R.drawable.ic_edit, "Edit") { stop(); app.push(if (i.video) VideoEditor(app, i, secret) else PhotoEditor(app, i, secret)) }
        act(R.drawable.ic_info, "Info") { info() }
        act(R.drawable.ic_trash, "Delete") { stop(); app.trash(listOf(i)) { deleted() } }
        low.addView(bar)
    }

    private fun stop() { player?.play(false) }
    private fun videoBar(): View {
        val time = k.text("0:00", 13f, Font.bold); val end = k.text(clockText(item.duration), 13f, Font.bold); var dragging = false
        val seek = SeekBar(app).apply { max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(-1); thumbTintList = progressTintList; contentDescription = "Position in video" }
        lateinit var play: android.widget.ImageView; lateinit var sound: android.widget.ImageView
        fun start(at: Int = 0, go: Boolean = true) {
            val p = Player(app, lib, item); player = p; box.addView(p, 1, FrameLayout.LayoutParams(FILL, FILL)); p.isClickable = false
            p.ready = { end.text = clockText(it.duration.toLong()); if (at > 0) p.seek(at); p.play(go); play.setImageResource(if (go) R.drawable.ic_pause else R.drawable.ic_play) }
            p.tick = { a, b -> if (!dragging && b > 0) { seek.progress = (a * 1000L / b).toInt(); time.text = clockText(a.toLong()) } }
            p.ended = { play.setImageResource(R.drawable.ic_play) }; p.failed = { app.toast("This video cannot be played on this phone") }
        }
        play = k.round(R.drawable.ic_play, "Play or pause", 0xFF1C2530.toInt()) { val p = player; if (p == null) start() else { p.play(!p.playing); play.setImageResource(if (p.playing) R.drawable.ic_pause else R.drawable.ic_play) } }
        sound = k.round(R.drawable.ic_sound, "Sound on or off", 0xFF1C2530.toInt()) { player?.let { it.muted = !it.muted; sound.setImageResource(if (it.muted) R.drawable.ic_mute else R.drawable.ic_sound) } }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar, v: Int, user: Boolean) { if (user) { val d = player?.mp?.takeIf { player!!.prepared }?.duration ?: item.duration.toInt(); val ms = (d.toLong() * v / 1000).toInt(); time.text = clockText(ms.toLong()); player?.seek(ms) } }
            override fun onStartTrackingTouch(b: SeekBar) { dragging = true; if (player == null) start(0, false) }
            override fun onStopTrackingTouch(b: SeekBar) { dragging = false }
        })
        return k.row(10, play, time, k.wide(seek), end, sound)
    }

    private fun info() {
        val i = item
        app.sheet { col(6, text("Details", 22f, Font.heavy), pair("Name", if (i.name.length > 28) i.name.take(12) + "…" + i.name.takeLast(12) else i.name), pair("Date", Days.full(i.taken)), pair("Size", megabytes(i.size)), if (i.w > 0) pair("Pixels", "${i.w} × ${i.h}") else null, if (i.video) pair("Length", clockText(i.duration)) else null,
            lib.city(i).takeIf { it.isNotEmpty() }?.let { pair("Place", it) }, if (i.path.isNotEmpty()) pair("Folder", i.path.trimEnd('/').takeLast(28)) else null, pair("Encrypted by Memory", if (i.row != null) "Yes" else "No"),
            if (lib.scans[i.key]?.q?.paper == true) link("This is not a document") { app.closeOver(); lib.db["notpaper"] = (lib.db["notpaper"] ?: "") + ",${i.key}"; app.toast("Removed from Documents") } else null) }
    }

    /** The photo shrinks into the Delete button, then the grid closes the gap. */
    private fun deleted() {
        val b = stage.current; val gone = item.key
        val finish = { list = list.filter { it.key != gone }; app.pop(); grid?.hidden = gone; grid?.shrink(setOf(gone)) { app.refresh(); mainThread.postDelayed({ grid.hidden = null }, 900) } ?: app.refresh(); Unit }
        if (b == null || calm()) return finish()
        leaving = true; stage.from = RectF(stage.width * .82f, stage.height * .92f, stage.width * .86f, stage.height * .92f + stage.width * .04f)
        animate(380, finish) { stage.grow = 1 - it; low.alpha = 1 - it; top.alpha = 1 - it }
    }

    private fun close() {
        if (leaving) return
        leaving = true; player?.let { box.removeView(it) }; player = null
        grid?.reveal(item.key); val to = grid?.place(item.key); val start = stage.now()
        if (to == null || start == null || calm()) { app.pop(); return }
        grid?.hidden = item.key; val fit = stage.fit(stage.current!!); val f = RectF()
        app.stack.getOrNull(app.stack.size - 2)?.view?.visibility = View.VISIBLE; stage.drop = 0f
        animate(280, { grid?.hidden = null; app.pop() }) { t ->
            // Works backwards: "grow" 1 is the full photo and 0 is the tile, starting from where the finger let go
            f.set(to); stage.from = f; stage.grow = (1 - t).coerceAtMost(.999f) * (start.width() / fit.width()).coerceAtMost(1f); top.alpha = 1 - t; low.alpha = 1 - t
        }
    }
    override fun back(): Boolean { close(); return true }
    override fun shown() { list = source(); lib.items.firstOrNull { it.key == item.key }?.let { if (it.modified != item.modified) { item = it; full.clear(); open() } } }
    override fun hidden() { stop() }
}
