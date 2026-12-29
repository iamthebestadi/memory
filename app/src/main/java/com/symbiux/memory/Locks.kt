package com.symbiux.memory

import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/** The number pad used for every PIN. */
class PinPad(private val s: Screen, private val length: Int = 6, private val done: (String) -> Unit) {
    private val k = s.k; private var typed = ""
    private val dots = LinearLayout(s.app).apply { gravity = Gravity.CENTER; contentDescription = "No numbers entered" }
    var enabled = true
    private fun draw() { dots.removeAllViews(); repeat(length) { n -> dots.addView(View(s.app).apply { background = shape(if (n < typed.length) 0xFF8FA6FF.toInt() else 0, 9f, 0xFF8FA6FF.toInt(), 2f) }, LinearLayout.LayoutParams(18.dp(), 18.dp()).apply { setMargins(6.dp(), 0, 6.dp(), 0) }) }; dots.contentDescription = "${typed.length} of $length numbers entered" }
    fun clear() { typed = ""; draw() }
    fun shake() { clear(); dots.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); animate(320, { dots.translationX = 0f }) { dots.translationX = (Math.sin(it * 18.0) * 14 * density * (1 - it)).toFloat() } }
    private fun key(n: String) { if (!enabled || typed.length >= length) return; typed += n; draw(); if (typed.length == length) { val p = typed; mainThread.postDelayed({ done(p) }, 60) } }

    fun view(finger: (() -> Unit)?): View {
        draw()
        fun num(n: String) = k.text(n, 26f, Font.heavy).apply { gravity = Gravity.CENTER; background = press(k.ink.card, 28f); setOnClickListener { key(n) }; role(this, "android.widget.Button") }
        fun line(vararg v: View) = LinearLayout(s.app).apply { gravity = Gravity.CENTER; v.forEachIndexed { i, x -> addView(x, LinearLayout.LayoutParams(88.dp(), 72.dp()).apply { if (i > 0) leftMargin = 16.dp() }) } }
        fun ic(id: Int, l: String, back: Int, f: () -> Unit) = FrameLayout(s.app).apply { background = press(back, 28f); addView(k.icon(id, -1, 26), FrameLayout.LayoutParams(26.dp(), 26.dp(), Gravity.CENTER)); contentDescription = l; setOnClickListener { f() } }
        return k.col(12, dots, View(s.app).apply { minimumHeight = 18.dp() }, line(num("1"), num("2"), num("3")), line(num("4"), num("5"), num("6")), line(num("7"), num("8"), num("9")),
            line(if (finger != null) ic(R.drawable.ic_finger, "Use fingerprint", Look.accent, finger) else View(s.app), num("0"), ic(R.drawable.ic_delkey, "Delete last number", 0) { if (typed.isNotEmpty()) { typed = typed.dropLast(1); draw() } }))
    }
}

class LockScreen(app: MainActivity, private val space: Space, private val opened: () -> Unit) : Screen(app, true) {
    override val secret get() = space.name == "vault"
    private lateinit var pad: PinPad; private lateinit var note: android.widget.TextView; private var tried = false
    private val tick = object : Runnable { override fun run() { val w = space.wait(); pad.enabled = w <= 0; if (w > 0) { note.text = "Too many wrong tries. Wait ${clockText(w + 999)}"; note.postDelayed(this, 500) } else if (note.text.startsWith("Too many")) note.text = " " } }

    override fun build(): View {
        pad = PinPad(this) { p -> pad.enabled = false; note.text = "Checking…"; bg { val ok = space.tryPin(p); ui { pad.enabled = true; note.text = " "; if (ok) opened() else { note.text = "Wrong PIN"; pad.shake(); tick.run() } } } }
        note = k.note(" ").apply { gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val f = FrameLayout(app).apply { setBackgroundColor(ink.back) }
        val body = k.col(18, k.text(if (secret) "Enter your PIN" else "Unlock your gallery", 26f, Font.heavy).apply { gravity = Gravity.CENTER }, pad.view(if (space.fingerprint) ({ finger() }) else null), note, k.link("Use recovery code") { recovery() })
        f.addView(k.scroll(body), FrameLayout.LayoutParams(FILL, WRAP, Gravity.CENTER))
        val x = if (secret) k.round(R.drawable.ic_close, "Close") { app.pop() } else null
        if (x != null) f.addView(x, FrameLayout.LayoutParams(48.dp(), 48.dp()).apply { leftMargin = 16.dp() })
        newer.edges(f) { _, t, _, b -> body.setPadding(16.dp(), t + 60.dp(), 16.dp(), b + 16.dp()); (x?.layoutParams as? FrameLayout.LayoutParams)?.topMargin = t + 12.dp(); x?.requestLayout() }
        return f
    }
    override fun shown() { tick.run(); if (!tried && space.fingerprint) { tried = true; finger() } }
    override fun hidden() { note.removeCallbacks(tick) }
    private fun finger() = Finger.ask(app, if (secret) "Open" else "Unlock your gallery", space, false) { if (it) opened() else if (!space.fingerprint) { app.toast("Fingerprints changed. Use your PIN, then turn it on again."); redraw() } }
    private fun recovery() = app.input("Recovery code", "", "XXXX-XXXX-…", "Open", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) { c ->
        if (space.tryRecovery(c)) { app.toast("Choose a new PIN"); app.push(NewPin(app, space, true) { opened() }) } else app.toast("That code is not right")
    }
}

/** Choose a PIN twice. After a recovery the used code is replaced too. */
class NewPin(app: MainActivity, private val space: Space, private val recovered: Boolean, private val done: () -> Unit) : Screen(app, true) {
    override val secret get() = space.name == "vault"
    private var first = ""
    override fun build(): View {
        lateinit var pad: PinPad
        pad = PinPad(this) { p -> when { weak(p) -> { app.toast("Too easy to guess. Choose another."); pad.shake() }; first.isEmpty() -> { first = p; redraw() }; p != first -> { app.toast("The PINs were different. Start again."); first = ""; redraw() }
            else -> { pad.enabled = false; bg { space.changePin(p); val code = if (recovered) space.newRecovery() else null; ui { app.pop(); if (code != null) app.push(CodeScreen(app, code, secret) { app.pop(); done() }) else { app.toast("PIN changed"); done() } } } } } }
        return page(k.row(0, k.round(R.drawable.ic_close, "Close") { if (recovered) app.toast("Choose a new PIN to finish") else app.pop() }), k.text(if (first.isEmpty()) "Choose a new PIN" else "Enter it again", 26f, Font.heavy).apply { gravity = Gravity.CENTER }, pad.view(null))
    }
    override fun back() = recovered
}
fun weak(p: String) = p.toSet().size <= 2 || p in "01234567890" || p in "09876543210" || p.take(3) == p.takeLast(3)

/** Shows the recovery code once. Part of it must be typed back before going on. */
class CodeScreen(app: MainActivity, private val code: String, override val secret: Boolean, private val done: () -> Unit) : Screen(app, true) {
    override fun build(): View {
        val part = (1..6).random(); val answer = code.split("-")[part]
        val e = k.field("", "Group ${part + 1}", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        return page(k.text("Your recovery code", 28f, Font.heavy), k.text("Write this on paper and keep it safe. If you forget your PIN, this is the only way in. Memory cannot show it again.", 16f, Font.medium, ink.soft),
            k.card(0, k.text(code.split("-").chunked(2).joinToString("\n") { it.joinToString("   ") }, 24f, Font.heavy).apply { gravity = Gravity.CENTER; letterSpacing = .08f; setPadding(0, 10.dp(), 0, 10.dp()) }),
            k.text("To check, type group number ${part + 1}", 16f, Font.bold), e, k.button("I have written it down") { if (Recovery.clean(e.text.toString()) == answer) { app.keyboard(false); done() } else app.toast("That does not match group ${part + 1}") })
    }
    override fun back(): Boolean { app.toast("Write down the code first"); return true }
}

/** First time: PIN twice, fingerprint if wanted, then the recovery code. */
class VaultSetup(app: MainActivity, private val space: Space = app.lib.vault, private val done: () -> Unit = { app.goHome(); app.push(VaultScreen(app)) }) : Screen(app, true) {
    override val secret get() = space.name == "vault"
    private var first = ""
    override fun build(): View {
        lateinit var pad: PinPad
        pad = PinPad(this) { p -> when { weak(p) -> { app.toast("Too easy to guess. Choose another."); pad.shake() }; first.isEmpty() -> { first = p; redraw() }; p != first -> { app.toast("The PINs were different. Start again."); first = ""; redraw() }
            else -> app.work("Creating your keys", { space.setup(p) }, { code -> app.pop(); app.push(CodeScreen(app, code, secret) { app.pop(); if (Finger.available(app)) app.confirm("Use your fingerprint too?", "It opens this without the PIN. The PIN and recovery code keep working.", "Turn on fingerprint") { Finger.ask(app, "Turn on fingerprint", space, true) { app.toast(if (it) "Fingerprint is on" else "Fingerprint was not turned on") } }; done() }) }) } }
        return page(k.row(0, k.round(R.drawable.ic_close, "Close") { app.pop() }), k.text(if (first.isEmpty()) "Choose a 6-digit PIN" else "Enter it again", 26f, Font.heavy).apply { gravity = Gravity.CENTER },
            k.text(if (secret) "It opens your hidden vault. Use a different PIN from your phone." else "It opens your encrypted gallery. It is separate from the vault PIN.", 15f, Font.medium, ink.soft).apply { gravity = Gravity.CENTER }, pad.view(null))
    }
}

class VaultScreen(app: MainActivity) : Screen(app, true) {
    override val secret = true
    private lateinit var area: PhotoArea; private var all = emptyList<Item>(); private var album: Db.Album? = null
    override fun build(): View {
        area = PhotoArea(this, { album?.let { a -> val m = lib.db.members(a.id); all.filter { it.key in m } } ?: all }).apply { foot = 100 }
        val add = k.button("Add photos and videos", -1, 0xFF101820.toInt()) { app.push(PickScreen(app) { hide(it) }) }
        area.box.addView(add, 1, FrameLayout.LayoutParams(FILL, WRAP, Gravity.BOTTOM)); area.bars = { add.visibility = if (it) View.GONE else View.VISIBLE }
        area.box.postDelayed({ (add.layoutParams as FrameLayout.LayoutParams).setMargins(16.dp(), 0, 16.dp(), area.bottomEdge + 20.dp()); add.requestLayout() }, 60)
        return area.box
    }
    override fun shown() { bg { val l = if (lib.vault.open) lib.sealed.items("vault", false) else emptyList(); ui { all = l; if (!area.grid.selecting) head(); area.refresh(true) } } }
    private fun head() {
        val albums = lib.db.albums("vault"); val a = album
        fun tile(x: Db.Album): View { val m = lib.db.members(x.id); val l = all.filter { it.key in m }; return k.sized(k.col(5, k.sized(k.cover(l.firstOrNull(), lib), 130, 90), k.text(Albums.name(lib, x), 14f, Font.bold).apply { maxLines = 1 }, k.note("${l.size}")).apply { setOnClickListener { album = x; shown() }; setOnLongClickListener { edit(x); true } }, 130, -2) }
        area.grid.header = k.col(14, k.row(8, if (a != null) k.round(R.drawable.ic_back, "All locked items") { album = null; shown() } else null, k.wide(k.title(a?.let { Albums.name(lib, it) } ?: "Vault")), k.round(R.drawable.ic_sliders, "Vault settings") { app.push(VaultSettings(app)) }, k.round(R.drawable.ic_lock, "Lock and close", Look.accent, -1) { app.lockVault() }),
            if (a == null && all.isEmpty()) k.card(6, k.text("Your vault is empty", 18f, Font.heavy), k.note("Tap Add photos and videos. They are encrypted, checked, and then leave the gallery and your other apps.")) else null,
            if (a == null && lib.db.rows("space='vault' AND backed=0 AND state=2").isNotEmpty()) k.card(0, k.line(R.drawable.ic_warn, "Not backed up", "Uninstalling Memory or losing the phone deletes the vault") { app.push(BackupScreen(app, true)) }) else null,
            if (a == null && albums.isNotEmpty()) k.head("Locked albums") else null, if (a == null && albums.isNotEmpty()) k.side(k.row(12, *albums.map { tile(it) }.toTypedArray())) else null).apply { setPadding(16.dp(), 8.dp(), 16.dp(), 6.dp()) }
    }
    private fun edit(a: Db.Album) = app.sheet { col(4, text(Albums.name(lib, a), 22f, Font.heavy), line(R.drawable.ic_edit, "Rename", null) { app.closeOver(); app.input("Rename album", Albums.name(lib, a), "Album name", "Save") { Albums.rename(lib, a, it); shown() } }, line(R.drawable.ic_trash, "Delete album", "Its photos stay in the vault") { app.closeOver(); lib.db.dropAlbum(a.id); shown(); app.toast("Album deleted. Photos kept.") }) }

    /** Encrypt, check, then ask Android to remove the originals. */
    private fun hide(list: List<Item>): Unit = app.permit(arrayOf("android.permission.ACCESS_MEDIA_LOCATION")) {
        val made = ArrayList<Pair<String, Item>>()
        app.work("Encrypting", { t -> list.forEachIndexed { n, i -> t.check(); made += lib.sealed.add(i, "vault", 0, app.step(t, n, list.size)) to i } }, {
            app.deleteOriginals(list.map { it.uri!! }) { yes ->
                if (yes) { made.forEach { (id, i) -> lib.sealed.done(id, i) }; app.toast(count(list.size, "item") + " hidden in the vault"); app.refresh() }
                else { bg { made.forEach { lib.sealed.erase(it.first) }; ui { shown() } }; app.confirm("Nothing was hidden", "Android needs your permission to remove the originals. Without it they would still be visible in other apps, so Memory took the copies out of the vault again.", "Try again") { hide(list) } }
                shown()
            }
        }, { bg { made.forEach { lib.sealed.erase(it.first) } } })
    }
    fun restore(list: List<Item>, done: () -> Unit) = app.confirm("Put back in the gallery?", count(list.size, "item") + " will be visible to other apps again.", "Restore") { app.permit(arrayOf("android.permission.ACCESS_MEDIA_LOCATION")) {
        app.work("Restoring", { t -> list.forEachIndexed { n, i -> t.check(); lib.sealed.restore(i, app.step(t, n, list.size)) } }, { done(); shown(); app.refresh(); app.toast(count(list.size, "item") + " restored") }, { shown() }) } }
    override fun back(): Boolean { if (area.back()) return true; if (album != null) { album = null; shown(); return true }; app.lockVault(); return true }
}

/** Choose photos from the gallery. */
class PickScreen(app: MainActivity, private val done: (List<Item>) -> Unit) : Screen(app, true) {
    override val secret = true
    private lateinit var grid: GridView
    override fun build(): View {
        val f = FrameLayout(app).apply { setBackgroundColor(ink.back) }; grid = GridView(app, lib, ink, 4)
        val b = k.button("Choose photos") { val l = grid.chosen(); if (l.isNotEmpty()) { app.pop(); done(l) } else app.toast("Tap photos to choose them") }
        grid.header = k.col(8, k.top("Add to vault") { app.pop() }, k.note("Tap to choose. Hold and drag to choose many.")).apply { setPadding(16.dp(), 8.dp(), 16.dp(), 8.dp()) }
        grid.onOpen = { i -> grid.selected.add(i.key); grid.onSelection(); grid.start() }; grid.onSelection = { b.text = if (grid.selected.isEmpty()) "Choose photos" else "Hide ${grid.selected.size}" }
        f.addView(grid, FILL, FILL); f.addView(b, FrameLayout.LayoutParams(FILL, WRAP, Gravity.BOTTOM))
        newer.edges(f) { _, t, _, bt -> grid.topSpace = t + 8.dp(); grid.bottomSpace = bt + 100.dp(); (b.layoutParams as FrameLayout.LayoutParams).setMargins(16.dp(), 0, 16.dp(), bt + 16.dp()); b.requestLayout() }
        grid.show(lib.items.filter { it.uri != null }.groupBy { Days.key(it.taken) }.values.map { Group("${Days.key(it[0].taken)}", Days.name(it[0].taken), "", it) })
        return f
    }
    override fun back(): Boolean { if (grid.selecting) { grid.clear(); return true }; return false }
}

class VaultSettings(app: MainActivity) : Screen(app, true) {
    override val secret = true
    override fun build() = page(k.top("Vault settings") { app.pop() },
        k.card(0, k.line(R.drawable.ic_backup, "Back up the vault", backupText(lib, "vault")) { app.push(BackupScreen(app, true)) }, k.line(R.drawable.ic_trash, "Vault Trash", "Kept for 60 days") { app.push(TrashScreen(app, true)) }),
        k.card(4, k.switchLine("Fingerprint", "Opens the vault without the PIN", lib.vault.fingerprint) { on -> if (on) Finger.ask(app, "Turn on fingerprint", lib.vault, true) { ok -> app.toast(if (ok) "Fingerprint is on" else "Fingerprint was not turned on"); redraw() } else { lib.vault.dropFinger(); app.toast("Fingerprint is off") } },
            k.switchLine("Show Vault in Settings", "Off keeps it completely hidden", lib.db["showvault"] == "1") { lib.db["showvault"] = if (it) "1" else "0"; app.toast(if (it) "Vault now appears in Settings" else "Vault is hidden again") }),
        k.card(0, k.line(R.drawable.ic_lock, "Change PIN", null) { app.push(NewPin(app, lib.vault, false) {}) }, k.line(R.drawable.ic_doc, "New recovery code", "The old one stops working") { app.push(CodeScreen(app, lib.vault.newRecovery(), true) { app.pop(); app.toast("New recovery code saved") }) }, k.line(R.drawable.ic_info, "How the vault works", null) { app.push(GuideScreen(app, true)) }),
        k.note("Uninstalling Memory or clearing its data deletes the vault. Keep a backup."))
}
fun backupText(lib: Library, space: String): String { val t = lib.db["backup.$space"]?.toLongOrNull(); val left = lib.db.rows(if (space == "vault") "space='vault' AND backed=0 AND state>0" else "space='gallery' AND backed=0 AND state>0").size
    return if (t == null) "Not done yet" else "Last: " + Days.name(t) + if (left > 0) ", " + count(left, "new item") + " not included" else "" }
