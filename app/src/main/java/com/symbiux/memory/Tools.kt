package com.symbiux.memory

import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/** New photos that look like one event. Vault photos are never looked at. */
object Events {
    class Card(val items: List<Item>, val shots: List<Smart.Shot>, val guess: Smart.Guess, val name: String, val home: String)

    fun home(lib: Library): String = lib.scans.values.filter { it.city.isNotEmpty() }.groupingBy { it.city }.eachCount().maxByOrNull { it.value }?.key ?: ""

    /** One card per event from the last 30 days, not one per photo. */
    fun open(lib: Library): List<Card> {
        val since = System.currentTimeMillis() - 30 * Smart.DAY; val seen = lib.db.seenEvents()
        val fresh = lib.items.filter { it.taken > since && it.key !in seen && lib.scans.containsKey(it.key) && it.row == null && (it.path.startsWith("DCIM/Camera") || it.path.contains("Memory received")) }
        if (fresh.size < 6) return emptyList()
        val by = fresh.associateBy { it.key }; val home = home(lib); val lessons = lib.db.lessons()
        val shots = fresh.map { i -> val s = lib.scans[i.key]!!; Smart.Shot(i.key, i.taken, s.lat, s.lon, s.city, i.video) }
        // Still going on? Wait until an hour after the last photo
        return Smart.events(shots).filter { it.size >= 6 && System.currentTimeMillis() - it.last().time > 3600_000 }.sortedByDescending { it.last().time }.take(20).map { e ->
            val g = Smart.guess(e, home, lessons); val city = e.map { it.city }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            Card(e.mapNotNull { by[it.key] }, e, g, listOfNotNull(g.kind, city?.takeIf { it != home }, Days.name(e[0].time).let { d -> if (d == "Today" || d == "Yesterday") java.text.SimpleDateFormat("d MMMM", java.util.Locale.ENGLISH).format(e[0].time) else d }).joinToString(", "), home)
        }
    }
}

class OrganizeScreen(app: MainActivity) : Screen(app) {
    private var cards: List<Events.Card>? = null; private var kinds = HashMap<Events.Card, String>(); private var names = HashMap<Events.Card, String>(); private var open = 0
    override fun build(): View {
        val c = cards
        if (c == null) bg { val e = Events.open(lib); ui { cards = e; redraw() } }
        return page(k.top("New photos") { app.pop() }, when { c == null -> k.note("Looking for events…"); c.isEmpty() -> k.note("Everything is organized. New events appear here after you take photos."); else -> k.note(count(c.size, "event") + " found. Nothing moves until you agree.") },
            *(c ?: emptyList()).mapIndexed { n, e -> if (n == open) big(e) else small(e, n) }.toTypedArray())
    }
    private fun small(e: Events.Card, n: Int) = k.card(0, k.row(12, k.sized(k.cover(e.items[0], lib, 14f), 60, 60), k.wide(k.col(2, k.text("Looks like: " + e.guess.kind.lowercase(), 16f, Font.heavy), k.note("${Days.name(e.items.last().taken)}, ${e.items.size} items"))))).apply { setOnClickListener { open = n; redraw() } }
    private fun big(e: Events.Card): View {
        val kind = kinds[e] ?: e.guess.kind; val name = k.field(names[e] ?: e.name, "Album name").apply { background = shape(ink.card, 24f, ink.line, 2f) }
        val pics = LinearLayout(app).apply { e.items.take(4).forEachIndexed { i, x -> addView(Square(app).apply { addView(k.cover(x, lib, 14f), FILL, FILL) }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { if (i > 0) leftMargin = 6.dp() }) } }
        val choices = (listOf(e.guess.kind) + Smart.KINDS.filter { it != e.guess.kind }).chunked(3).map { r -> k.row(6, *r.map { x -> k.chip(x, x == kind) { names[e] = name.text.toString().replaceFirst(kind, x); kinds[e] = x; redraw() } }.toTypedArray()) }
        return k.card(12, k.note(Days.full(e.items.first().taken) + ", " + count(e.items.size, "item")), k.text("Looks like: " + kind.lowercase(), 22f, Font.heavy), pics, k.note("Why: " + e.guess.reason + ". This is a guess from time and place."), k.col(6, *choices.toTypedArray()), name,
            k.row(8, k.wide(k.button("Create album") {
                val n = name.text.toString().trim().ifEmpty { kind }; val id = Albums.create(lib, n, "main"); val keys = e.items.map { it.key }
                lib.db.put(id, keys); lib.db.seeEvent(keys); lib.db.addLesson(Smart.features(e.shots, e.home), kind) // remembered on this phone only
                next(e); app.toast("Album $n created") { lib.db.dropAlbum(id); app.toast("Album removed") }
            }), k.button("Not now", ink.line, ink.text) { lib.db.seeEvent(e.items.map { it.key }); next(e); app.toast("Left as they are") }))
    }
    private fun next(e: Events.Card) { cards = cards!!.filter { it !== e }; open = 0; redraw() }
}

class CleanScreen(app: MainActivity) : Screen(app) {
    private var tab = "Duplicates"; private var same: List<List<Item>>? = null; private var alike: List<List<Item>> = emptyList(); private var poor: List<Pair<Item, String>> = emptyList()
    private val marked = LinkedHashMap<String, Item>(); private var looking = false

    private fun look() { looking = true
        app.work("Looking for duplicates", { t ->
            val normal = lib.items.filter { it.uri != null }
            // Same size first, then compare the full contents: only byte-for-byte copies count as exact
            val sizes = normal.groupBy { it.size }.values.filter { it.size > 1 && it[0].size > 0 }; var n = 0; val total = sizes.sumOf { it.size }
            val exact = sizes.flatMap { g -> g.groupBy { i -> t.check(); t.show(++n * 90 / total.coerceAtLeast(1), i.name); try { Pairing.hex(app.contentResolver.openInputStream(i.uri!!)!!.use { Seal.copy(it, null) { t.check() } }) } catch (e: java.io.IOException) { if (t.stop) throw e; i.key } }.values.filter { it.size > 1 } }.map { g -> g.sortedBy { it.taken * 2 + if (it.path.startsWith("DCIM/Camera")) 0 else 1 } }
            val copies = exact.flatMap { it.drop(1) }.map { it.key }.toSet()
            val groups = ArrayList<List<Item>>(); val photos = normal.filter { !it.video && it.key !in copies && lib.scans[it.key]?.print?.let { p -> p != 0L } == true }.sortedBy { it.taken }; var run = ArrayList<Item>()
            fun close() { if (run.size > 1) groups += run.sortedByDescending { lib.scans[it.key]!!.q.score }; run = ArrayList() }
            for (i in photos) { if (run.isNotEmpty() && (i.taken - run.last().taken > 120_000 || Smart.distance(lib.scans[i.key]!!.print, lib.scans[run.last().key]!!.print) > 9)) close(); run.add(i) }; close()
            Triple(exact, groups.takeLast(60).reversed(), normal.filter { !it.video }.mapNotNull { i -> lib.scans[i.key]?.q?.problem()?.let { p -> i to p } }.take(300))
        }, { (a, b, c) -> same = a; alike = b; poor = c; marked.clear(); a.forEach { g -> g.drop(1).forEach { marked[it.key] = it } }; redraw() }, { same = emptyList(); redraw() }) }

    override fun shown() { if (same == null && !looking) look() }

    override fun build(): View {
        val list = marked.values.toList()
        val bar = if (list.isEmpty()) null else FrameLayout(app).apply { addView(k.button("Move ${list.size} to Trash (${megabytes(list.sumOf { it.size })})", ink.bar) { app.trash(list) { marked.clear(); same = null; looking = false; app.refresh(); app.pop() } }, FILL, WRAP) }
        return page(k.top("Clean up") { app.pop() }, k.choose(listOf("Duplicates", "Blurry or poor"), tab) { tab = it; marked.clear(); if (it == "Duplicates") same.orEmpty().forEach { g -> g.drop(1).forEach { i -> marked[i.key] = i } }; redraw() },
            *(if (same == null) listOf(k.note("Looking…")) else if (tab == "Duplicates") dupes() else poorOnes()).toTypedArray(), bottom = bar)
    }

    private fun dupes(): List<View> = listOf(k.card(0, k.switchLine("Clean exact copies by itself", "Keeps one. Asks Android before deleting.", lib.db["autoclean"] == "1") { lib.db["autoclean"] = if (it) "1" else "0"; app.toast(if (it) "On. Memory asks when copies are found." else "Off") })) +
        (if (same!!.isEmpty() && alike.isEmpty()) listOf(k.note("No duplicates found.")) else emptyList()) +
        same!!.take(100).map { g -> k.col(8, k.row(8, k.wide(k.head(if (g[0].video) "${g.size} same videos" else "${g.size} same photos")), k.note("Exact copies")), tiles(g, false)) } +
        alike.map { g -> k.col(8, k.row(8, k.wide(k.head("${g.size} similar shots")), k.note("You choose")), tiles(g, true)) }

    private fun tiles(g: List<Item>, similar: Boolean): View = k.col(6, *g.chunked(3).map { r -> LinearLayout(app).apply { (0..2).forEach { n -> addView(r.getOrNull(n)?.let { i -> tile(i, g, similar && i === g[0]) } ?: View(app), LinearLayout.LayoutParams(0, WRAP, 1f).apply { if (n > 0) leftMargin = 6.dp() }) } } }.toTypedArray())
    private fun tile(i: Item, g: List<Item>, best: Boolean): View = Square(app).apply {
        val off = i.key in marked
        addView(k.cover(i, lib).apply { alpha = if (off) .45f else 1f }, FILL, FILL)
        addView(k.text(if (off) "Delete" else if (best) "Best, keep" else "Keep", 11f, Font.heavy, -1).apply { background = shape(if (off) RED else 0xFF0B7A4B.toInt(), 10f); setPadding(8.dp(), 4.dp(), 8.dp(), 4.dp()) }, FrameLayout.LayoutParams(WRAP, WRAP, android.view.Gravity.BOTTOM).apply { setMargins(6.dp(), 0, 0, 6.dp()) })
        contentDescription = (if (off) "Will be deleted: " else "Kept: ") + i.name + ", " + i.path
        setOnClickListener { if (off) marked.remove(i.key) else if (g.count { it.key !in marked } <= 1) return@setOnClickListener app.toast("At least one copy is always kept") else marked[i.key] = i; redraw() }
        setOnLongClickListener { app.push(ViewerScreen(app, { g }, i, null, false)); true }
    }

    private fun poorOnes(): List<View> = if (poor.isEmpty()) listOf(k.note("No poor photos found.")) else listOf<View>(k.note("Suggestions only. Nothing is deleted by itself.")) + poor.map { (i, why) ->
        k.card(0, k.row(12, k.sized(k.cover(i, lib, 14f), 72, 72).apply { setOnClickListener { app.push(ViewerScreen(app, { listOf(i) }, i, null, false)) } }, k.wide(k.col(2, k.text(why, 16f, Font.heavy), k.note(Days.name(i.taken)))),
            if (why != "Blurry") k.button("Improve", height = 44) { app.push(PhotoEditor(app, i, false)) } else null, k.button(if (i.key in marked) "Marked" else "Delete", if (i.key in marked) RED else ink.line, if (i.key in marked) -1 else ink.text, 44) { if (marked.remove(i.key) == null) marked[i.key] = i; redraw() }))
    }
}

class TrashScreen(app: MainActivity, override val secret: Boolean) : Screen(app, secret || Look.dark) {
    private lateinit var grid: GridView; private lateinit var bar: LinearLayout; private lateinit var empty: View; private var clock = 0L
    override fun build(): View {
        val f = FrameLayout(app).apply { setBackgroundColor(ink.back) }; clock = lib.clock()
        grid = GridView(app, lib, ink, 3); bar = LinearLayout(app); empty = k.note("Trash is empty.")
        grid.caption = { i -> val d = Smart.daysLeft(i.row!!.trashed, clock); (if (d == 1) "1 day left" else "$d days left") to if (d <= 7) (if (ink.dark) 0xFFFF9BAA.toInt() else RED) else ink.soft }
        grid.onSelection = { buttons() }; grid.onOpen = { i -> grid.selected.clear(); app.push(ViewerPeek(app, i, secret)) }
        f.addView(grid, FILL, FILL); f.addView(bar, FrameLayout.LayoutParams(FILL, WRAP, android.view.Gravity.BOTTOM)); newer.edges(f) { _, t, _, b -> grid.topSpace = t + 8.dp(); grid.bottomSpace = b + 100.dp(); bar.setPadding(16.dp(), 0, 16.dp(), b + 16.dp()) }
        grid.header = k.col(10, k.top("Trash") { app.pop() }, k.note("These are already removed from phone storage and kept encrypted here. Each one is deleted permanently after 60 days."), empty).apply { setPadding(16.dp(), 8.dp(), 16.dp(), 8.dp()) }
        return f
    }
    override fun shown() { bg { val l = lib.sealed.trash(secret); ui { empty.visibility = if (l.isEmpty()) View.VISIBLE else View.GONE; grid.show(if (l.isEmpty()) emptyList() else listOf(Group("t", "", "", l)), true); buttons() } } }
    private fun buttons() {
        bar.removeAllViews(); if (grid.items().isEmpty()) return
        val list = grid.chosen().ifEmpty { grid.items() }; val all = !grid.selecting
        bar.addView(k.row(8, k.wide(k.button(if (all) "Restore all" else "Restore ${list.size}") { restore(list) }), k.wide(k.button(if (all) "Empty Trash" else "Delete ${list.size}", RED) { app.confirm("Delete permanently?", count(list.size, "item") + " will be gone for good. This cannot be undone.", "Delete permanently", true) { app.work("Deleting", { list.forEach { lib.sealed.erase(it.row!!.id) } }, { grid.clear(); shown(); app.toast("Deleted permanently") }) } })), FILL, WRAP)
    }
    private fun restore(l: List<Item>) = app.permit(arrayOf("android.permission.ACCESS_MEDIA_LOCATION")) { app.work("Restoring", { t -> l.forEachIndexed { n, i -> t.check(); if (i.row!!.space == "device") lib.sealed.restore(i, app.step(t, n, l.size)) else lib.db.trash(i.row.id, 0) } }, { grid.clear(); shown(); app.refresh(); app.toast(count(l.size, "item") + " restored") }, { shown(); app.refresh() }) }
    override fun back(): Boolean { if (grid.selecting) { grid.clear(); return true }; return false }
}

/** A simple look at one item in the Trash. */
class ViewerPeek(app: MainActivity, private val i: Item, override val secret: Boolean) : Screen(app, true) {
    override fun build(): View { val s = PhotoStage(app); s.current = lib.thumbs.ready(i); s.onClose = { app.pop() }; bg { val b = lib.picture(i, 2000); ui { s.current = b } }
        return FrameLayout(app).apply { addView(s, FILL, FILL); addView(k.round(R.drawable.ic_back, "Back", 0xFF1C2530.toInt()) { app.pop() }, FrameLayout.LayoutParams(48.dp(), 48.dp()).apply { leftMargin = 16.dp() }); val b = getChildAt(1); newer.edges(this) { _, t, _, _ -> (b.layoutParams as FrameLayout.LayoutParams).topMargin = t + 10.dp(); b.requestLayout() } } }
}
