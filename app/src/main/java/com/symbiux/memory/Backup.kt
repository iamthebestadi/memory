package com.symbiux.memory

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.text.InputType
import android.view.View
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One backup = one or more part files in a folder you choose, protected by a password.
 * Part 1 begins with a small open header (salt and Argon2id settings). Everything after it is encrypted.
 */
object Backup {
    private const val MAGIC = "MEMORYBACKUP1\n"
    private const val PART = 3_500_000_000L // some drives cannot hold files over 4 GB

    /** Writes one part after another. */
    class Parts(private val limit: Long, private val open: (Int) -> OutputStream) : OutputStream() {
        private var out: OutputStream? = null; private var left = 0L; var count = 0; private set
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) { var o = off; var n = len
            while (n > 0) { if (left == 0L) { out?.close(); out = open(++count); left = limit }; val k = minOf(n.toLong(), left).toInt(); out!!.write(b, o, k); o += k; n -= k; left -= k } }
        override fun flush() { out?.flush() }
        override fun close() { out?.close(); out = null }
    }
    /** Reads the parts as one file. */
    class Joined(private val count: Int, private val open: (Int) -> InputStream) : InputStream() {
        private var now: InputStream? = null; private var n = 0
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, off: Int, len: Int): Int { if (len == 0) return 0
            while (true) { val s = now ?: if (n < count) open(++n).also { now = it } else return -1; val r = s.read(b, off, len); if (r >= 0) return r; s.close(); now = null } }
        override fun close() { now?.close() }
    }

    fun header(out: OutputStream, password: String): ByteArray {
        val salt = Seal.bytes(16); out.write(MAGIC.toByteArray()); out.write(salt)
        return Seal.argon(password, salt, 131072, 3)
    }
    fun readHeader(s: InputStream, password: String): ByteArray {
        val d = java.io.DataInputStream(s); val m = ByteArray(MAGIC.length)
        try { d.readFully(m) } catch (e: IOException) { throw IOException("This is not a Memory backup") }
        if (String(m) != MAGIC) throw IOException("This is not a Memory backup")
        return Seal.argon(password, ByteArray(16).also { d.readFully(it) }, 131072, 3)
    }

    // ---- The chosen folder ----

    private fun name(base: String, n: Int) = "$base.part%03d".format(n)
    private fun children(app: MainActivity, tree: Uri): Map<String, Uri> {
        val id = DocumentsContract.getTreeDocumentId(tree); val out = HashMap<String, Uri>()
        app.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), arrayOf("document_id", "_display_name"), null, null, null)?.use { c -> while (c.moveToNext()) out[c.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)) }
        return out
    }

    fun make(app: MainActivity, lib: Library, spaces: List<String>, tree: Uri, password: String, t: Task): Int {
        val rows = spaces.flatMap { lib.db.rows("space=? AND state>0", it) }.map { r -> r to (lib.sealed.item(r) ?: throw IOException("An item could not be opened. Unlock first.")) }
        if (rows.isEmpty()) throw IOException("There is nothing to back up yet")
        val total = rows.sumOf { it.second.size }.coerceAtLeast(1); var before = 0L
        val base = "Memory-" + (if ("vault" in spaces) "vault" else "gallery") + "-" + SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.ENGLISH).format(Date())
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)); val made = ArrayList<Uri>()
        try {
            val albums = lib.db.albums(if ("vault" in spaces) "vault" else "main").associate { it.id to Albums.name(lib, it) }
            val parts = Parts(PART) { n -> val u = DocumentsContract.createDocument(app.contentResolver, root, "application/octet-stream", name(base, n)) ?: throw IOException("The folder does not allow saving"); made += u; app.contentResolver.openOutputStream(u)!!.buffered(1 shl 20) }
            parts.use { out ->
                val key = header(out, password); val w = PackWriter(out, key, "backup"); w.start(rows.size, total, "backup")
                for ((r, i) in rows) { t.check(); w.add(i.meta!!.copy(favourite = i.key in lib.favourites || i.meta.favourite), r.space + "|" + r.trashed + "|" + lib.db.albumsOf(i.key).mapNotNull { albums[it] }.joinToString("\u0001"), lib.input(i)) { n -> t.check(); t.show(((before + n) * 50 / total).toInt(), "Saving " + i.name) }; before += i.size }
                w.finish()
            }
            // Read everything back from the drive before calling it a backup
            before = 0; var seen = 0
            read(app, made, password, t) { m, _, s -> val h = Seal.copy(s, null) { n -> t.check(); t.show(50 + ((before + n) * 50 / total).toInt(), "Checking " + m.name) }; before += m.size; seen++; h }
            if (seen != rows.size) throw IOException("The backup is not complete")
        } catch (e: Throwable) { made.forEach { try { DocumentsContract.deleteDocument(app.contentResolver, it) } catch (x: Exception) { } }; throw e }
        val now = System.currentTimeMillis()
        lib.db.together { rows.forEach { lib.db.backed(it.first.id, now) }; spaces.forEach { lib.db["backup.$it"] = "$now" } }
        return rows.size
    }

    private fun read(app: MainActivity, parts: List<Uri>, password: String, t: Task, each: (Meta, String, InputStream) -> ByteArray) {
        Joined(parts.size) { n -> app.contentResolver.openInputStream(parts[n - 1])?.buffered(1 shl 20) ?: throw IOException("Part $n cannot be opened") }.use { s ->
            val key = readHeader(s, password); val r = PackReader(s, key, "backup")
            try { r.start() } catch (e: IOException) { throw IOException("Wrong password, or the backup is damaged") }
            while (r.next(each)) t.check()
        }
    }

    /** Newest first: the backups found in a folder. */
    fun find(app: MainActivity, tree: Uri): Map<String, List<Uri>> {
        val files = children(app, tree); val out = java.util.TreeMap<String, List<Uri>>(java.util.Collections.reverseOrder())
        for (f in files.keys.filter { it.startsWith("Memory-") && it.endsWith(".part001") }) { val base = f.removeSuffix(".part001"); val l = ArrayList<Uri>(); var n = 1; while (true) l += files[name(base, n++)] ?: break; out[base] = l }
        return out
    }

    /** Step 1 checks the whole backup and changes nothing. Step 2 adds what is missing. */
    fun restore(app: MainActivity, lib: Library, parts: List<Uri>, password: String, testOnly: Boolean, t: Task): Int {
        var total = 0L; var spaces = HashSet<String>()
        read(app, parts, password, t) { m, x, s -> spaces.add(x.substringBefore('|')); total += m.size; Seal.copy(s, null) { t.check(); t.show(25, "Checking " + m.name) } }
        if (testOnly) return 0
        for (s in spaces) if (!lib.space(s).open) throw IOException(if (s == "vault") "Open the vault first, then restore from Vault settings" else "Set up and unlock the encrypted gallery first")
        val have = spaces.flatMap { s -> lib.db.rows("space=? AND state>0", s).mapNotNull { lib.sealed.item(it)?.meta?.sha?.let(Pairing::hex) } }.toHashSet()
        val albums = HashMap<String, Long>(); var added = 0; var done = 0L
        read(app, parts, password, t) { m, x, s ->
            val (space, trashed, names) = x.split("|", limit = 3)
            if (Pairing.hex(m.sha) in have) { done += m.size; return@read Seal.copy(s, null) { t.check() } } // already here: never add twice
            var h = ByteArray(0)
            val i = Item("", m.video, m.name, m.taken, m.modified, m.size, m.w, m.h, m.duration, m.path, m.mime, null, null, m)
            val sub = Task().also { q -> q.show = { p, n -> t.show(25 + ((done + m.size * p / 100) * 75 / total.coerceAtLeast(1)).toInt(), "Restoring $n"); if (t.stop) q.stop = true } }
            val id = lib.sealed.write(i, space, if (trashed == "0") 0 else lib.clock(), "", 2, sub) { s }
            h = Meta.unpack(lib.space(space).unlock(lib.db.rows("id=?", id).first().box, id)).sha
            if (!h.contentEquals(m.sha)) { lib.sealed.erase(id); throw IOException("An item in the backup is damaged") }
            if (m.favourite) lib.db.favourite("s:$id", true)
            val area = if (space == "vault") "vault" else "main"
            names.split("\u0001").filter { it.isNotEmpty() }.forEach { a -> lib.db.put(albums.getOrPut(a) { lib.db.albums(area).firstOrNull { Albums.name(lib, it) == a }?.id ?: Albums.create(lib, a, area) }, listOf("s:$id")) }
            added++; done += m.size; h
        }
        return added
    }
}

class BackupScreen(app: MainActivity, private val forVault: Boolean) : Screen(app, forVault || Look.dark) {
    override val secret get() = forVault
    private val spaces get() = if (forVault) listOf("vault") else listOf("gallery")
    override fun build() = page(k.top(if (forVault) "Vault backup" else "Encrypted backup") { app.pop() },
        k.card(10, k.text(backupText(lib, spaces[0]), 20f, Font.heavy), k.note("Choose a folder on a USB drive, SD card or this phone. A copy only on this phone is lost with the phone."), k.button("Back up now") { password(true) { p -> folder { u -> save(u, p) } } }),
        k.card(10, k.head("Test or restore"), k.note("A test reads the whole backup and changes nothing. Restore adds what is missing and never adds the same item twice."), k.button("Test a backup", ink.line, ink.text) { choose(true) }, k.button("Restore a backup", ink.line, ink.text) { choose(false) }),
        k.note("Keep the password safe. Nobody can open a backup without it, not even with your PIN."))

    private fun folder(f: (Uri) -> Unit) = app.ask(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) { r, d -> d?.data?.let { if (r == -1) f(it) } }
    private fun password(new: Boolean, f: (String) -> Unit) = app.input("Backup password", "", if (new) "At least 12 characters" else "Password", "Continue", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) { p ->
        if (!new) f(p) else if (p.length < 12) app.toast("Use at least 12 characters") else app.input("Type it again", "", "Same password", "Continue", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) { q -> if (q == p) f(p) else app.toast("The passwords were different") } }
    private fun save(u: Uri, p: String) = app.work("Backing up", { t -> Backup.make(app, lib, spaces, u, p, t) }, { n -> app.toast(count(n, "item") + " backed up and checked"); redraw() })
    private fun choose(test: Boolean) = folder { u -> app.work("Looking", { Backup.find(app, u) }, { m ->
        if (m.isEmpty()) app.toast("No Memory backup in that folder") else app.sheet { col(4, text("Choose a backup", 22f, Font.heavy), *m.map { (n, l) -> line(R.drawable.ic_backup, n.removePrefix("Memory-"), count(l.size, "file")) { app.closeOver(); password(false) { p -> run(l, p, test) } } }.toTypedArray()) } }) }
    private fun run(l: List<Uri>, p: String, test: Boolean) = app.work(if (test) "Testing" else "Restoring", { t -> Backup.restore(app, lib, l, p, test, t) }, { n -> if (test) { lib.db["tested.${spaces[0]}"] = "1"; app.toast("The backup is complete and opens correctly") } else { app.toast(if (n == 0) "Everything was already here" else count(n, "item") + " restored"); app.refresh() }; redraw() })
}
