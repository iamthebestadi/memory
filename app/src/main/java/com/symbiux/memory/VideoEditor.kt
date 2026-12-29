package com.symbiux.memory

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class VideoEdits(val start: Long = 0, val end: Long = 0, val crop: List<Float> = listOf(0f, 0f, 1f, 1f), val shape: String = "Full", val turn: Int = 0, val speed: Float = 1f, val mute: Boolean = false, val words: List<Words> = emptyList())

/** Strip of small pictures with two handles for cutting the start and end. */
@SuppressLint("ViewConstructor")
class TrimBar(private val app: MainActivity, private val length: Long) : View(app) {
    val pictures = arrayOfNulls<Bitmap>(8); var start = 0L; var end = length; var at = 0L; set(v) { field = v; invalidate() }
    var change: (Boolean) -> Unit = {}; var seek: (Long) -> Unit = {}
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); private var grip = 0; private val pad get() = 14 * density
    private fun x(t: Long) = pad + (width - 2 * pad) * t / max(1, length)
    private fun time(x: Float) = ((x - pad) / (width - 2 * pad) * length).toLong().coerceIn(0, length)
    init { contentDescription = "Trim. Drag the ends to cut the start or end." }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 64.dp())
    override fun onDraw(k: Canvas) {
        val w = (width - 2 * pad) / pictures.size; val h = height.toFloat()
        pictures.forEachIndexed { n, b -> val r = RectF(pad + n * w, 4 * density, pad + (n + 1) * w, h - 4 * density); if (b == null) { p.color = 0xFF33404F.toInt(); k.drawRect(r, p) } else { val s = max(r.width() / b.width, r.height() / b.height); k.save(); k.clipRect(r); k.translate(r.centerX() - b.width * s / 2, r.centerY() - b.height * s / 2); k.scale(s, s); k.drawBitmap(b, 0f, 0f, p); k.restore() } }
        p.color = 0xB30B1016.toInt(); k.drawRect(pad, 0f, x(start), h, p); k.drawRect(x(end), 0f, width - pad, h, p)
        p.color = 0xFF8FA6FF.toInt(); p.style = Paint.Style.STROKE; p.strokeWidth = 3 * density; k.drawRoundRect(x(start), 2 * density, x(end), h - 2 * density, 8 * density, 8 * density, p); p.style = Paint.Style.FILL
        for (e in listOf(x(start), x(end))) { k.drawRoundRect(e - 6 * density, 0f, e + 6 * density, h, 6 * density, 6 * density, p) }
        p.color = -1; k.drawRoundRect(x(at) - 1.5f * density, 0f, x(at) + 1.5f * density, h, 2 * density, 2 * density, p)
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent.requestDisallowInterceptTouchEvent(true); val a = abs(e.x - x(start)); val b = abs(e.x - x(end)); grip = if (min(a, b) > 28 * density) 3 else if (a < b) 1 else 2; if (grip == 3) { at = time(e.x).coerceIn(start, end); seek(at) } }
            MotionEvent.ACTION_MOVE -> { val t = time(e.x); when (grip) { 1 -> { start = min(t, end - 500).coerceAtLeast(0); at = start }; 2 -> { end = max(t, start + 500).coerceAtMost(length); at = end }; else -> at = t.coerceIn(start, end) }; seek(at); if (grip < 3) change(false) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (grip < 3) change(true)
        }
        return true
    }
}

class VideoEditor(app: MainActivity, private val i: Item, override val secret: Boolean) : Screen(app, true) {
    private var length = i.duration.coerceAtLeast(1); private var now = VideoEdits(end = length); private val past = ArrayList<VideoEdits>(); private val future = ArrayList<VideoEdits>()
    private var tab = "Trim"; private var word = -1; private var live: List<Words>? = null; private var vw = i.w; private var vh = i.h
    private lateinit var stage: EditStage; private lateinit var player: Player; private lateinit var top: FrameLayout; private lateinit var panel: LinearLayout; private lateinit var tabs: FrameLayout; private lateinit var trim: TrimBar; private lateinit var label: android.widget.TextView

    override fun build(): View {
        stage = EditStage(app); player = Player(app, lib, i); top = FrameLayout(app); panel = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL }; tabs = FrameLayout(app); trim = TrimBar(app, length)
        val f = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(ink.back) }; val box = FrameLayout(app).apply { addView(player, FILL, FILL); addView(stage, FILL, FILL) }
        f.addView(top, LinearLayout.LayoutParams(FILL, WRAP)); f.addView(box, LinearLayout.LayoutParams(FILL, 0, 1f)); f.addView(panel, LinearLayout.LayoutParams(FILL, WRAP)); f.addView(tabs, LinearLayout.LayoutParams(FILL, WRAP))
        newer.edges(f) { l, t, r, b -> top.setPadding(16.dp() + l, 10.dp() + t, 16.dp() + r, 10.dp()); panel.setPadding(16.dp() + l, 12.dp(), 16.dp() + r, 8.dp()); tabs.setPadding(16.dp() + l, 4.dp(), 16.dp() + r, 14.dp() + b) }
        player.ready = { m -> vw = m.videoWidth; vh = m.videoHeight; if (abs(m.duration - length) > 100 && past.isEmpty()) { length = m.duration.toLong().coerceAtLeast(1); now = now.copy(end = length); trim = TrimBar(app, length); wire(); controls() }; look(); player.seek(0) }
        player.tick = { a, _ -> trim.at = a.toLong(); if (player.playing && a >= now.end) { player.play(false); player.seek(now.start.toInt()) } }; player.failed = { app.toast("This video cannot be edited on this phone") }
        stage.onWords = { l, done -> if (done) set(now.copy(words = l)) else { stage.words = l; live = l } }; stage.onChoose = { word = it; if (tab == "Text") controls() }
        stage.onCrop = { done -> if (done) stage.crop?.let { c -> set(now.copy(crop = listOf(c.left, c.top, c.right, c.bottom))) } }
        stage.onHold = { on -> player.turn = if (on) 0 else now.turn; player.speed = if (on) 1f else now.speed; player.muted = if (on) false else now.mute; if (on) player.play(true) else player.play(false) }
        stage.contentDescription = "Video being edited. Hold to see the original."
        wire(); controls(); return f
    }
    private fun wire() { trim.start = now.start; trim.end = now.end; trim.seek = { player.play(false); player.seek(it.toInt()) }; trim.change = { done -> times(); if (done) set(now.copy(start = trim.start, end = trim.end)) }; val bar = trim
        bg { val r = android.media.MediaMetadataRetriever(); try { if (i.uri != null) r.setDataSource(app, i.uri) else r.setDataSource(VideoBytes(lib.sealed.channel(i.row!!.id, i.meta!!))); for (n in bar.pictures.indices) { val b = r.getScaledFrameAtTime(length * 1000 * n / bar.pictures.size, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160) ?: continue; ui { bar.pictures[n] = b; bar.invalidate() } } } finally { r.release() } } }

    private fun set(e: VideoEdits) { past.add(now); future.clear(); now = e; live = null; look(); controls() }
    private fun undo() { if (past.isEmpty()) return; future.add(now); now = past.removeAt(past.size - 1); after() }
    private fun redo() { if (future.isEmpty()) return; past.add(now); now = future.removeAt(future.size - 1); after() }
    private fun after() { word = -1; trim.start = now.start; trim.end = now.end; trim.invalidate(); look(); controls() }

    /** Shows the edits over the playing video. */
    private fun look() {
        if (vw <= 0 || vh <= 0) return; val side = now.turn % 2 == 1; val w = if (side) vh else vw; val h = if (side) vw else vh; val s = 400f / max(w, h)
        stage.picture = Bitmap.createBitmap(max(1, (w * s).toInt()), max(1, (h * s).toInt()), Bitmap.Config.ARGB_8888) // clear sheet with the video's shape
        player.turn = now.turn; player.speed = now.speed; player.muted = now.mute
        val c = now.crop; stage.crop = if (tab == "Crop" || now.shape != "Full") RectF(c[0], c[1], c[2], c[3]) else null; stage.ratio = ratio(now.shape)
        stage.words = if (tab == "Crop") emptyList() else now.words; stage.chosen = if (tab == "Text") word else -1
    }
    private fun ratio(s: String) = when (s) { "1:1" -> 1f; "4:5" -> .8f; "9:16" -> 9 / 16f; "16:9" -> 16 / 9f; else -> 0f }
    private fun times() { if (::label.isInitialized) label.text = "${clockText(trim.start)} to ${clockText(trim.end)}, ${clockText(((trim.end - trim.start) / now.speed).toLong())} long" }

    private fun controls() {
        val dark = 0xFF1C2530.toInt(); top.removeAllViews()
        top.addView(k.row(8, k.round(R.drawable.ic_close, "Close editor") { close() }, k.wide(k.text("Video", 18f, Font.heavy)), k.round(R.drawable.ic_undo, "Undo", color = if (past.isEmpty()) 0xFF55626F.toInt() else -1) { undo() }, k.round(R.drawable.ic_redo, "Redo", color = if (future.isEmpty()) 0xFF55626F.toInt() else -1) { redo() }, k.button("Save copy", height = 48) { save() }))
        panel.removeAllViews(); val gap = LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = 8.dp() }
        label = k.note("").apply { gravity = Gravity.CENTER }; times()
        panel.addView(k.row(8, k.round(R.drawable.ic_play, "Play or pause", dark) { if (player.playing) player.play(false) else { if (trim.at !in now.start until now.end - 50) player.seek(now.start.toInt()); player.play(true) } }, k.wide(label), k.link("Save frame") { frame() }))
        when (tab) {
            "Trim" -> { (trim.parent as? LinearLayout)?.removeView(trim); panel.addView(trim, gap); panel.addView(k.note("Drag the ends to cut. Hold the video to see the original."), gap) }
            "Crop" -> { panel.addView(k.choose(listOf("Full", "1:1", "4:5", "9:16", "16:9"), now.shape, dark, -1, 0xFF101820.toInt()) { s -> stage.frame(ratio(s)); val c = stage.crop!!; set(now.copy(shape = s, crop = listOf(c.left, c.top, c.right, c.bottom))) }, gap)
                panel.addView(k.row(8, k.wide(k.button("Rotate", dark, height = 48) { set(now.copy(turn = (now.turn + 1) % 4, shape = "Full", crop = listOf(0f, 0f, 1f, 1f))) }), k.wide(k.button("Centre frame", dark, height = 48) { val c = RectF(stage.crop ?: return@button); c.offset(.5f - c.centerX(), .5f - c.centerY()); set(now.copy(crop = listOf(c.left, c.top, c.right, c.bottom))) })), gap) }
            "Text" -> panel.addView(wordsPanel(live ?: now.words, word) { l, at, done -> word = at; if (done) set(now.copy(words = l)) else { live = l; stage.words = l } }, gap)
            else -> { panel.addView(k.choose(listOf("0.5x", "0.75x", "1x", "1.5x", "2x", "4x"), (if (now.speed % 1 == 0f) "${now.speed.toInt()}" else "${now.speed}") + "x", dark, -1, 0xFF101820.toInt()) { set(now.copy(speed = it.removeSuffix("x").toFloat())) }, gap); panel.addView(k.switchLine("Remove sound", null, now.mute) { set(now.copy(mute = it)) }, gap) }
        }
        tabs.removeAllViews(); tabs.addView(k.choose(listOf("Trim", "Crop", "Text", "Speed"), tab, dark, -1, 0xFF101820.toInt()) { tab = it; if (it != "Text") word = -1; look(); controls() })
    }

    private fun frame() { val at = trim.at; player.play(false); app.work("Saving frame", { t -> val r = android.media.MediaMetadataRetriever(); try { if (i.uri != null) r.setDataSource(app, i.uri) else r.setDataSource(VideoBytes(lib.sealed.channel(i.row!!.id, i.meta!!))); val b = r.getFrameAtTime(at * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST) ?: throw IOException("No picture at this place"); val name = i.name.substringBeforeLast('.') + "_frame_${at / 1000}.jpg"
        if (i.row != null) Copies.photo(lib, i, b, name, i.taken + at, t) else { val u = lib.save(name, "image/jpeg", false, "Pictures/Memory/", i.taken + at) { o -> b.compress(Bitmap.CompressFormat.JPEG, 95, o) }; lib.publish(u, i.taken + at) } } finally { r.release() } }, { app.refresh(); app.toast("Frame saved as a photo") }) }

    private fun save() {
        player.play(false); val e = now.copy(words = live ?: now.words); if (vw <= 0) return app.toast("The video is still opening")
        app.work("Saving copy", { t -> VideoExport.run(app, lib, i, e, vw, vh, length, t) }, { app.pop(); app.refresh(); app.toast("Copy saved. The original is unchanged.") })
    }
    private fun close() { if (past.isEmpty()) app.pop() else app.confirm("Leave without saving?", "Your edits will be lost. The original video is safe.", "Leave", true) { app.pop() } }
    override fun back(): Boolean { close(); return true }
    override fun hidden() { if (::player.isInitialized) player.play(false) }
}

/** Makes the new video with AndroidX Media3. Temporary files stay in Memory's private storage and are always removed. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object VideoExport {
    private fun folder(app: MainActivity) = File(app.filesDir, "export").apply { mkdirs() }
    /** Removes leftovers after a crash. Called at every start. */
    fun clean(c: android.content.Context) { File(c.filesDir, "export").listFiles()?.forEach { it.delete() } }

    fun run(app: MainActivity, lib: Library, i: Item, e: VideoEdits, vw: Int, vh: Int, length: Long, t: Task) {
        val dir = folder(app); val out = File(dir, "out.mp4"); val plain = File(dir, "in.mp4")
        try {
            if (dir.usableSpace < i.size * 2 + 100_000_000) throw IOException("Not enough free space")
            // The exporter needs a normal file, so an encrypted video is unlocked for this step only
            val source = i.uri ?: run { t.show(0, "Preparing"); FileOutputStream(plain).use { o -> lib.input(i).use { s -> Seal.copy(s, o) { t.check() } } }; Uri.fromFile(plain) }
            export(app, source, out, e, vw, vh, length, t)
            if (!out.exists() || out.length() < 1000) throw IOException("The video could not be made")
            val name = i.name.substringBeforeLast('.') + "_edit.mp4"; val taken = i.taken + 1000
            if (i.row != null) lib.sealed.write(Item("", true, name, taken, System.currentTimeMillis(), out.length(), vw, vh, ((e.end - e.start) / e.speed).toLong(), i.path, "video/mp4", null, null, i.meta!!.copy(favourite = false)), i.row.space, 0, "", 2, t) { FileInputStream(out) }
            else { val u = lib.save(name, "video/mp4", true, i.path, taken) { o -> FileInputStream(out).use { Seal.copy(it, o) { t.check() } } }; lib.publish(u, taken) }
        } finally { out.delete(); plain.delete() }
    }

    private fun export(app: MainActivity, source: Uri, out: File, e: VideoEdits, vw: Int, vh: Int, length: Long, t: Task) {
        val side = e.turn % 2 == 1; val w = if (side) vh else vw; val h = if (side) vw else vh; val c = e.crop
        val cw = ((c[2] - c[0]) * w).toInt().coerceAtLeast(16) / 2 * 2; val ch = ((c[3] - c[1]) * h).toInt().coerceAtLeast(16) / 2 * 2
        val video = ArrayList<Effect>()
        if (e.turn != 0) video += ScaleAndRotateTransformation.Builder().setRotationDegrees(-90f * e.turn).build() // Media3 turns the other way
        if (c != listOf(0f, 0f, 1f, 1f)) { video += Crop(c[0] * 2 - 1, c[2] * 2 - 1, 1 - c[3] * 2, 1 - c[1] * 2) }
        if (video.isNotEmpty()) video += Presentation.createForWidthAndHeight(cw, ch, Presentation.LAYOUT_STRETCH_TO_FIT)
        if (e.words.isNotEmpty()) {
            val sheet = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888); val whole = RectF(-c[0] * w, -c[1] * h, (1 - c[0]) * w, (1 - c[1]) * h) // texts keep their place when the video is cropped
            Canvas(sheet).let { k -> e.words.forEach { WordArt.draw(k, it, whole) } }; video += OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(sheet)))
        }
        val audio = ArrayList<AudioProcessor>()
        if (e.speed != 1f) { video += SpeedChangeEffect(e.speed); audio += SonicAudioProcessor().apply { setSpeed(e.speed); setPitch(1f) } }
        val media = MediaItem.Builder().setUri(source).apply { if (e.start > 0 || e.end < length) setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(e.start).setEndPositionMs(e.end).build()) }.build()
        val item = EditedMediaItem.Builder(media).setRemoveAudio(e.mute).setEffects(Effects(audio, video)).build()
        val done = CountDownLatch(1); var error: Exception? = null; var maker: Transformer? = null
        ui {
            try {
                maker = Transformer.Builder(app).addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) = done.countDown()
                    override fun onError(composition: Composition, result: ExportResult, x: ExportException) { error = x; done.countDown() }
                }).build()
                // HDR videos become normal colour, which every phone can save
                maker!!.start(Composition.Builder(EditedMediaItemSequence.Builder(item).build()).setHdrMode(if (video.isEmpty()) Composition.HDR_MODE_KEEP_HDR else Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build(), out.path)
            } catch (x: Exception) { error = x; done.countDown() }
        }
        val holder = ProgressHolder()
        while (!done.await(250, TimeUnit.MILLISECONDS)) { if (t.stop) { ui { maker?.cancel(); done.countDown() }; done.await(); t.check() }; ui { try { if (maker?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) t.show(holder.progress * 90 / 100, "Making the video") } catch (x: Exception) { } } }
        error?.let { throw IOException("This phone could not make the video", it) }
    }
}
