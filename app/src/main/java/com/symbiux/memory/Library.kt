package com.symbiux.memory

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

val mainThread = Handler(Looper.getMainLooper())
fun ui(f: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) f() else mainThread.post(f) }
private val pool = Executors.newFixedThreadPool(3)
/** Runs work away from the screen, so the app never freezes. */
fun bg(f: () -> Unit) { pool.execute { try { f() } catch (e: Exception) { android.util.Log.w("Memory", "Background step failed: ${e.javaClass.simpleName}") } } }

/** A photo or video on screen. [uri] is set for normal files, [row] for encrypted ones. */
class Item(
    val key: String, val video: Boolean, val name: String, val taken: Long, val modified: Long, val size: Long, val w: Int, val h: Int,
    val duration: Long, val path: String, val mime: String, val uri: Uri?, val row: Row? = null, val meta: Meta? = null
) {
    val gif get() = mime == "image/gif"
}

/** Long work with progress and a Cancel button. */
class Task { @Volatile var stop = false; @Volatile var show: (Int, String) -> Unit = { _, _ -> }
    fun check() { if (stop) throw IOException("Cancelled") } }

/** All photos and videos: the normal ones from Android, the encrypted ones from Memory's own storage. */
class Library(val ctx: Context) {
    val db = Db.open(ctx)
    val device = Space(ctx, "device").apply { openDevice() }
    val gallery = Space(ctx, "gallery")
    val vault = Space(ctx, "vault")
    fun space(name: String) = when (name) { "vault" -> vault; "gallery" -> gallery; else -> device }

    @Volatile var items: List<Item> = emptyList()
    @Volatile var favourites = db.favourites()
    @Volatile var scans = db.scans()
    val listeners = LinkedHashSet<() -> Unit>()
    val sealed = Sealed(this)
    val thumbs = Thumbs(this)
    private val resolver = ctx.contentResolver
    private var loading = false; private var again = false

    init {
        resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, watcher())
        resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, watcher())
    }
    private val reload = Runnable { load() }
    private fun watcher() = object : ContentObserver(mainThread) {
        override fun onChange(self: Boolean) { mainThread.removeCallbacks(reload); mainThread.postDelayed(reload, 600) }
    }

    fun canRead() = newer.mediaPermissions().any { ctx.checkSelfPermission(it) == 0 }

    /** Reads the list again in the background, then tells the screens. */
    fun load(then: () -> Unit = {}) {
        if (loading) { again = true; return }
        loading = true
        bg {
            val all = try { read() } catch (e: Exception) { items }
            val fav = db.favourites()
            ui {
                items = all; favourites = fav; loading = false
                listeners.toList().forEach { it() }; then()
                if (again) { again = false; load() }
            }
        }
    }

    private fun read(): List<Item> {
        val out = ArrayList<Item>()
        if (canRead()) {
            val table = MediaStore.Files.getContentUri("external")
            val cols = arrayOf("_id", "media_type", "_display_name", "datetaken", "date_modified", "_size", "width", "height", "duration", "relative_path", "mime_type")
            resolver.query(table, cols, "media_type IN (1,3)", null, null)?.use { c ->
                while (c.moveToNext()) {
                    val video = c.getInt(1) == 3; val id = c.getLong(0); val modified = c.getLong(4) * 1000
                    out.add(Item("m:$id", video, c.getString(2) ?: "", c.getLong(3).takeIf { it > 0 } ?: modified, modified, c.getLong(5), c.getInt(6), c.getInt(7),
                        c.getLong(8), c.getString(9) ?: "", c.getString(10) ?: "", ContentUris.withAppendedId(if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)))
                }
            }
        }
        // Encrypted gallery items appear among the others once the gallery is unlocked
        if (gallery.open) out += sealed.items("gallery", false)
        out.sortByDescending { it.taken }
        return out
    }

    /** The untouched original bytes. Refuses to continue if Android would remove the photo's location. */
    fun original(uri: Uri): InputStream {
        val whole = if (ctx.checkSelfPermission("android.permission.ACCESS_MEDIA_LOCATION") == 0) newer.requireOriginal(uri) else throw IOException("Allow access to photo locations first, so nothing is lost")
        return resolver.openInputStream(whole) ?: throw IOException("The file cannot be opened")
    }

    fun input(i: Item): InputStream = if (i.uri != null) resolver.openInputStream(i.uri) ?: throw IOException("The file cannot be opened") else sealed.input(i.row!!.id, i.meta!!)

    /** Decodes a picture, turned the right way up, no larger than [max] pixels on its longer side. */
    fun picture(i: Item, max: Int): Bitmap = when {
        i.video -> frame(i, max)
        i.uri != null -> newer.decode(resolver, i.uri, max)
        else -> newer.decode(ByteBuffer.wrap(sealed.input(i.row!!.id, i.meta!!).use { it.readBytes() }), max)
    }

    private fun frame(i: Item, max: Int): Bitmap {
        val r = MediaMetadataRetriever()
        try {
            if (i.uri != null) r.setDataSource(ctx, i.uri) else r.setDataSource(VideoBytes(sealed.channel(i.row!!.id, i.meta!!)))
            val b = r.getFrameAtTime(0) ?: throw IOException("No picture in this video")
            val s = minOf(1f, max.toFloat() / maxOf(b.width, b.height))
            return if (s < 1f) Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true) else b
        } finally { r.release() }
    }

    fun city(i: Item) = i.meta?.city ?: scans[i.key]?.city ?: ""
    fun setFavourite(list: List<Item>, on: Boolean) {
        list.forEach { db.favourite(it.key, on) }
        favourites = db.favourites(); listeners.toList().forEach { it() }
    }

    /** Memory's own clock for the Trash. See Smart.tick. */
    @Synchronized fun clock(): Long {
        val now = System.currentTimeMillis()
        val clock = Smart.tick(db["clock"]?.toLong() ?: now, db["seen"]?.toLong() ?: now, now)
        db["clock"] = "$clock"; db["seen"] = "$now"
        return clock
    }

    /** Saves a new photo or video in the phone's gallery. Nothing is visible until it is complete. */
    fun save(name: String, mime: String, video: Boolean, path: String, taken: Long, write: (java.io.OutputStream) -> Unit): Uri {
        val top = path.substringBefore('/')
        val folder = if (top == "DCIM" || top == "Pictures" || (video && top == "Movies")) path else if (video) "Movies/Memory/" else "Pictures/Memory/"
        val table = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = resolver.insert(table, ContentValues().apply {
            put("_display_name", name); put("mime_type", mime); put("relative_path", folder); put("is_pending", 1); if (taken > 0) put("datetaken", taken)
        }) ?: throw IOException("Android did not allow saving")
        try {
            resolver.openFileDescriptor(uri, "rw")!!.use { fd -> FileOutputStream(fd.fileDescriptor).let { o -> write(o); o.flush(); fd.fileDescriptor.sync() } }
            return uri
        } catch (e: Throwable) { resolver.delete(uri, null, null); throw e }
    }

    fun publish(uri: Uri, taken: Long) {
        // The file's own date, so photos without a date inside still sort correctly
        try { resolver.query(uri, arrayOf("_data"), null, null, null)?.use { if (it.moveToFirst() && taken > 0) File(it.getString(0)).setLastModified(taken) } } catch (e: Exception) { }
        resolver.update(uri, ContentValues().apply { put("is_pending", 0) }, null, null)
    }

    /** Position saved in a photo or video, or null. */
    fun position(i: Item): Pair<Double, Double>? = try {
        if (i.video) MediaMetadataRetriever().run {
            try {
                setDataSource(ctx, i.uri!!)
                Regex("([+-][0-9.]+)([+-][0-9.]+)").find(extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION) ?: "")?.let { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }
            } finally { release() }
        } else original(i.uri!!).use { s -> FloatArray(2).let { p -> if (newer.exif(s).getLatLong(p)) p[0].toDouble() to p[1].toDouble() else null } }
    } catch (e: Exception) { null }

    /** Looks at new photos once: places, similar shots, blur and papers. Everything stays on the phone. */
    @Volatile private var scanning = false
    fun scan() {
        if (scanning || !canRead()) return
        scanning = true
        bg {
            try {
                val known = scans; val todo = items.filter { it.uri != null && known[it.key]?.modified != it.modified }
                if (todo.isNotEmpty()) {
                    val cities = Cities(ctx); val batch = ArrayList<Db.Scan>()
                    fun flush() { if (batch.isNotEmpty()) { db.addScans(batch); val m = HashMap(scans); batch.forEach { m[it.k] = it }; scans = m; batch.clear() } }
                    for (i in todo) {
                        val pos = position(i)
                        var print = 0L; var q = Smart.Quality(999.0, 125, 200, false)
                        try {
                            val b = newer.thumbnail(resolver, i.uri!!, 256).let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }
                            val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                            print = Smart.fingerprint(px, b.width, b.height); if (!i.video) q = Smart.quality(px, b.width, b.height)
                        } catch (e: Exception) { }
                        batch += Db.Scan(i.key, i.modified, print, q, pos?.let { cities.near(it.first, it.second) } ?: "", pos?.first ?: Double.NaN, pos?.second ?: Double.NaN)
                        if (batch.size >= 100) flush()
                    }
                    flush()
                    ui { listeners.toList().forEach { it() } }
                }
            } finally { scanning = false }
        }
    }
}

/** City names from GeoNames (CC BY 4.0), stored inside the app. */
class Cities(ctx: Context) {
    private val cells = HashMap<Int, ArrayList<String>>()
    init {
        java.util.zip.GZIPInputStream(ctx.assets.open("cities.dat")).bufferedReader().forEachLine { l ->
            val a = l.indexOf(','); val b = l.indexOf(',', a + 1)
            cells.getOrPut(cell(l.substring(0, a).toDouble(), l.substring(a + 1, b).toDouble())) { ArrayList(4) }.add(l)
        }
    }
    private fun cell(lat: Double, lon: Double) = (Math.floor(lat).toInt() + 90) * 400 + Math.floor(lon).toInt() + 180
    fun near(lat: Double, lon: Double): String {
        var best = ""; var d = 40.0
        for (y in -1..1) for (x in -1..1) cells[cell(lat + y, lon + x)]?.forEach { l ->
            val a = l.indexOf(','); val b = l.indexOf(',', a + 1)
            val k = Smart.km(lat, lon, l.substring(0, a).toDouble(), l.substring(a + 1, b).toDouble())
            if (k < d) { d = k; best = l.substring(b + 1) }
        }
        return best
    }
}

/** Lets Android's video player read an encrypted video piece by piece. Nothing is written to storage. */
class VideoBytes(private val c: SeekableByteChannel) : MediaDataSource() {
    @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= c.size()) return -1
        if (size == 0) return 0
        c.position(position)
        val b = ByteBuffer.wrap(buffer, offset, size); var n = 0
        while (b.hasRemaining()) { val r = c.read(b); if (r < 0) break; n += r }
        return if (n == 0) -1 else n
    }
    @Synchronized override fun getSize(): Long = c.size()
    @Synchronized override fun close() = c.close()
}

/** Small pictures for the grid. The newest request is served first, so scrolling feels quick. */
class Thumbs(private val lib: Library) {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 5 / 1024).toInt()) { override fun sizeOf(k: String, b: Bitmap) = b.allocationByteCount / 1024 }
    private val queue = LinkedBlockingDeque<Runnable>()
    private val workers = ThreadPoolExecutor(3, 3, 5, TimeUnit.SECONDS, object : java.util.concurrent.BlockingQueue<Runnable> by queue {
        override fun offer(e: Runnable) = queue.offerFirst(e)
    })
    private val waiting = HashMap<String, ArrayList<(Bitmap?) -> Unit>>()
    private val bad = HashSet<String>()

    fun ready(i: Item): Bitmap? = cache.get(i.key + i.modified)
    fun broken(i: Item) = i.key + i.modified in bad

    fun get(i: Item, done: (Bitmap?) -> Unit) {
        val k = i.key + i.modified
        cache.get(k)?.let { return done(it) }
        if (k in bad) return done(null)
        waiting[k]?.let { it.add(done); return }
        waiting[k] = arrayListOf(done)
        workers.execute {
            val b = try { load(i) } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            ui { if (b != null) cache.put(k, b) else bad += k; waiting.remove(k)?.forEach { it(b) } }
        }
    }

    /** Drops requests for photos that have scrolled away. */
    fun forget() { queue.clear(); waiting.clear() }

    private fun load(i: Item): Bitmap = if (i.uri != null) newer.thumbnail(lib.ctx.contentResolver, i.uri, 384) else lib.sealed.thumb(i.row!!.id, i.meta!!)
    /** Removes decrypted pictures from memory when the vault locks. */
    fun clearSealed() { cache.snapshot().keys.filter { it.startsWith("s:") }.forEach { cache.remove(it) } }
    fun clear() = cache.evictAll()
}

/** Encrypted files. The rule here: an original is only removed after its copy was read back and matched. */
class Sealed(private val lib: Library) {
    private val dir = File(lib.ctx.filesDir, "sealed").apply { mkdirs() }
    private fun file(id: String) = File(dir, "$id.bin")
    private fun thumbFile(id: String) = File(dir, "$id.thm")
    private val db get() = lib.db
    private var recovered = false

    fun input(id: String, m: Meta): InputStream = Seal.reader(FileInputStream(file(id)).buffered(), m.key, id)
    fun channel(id: String, m: Meta): SeekableByteChannel = Seal.channel(FileInputStream(file(id)).channel, m.key, id)
    fun thumb(id: String, m: Meta): Bitmap = Seal.unbox(Seal.derive(m.key, "thumb"), thumbFile(id).readBytes(), id).let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: throw IOException()
    fun used() = dir.listFiles().orEmpty().sumOf { it.length() }

    fun item(r: Row): Item? = try {
        val m = Meta.unpack(lib.space(r.space).unlock(r.box, r.id))
        Item("s:${r.id}", m.video, m.name, m.taken, m.modified, m.size, m.w, m.h, m.duration, m.path, m.mime, null, r, m)
    } catch (e: Exception) { null }
    fun items(space: String, trashed: Boolean): List<Item> = db.rows("space=? AND state=2 AND trashed${if (trashed) ">" else "="}0", space).mapNotNull { item(it) }.sortedByDescending { it.taken }
    fun trash(vault: Boolean): List<Item> = (if (vault) listOf("vault") else listOf("device", "gallery")).filter { lib.space(it).open }.flatMap { items(it, true) }.sortedByDescending { it.row!!.trashed }

    private fun room(size: Long) { if (dir.usableSpace < size + size / 50 + 60_000_000) throw IOException("Not enough free space. Your original is untouched.") }

    /** Copies one item into encrypted storage and checks the copy. The original is not touched here. */
    fun add(i: Item, space: String, trashed: Long, task: Task): String {
        room(i.size)
        return write(i, space, trashed, i.uri.toString(), 1, task) { lib.original(i.uri!!) }
    }

    /** Encrypts a stream. Used for locking, receiving, restoring backups and saving edits. */
    fun write(i: Item, space: String, trashed: Long, origin: String, state: Int, task: Task, thumb: Bitmap? = null, open: () -> InputStream): String {
        val id = Pairing.hex(Seal.bytes(16)); val key = Seal.bytes(32); val s = lib.space(space)
        val part = File(dir, "$id.part")
        // Journal: if the app closes from here on, recover() removes the unfinished copy
        db.addRow(Row(id, space, ByteArray(0), 0, trashed, origin, 0))
        try {
            val sha = open().use { input -> FileOutputStream(part).use { f ->
                val h = Seal.writer(NoClose(f), key, id).use { o -> Seal.copy(input, o) { n -> task.check(); if (i.size > 0) task.show((n * 60 / i.size).toInt(), i.name) } }
                f.fd.sync(); h
            } }
            // Read the encrypted copy back from storage and compare
            val back = Seal.reader(FileInputStream(part).buffered(), key, id).use { Seal.copy(it, null) { n -> task.check(); if (i.size > 0) task.show(60 + (n * 40 / i.size).toInt(), i.name) } }
            if (!sha.contentEquals(back)) throw IOException("The copy did not match, so the original was kept")
            if (!part.renameTo(file(id))) throw IOException("Could not finish the copy")
            val m = Meta(key, i.name, i.path, i.mime, i.video, i.taken, i.modified, file(id).let { plainSize(id, key) }, i.w, i.h, i.duration, sha, i.key in lib.favourites, lib.city(i))
            try {
                val b = thumb ?: if (i.uri != null) newer.thumbnail(lib.ctx.contentResolver, i.uri, 384) else lib.picture(Item("s:$id", i.video, i.name, 0, 0, m.size, 0, 0, 0, "", i.mime, null, Row(id, space, ByteArray(0), 1, 0, "", 0), m), 384)
                val o = ByteArrayOutputStream(); (if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false)).compress(Bitmap.CompressFormat.JPEG, 82, o)
                thumbFile(id).writeSafely(Seal.box(Seal.derive(key, "thumb"), o.toByteArray(), id))
            } catch (e: Exception) { } // a missing small picture is not a reason to stop
            db.together { db.box(id, s.lock(m.pack(), id)); db.state(id, state) }
            return id
        } catch (e: Throwable) { part.delete(); erase(id); throw e }
    }
    private fun plainSize(id: String, key: ByteArray) = Seal.channel(FileInputStream(file(id)).channel, key, id).use { it.size() }
    private class NoClose(o: java.io.OutputStream) : java.io.FilterOutputStream(o) { override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len); override fun close() = flush() }

    /** The original is gone now: the encrypted copy is the only one. */
    fun done(id: String, from: Item) {
        db.state(id, 2)
        if (db.rows("id=?", id).first().space == "vault") { db.albumsOf(from.key).forEach { db.take(it, listOf(from.key)) }; db.favourite(from.key, false) } // leave no trace outside the vault
        else db.rename(from.key, "s:$id")
    }

    /** Removes an encrypted copy for good. */
    fun erase(id: String) { file(id).delete(); thumbFile(id).delete(); File(dir, "$id.part").delete(); db.dropRow(id) }

    /** Puts the item back in the phone's gallery, checks it, and only then removes the encrypted copy. */
    fun restore(i: Item, task: Task, keep: Boolean = false): Uri {
        val m = i.meta!!; val id = i.row!!.id
        val uri = lib.save(m.name, m.mime, m.video, m.path, m.taken) { o -> input(id, m).use { Seal.copy(it, o) { n -> task.check(); if (m.size > 0) task.show((n * 70 / m.size).toInt(), m.name) } } }
        try {
            val back = lib.original(uri).use { Seal.copy(it, null) { n -> task.check(); if (m.size > 0) task.show(70 + (n * 30 / m.size).toInt(), m.name) } }
            if (!back.contentEquals(m.sha)) throw IOException("The restored file did not match, so the encrypted copy was kept")
        } catch (e: Throwable) { lib.ctx.contentResolver.delete(uri, null, null); throw e }
        lib.publish(uri, m.taken)
        if (!keep) { val k = "m:" + ContentUris.parseId(uri); if (m.favourite) db.favourite(k, true); db.rename("s:$id", k); erase(id) }
        return uri
    }

    private fun gone(origin: String): Boolean? = try { lib.ctx.contentResolver.query(Uri.parse(origin), arrayOf("_id"), null, null, null)?.use { it.count == 0 } } catch (e: Exception) { null }

    /** Runs at every start: finishes or undoes anything that was interrupted. */
    fun recover() {
        if (recovered) return // only once per start: work that is running now must not be disturbed
        recovered = true
        for (r in db.rows("state<2")) when {
            r.state == 0 -> erase(r.id)                                   // unfinished copy, the original still exists
            r.origin.isEmpty() -> db.state(r.id, 2)
            lib.canRead() && gone(r.origin) == true -> db.state(r.id, 2)   // the original was removed just before closing
            r.space != "gallery" && gone(r.origin) == false -> erase(r.id) // removal was never confirmed
        }
        val known = db.rows().map { it.id }.toHashSet()
        dir.listFiles()?.forEach { if (it.name.substringBefore('.') !in known && it.name.endsWith(".part")) it.delete() }
        purge()
    }

    /** Deletes Trash items older than 60 days. */
    fun purge() { val c = lib.clock(); for (r in db.rows("trashed>0 AND state=2")) if (Smart.expired(r.trashed, c)) erase(r.id) }
}
