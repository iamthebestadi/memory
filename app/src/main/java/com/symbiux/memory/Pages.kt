package com.symbiux.memory

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout

class SettingsScreen(app: MainActivity) : Screen(app) {
    override val rebuilds = true
    private var first = true
    override fun shown() { if (!first) { first = true; redraw() } }
    override fun hidden() { first = false }
    override fun build() = page(k.top("Settings") { app.pop() },
        k.row(16, k.icon(R.drawable.ic_sliders, -1), k.wide(k.col(2, k.text("Customize", 18f, Font.heavy, -1), k.text("Colour, theme, grid size and corners", 13f, Font.medium, -1))), k.icon(R.drawable.ic_next, -1, 18)).apply { background = press(Look.accent, 26f); setPadding(18.dp(), 18.dp(), 18.dp(), 18.dp()); setOnClickListener { app.push(CustomizeScreen(app)) } },
        k.head("Gallery"), k.card(0, k.line(R.drawable.ic_sparkle, "Clean up", "Duplicates and blurry photos") { app.push(CleanScreen(app)) }, k.line(R.drawable.ic_photo, "Organize new photos", "Suggests albums for events") { app.push(OrganizeScreen(app)) }, k.line(R.drawable.ic_trash, "Trash", "Deleted after 60 days") { app.push(TrashScreen(app, false)) }),
        k.head("Privacy"), k.card(0, k.line(R.drawable.ic_lock, "Automatic encryption", if (lib.db["auto"] == "1") "On for chosen folders" else "Off") { app.push(EncryptionScreen(app)) },
            if (lib.gallery.exists) k.line(R.drawable.ic_backup, "Encrypted backup", backupText(lib, "gallery")) { app.push(BackupScreen(app, false)) } else null,
            if (lib.db["showvault"] == "1" && lib.vault.exists) k.line(R.drawable.ic_shield, "Vault", "Opens with its PIN") { app.push(LockScreen(app, lib.vault) { app.pop(); app.push(VaultScreen(app)) }) } else null,
            k.line(R.drawable.ic_shield, "App permissions", "No internet access") { app.startActivity(Intent("android.settings.APPLICATION_DETAILS_SETTINGS", android.net.Uri.parse("package:" + app.packageName))) },
            if (Build.VERSION.SDK_INT >= 31 && !newer.canManage(app)) k.line(R.drawable.ic_check, "Delete without asking each time", "Lets Memory manage media") { app.ask(Intent("android.settings.REQUEST_MANAGE_MEDIA", android.net.Uri.parse("package:" + app.packageName))) { _, _ -> redraw() } } else null),
        k.head("About"), k.card(0, k.line(R.drawable.ic_share, "Share this app", "Send Memory to another phone") { app.push(ShareAppScreen(app)) }, k.line(R.drawable.ic_info, "About Memory", "Version ${newer.version(app).first}, licences") { app.push(AboutScreen(app)) }))
}

class CustomizeScreen(app: MainActivity) : Screen(app) {
    override val rebuilds = true
    private fun set(f: () -> Unit) { f(); app.stack.toList().filter { it !== this && it.rebuilds }.forEach { app.replace(rebuilt(it)) }; app.stack[app.stack.indexOf(this)].let { val s = CustomizeScreen(app); swap(it, s) } }
    /** Colours are read when a page is made, so pages are made again after a change. */
    private fun rebuilt(s: Screen): Screen { val n = when (s) { is HomeScreen -> HomeScreen(app); is SettingsScreen -> SettingsScreen(app); else -> return s }; n.view = s.view; app.stack[app.stack.indexOf(s)] = n; return n }
    private fun swap(a: Screen, b: Screen) { b.view = a.view; app.stack[app.stack.indexOf(a)] = b; app.replace(b) }

    override fun build(): View {
        val grid = GridView(app, lib, ink, Look.columns).apply { selectable = false; isClickable = false; show(listOf(Group("t", "Today", if (Look.places) lib.items.firstOrNull()?.let { lib.city(it) } ?: "" else "", lib.items.take(Look.columns * 2)))) }
        val preview = object : FrameLayout(app) { override fun onInterceptTouchEvent(e: MotionEvent) = true }.apply { background = shape(ink.card, 26f); clipToOutline = true; addView(grid, FILL, 200.dp()); contentDescription = "Preview of your grid"; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        return page(k.top("Customize", k.link("Reset") { set { Look.accentName = "Blue"; Look.theme = "Light"; Look.columns = 3; Look.corners = "Round"; Look.places = true; Look.lengths = true }; app.toast("Back to the original look") }) { app.pop() }, preview,
            k.head("Colour"), k.row(18, *Look.accents.map { (n, c) -> View(app).apply { background = shape(c, 24f, if (n == Look.accentName) ink.text else ink.back, 4f); contentDescription = n + if (n == Look.accentName) ", chosen" else ""; layoutParams = LinearLayout.LayoutParams(48.dp(), 48.dp()); setOnClickListener { set { Look.accentName = n } } } }.toTypedArray()),
            k.head("Theme"), k.choose(listOf("Light", "Dark", "Auto"), Look.theme) { set { Look.theme = it } },
            k.head("Photos per row"), k.choose(listOf("2", "3", "4", "5"), "${Look.columns}") { set { Look.columns = it.toInt() } },
            k.head("Corners"), k.choose(listOf("Square", "Soft", "Round"), Look.corners) { set { Look.corners = it } },
            k.switchLine("Show place names", null, Look.places) { set { Look.places = it } }, k.switchLine("Show video length", null, Look.lengths) { set { Look.lengths = it } })
    }
}

class AboutScreen(app: MainActivity) : Screen(app) {
    override fun build(): View { val (v, b) = newer.version(app)
        return page(k.top("About") { app.pop() }, k.card(8, k.row(0, k.gap(), k.sized(AppIcon.view(app, 92), 92, 92), k.gap()), k.text("Memory", 26f, Font.heavy).apply { gravity = Gravity.CENTER }, k.note("Your photos, private on your phone").apply { gravity = Gravity.CENTER }).apply { setPadding(16.dp(), 24.dp(), 16.dp(), 20.dp()) },
            k.card(0, k.pair("Version", v), k.pair("Build", "$b"), k.pair("Works on", "Android 11 and above"), k.pair("Internet access", if (app.checkSelfPermission("android.permission.INTERNET") == 0) "Allowed" else "None"), k.pair("Encrypted storage used", megabytes(lib.sealed.used()))),
            k.card(0, k.line(R.drawable.ic_doc, "Copy version details", "Useful when reporting a problem") { app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Memory", "Memory $v ($b), Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")); app.toast("Copied") },
                k.line(R.drawable.ic_shield, "Licences", "Memory and the software it uses") { app.push(LicenceScreen(app)) }, k.line(R.drawable.ic_share, "Share this app", null) { app.push(ShareAppScreen(app)) }))
    }
}
object AppIcon { fun view(app: MainActivity, size: Int): View = FrameLayout(app).apply { background = shape(0xFF101820.toInt(), size * .27f, 0xFF44525F.toInt(), 1f); clipToOutline = true; val s = size.dp() * 3 / 2; addView(android.widget.ImageView(app).apply { setImageResource(R.drawable.launcher_front) }, FrameLayout.LayoutParams(s, s, Gravity.CENTER)); contentDescription = "Memory app icon"; clipChildren = true } }

class LicenceScreen(app: MainActivity) : Screen(app) {
    private val used = listOf("Google Tink" to "Encryption. Apache 2.0", "SQLCipher" to "Encrypted database. BSD-style, Zetetic LLC", "Bouncy Castle" to "Protects the PIN. MIT-style", "AndroidX Media3" to "Video editing. Apache 2.0", "ZXing" to "QR codes. Apache 2.0",
        "Google Play services Nearby" to "Phone to phone sharing. Google terms", "Kotlin" to "Programming language. Apache 2.0", "GeoNames" to "City names. CC BY 4.0, geonames.org", "Manrope, Lora, Caveat, Anton" to "Lettering. SIL Open Font License 1.1")
    override fun build() = page(k.top("Licences") { app.pop() }, k.card(0, k.row(14, k.sized(AppIcon.view(app, 48), 48, 48), k.wide(k.col(2, k.text("Memory", 16f, Font.heavy), k.note("Apache License 2.0"))))).apply { setOnClickListener { full("Memory", "LICENSE.txt") } },
        k.head("Software Memory uses"), k.card(0, *used.map { (a, b) -> k.line(R.drawable.ic_doc, a, b) { full(a, if ("SQLCipher" in a) "SQLCIPHER.txt" else if ("Bouncy" in a) "BOUNCYCASTLE.txt" else if ("Manrope" in a) "OFL.txt" else if ("GeoNames" in a) "GEONAMES.txt" else if ("Nearby" in a) "NEARBY.txt" else "LICENSE.txt") } }.toTypedArray()))
    private fun full(n: String, f: String) = app.push(object : Screen(app) { override fun build() = page(k.top(n) { app.pop() }, k.text(app.assets.open("licences/$f").bufferedReader().use { it.readText() }, 13f).apply { setTextIsSelectable(true) }) })
}

class ShareAppScreen(app: MainActivity) : Screen(app) {
    private fun send() = SharedFiles.app(app).let { u -> app.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("", u) }, "Send Memory")) }
    override fun build(): View { fun n(i: Int, s: String) = k.row(12, k.text("$i", 14f, Font.heavy, ink.back).apply { gravity = Gravity.CENTER; background = shape(ink.text, 14f); layoutParams = LinearLayout.LayoutParams(28.dp(), 28.dp()) }, k.wide(k.text(s, 15f, Font.bold))).apply { minimumHeight = 42.dp() }
        return page(k.top("Share app") { app.pop() }, k.card(0, k.row(14, k.sized(AppIcon.view(app, 64), 64, 64), k.wide(k.col(2, k.text("Memory", 18f, Font.heavy), k.note("Version ${newer.version(app).first}, Android 11 and above"))))),
            k.button("Send the app") { send() }, k.note("Choose Quick Share, WhatsApp, Drive, Bluetooth or another app."), k.head("On the other phone"), k.card(0, n(1, "Open the file you received"), n(2, "Allow the install when Android asks"), n(3, "Open Memory and follow the guide")),
            k.note("Only the app is sent, never your photos or vault. Gmail blocks app files, so put it on Drive and email the link."))
    }
}

/** Five short pages shown once, before the gallery. [again] is the replay inside the vault: vault pages only. */
class GuideScreen(app: MainActivity, private val again: Boolean = false) : Screen(app, again || Look.dark) {
    override val secret get() = again
    private val pages = if (again) listOf(2, 3, 4) else listOf(0, 1, 2, 3, 4)
    private var at = if (again) 0 else Look.guide.coerceIn(0, 4)
    private fun go(n: Int) { if (n !in pages.indices) return; at = n; if (!again) Look.guide = n; redraw() }
    private fun next() { when {
        at == pages.size - 1 -> if (again) app.pop() else { Look.guide = -1; app.goHome(); app.refresh() }
        pages[at] == 0 -> app.permit(newer.mediaPermissions() + "android.permission.ACCESS_MEDIA_LOCATION") { app.refresh(); go(at + 1) } // continues even when refused
        else -> go(at + 1) } }
    override fun back(): Boolean { if (at > 0) { go(at - 1); return true }; return false }

    private fun mark(id: Int): View = FrameLayout(app).apply { background = shape(if (ink.dark) 0xFF26345F.toInt() else 0xFFE4EAFF.toInt(), 18f); addView(k.icon(id, if (ink.dark) 0xFFB9C6FF.toInt() else 0xFF1F4BFF.toInt(), 26), FrameLayout.LayoutParams(26.dp(), 26.dp(), Gravity.CENTER)) }
    private fun num(n: Int) = k.text("$n", 18f, Font.heavy, -1).apply { gravity = Gravity.CENTER; background = shape(0xFF1F4BFF.toInt(), 28f) }
    private fun tip(v: View, a: String, b: String) = k.row(14, k.sized(v, 56, 56), k.wide(k.col(2, k.text(a, 17f, Font.heavy), k.text(b, 15f, Font.medium, ink.soft))))

    override fun build(): View {
        val p = pages[at]
        val art = when (p) {
            0 -> k.card(0, k.row(0, k.gap(), k.sized(AppIcon.view(app, 136), 136, 136), k.gap())).apply { gravity = Gravity.CENTER; minimumHeight = 300.dp() }
            1 -> k.card(22, tip(mark(R.drawable.ic_check), "Hold a photo", "Selects it. Then tap or drag to add more."), tip(mark(R.drawable.ic_share), "Share", "Encrypted to another phone, or through other apps."), tip(mark(R.drawable.ic_trash), "Delete", "Also leaves your phone storage. Stays in Trash for 60 days."))
            2 -> Practice(app)
            3 -> k.card(22, tip(num(1), "Open the vault", "Pull down on Photos and hold. Enter your PIN."), tip(num(2), "Tap Add photos and videos", "Choose what you want to hide."), tip(num(3), "Tap Allow", "Android asks before the original is removed."))
            else -> k.card(22, tip(mark(R.drawable.ic_lock), "Choose a 6-digit PIN", "Memory asks the first time you open the vault."), tip(mark(R.drawable.ic_doc), "Write the recovery code on paper", "Without it and your PIN, nobody can open the vault."), tip(mark(R.drawable.ic_warn), "Don't uninstall without a backup", "Uninstalling Memory deletes the vault."))
        }
        val (h, s) = when (p) { 0 -> "Welcome to Memory" to "Your photos stay on this phone, with no internet and no account. Next, Android asks to see your photos. Tap Allow."; 1 -> "The basics" to "Everything starts by holding a photo."; 2 -> "Your vault is hidden" to "No button shows it. Pull Photos all the way down and hold for 1 second. Try it here."
            3 -> "Hide a photo" to "Hidden photos leave the gallery and your other apps."; else -> "Keep your vault safe" to "Three things to remember before you start." }
        val b = FrameLayout(app).apply { addView(k.button(if (at < pages.size - 1) "Next" else if (again) "Done" else "Start using Memory", height = 58) { next() }, FILL, WRAP) }
        return page(k.row(0, if (at > 0 || again) k.round(R.drawable.ic_back, "Back") { if (at > 0) go(at - 1) else app.pop() } else k.sized(View(app), 48, 48), k.gap(), k.note("${at + 1} of ${pages.size}")), art, k.text(h, 32f, Font.heavy).apply { letterSpacing = -.03f }, k.text(s, 17f, Font.medium, ink.soft), bottom = b)
    }
}

/** A small Photos page where pulling down and holding can be tried. It does not open anything. */
class Practice(private val app: MainActivity) : FrameLayout(app) {
    private val k = Kit(app, Ink(true)); private val ring = Ring(app); private val hint = k.text("Pull further down", 15f, Font.heavy).apply { gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val sheet = LinearLayout(app); private val arrow = k.text("↓", 56f, Font.heavy, 0xFF101820.toInt()); private var y0 = 0f; private var done = false; private var far = false
    private val held = Runnable { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); finish() }
    init {
        background = shape(0xFF0B1016.toInt(), 28f); clipToOutline = true; minimumHeight = 330.dp()
        addView(ring, LayoutParams(FILL, 130.dp())); addView(hint, LayoutParams(FILL, WRAP).apply { topMargin = 128.dp() })
        sheet.apply { orientation = LinearLayout.VERTICAL; background = shape(0xFFE3E8EF.toInt(), 28f); setPadding(16.dp(), 18.dp(), 16.dp(), 16.dp()); addView(k.text("Photos", 24f, Font.heavy, 0xFF101820.toInt())); addView(View(app), LinearLayout.LayoutParams(1, 12.dp()))
            repeat(2) { r -> addView(LinearLayout(app).apply { repeat(3) { c -> addView(View(app).apply { background = shape(listOf(0xFF8FA6FF, 0xFFFFC53D, 0xFF5FAE9A, 0xFFE59C73, 0xFF6E7FA8, 0xFF9CC36B)[r * 3 + c].toInt(), 14f) }, LinearLayout.LayoutParams(0, 96.dp(), 1f).apply { setMargins(3.dp(), 3.dp(), 3.dp(), 3.dp()) }) } }) } }
        addView(sheet, LayoutParams(FILL, 330.dp()))
        addView(arrow.apply { gravity = Gravity.CENTER; background = shape(-1, 45f); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }, LayoutParams(90.dp(), 90.dp(), Gravity.CENTER))
        contentDescription = "Practice area. Pull down and hold for one second."
        accessibilityDelegate = object : AccessibilityDelegate() { override fun onInitializeAccessibilityNodeInfo(h: View, i: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(h, i); i.addAction(AccessibilityNodeInfo.ACTION_CLICK); i.isClickable = true }
            override fun performAccessibilityAction(h: View, a: Int, b: android.os.Bundle?): Boolean { if (a == AccessibilityNodeInfo.ACTION_CLICK) { finish(); return true }; return super.performAccessibilityAction(h, a, b) } }
    }
    private fun finish() { done = true; hint.text = "That is it. Tap Next."; sheet.translationY = 170 * density; ring.at = 1f; announceForAccessibility(hint.text) }
    override fun onInterceptTouchEvent(e: MotionEvent) = true
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (done) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { y0 = e.rawY; parent.requestDisallowInterceptTouchEvent(true); arrow.visibility = GONE }
            MotionEvent.ACTION_MOVE -> { val d = ((e.rawY - y0) * .8f).coerceIn(0f, 170 * density); sheet.translationY = d; val f = d > 125 * density; ring.at = if (f) 1f else d / (126 * density); if (f && !far) { hint.text = "Keep holding"; postDelayed(held, 1000) } else if (!f && far) { hint.text = "Pull further down"; removeCallbacks(held) }; far = f }
            else -> { removeCallbacks(held); far = false; arrow.visibility = VISIBLE; val d = sheet.translationY; animate(220) { sheet.translationY = d * (1 - it) }; ring.at = 0f; hint.text = "Pull further down" }
        }
        return true
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(held) }
}

class EncryptionScreen(app: MainActivity) : Screen(app) {
    override fun build(): View {
        val on = lib.db["auto"] == "1"; val tested = lib.db["tested.gallery"] == "1"; val backed = lib.db["backup.gallery"] != null
        val rows = lib.db.rows("space='gallery' AND state>0 AND trashed=0"); val waiting = rows.filter { it.state == 1 }; val ready = waiting.filter { it.backed > 0 }
        val folders = lib.items.filter { it.uri != null }.groupBy { it.path }.filter { it.key.isNotEmpty() }.entries.sortedByDescending { it.value.size }.take(15); val chosen = Jobs.folders(lib)
        return page(k.top("Encryption") { app.pop() },
            k.col(6, k.text("%,d".format(rows.size), 36f, Font.heavy, -1), k.text("photos and videos have an encrypted copy", 15f, Font.bold, -1), k.text("Large videos are encrypted while charging", 13f, Font.medium, 0xFFAEBAC7.toInt())).apply { background = shape(0xFF101820.toInt(), 26f); setPadding(18.dp(), 18.dp(), 18.dp(), 18.dp()) },
            if (!lib.gallery.exists) k.card(10, k.head("Set up the gallery lock"), k.note("Encrypted photos open with their own PIN when you start Memory. After originals are removed, other apps cannot see those photos."), k.button("Set up") { app.push(VaultSetup(app, lib.gallery) { app.toast("Now choose one test folder"); redraw() }) }) else null,
            if (lib.gallery.exists) k.card(0, k.switchLine("Encrypt new items", "In the folders below", on) { lib.db["auto"] = if (it) "1" else "0"; if (it) { Jobs.schedule(app); app.work("Encrypting", { t -> Jobs.encrypt(lib, true, t) }, { n -> app.toast(count(n, "item") + " encrypted. Originals are still there."); redraw() }) } else app.toast("Off. Nothing more is encrypted."); }) else null,
            if (lib.gallery.exists) k.head("Folders to encrypt") else null, if (lib.gallery.exists) k.note("Start with one test folder. If WhatsApp originals are removed, old photos may stop opening inside chats.") else null,
            if (lib.gallery.exists) k.card(0, *folders.map { (p, l) -> k.switchLine(p.trimEnd('/').substringAfterLast('/'), count(l.size, "item") + ", " + p.trimEnd('/'), p in chosen) { Jobs.folder(lib, p, it) } }.toTypedArray()) else null,
            if (rows.isNotEmpty()) k.head("Remove unencrypted originals") else null,
            if (rows.isNotEmpty()) k.card(10, step("Encrypted copies made", rows.isNotEmpty()), step("Backup made and checked", backed), step("Backup tested once", tested), k.note("Until all three are done, your originals stay where they are."),
                if (!backed || !tested || ready.size < waiting.size) k.button("Open backup", ink.line, ink.text) { app.push(BackupScreen(app, false)) } else null,
                if (backed && tested && ready.isNotEmpty()) k.button("Remove ${ready.size} originals", RED) { remove(ready) } else null) else null,
            if (rows.isNotEmpty()) k.button("Decrypt everything and put it back", ink.line, ink.text) { putBack() } else null)
    }
    private fun step(s: String, ok: Boolean) = k.row(12, k.icon(if (ok) R.drawable.ic_check else R.drawable.ic_close, if (ok) 0xFF0B7A4B.toInt() else ink.soft, 20), k.text(s, 15f, Font.bold))
    private fun remove(l: List<Row>) = app.confirm("Remove ${l.size} originals?", "Only items inside your checked backup are removed. They stay in Memory, behind your gallery PIN.", "Remove originals", true) {
        val by = lib.items.associateBy { it.uri.toString() }
        app.work("Checking copies", { t -> l.filterIndexed { n, r -> t.check(); t.show(n * 100 / l.size, ""); lib.sealed.item(r)?.let { i -> lib.input(i).use { Seal.copy(it, null) { t.check() } }.contentEquals(i.meta!!.sha) } == true && by[r.origin]?.let { lib.original(it.uri!!).use { s -> Seal.copy(s, null) { t.check() } }.contentEquals(lib.sealed.item(r)!!.meta!!.sha) } == true } }, { good ->
            app.deleteOriginals(good.map { android.net.Uri.parse(it.origin) }) { yes -> if (yes) { good.forEach { r -> by[r.origin]?.let { lib.sealed.done(r.id, it) } }; app.toast(count(good.size, "original") + " removed") } else app.toast("Nothing was removed"); app.refresh(); redraw() } })
    }
    private fun putBack() = app.confirm("Decrypt everything?", "Every encrypted gallery photo goes back to your phone's normal storage, visible to other apps. Automatic encryption turns off.", "Decrypt everything") { app.permit(arrayOf("android.permission.ACCESS_MEDIA_LOCATION")) {
        lib.db["auto"] = "0"
        app.work("Decrypting", { t -> val r = lib.db.rows("space='gallery' AND state>0"); r.forEachIndexed { n, x -> t.check(); if (x.state == 1) lib.sealed.erase(x.id) else lib.sealed.item(x)?.let { lib.sealed.restore(it, app.step(t, n, r.size)) } ?: throw java.io.IOException("Unlock your gallery first") }; r.size }, { n -> app.toast(count(n, "item") + " back in normal storage"); app.refresh(); redraw() }, { app.refresh(); redraw() }) } }
}
