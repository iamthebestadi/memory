package com.symbiux.memory

import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** "Today", "Yesterday" or a date. */
object Days {
    private val day = SimpleDateFormat("d MMMM", Locale.ENGLISH); private val year = SimpleDateFormat("d MMMM yyyy", Locale.ENGLISH)
    fun key(t: Long): Int { val c = Calendar.getInstance().apply { timeInMillis = t }; return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR) }
    fun name(t: Long): String {
        val now = System.currentTimeMillis(); val k = key(t)
        return when { k == key(now) -> "Today"; k == key(now - 86_400_000) -> "Yesterday"; k / 1000 == key(now) / 1000 -> day.format(Date(t)); else -> year.format(Date(t)) }
    }
    fun full(t: Long): String = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.ENGLISH).format(Date(t))
}

/**
 * A grid with the shared selection bars: hold a photo, then Select all, Date / Location,
 * All / Photos / Videos and the actions appear. Used by Photos, albums and the vault.
 */
class PhotoArea(private val s: Screen, private val source: () -> List<Item>, private val album: Long? = null, private val extra: ((List<Item>) -> View?)? = null) {
    private val app = s.app; private val lib = s.lib; private val k = s.k; private val ink = s.ink
    val grid = GridView(app, lib, ink, Look.columns).apply { featured = album == null && !s.secret }
    val box = FrameLayout(app)
    private val topBar = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(ink.back); visibility = View.GONE; isClickable = true }
    private val low = LinearLayout(app).apply { background = shape(if (ink.dark) 0xFF26313E.toInt() else 0xFF101820.toInt(), 30f); setPadding(6.dp(), 6.dp(), 6.dp(), 6.dp()); elevation = 8 * density; visibility = View.GONE; isClickable = true }
    var byPlace = false; var kind = "All"; var search = ""
    var bars: (Boolean) -> Unit = {}
    private var edges = intArrayOf(0, 0, 0, 0); var foot = 100

    init {
        box.setBackgroundColor(ink.back); box.addView(grid, FILL, FILL); box.addView(topBar, FrameLayout.LayoutParams(FILL, WRAP, Gravity.TOP))
        box.addView(low, FrameLayout.LayoutParams(FILL, WRAP, Gravity.BOTTOM).apply { setMargins(16.dp(), 0, 16.dp(), 20.dp()) })
        newer.edges(box) { l, t, r, b -> edges = intArrayOf(l, t, r, b); space() }
        grid.onSelection = { selection() }
        grid.onOpen = { i -> app.push(ViewerScreen(app, { list() }, i, grid, s.secret)) }
    }
    private fun space() { grid.setPadding(0, 0, 0, 0); grid.topSpace = edges[1] + 8.dp(); grid.bottomSpace = edges[3] + foot.dp(); topBar.setPadding(16.dp(), edges[1] + 8.dp(), 16.dp(), 8.dp()); (low.layoutParams as FrameLayout.LayoutParams).bottomMargin = edges[3] + 20.dp() }
    val bottomEdge get() = edges[3]

    private var shownList = emptyList<Item>()
    fun list() = shownList

    fun refresh(animated: Boolean = false) {
        grid.columns(Look.columns)
        val all = source(); val find = search.trim().lowercase()
        shownList = all.filter { i -> (kind == "All" || kind == "Photos" && !i.video || kind == "Videos" && i.video || kind == "Favourites" && i.key in lib.favourites) && (find.isEmpty() || find in i.name.lowercase() || find in lib.city(i).lowercase()) }
        val groups = if (byPlace) shownList.groupBy { lib.city(it) }.entries.sortedWith(compareBy({ it.key.isEmpty() }, { -it.value.size })).map { Group(it.key, it.key.ifEmpty { "No location" }, count(it.value.size, "item"), it.value) }
        else shownList.groupBy { Days.key(it.taken) }.values.map { g -> Group("${Days.key(g[0].taken)}", Days.name(g[0].taken), if (Look.places) g.map { lib.city(it) }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: "" else "", g) }
        shownList = groups.flatMap { it.items }
        grid.show(groups, animated)
    }

    private fun selection() {
        val on = grid.selecting; val list = if (on) grid.chosen() else emptyList()
        topBar.visibility = if (on) View.VISIBLE else View.GONE; low.visibility = topBar.visibility; bars(on)
        if (!on) return
        topBar.removeAllViews(); low.removeAllViews()
        val videos = list.count { it.video }
        val sub = listOfNotNull((list.size - videos).takeIf { it > 0 }?.let { count(it, "photo") }, videos.takeIf { it > 0 }?.let { count(it, "video") }, megabytes(list.sumOf { it.size })).joinToString(", ")
        topBar.addView(k.row(12, k.round(R.drawable.ic_close, "Stop selecting") { grid.clear() }, k.wide(k.col(2, k.text("${list.size} selected", 20f, Font.heavy), k.note(sub))), k.link(if (list.size == shownList.size) "Unselect all" else "Select all") { grid.selectAll() }))
        fun keep(f: () -> Unit) { f(); refresh() }
        topBar.addView(k.row(10, k.sized(k.choose(listOf("Date", "Location"), if (byPlace) "Location" else "Date") { keep { byPlace = it == "Location" } }, 158, -2), k.wide(k.choose(listOf("All", "Photos", "Videos"), if (kind == "Favourites") "All" else kind) { keep { kind = it } })), LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = 10.dp() })
        fun act(icon: Int, label: String, f: (View) -> Unit) = low.addView(LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; minimumHeight = 60.dp(); background = press(0, 24f)
            addView(k.icon(icon, -1)); addView(k.text(label, 12f, Font.bold, -1).apply { maxLines = 1 }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = 5.dp() }); setOnClickListener { f(this) }; contentDescription = label
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        act(R.drawable.ic_share, "Share") { app.share(list, it) }
        if (s.secret) act(R.drawable.ic_undo, "Restore") { (s as? VaultScreen)?.restore(list) { done() } } else act(R.drawable.ic_plus, "Album") { app.addToAlbum(list) { done() } }
        if (album != null) act(R.drawable.ic_close, "Take out") { lib.db.take(album, list.map { it.key }); done(); app.toast(count(list.size, "item") + " taken out. They stay in Photos.") { lib.db.put(album, list.map { it.key }); refresh() } }
        else if (s.secret) act(R.drawable.ic_plus, "Album") { app.addToAlbum(list) { done() } }
        else act(R.drawable.ic_heart, "Favourite") { val add = list.any { it.key !in lib.favourites }; lib.setFavourite(list, add); done(); app.toast(if (add) "Added to Favourites" else "Removed from Favourites") { lib.setFavourite(list, !add) } }
        act(R.drawable.ic_trash, "Delete") { app.trash(list) { val keys = list.map { it.key }.toSet(); grid.shrink(keys) { grid.clear(); app.refresh() } } }
    }
    private fun done() { grid.clear(); refresh() }
    fun back(): Boolean { if (grid.selecting) { grid.clear(); return true }; return false }
}

/** The ring shown behind Photos while pulling down to open the hidden vault. */
class Ring(app: MainActivity) : View(app) {
    var at = 0f; set(v) { field = v; if (v >= 1f && full == 0L) full = System.currentTimeMillis() else if (v < 1f) full = 0; invalidate() }
    private var full = 0L; private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val lock = app.getDrawable(R.drawable.ic_lock)!!.mutate()
    override fun onDraw(k: Canvas) {
        if (at < .35f) return
        k.drawColor(0xFF0B1016.toInt()); val x = width / 2f; val y = height / 2f + 14 * density; val r = 34 * density
        p.style = Paint.Style.STROKE; p.strokeWidth = 6 * density; p.strokeCap = Paint.Cap.ROUND; p.color = 0xFF33404F.toInt(); k.drawCircle(x, y, r, p)
        if (full > 0) { p.color = 0xFF8FA6FF.toInt(); k.drawArc(x - r, y - r, x + r, y + r, -90f, 360 * ((System.currentTimeMillis() - full) / 1000f).coerceAtMost(1f), false, p); postInvalidateOnAnimation() }
        val s = 11.dp(); lock.setBounds(x.toInt() - s, y.toInt() - s, x.toInt() + s, y.toInt() + s); lock.draw(k)
    }
}

class HomeScreen(app: MainActivity) : Screen(app) {
    override val rebuilds = true
    private var tab = "Photos"
    private lateinit var area: PhotoArea
    private lateinit var holder: FrameLayout
    private lateinit var barBox: FrameLayout
    private var kind = "All"; private var search: String? = null
    private var events = 0; private var eventText = ""; private var eventCover: Item? = null

    override fun build(): View {
        val all = FrameLayout(app); val ring = Ring(app); holder = FrameLayout(app)
        area = PhotoArea(this, { lib.items }).apply {
            box.setBackgroundColor(0); grid.setBackgroundColor(0)
            grid.onPull = { app.push(if (lib.vault.exists) LockScreen(app, lib.vault) { app.pop(); app.push(VaultScreen(app)) } else VaultSetup(app)) }
            grid.pulling = { ring.at = it; ring.visibility = if (it > 0) View.VISIBLE else View.GONE }
            bars = { on -> barBox.visibility = if (on) View.GONE else View.VISIBLE }
        }
        barBox = FrameLayout(app); ring.visibility = View.GONE
        all.setBackgroundColor(ink.back); all.addView(ring, FrameLayout.LayoutParams(FILL, 190.dp())); all.addView(holder, FILL, FILL); all.addView(barBox, FrameLayout.LayoutParams(FILL, WRAP, Gravity.BOTTOM))
        newer.edges(all) { _, _, _, b -> barBox.setPadding(0, 0, 0, b + 20.dp()) }
        open(tab)
        return all
    }

    private fun open(t: String) {
        tab = t; holder.removeAllViews()
        when (t) { "Photos" -> holder.addView(area.box, FILL, FILL); "Albums" -> holder.addView(albums(), FILL, FILL); else -> holder.addView(sharing(), FILL, FILL) }
        barBox.removeAllViews()
        val b = k.choose(listOf("Photos", "Albums", "Share"), t, ink.bar, -1, 0xFF101820.toInt()) { if (it != tab) { open(it); shown() } else if (it == "Photos") area.grid.toTop() }
        (b as LinearLayout).apply { setPadding(6.dp(), 6.dp(), 6.dp(), 6.dp()); background = shape(ink.bar, 32f); elevation = 8 * density; for (i in 0 until childCount) (getChildAt(i) as android.widget.TextView).let { it.minHeight = 52.dp(); if (!it.isSelected) it.setTextColor(-1); it.background = press(if (it.isSelected) -1 else 0, 26f) } }
        barBox.addView(b, FrameLayout.LayoutParams(300.dp(), WRAP, Gravity.CENTER))
        holder.requestApplyInsets()
    }

    override fun back(): Boolean { if (area.back()) return true; if (search != null) { search = null; shown(); return true }; if (tab != "Photos") { open("Photos"); shown(); return true }; return false }

    override fun shown() {
        if (tab == "Photos") { area.kind = if (area.grid.selecting) area.kind else kind; area.search = search ?: ""; if (!area.grid.selecting) header(); area.refresh(true) }
        else if (tab == "Albums") { holder.removeAllViews(); holder.addView(albums(), FILL, FILL); holder.requestApplyInsets() }
        findEvents()
    }

    private fun header() {
        val items = lib.items
        val head = k.row(8, k.wide(k.title("Photos")), k.round(R.drawable.ic_search, "Search") { search = if (search == null) "" else null; shown() }, k.round(R.drawable.ic_sliders, "Settings") { app.push(SettingsScreen(app)) })
        val find = search?.let { q -> k.field(q, "Name or city").apply { addTextChangedListener(object : android.text.TextWatcher { override fun beforeTextChanged(a: CharSequence, b: Int, c: Int, d: Int) = Unit; override fun onTextChanged(a: CharSequence, b: Int, c: Int, d: Int) = Unit
            override fun afterTextChanged(e: android.text.Editable) { search = e.toString(); area.search = search!!; area.refresh() } }); post { requestFocus(); setSelection(text.length); app.keyboard(true, this) } } }
        val chips = k.side(k.row(8, *listOf("All" to items.size, "Photos" to items.count { !it.video }, "Videos" to items.count { it.video }, "Favourites" to items.count { it.key in lib.favourites }).map { (n, c) ->
            k.text("$n  ${"%,d".format(c)}", 14f, Font.bold, if (n == kind) -1 else ink.text).apply { gravity = Gravity.CENTER; minHeight = 48.dp(); setPadding(18.dp(), 0, 18.dp(), 0); background = press(if (n == kind) Look.accent else ink.card, 24f); isSelected = n == kind; setOnClickListener { kind = n; shown() } }
        }.toTypedArray()))
        val note = when {
            !lib.canRead() -> notice("Memory cannot see your photos yet", "Allow access to show them here.", "Allow") { app.permit(newer.mediaPermissions() + "android.permission.ACCESS_MEDIA_LOCATION") { if (!lib.canRead()) app.startActivity(Intent("android.settings.APPLICATION_DETAILS_SETTINGS", android.net.Uri.parse("package:" + app.packageName))); app.refresh() } }
            newer.partial(app) -> notice("Only some photos are shown", "You allowed selected photos only.", "Change") { asked() }
            items.isEmpty() -> notice("No photos yet", "Photos and videos on this phone appear here.", null) {}
            events > 0 && kind == "All" && search == null -> k.card(0, k.row(12, k.sized(k.cover(eventCover, lib, 14f), 56, 56), k.wide(k.col(2, k.text("$events new " + if (events == 1) "event" else "events", 16f, Font.heavy), k.note(eventText))), k.button("Organize", height = 44) { app.push(OrganizeScreen(app)) })).apply { setPadding(8.dp(), 8.dp(), 14.dp(), 8.dp()) }
            else -> null
        }
        area.grid.header = k.col(14, head, find, chips, note).apply { setPadding(16.dp(), 8.dp(), 16.dp(), 6.dp()) }
    }
    private fun asked() { app.asking = true; app.requestPermissions(newer.mediaPermissions(), 5) }
    private fun notice(t: String, s: String, b: String?, f: () -> Unit) = k.card(0, k.row(12, k.wide(k.col(2, k.text(t, 16f, Font.heavy), k.note(s))), b?.let { k.button(it, height = 44, f = f) }))

    private fun findEvents() {
        bg {
            val e = Events.open(lib)
            ui { val n = e.size; if (n != events) { events = n; eventCover = e.firstOrNull()?.items?.first(); eventText = e.firstOrNull()?.let { "Looks like: ${it.guess.kind.lowercase()}" } ?: ""; if (tab == "Photos" && !area.grid.selecting && search == null) header() } }
        }
    }

    // ---- Albums ----

    private fun tile(name: String, items: List<Item>, open: () -> Unit, hold: (() -> Unit)? = null): View = k.col(6, Square(app).apply { addView(k.cover(items.firstOrNull(), lib), FILL, FILL) }, k.col(1, k.text(name, 15f, Font.bold).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, k.text("%,d".format(items.size), 13f, Font.medium, ink.soft))).apply { setOnClickListener { open() }; if (hold != null) setOnLongClickListener { hold(); true }; contentDescription = "$name, ${items.size} items" }
    private fun rows(n: Int, v: List<View>) = k.col(16, *v.chunked(n).map { r -> LinearLayout(app).apply { (0 until n).forEach { i -> addView(r.getOrNull(i) ?: View(app), LinearLayout.LayoutParams(0, WRAP, 1f).apply { if (i > 0) leftMargin = 10.dp() }) } } }.toTypedArray())

    private fun albums(): View {
        val it = lib.items
        val auto = listOf("Camera" to it.filter { i -> i.path.startsWith("DCIM/Camera") }, "Screenshots" to it.filter { i -> "screenshot" in i.path.lowercase() || i.name.startsWith("Screenshot") }, "Screen recordings" to it.filter { i -> i.video && ("screenrecord" in (i.path + i.name).lowercase().replace(" ", "").replace("_", "")) },
            "WhatsApp" to it.filter { i -> "whatsapp" in i.path.lowercase() }, "Downloads" to it.filter { i -> i.path.startsWith("Download") }, "Large videos" to it.filter { i -> i.video && i.size > 200L shl 20 }.sortedByDescending { i -> i.size },
            "Documents" to it.filter { i -> lib.scans[i.key]?.q?.paper == true && i.key !in notPaper() }).filter { p -> p.second.isNotEmpty() }
        val places = it.filter { i -> lib.city(i).isNotEmpty() }
        val mine = lib.db.albums("main").map { a -> a to lib.db.members(a.id).let { m -> it.filter { i -> i.key in m } } }
        return page(
            k.row(8, k.wide(k.title("Albums")), k.round(R.drawable.ic_plus, "New album", Look.accent, -1) { app.input("New album", "", "Album name", "Create") { n -> Albums.create(lib, n, "main"); shown(); app.toast("$n created. Hold photos to add them.") } }),
            k.head("Sorted for you"), if (auto.isEmpty() && places.isEmpty()) k.note("Albums appear here when Memory has found your photos.") else null,
            rows(3, auto.map { (n, l) -> tile(n, l, { app.push(AlbumScreen(app, n, null) { albumItems(n) }) }) } + if (places.isEmpty()) emptyList() else listOf(tile("Places", places, { app.push(AlbumScreen(app, "Places", null, true) { lib.items.filter { i -> lib.city(i).isNotEmpty() } }) }))),
            k.head("My albums"), if (mine.isEmpty()) k.note("Tap + to make your first album.") else null,
            rows(2, mine.map { (a, l) -> tile(a.name, l, { app.push(AlbumScreen(app, a.name, a.id) { lib.db.members(a.id).let { m -> lib.items.filter { i -> i.key in m } } }) }, { edit(a, mine.map { m -> m.first }) }) }),
            if (mine.isNotEmpty()) k.note("Hold an album to rename, move or delete it.") else null, View(app).apply { minimumHeight = 90.dp() })
    }
    private fun notPaper() = (lib.db["notpaper"] ?: "").split(",").toSet()
    private fun albumItems(n: String): List<Item> = lib.items.let { it2 -> when (n) {
        "Camera" -> it2.filter { it.path.startsWith("DCIM/Camera") }; "Screenshots" -> it2.filter { "screenshot" in it.path.lowercase() || it.name.startsWith("Screenshot") }
        "Screen recordings" -> it2.filter { it.video && ("screenrecord" in (it.path + it.name).lowercase().replace(" ", "").replace("_", "")) }; "WhatsApp" -> it2.filter { "whatsapp" in it.path.lowercase() }
        "Downloads" -> it2.filter { it.path.startsWith("Download") }; "Large videos" -> it2.filter { it.video && it.size > 200L shl 20 }
        else -> it2.filter { lib.scans[it.key]?.q?.paper == true && it.key !in notPaper() } } }

    private fun edit(a: Db.Album, all: List<Db.Album>) = app.sheet { col(4, text(a.name, 22f, Font.heavy),
        line(R.drawable.ic_edit, "Rename", null) { app.closeOver(); app.input("Rename album", a.name, "Album name", "Save") { Albums.rename(lib, a, it); shown(); app.toast("Album renamed") } },
        line(R.drawable.ic_up, "Move to the front", null) { app.closeOver(); lib.db.sortAlbums(listOf(a.id) + all.map { it.id }.filter { it != a.id }); shown(); app.toast("Album moved") },
        line(R.drawable.ic_trash, "Delete album", "Its photos stay in Photos") { app.closeOver(); val m = lib.db.members(a.id); lib.db.dropAlbum(a.id); shown(); app.toast("Album deleted. Photos kept.") { lib.db.put(Albums.create(lib, a.name, "main"), m); shown() } }) }

    // ---- Share tab ----

    private fun sharing() = page(k.title("Share"),
        k.card(4, k.line(R.drawable.ic_photo, "Choose photos and videos", "Hold a photo in Photos, then tap Share") { open("Photos"); shown() }),
        k.head("From another phone"), k.card(12, k.text("Receive photos from a phone that has Memory. They arrive encrypted, without internet.", 15f), k.button("Receive on this phone") { app.push(ReceiveScreen(app)) }),
        k.head("Memory itself"), k.card(0, k.line(R.drawable.ic_phone, "Share this app", "Send Memory to another phone") { app.push(ShareAppScreen(app)) }), View(app).apply { minimumHeight = 90.dp() })
}

class AlbumScreen(app: MainActivity, private val name: String, private val id: Long?, private val place: Boolean = false, private val source: () -> List<Item>) : Screen(app) {
    private lateinit var area: PhotoArea
    override fun build(): View { area = PhotoArea(this, source, id).apply { byPlace = place; foot = 100 }; area.grid.header = k.col(0, k.top(name) { app.pop() }).apply { setPadding(16.dp(), 8.dp(), 16.dp(), 8.dp()) }; return area.box }
    override fun shown() = area.refresh(true)
    override fun back() = area.back()
}
