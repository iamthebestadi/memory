package com.symbiux.memory

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Intent
import android.content.IntentSender
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.net.Uri

class MemoryApp : Application() {
    val library: Library by lazy { Library(this) }
    override fun onCreate() { super.onCreate(); Look.ctx = this }
}

/** One page of the app. */
abstract class Screen(val app: MainActivity, dark: Boolean = Look.dark) {
    val ink = Ink(dark)
    val k = Kit(app, ink)
    val lib get() = app.lib
    lateinit var view: View
    /** Private pages block screenshots and the recent-apps picture. */
    open val secret = false
    abstract fun build(): View
    /** Called every time the page becomes visible again. */
    open fun shown() {}
    open fun hidden() {}
    /** Return true when the page used the Back button itself. */
    open fun back() = false
    open val plain = false // no slide animation
    /** False for pages that would lose work when built again. */
    open val rebuilds = false
    fun redraw() { app.replace(this) }

    /** Standard page: title and content that scrolls, kept clear of the system bars. */
    fun page(vararg v: View?, gap: Int = 14, bottom: View? = null): View {
        val body = k.col(gap, *v)
        val s = k.scroll(body)
        val f = FrameLayout(app).apply { setBackgroundColor(ink.back); addView(s, FILL, FILL); if (bottom != null) addView(bottom, FrameLayout.LayoutParams(FILL, WRAP, Gravity.BOTTOM)) }
        newer.edges(f) { l, t, r, b ->
            body.setPadding(16.dp() + l, 16.dp() + t, 16.dp() + r, 28.dp() + b + if (bottom != null) 84.dp() else 0)
            bottom?.setPadding(16.dp() + l, 8.dp(), 16.dp() + r, 16.dp() + b)
        }
        return f
    }
}

class MainActivity : Activity() {
    lateinit var lib: Library
    lateinit var root: FrameLayout
    private lateinit var pages: FrameLayout
    private lateinit var over: FrameLayout
    val stack = ArrayList<Screen>()
    /** True while Android's own question is on screen, so the vault does not lock in the middle. */
    var asking = false
    private val results = HashMap<Int, (Int, Intent?) -> Unit>()
    private val permits = HashMap<Int, () -> Unit>()
    private var number = 10
    private val changed = { stack.lastOrNull()?.shown(); Unit }

    override fun onCreate(b: Bundle?) {
        super.onCreate(null) // always start clean: nothing private is kept in the saved state
        Look.ctx = applicationContext
        newer.fullScreen(window)
        root = FrameLayout(this); pages = FrameLayout(this); over = FrameLayout(this)
        root.addView(pages, FILL, FILL); root.addView(over, FILL, FILL); setContentView(root)
        try { lib = (application as MemoryApp).library } catch (e: Throwable) { return broken(e) }
        lib.listeners.add(changed)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        push(when {
            Look.guide >= 0 -> GuideScreen(this)
            lib.gallery.exists && !lib.gallery.open -> LockScreen(this, lib.gallery) { goHome() }
            else -> HomeScreen(this)
        })
        bg { VideoExport.clean(this); lib.sealed.recover(); ui { refresh() } }
        Jobs.schedule(this)
    }

    /** The database could not be opened. Say so clearly and change nothing. */
    private fun broken(e: Throwable) {
        val k = Kit(this, Ink(true))
        root.addView(k.col(16, k.text("Memory cannot open its data", 26f, Font.heavy), k.text("The phone's security key for Memory's database is missing or the database is damaged. Nothing was deleted, and normal photos on your phone are not affected.\n\nYou can restore the vault from a backup after reinstalling. Reinstalling deletes the vault on this phone.", 16f), k.note(e.javaClass.simpleName)).apply { setPadding(24.dp(), 100.dp(), 24.dp(), 24.dp()); setBackgroundColor(0xFF0B1016.toInt()) }, FILL, FILL)
    }

    fun refresh() { lib.load { lib.scan(); autoClean() } }

    /** Once a day, when "Clean exact copies by itself" is on. Android still asks before anything is deleted. */
    private fun autoClean() {
        val today = System.currentTimeMillis() / Smart.DAY
        if (lib.db["autoclean"] != "1" || busy || stack.lastOrNull() !is HomeScreen || lib.db["cleaned"] == "$today" || !lib.canRead()) return
        lib.db["cleaned"] = "$today"
        bg {
            val copies = lib.items.filter { it.uri != null && it.size > 0 }.groupBy { it.size }.values.filter { it.size > 1 }.flatMap { g ->
                g.groupBy { i -> try { Pairing.hex(contentResolver.openInputStream(i.uri!!)!!.use { Seal.copy(it, null) }) } catch (e: Exception) { i.key } }.values.filter { it.size > 1 }.flatMap { s -> s.sortedBy { it.taken }.drop(1) }
            }
            ui { if (copies.isNotEmpty() && stack.lastOrNull() is HomeScreen && !busy) confirm(count(copies.size, "exact copy", "exact copies") + " found", "One of each is kept. The rest go to Trash for 60 days and free ${megabytes(copies.sumOf { it.size })} after that.", "Move copies to Trash") { trash(copies) { refresh() } } }
        }
    }

    override fun onResume() { super.onResume(); asking = false; if (::lib.isInitialized && stack.isNotEmpty()) refresh() }

    override fun onStop() {
        super.onStop()
        if (!::lib.isInitialized || asking || busy) return
        stack.lastOrNull()?.hidden()
        if (lib.vault.open) lockVault()
    }
    /** Light or dark was switched on the phone, or the phone was turned. */
    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); if (!::lib.isInitialized || busy) return; val top = stack.lastOrNull() ?: return
        if (top is HomeScreen && top.ink.dark != Look.dark) goHome() else stack.toList().filter { it.rebuilds }.forEach { replace(it) } }
    override fun onDestroy() { if (::lib.isInitialized) lib.listeners.remove(changed); super.onDestroy() }

    fun lockVault() {
        lib.vault.close(); lib.thumbs.clearSealed()
        val at = stack.indexOfFirst { it.secret }
        if (at >= 0) { while (stack.size > at) { stack.last().hidden(); pages.removeView(stack.last().view); stack.removeAt(stack.size - 1) }; if (stack.isEmpty()) push(HomeScreen(this)) else arrive(stack.last()) }
    }

    // ---- Moving between pages ----

    fun push(s: Screen) {
        val old = stack.lastOrNull(); old?.hidden()
        s.view = s.build(); stack.add(s); pages.addView(s.view, FILL, FILL); arrive(s)
        if (old != null && !s.plain) { s.view.alpha = 0f; s.view.translationY = 40 * density; animate(240, { if (stack.lastOrNull() === s && old in stack) old.view.visibility = View.INVISIBLE }) { s.view.alpha = it; s.view.translationY = 40 * density * (1 - it) } }
    }
    fun pop() {
        if (stack.size < 2) return finish()
        val s = stack.removeAt(stack.size - 1); s.hidden(); keyboard(false)
        arrive(stack.last())
        if (s.plain) pages.removeView(s.view) else animate(200, { pages.removeView(s.view) }) { s.view.alpha = 1 - it; s.view.translationY = 40 * density * it }
    }
    fun goHome(s: Screen = HomeScreen(this)) { stack.forEach { it.hidden() }; stack.clear(); pages.removeAllViews(); push(s) }
    fun replace(s: Screen) {
        val n = stack.indexOf(s); if (n < 0) return
        val at = pages.indexOfChild(s.view); pages.removeView(s.view); s.view = s.build(); pages.addView(s.view, at.coerceAtLeast(0), FrameLayout.LayoutParams(FILL, FILL))
        if (n == stack.size - 1) arrive(s) else s.view.visibility = View.INVISIBLE
    }
    private fun arrive(s: Screen) {
        s.view.visibility = View.VISIBLE; newer.barIcons(window, s.ink.dark)
        if (s.secret) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        s.view.requestApplyInsets(); s.shown()
    }

    @Deprecated("Android's newer Back system is turned off in the manifest")
    override fun onBackPressed() { if (busy) return; if (over.childCount > 0) { closeOver(); return }; if (stack.lastOrNull()?.back() == true) return; pop() }

    // ---- Questions to Android ----

    fun ask(i: Intent, f: (Int, Intent?) -> Unit) { val n = number++; results[n] = f; asking = true; try { startActivityForResult(i, n) } catch (e: Exception) { asking = false; results.remove(n); toast("No app on this phone can do that") } }
    fun ask(i: IntentSender, f: (Boolean) -> Unit) { val n = number++; results[n] = { r, _ -> f(r == RESULT_OK) }; asking = true; startIntentSenderForResult(i, n, null, 0, 0, 0) }
    override fun onActivityResult(q: Int, r: Int, d: Intent?) { asking = false; results.remove(q)?.invoke(r, d) }
    fun permit(p: Array<String>, f: () -> Unit) {
        val need = p.filter { checkSelfPermission(it) != 0 }
        if (need.isEmpty()) return f()
        val n = number++; permits[n] = f; asking = true; requestPermissions(need.toTypedArray(), n)
    }
    override fun onRequestPermissionsResult(q: Int, p: Array<String>, g: IntArray) { asking = false; permits.remove(q)?.invoke() }

    /** Asks Android to delete originals. Android shows its own question unless Memory may manage media. */
    fun deleteOriginals(u: List<Uri>, f: (Boolean) -> Unit) = if (u.isEmpty()) f(true) else ask(newer.deleteRequest(contentResolver, u).intentSender, f)

    // ---- Messages, menus and long work ----

    private var toastView: View? = null
    fun toast(s: String, undo: (() -> Unit)? = null) {
        toastView?.let { root.removeView(it) }
        val k = Kit(this, Ink(true))
        val v = k.row(10, k.icon(R.drawable.ic_check, Color.WHITE, 18), k.wide(k.text(s, 14f, Font.bold)), undo?.let { f -> k.link("Undo") { toastView?.let { root.removeView(it) }; toastView = null; f() } }).apply {
            background = shape(0xFF101820.toInt(), 27f, 0xFF33404F.toInt(), 1f); setPadding(18.dp(), 4.dp(), 10.dp(), 4.dp()); minimumHeight = 54.dp(); elevation = 8 * density; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val b = root.rootWindowInsets?.let { it.systemWindowInsetBottom } ?: 0
        root.addView(v, FrameLayout.LayoutParams(FILL, WRAP, Gravity.BOTTOM).apply { setMargins(16.dp(), 0, 16.dp(), b + 100.dp()) })
        toastView = v; v.alpha = 0f; animate(180) { v.alpha = it }
        mainThread.postDelayed({ if (toastView === v) { root.removeView(v); toastView = null } }, if (undo != null) 6000 else 3200)
    }

    fun closeOver() { over.removeAllViews(); over.setOnClickListener(null); over.isClickable = false }
    /** A sheet from the bottom. Tapping outside closes it. */
    fun sheet(build: Kit.() -> View) {
        closeOver()
        val k = Kit(this, stack.last().ink)
        val v = k.scroll(k.build()).apply { background = shape(k.ink.card, 28f); setPadding(20.dp(), 20.dp(), 20.dp(), 24.dp()); isClickable = true; elevation = 12 * density }
        over.setBackgroundColor(0x99000000.toInt()); over.setOnClickListener { closeOver(); over.background = null }
        over.addView(v, FrameLayout.LayoutParams(FILL, WRAP, Gravity.BOTTOM).apply { val b = root.rootWindowInsets?.systemWindowInsetBottom ?: 0; setMargins(8.dp(), 80.dp(), 8.dp(), b + 8.dp()) })
        over.setOnHierarchyChangeListener(object : android.view.ViewGroup.OnHierarchyChangeListener { override fun onChildViewAdded(p: View, c: View) = Unit; override fun onChildViewRemoved(p: View, c: View) { if (over.childCount == 0) over.background = null } })
        v.translationY = 200 * density; animate(240) { v.translationY = 200 * density * (1 - it) }
    }
    /** The small Share menu that opens just above its button. */
    fun popup(from: View, build: Kit.() -> View) {
        closeOver()
        val k = Kit(this, stack.last().ink); val v = k.build().apply { background = shape(k.ink.card, 24f); setPadding(16.dp(), 8.dp(), 20.dp(), 8.dp()); elevation = 14 * density; isClickable = true }
        val at = IntArray(2); from.getLocationInWindow(at)
        over.setOnClickListener { closeOver() }
        over.addView(v, FrameLayout.LayoutParams(260.dp(), WRAP, Gravity.BOTTOM or Gravity.START).apply { leftMargin = (at[0] - 8.dp()).coerceIn(12.dp(), (root.width - 272.dp()).coerceAtLeast(12.dp())); bottomMargin = root.height - at[1] + 12.dp() })
        v.pivotX = 40 * density; v.scaleX = .9f; v.scaleY = .9f; animate(160) { v.scaleX = .9f + .1f * it; v.scaleY = v.scaleX }
    }

    fun confirm(title: String, body: String, yes: String, danger: Boolean = false, f: () -> Unit) = sheet { col(14, text(title, 22f, Font.heavy), text(body, 15f, Font.medium, ink.soft), button(yes, if (danger) RED else Look.accent) { closeOver(); f() }, button("Cancel", ink.line, ink.text) { closeOver() }) }
    fun input(title: String, value: String, hint: String, yes: String, type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, f: (String) -> Unit) = sheet {
        val e = field(value, hint, type); e.post { e.requestFocus(); e.setSelection(e.text.length); keyboard(true, e) }
        col(14, text(title, 22f, Font.heavy), e, button(yes) { val s = e.text.toString().trim(); if (s.isNotEmpty()) { keyboard(false); closeOver(); f(s) } })
    }
    fun keyboard(on: Boolean, v: View = root) { val m = getSystemService(InputMethodManager::class.java); if (on) m.showSoftInput(v, 0) else m.hideSoftInputFromWindow(root.windowToken, 0) }

    var busy = false; private set
    /** Runs long work with a progress box. The screen stays on, and Cancel always leaves originals untouched. */
    fun <T> work(title: String, block: (Task) -> T, done: (T) -> Unit, failed: (Throwable) -> Unit = {}) {
        if (busy) return
        busy = true; val t = Task(); val k = Kit(this, stack.last().ink); closeOver()
        val name = k.note(" ").apply { maxLines = 1 }; val bar = k.progress()
        val box = k.col(16, k.text(title, 20f, Font.heavy), bar, name, k.note("Keep Memory open until this finishes."), k.button("Cancel", k.ink.line, k.ink.text) { t.stop = true }).apply { background = shape(k.ink.card, 28f); setPadding(22.dp(), 22.dp(), 22.dp(), 18.dp()); isClickable = true }
        val shade = FrameLayout(this).apply { setBackgroundColor(0x99000000.toInt()); isClickable = true; addView(box, FrameLayout.LayoutParams(FILL, WRAP, Gravity.CENTER).apply { setMargins(24.dp(), 0, 24.dp(), 0) }); visibility = View.INVISIBLE }
        root.addView(shade, FILL, FILL); mainThread.postDelayed({ shade.visibility = View.VISIBLE }, 250) // short work shows no box
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        t.show = { p, s -> ui { bar.value = p; name.text = s } }
        Thread({
            val r = runCatching { block(t) }
            ui {
                busy = false; root.removeView(shade); window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                r.onSuccess(done).onFailure { failed(it); toast(if (t.stop) "Cancelled. Nothing was lost." else it.message?.takeIf { m -> it is java.io.IOException || it is IllegalStateException && m.length < 90 } ?: "That did not work (${it.javaClass.simpleName})") }
                if (!hasWindowFocus() && !asking && lib.vault.open) lockVault()
            }
        }, "work").start()
    }

    // ---- Actions used by several pages ----

    /** Copies to the encrypted Trash, checks the copies, then deletes the originals. */
    fun trash(list: List<Item>, gone: () -> Unit) {
        if (list.isEmpty()) return
        val normal = list.filter { it.uri != null }; val sealed = list.filter { it.row != null }
        permit(arrayOf("android.permission.ACCESS_MEDIA_LOCATION")) {
            val made = ArrayList<Pair<String, Item>>()
            work("Moving to Trash", { t -> val now = lib.clock(); normal.forEachIndexed { n, i -> t.check(); made += lib.sealed.add(i, "device", now, step(t, n, normal.size)) to i } }, {
                deleteOriginals(normal.map { it.uri!! }) { yes ->
                    if (!yes) { bg { made.forEach { lib.sealed.erase(it.first) } }; toast("Nothing was deleted") }
                    else {
                        val now = lib.clock(); made.forEach { (id, i) -> lib.sealed.done(id, i) }; sealed.forEach { lib.db.trash(it.row!!.id, now) }
                        gone()
                        toast(count(list.size, "item") + " moved to Trash for 60 days") { undoTrash(made.map { it.first }, sealed) }
                    }
                }
            }, { bg { made.forEach { lib.sealed.erase(it.first) } } })
        }
    }
    private fun undoTrash(ids: List<String>, sealed: List<Item>) = work("Bringing back", { t -> sealed.forEach { lib.db.trash(it.row!!.id, 0) }; ids.mapNotNull { id -> lib.db.rows("id=?", id).firstOrNull()?.let { lib.sealed.item(it) } }.forEach { lib.sealed.restore(it, t) } }, { refresh(); toast("Brought back") }, { refresh() })

    /** Splits one progress bar over several files. */
    fun step(t: Task, n: Int, of: Int): Task { val x = Task(); x.show = { p, s -> t.show((n * 100 + p) / of, s); if (t.stop) x.stop = true }; return x }

    fun share(list: List<Item>, from: View) = popup(from) {
        val secret = stack.last().secret
        col(0,
            line(R.drawable.ic_phone, "Another phone", "Nearby, no internet") { closeOver(); push(SendScreen(this@MainActivity, list)) },
            line(R.drawable.ic_share, "Other apps", "WhatsApp, Gmail, others") { closeOver(); if (secret || list.any { it.row != null }) confirm("Share an unlocked copy?", "The other app gets a normal copy. Memory cannot protect it there.", "Share") { shareOut(list) } else shareOut(list) })
    }
    private fun shareOut(list: List<Item>) {
        val uris = ArrayList(list.map { it.uri ?: SharedFiles.link(it) })
        val type = if (list.all { !it.video }) "image/*" else if (list.all { it.video }) "video/*" else "*/*"
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]).setType(list[0].mime.ifEmpty { type }) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris).setType(type)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri("", uris[0]).also { c -> uris.drop(1).forEach { c.addItem(android.content.ClipData.Item(it)) } }
        startActivity(Intent.createChooser(i, "Share"))
    }

    fun addToAlbum(list: List<Item>, done: () -> Unit) {
        val space = if (stack.last().secret) "vault" else "main"
        val albums = lib.db.albums(space)
        fun name(a: Db.Album) = Albums.name(lib, a)
        sheet { col(6, text("Add to album", 22f, Font.heavy), line(R.drawable.ic_plus, "New album", null) { closeOver(); input("New album", "", "Album name", "Create") { n -> val id = Albums.create(lib, n, space); lib.db.put(id, list.map { it.key }); done(); toast("Added to $n") } },
            *albums.map { a -> line(R.drawable.ic_folder, name(a), null) { closeOver(); lib.db.put(a.id, list.map { it.key }); done(); toast("Added to ${name(a)}") { lib.db.take(a.id, list.map { it.key }) } } }.toTypedArray()) }
    }
}

object Albums {
    /** Names of vault albums are encrypted with the vault's key. */
    fun name(lib: Library, a: Db.Album): String = if (a.box == null) a.name else try { String(lib.vault.unlock(a.box, "album")) } catch (e: Exception) { "Locked" }
    fun create(lib: Library, name: String, space: String) = if (space == "vault") lib.db.addAlbum("", lib.vault.lock(name.toByteArray(), "album"), space) else lib.db.addAlbum(name, null, space)
    fun rename(lib: Library, a: Db.Album, name: String) = if (a.box != null) lib.db.renameAlbum(a.id, "", lib.vault.lock(name.toByteArray(), "album")) else lib.db.renameAlbum(a.id, name, null)
}
