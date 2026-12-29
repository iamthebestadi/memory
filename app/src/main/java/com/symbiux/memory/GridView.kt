package com.symbiux.memory

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class Group(val key: String, val title: String, val sub: String, val items: List<Item>)

/**
 * The photo grid. It draws only what is visible, so tens of thousands of photos stay smooth.
 * It also handles holding to select, dragging across many photos, and the hidden pull-down gesture.
 */
@SuppressLint("ViewConstructor")
class GridView(c: Context, private val lib: Library, private val ink: Ink, private var columns: Int) : ViewGroup(c) {
    var header: View? = null; set(v) { field?.let { removeView(it) }; field = v; if (v != null) addView(v) }
    var onOpen: (Item) -> Unit = {}
    var onSelection: () -> Unit = {}
    /** Pull down past the top and hold for one second. */
    var onPull: (() -> Unit)? = null
    var selectable = true
    var bottomSpace = 0; set(v) { field = v; layoutTiles() }
    var topSpace = 0; set(v) { field = v; requestLayout() }
    var featured = false
    var caption: ((Item) -> Pair<String, Int>?)? = null

    val selected = LinkedHashSet<String>()
    var selecting = false; private set

    private var groups = emptyList<Group>()
    private class Tile(val item: Item, val group: Int, val r: RectF)
    private var tiles = ArrayList<Tile>()
    private val heads = ArrayList<Pair<Int, Float>>()
    private var total = 0f
    private val gap = 6.dp().toFloat()
    private val side = 16.dp().toFloat()
    private val headH get() = 46.dp().toFloat()

    fun items() = tiles.map { it.item }
    fun chosen(): List<Item> = tiles.filter { it.item.key in selected }.map { it.item }

    fun show(g: List<Group>, animated: Boolean = false) {
        val old = if (animated && !calm()) HashMap<String, RectF>().also { m -> visible { t -> m[t.item.key] = RectF(t.r) } } else null
        groups = g; layoutTiles()
        val keys = HashSet<String>(); tiles.forEach { keys.add(it.item.key) }
        if (selected.retainAll(keys)) changed()
        if (old != null) { moveFrom = old; animate(340, { moveFrom = null; invalidate() }) { move = it; invalidate() } }
        invalidate()
    }
    private var moveFrom: Map<String, RectF>? = null; private var move = 1f
    fun columns(n: Int) { columns = n; layoutTiles() }

    // ---- Where everything goes ----

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        header?.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(width, MeasureSpec.getSize(h))
    }
    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) { layoutTiles(); placeHeader() }
    private fun placeHeader() { header?.let { val y = topSpace - scroll.toInt() + pull.toInt(); it.layout(0, y, width, y + it.measuredHeight) } }

    private fun layoutTiles() {
        if (width == 0) return
        val out = ArrayList<Tile>(); heads.clear()
        var y = topSpace + (header?.measuredHeight ?: 0).toFloat()
        val cell = (width - 2 * side - gap * (columns - 1)) / columns
        val extra = if (caption != null) 24.dp().toFloat() else 0f
        groups.forEachIndexed { gi, g ->
            if (g.title.isNotEmpty()) { heads.add(gi to y); y += headH }
            var col = 0; var top = y; var from = 0
            fun add(i: Item, x: Float, yy: Float, s: Float) = out.add(Tile(i, gi, RectF(x, yy, x + s, yy + s)))
            if (featured && gi == 0 && columns == 3 && g.items.size >= 3) { // the newest photo is shown large
                val big = cell * 2 + gap
                add(g.items[0], side, y, big); add(g.items[1], side + big + gap, y, cell); add(g.items[2], side + big + gap, y + cell + gap, cell)
                from = 3; top = y + big + gap
            }
            for (n in from until g.items.size) {
                add(g.items[n], side + col * (cell + gap), top, cell)
                if (++col == columns) { col = 0; top += cell + gap + extra }
            }
            y = top + (if (col > 0) cell + gap + extra else 0f) + 10.dp()
        }
        tiles = out; total = y + bottomSpace
        scroll = scroll.coerceIn(0f, limit()); placeHeader(); invalidate()
    }
    private fun limit() = max(0f, total - height)

    private inline fun visible(f: (Tile) -> Unit) {
        // Quick search for the first visible tile; tiles are stored from top to bottom
        var a = 0; var b = tiles.size
        while (a < b) { val m = (a + b) / 2; if (tiles[m].r.bottom < scroll - width) a = m + 1 else b = m }
        while (a < tiles.size && tiles[a].r.top < scroll + height + width) { if (tiles[a].r.bottom >= scroll && tiles[a].r.top <= scroll + height) f(tiles[a]); a++ }
    }

    /** Where a photo is on the screen now, so it can grow from there. */
    fun place(key: String): RectF? = tiles.firstOrNull { it.item.key == key }?.let { t ->
        val at = IntArray(2); getLocationInWindow(at)
        RectF(t.r).apply { offset(at[0].toFloat(), at[1] - scroll) }.takeIf { it.bottom > 0 && it.top < height }
    }
    fun reveal(key: String) { val t = tiles.firstOrNull { it.item.key == key } ?: return; if (t.r.top < scroll + 60.dp() || t.r.bottom > scroll + height - bottomSpace) scrollToY(t.r.centerY() - height / 2) }
    var hidden: String? = null; set(v) { field = v; invalidate() }

    // ---- Drawing ----

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val plain = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaders = android.util.LruCache<Bitmap, BitmapShader>(300) // limited, so old pictures leave memory
    private val m = Matrix(); private val box = RectF()
    private val heart = c.getDrawable(R.drawable.ic_heart_full)!!.mutate().apply { setTint(0xFFD9264A.toInt()) }
    private val play = c.getDrawable(R.drawable.ic_play)!!.mutate()

    fun drawPhoto(k: Canvas, b: Bitmap, r: RectF, radius: Float, alpha: Int = 255) {
        val s = shaders.get(b) ?: BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { shaders.put(b, it) }
        val f = max(r.width() / b.width, r.height() / b.height)
        m.setScale(f, f); m.postTranslate(r.centerX() - b.width * f / 2, r.centerY() - b.height * f / 2); s.setLocalMatrix(m)
        paint.shader = s; paint.alpha = alpha; k.drawRoundRect(r, radius, radius, paint)
    }

    override fun dispatchDraw(k: Canvas) {
        super.dispatchDraw(k)
        k.save(); k.translate(0f, pull - scroll)
        val radius = Look.radius * density * (if (columns > 3) 0.75f else 1f)
        for ((gi, y) in heads) {
            if (y > scroll + height || y + headH < scroll) continue
            val g = groups[gi]; var x = side
            if (selecting) {
                val on = g.items.count { it.key in selected }
                circle(k, x + 13.dp(), y + headH / 2, on == g.items.size && on > 0, true); x += 38.dp()
            }
            text.typeface = Font.heavy; text.textSize = 18 * density; text.color = ink.text; text.textAlign = Paint.Align.LEFT
            k.drawText(g.title, x, y + headH / 2 + 6 * density, text)
            text.typeface = Font.medium; text.textSize = 14 * density; text.color = ink.soft; text.textAlign = Paint.Align.RIGHT
            k.drawText(if (selecting) "${g.items.size}" else g.sub, width - side, y + headH / 2 + 5 * density, text)
        }
        visible { t ->
            if (t.item.key == hidden) return@visible
            box.set(t.r)
            moveFrom?.get(t.item.key)?.let { o -> box.set(o.left + (t.r.left - o.left) * move, o.top + (t.r.top - o.top) * move, o.right + (t.r.right - o.right) * move, o.bottom + (t.r.bottom - o.bottom) * move) }
            val on = selecting && t.item.key in selected
            if (on) { plain.color = if (ink.dark) 0xFF3B4C9E.toInt() else 0xFFC9D4FF.toInt(); k.drawRoundRect(box, radius, radius, plain); box.inset(6 * density, 6 * density) }
            val leaving = removing?.contains(t.item.key) == true
            if (leaving) { val q = box.width() * 0.45f * removeAt; box.inset(q, q) }
            val b = lib.thumbs.ready(t.item)
            if (b != null) drawPhoto(k, b, box, radius, if (leaving) (255 * (1 - removeAt)).toInt() else 255)
            else { plain.color = ink.line; k.drawRoundRect(box, radius, radius, plain); if (!lib.thumbs.broken(t.item)) lib.thumbs.get(t.item) { invalidate() } else label(k, "Damaged", box.left + 8 * density, box.bottom - 8 * density) }
            if (t.item.video) { if (Look.lengths) label(k, clockText(t.item.duration), box.left + 8 * density, box.bottom - 8 * density) else { play.setBounds((box.left + 8 * density).toInt(), (box.bottom - 28 * density).toInt(), (box.left + 28 * density).toInt(), (box.bottom - 8 * density).toInt()); play.draw(k) } }
            if (t.item.key in lib.favourites && !selecting) { val s = 20 * density; heart.setBounds((box.right - s - 8 * density).toInt(), (box.bottom - s - 8 * density).toInt(), (box.right - 8 * density).toInt(), (box.bottom - 8 * density).toInt()); heart.draw(k) }
            if (selecting) circle(k, box.left + 17 * density, box.top + 17 * density, on, false)
            caption?.invoke(t.item)?.let { (s, c) -> text.typeface = Font.medium; text.textSize = 13 * density; text.color = c; text.textAlign = Paint.Align.LEFT; k.drawText(s, t.r.left, t.r.bottom + 17 * density, text) }
        }
        k.restore()
        if (thumbSeen > 0 && limit() > height * 4) { // the fast scroller appears only in long lists
            plain.color = if (dragBar) Look.accent else 0xAA7A8794.toInt(); val y = barY(); k.drawRoundRect(width - 9 * density, y, width - 3 * density, y + 56 * density, 3 * density, 3 * density, plain)
        }
    }
    private fun label(k: Canvas, s: String, x: Float, bottom: Float) {
        text.typeface = Font.heavy; text.textSize = 11 * density; text.textAlign = Paint.Align.LEFT
        val w = text.measureText(s) + 14 * density
        plain.color = 0xE6101820.toInt(); k.drawRoundRect(x, bottom - 20 * density, x + w, bottom, 10 * density, 10 * density, plain); text.color = -1; k.drawText(s, x + 7 * density, bottom - 6 * density, text)
    }
    private fun circle(k: Canvas, x: Float, y: Float, on: Boolean, onPage: Boolean) {
        val r = 12 * density
        plain.color = if (on) Look.accent else if (onPage) 0 else 0x66101820; k.drawCircle(x, y, r, plain)
        plain.style = Paint.Style.STROKE; plain.strokeWidth = 2 * density; plain.color = if (onPage && !on) ink.soft else -1; plain.strokeCap = Paint.Cap.ROUND
        k.drawCircle(x, y, r, plain)
        if (on) { plain.color = -1; k.drawLine(x - 5 * density, y, x - 1.5f * density, y + 4 * density, plain); k.drawLine(x - 1.5f * density, y + 4 * density, x + 5.5f * density, y - 4 * density, plain) }
        plain.style = Paint.Style.FILL
    }

    private var removing: Set<String>? = null; private var removeAt = 0f
    /** Selected photos shrink away, then the others glide together when show() is called. */
    fun shrink(keys: Set<String>, then: () -> Unit) { removing = keys; animate(if (tiles.any { it.item.key in keys }) 300 else 0, { then(); removing = null; removeAt = 0f; invalidate() }) { removeAt = it; invalidate() } }

    // ---- Scrolling and touch ----

    var scroll = 0f; private set
    private val fling = OverScroller(c); private var tracker: VelocityTracker? = null
    private val slop = ViewConfiguration.get(c).scaledTouchSlop
    private var x0 = 0f; private var y0 = 0f; private var lastY = 0f; private var dragging = false; private var dragBar = false
    private var pull = 0f; private var pulled = false
    private var sweep = -1; private var sweepOn = true; private var before = emptySet<String>(); private var fingerX = 0f; private var fingerY = 0f
    private var thumbSeen = 0
    private val hideBar = Runnable { thumbSeen = 0; invalidate() }

    private fun scrollToY(y: Float) { scroll = y.coerceIn(0f, limit()); placeHeader(); invalidate(); thumbSeen = 1; removeCallbacks(hideBar); postDelayed(hideBar, 1500) }
    private fun barY() = scroll / max(1f, limit()) * (height - bottomSpace - topSpace - 56 * density) + topSpace
    override fun computeScroll() { if (fling.computeScrollOffset()) { scrollToY(fling.currY.toFloat()); postInvalidateOnAnimation() } }
    fun toTop() { fling.forceFinished(true); scrollToY(0f) }

    private val hold = Runnable {
        val i = tileAt(x0, y0)
        if (selectable && i >= 0 && !dragging) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); parent.requestDisallowInterceptTouchEvent(true)
            before = selected.toSet(); sweep = i; sweepOn = tiles[i].item.key !in selected; selecting = true; sweepTo(i)
        }
    }
    private val vaultHold = Runnable { if (pulled) { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); endPull(); onPull?.invoke() } }
    var pulling: (Float) -> Unit = {} // 0..1 tells the screen to show the ring
    private val edge = object : Runnable { override fun run() { // dragging near the top or bottom keeps scrolling
        if (sweep < 0) return
        val zone = 90 * density; val v = if (fingerY < zone + topSpace) (fingerY - zone - topSpace) / 5 else if (fingerY > height - zone - bottomSpace) (fingerY - height + zone + bottomSpace) / 5 else 0f
        if (v != 0f) { scrollToY(scroll + v); nearest(fingerX, fingerY).let { if (it >= 0) sweepTo(it) } }
        postOnAnimation(this)
    } }

    private fun tileAt(x: Float, y: Float): Int { val yy = y + scroll; var a = 0; var b = tiles.size
        while (a < b) { val q = (a + b) / 2; if (tiles[q].r.bottom < yy - width) a = q + 1 else b = q }
        while (a < tiles.size && tiles[a].r.top <= yy) { if (tiles[a].r.contains(x, yy)) return a; a++ }
        return -1 }
    private fun nearest(x: Float, y: Float): Int { val t = tileAt(x, y); if (t >= 0) return t
        val yy = y + scroll; var best = -1; var d = Float.MAX_VALUE
        tiles.forEachIndexed { n, q -> if (abs(q.r.centerY() - yy) < height) { val e = abs(q.r.centerY() - yy) * 3 + abs(q.r.centerX() - x); if (e < d) { d = e; best = n } } }
        return best }
    private fun sweepTo(n: Int) {
        val s = LinkedHashSet(before)
        for (q in min(sweep, n)..max(sweep, n)) if (sweepOn) s.add(tiles[q].item.key) else s.remove(tiles[q].item.key)
        if (s != selected) { selected.clear(); selected.addAll(s); changed() }
        if (sweep >= 0) { removeCallbacks(edge); postOnAnimation(edge) }
    }
    private fun toggle(keys: List<String>) { if (keys.all { it in selected }) selected.removeAll(keys.toSet()) else selected.addAll(keys); changed() }
    private fun changed() { selecting = selected.isNotEmpty() || sweep >= 0; onSelection(); invalidate() } // removing the last one leaves selection
    /** Starts selecting without holding, for pages where choosing is the only job. */
    fun start() { changed() }
    fun clear() { selected.clear(); sweep = -1; changed() }
    fun selectAll() { val all = tiles.map { it.item.key }; if (selected.size == all.size) selected.clear() else selected.addAll(all); changed() }

    private fun endPull() { pulled = false; removeCallbacks(vaultHold); val p = pull; animate(220) { pull = p * (1 - it); placeHeader(); pulling(0f); invalidate() } ?: run { pull = 0f } }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; lastY = e.y; dragging = false; if (!fling.isFinished) { fling.forceFinished(true); return true } }
            MotionEvent.ACTION_MOVE -> if (abs(e.y - y0) > slop && abs(e.y - y0) > abs(e.x - x0)) { lastY = e.y; dragging = true; return true }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val t = tracker ?: VelocityTracker.obtain().also { tracker = it }
        t.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = e.x; y0 = e.y; lastY = e.y; dragging = false; fling.forceFinished(true)
                dragBar = thumbSeen > 0 && limit() > height * 4 && e.x > width - 28 * density && e.y in barY() - 12 * density..barY() + 68 * density
                if (!dragBar) postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                fingerX = e.x; fingerY = e.y
                if (dragBar) { scrollToY((e.y - topSpace - 28 * density) / (height - bottomSpace - topSpace - 56 * density) * limit()); return true }
                if (sweep >= 0) { val n = tileAt(e.x, e.y); if (n >= 0) sweepTo(n); return true }
                if (!dragging && (abs(e.y - y0) > slop || abs(e.x - x0) > slop)) { dragging = true; removeCallbacks(hold); lastY = e.y; parent.requestDisallowInterceptTouchEvent(true) }
                if (dragging) {
                    val d = lastY - e.y; lastY = e.y
                    if ((scroll <= 0f && d < 0 || pull > 0) && onPull != null && !selecting) {
                        pull = (pull - d * 0.6f).coerceIn(0f, 210 * density); placeHeader()
                        val far = pull > 150 * density
                        if (far && !pulled) { pulled = true; postDelayed(vaultHold, 1000) } else if (!far && pulled) { pulled = false; removeCallbacks(vaultHold) }
                        pulling(pull / (150 * density)); invalidate()
                    } else scrollToY(scroll + d)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold); removeCallbacks(edge)
                val tapped = e.actionMasked == MotionEvent.ACTION_UP && !dragging && !dragBar && sweep < 0
                if (sweep >= 0) { sweep = -1; if (selected.isEmpty()) changed() }
                if (pull > 0) endPull()
                else if (dragging && e.actionMasked == MotionEvent.ACTION_UP) { t.computeCurrentVelocity(1000, 9000 * density); fling.fling(0, scroll.toInt(), 0, -t.yVelocity.toInt(), 0, 0, 0, limit().toInt()); postInvalidateOnAnimation() }
                if (tapped) tap(e.x, e.y)
                t.recycle(); tracker = null; dragBar = false; invalidate()
            }
        }
        return true
    }
    private fun tap(x: Float, y: Float) {
        val n = tileAt(x, y)
        if (n >= 0) { playSoundEffect(android.view.SoundEffectConstants.CLICK); if (selecting) toggle(listOf(tiles[n].item.key)) else onOpen(tiles[n].item) }
        else if (selecting) heads.firstOrNull { y + scroll in it.second..it.second + headH }?.let { h -> toggle(groups[h.first].items.map { it.key }) }
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(hold); removeCallbacks(edge); removeCallbacks(vaultHold); removeCallbacks(hideBar) }

    // ---- Screen readers: every visible photo is announced and can be opened or selected ----

    private val dates = java.text.DateFormat.getDateInstance()
    private fun name(i: Item) = (if (i.video) "Video, " + clockText(i.duration) else "Photo") + ", " + dates.format(i.taken) + (if (i.key in lib.favourites) ", favourite" else "")
    private val reader = object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
            if (id == HOST_VIEW_ID) return AccessibilityNodeInfo.obtain(this@GridView).also { n ->
                onInitializeAccessibilityNodeInfo(n); n.isScrollable = true
                if (scroll < limit()) n.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); if (scroll > 0) n.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                header?.let { n.addChild(it) }
                var a = 0; tiles.forEachIndexed { q, t -> if (t.r.bottom > scroll && t.r.top < scroll + height && a++ < 80) n.addChild(this@GridView, q) }
            }
            val t = tiles.getOrNull(id) ?: return null
            return AccessibilityNodeInfo.obtain(this@GridView, id).apply {
                packageName = context.packageName; className = "android.widget.ImageView"; contentDescription = name(t.item); setParent(this@GridView)
                val at = IntArray(2); getLocationOnScreen(at); setBoundsInScreen(Rect(t.r.left.toInt() + at[0], (t.r.top - scroll).toInt() + at[1], t.r.right.toInt() + at[0], (t.r.bottom - scroll).toInt() + at[1]))
                isEnabled = true; isVisibleToUser = true; isFocusable = true; isClickable = true; isLongClickable = selectable; isSelected = t.item.key in selected; isAccessibilityFocused = focusId == id
                addAction(AccessibilityNodeInfo.ACTION_CLICK); if (selectable) addAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                addAction(if (focusId == id) AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS else AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
            }
        }
        private var focusId = -1
        override fun performAction(id: Int, action: Int, b: Bundle?): Boolean {
            if (id == HOST_VIEW_ID) return when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> { scrollToY(scroll + height * .7f); sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED); true }
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { scrollToY(scroll - height * .7f); sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED); true }
                else -> performAccessibilityAction(action, b)
            }
            val t = tiles.getOrNull(id) ?: return false
            when (action) {
                AccessibilityNodeInfo.ACTION_CLICK -> if (selecting) toggle(listOf(t.item.key)) else onOpen(t.item)
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> { selecting = true; toggle(listOf(t.item.key)) }
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> { focusId = id; say(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) }
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> { focusId = -1; say(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED) }
                else -> return false
            }
            return true
        }
        private fun say(id: Int, type: Int) { val e = AccessibilityEvent.obtain(type); e.packageName = context.packageName; e.setSource(this@GridView, id); parent?.requestSendAccessibilityEvent(this@GridView, e) }
    }
    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = reader
}
