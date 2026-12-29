package com.symbiux.memory

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper
import java.io.File

/** Every encrypted item has one row here. The names and dates inside [box] are encrypted for its space. */
class Row(val id: String, val space: String, val box: ByteArray, val state: Int, val trashed: Long, val origin: String, val backed: Long)

/**
 * Memory's own database, encrypted by SQLCipher with a random 256-bit key.
 * It never holds photos: only favourites, albums, places and the list of encrypted items.
 */
class Db private constructor(ctx: Context, key: ByteArray) : SQLiteOpenHelper(ctx, "memory.db", key, null, 1, 0, null, null, false) {

    override fun onCreate(db: SQLiteDatabase) {
        for (s in listOf(
            "CREATE TABLE pref(k TEXT PRIMARY KEY, v TEXT NOT NULL)",
            "CREATE TABLE fav(k TEXT PRIMARY KEY)",
            "CREATE TABLE album(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, box BLOB, space TEXT NOT NULL, sort INTEGER NOT NULL)",
            "CREATE TABLE inalbum(album INTEGER NOT NULL, k TEXT NOT NULL, PRIMARY KEY(album, k))",
            // state 0: being copied, 1: checked copy, original still on the phone, 2: only the encrypted copy is left
            "CREATE TABLE sealed(id TEXT PRIMARY KEY, space TEXT NOT NULL, box BLOB NOT NULL, state INTEGER NOT NULL, trashed INTEGER NOT NULL, origin TEXT NOT NULL, backed INTEGER NOT NULL)",
            "CREATE TABLE scan(k TEXT PRIMARY KEY, modified INTEGER NOT NULL, print INTEGER NOT NULL, sharp REAL NOT NULL, light INTEGER NOT NULL, spread INTEGER NOT NULL, paper INTEGER NOT NULL, city TEXT NOT NULL, lat REAL, lon REAL)",
            "CREATE TABLE lesson(id INTEGER PRIMARY KEY AUTOINCREMENT, f TEXT NOT NULL, kind TEXT NOT NULL)",
            "CREATE TABLE seenevent(k TEXT PRIMARY KEY)"
        )) db.execSQL(s)
    }

    /** When a later version adds tables, its steps go here. Never delete tables: that would lose the vault list. */
    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) { throw IllegalStateException("Missing database update from $from to $to") }

    private fun <T> list(sql: String, vararg a: Any?, make: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, a.map { it.toString() }.toTypedArray()).use { c -> ArrayList<T>(c.count).also { while (c.moveToNext()) it.add(make(c)) } }
    private fun run(sql: String, vararg a: Any?) = writableDatabase.execSQL(sql, a)
    fun <T> together(f: () -> T): T {
        val d = writableDatabase; d.beginTransaction()
        try { return f().also { d.setTransactionSuccessful() } } finally { d.endTransaction() }
    }

    operator fun get(k: String): String? = list("SELECT v FROM pref WHERE k=?", k) { it.getString(0) }.firstOrNull()
    operator fun set(k: String, v: String) = run("INSERT OR REPLACE INTO pref VALUES(?,?)", k, v)

    fun favourites(): HashSet<String> = HashSet(list("SELECT k FROM fav") { it.getString(0) })
    fun favourite(k: String, on: Boolean) = if (on) run("INSERT OR IGNORE INTO fav VALUES(?)", k) else run("DELETE FROM fav WHERE k=?", k)

    class Album(val id: Long, val name: String, val box: ByteArray?, val space: String)
    fun albums(space: String) = list("SELECT id,name,box,space FROM album WHERE space=? ORDER BY sort,id", space) { Album(it.getLong(0), it.getString(1), it.getBlob(2), it.getString(3)) }
    fun addAlbum(name: String, box: ByteArray?, space: String): Long = writableDatabase.insertOrThrow("album", null, ContentValues().apply {
        put("name", name); if (box != null) put("box", box); put("space", space); put("sort", System.currentTimeMillis())
    })
    fun renameAlbum(id: Long, name: String, box: ByteArray?) { writableDatabase.update("album", ContentValues().apply { put("name", name); if (box != null) put("box", box) }, "id=?", arrayOf("$id")) }
    fun sortAlbums(ids: List<Long>) = together { ids.forEachIndexed { i, id -> run("UPDATE album SET sort=? WHERE id=?", i, id) } }
    /** Removes the album only. Its photos stay. */
    fun dropAlbum(id: Long) = together { run("DELETE FROM inalbum WHERE album=?", id); run("DELETE FROM album WHERE id=?", id) }
    fun put(album: Long, keys: Collection<String>) = together { keys.forEach { run("INSERT OR IGNORE INTO inalbum VALUES(?,?)", album, it) } }
    fun take(album: Long, keys: Collection<String>) = together { keys.forEach { run("DELETE FROM inalbum WHERE album=? AND k=?", album, it) } }
    fun members(album: Long): HashSet<String> = HashSet(list("SELECT k FROM inalbum WHERE album=?", album) { it.getString(0) })
    fun albumsOf(k: String): List<Long> = list("SELECT album FROM inalbum WHERE k=?", k) { it.getLong(0) }
    /** After locking or restoring, the item has a new key: favourites and albums follow it. */
    fun rename(from: String, to: String) = together { run("UPDATE OR REPLACE inalbum SET k=? WHERE k=?", to, from); run("UPDATE OR REPLACE fav SET k=? WHERE k=?", to, from) }

    fun rows(where: String = "1=1", vararg a: Any?) = list("SELECT id,space,box,state,trashed,origin,backed FROM sealed WHERE $where", *a) {
        Row(it.getString(0), it.getString(1), it.getBlob(2), it.getInt(3), it.getLong(4), it.getString(5), it.getLong(6))
    }
    fun addRow(r: Row) { writableDatabase.insertOrThrow("sealed", null, ContentValues().apply {
        put("id", r.id); put("space", r.space); put("box", r.box); put("state", r.state); put("trashed", r.trashed); put("origin", r.origin); put("backed", r.backed)
    }) }
    fun box(id: String, box: ByteArray) { writableDatabase.update("sealed", ContentValues().apply { put("box", box) }, "id=?", arrayOf(id)) }
    fun state(id: String, s: Int) = run("UPDATE sealed SET state=?, origin=CASE WHEN ?=2 THEN '' ELSE origin END WHERE id=?", s, s, id)
    fun trash(id: String, at: Long) = run("UPDATE sealed SET trashed=? WHERE id=?", at, id)
    fun backed(id: String, at: Long) = run("UPDATE sealed SET backed=? WHERE id=?", at, id)
    fun dropRow(id: String) = together { run("DELETE FROM sealed WHERE id=?", id); run("DELETE FROM inalbum WHERE k=?", "s:$id"); run("DELETE FROM fav WHERE k=?", "s:$id") }

    class Scan(val k: String, val modified: Long, val print: Long, val q: Smart.Quality, val city: String, val lat: Double, val lon: Double)
    fun scans(): HashMap<String, Scan> = HashMap<String, Scan>().also { m ->
        list("SELECT k,modified,print,sharp,light,spread,paper,city,lat,lon FROM scan") { c ->
            m[c.getString(0)] = Scan(c.getString(0), c.getLong(1), c.getLong(2), Smart.Quality(c.getDouble(3), c.getInt(4), c.getInt(5), c.getInt(6) == 1), c.getString(7),
                if (c.isNull(8)) Double.NaN else c.getDouble(8), if (c.isNull(9)) Double.NaN else c.getDouble(9))
        }
    }
    fun addScans(s: List<Scan>) = together { s.forEach { run("INSERT OR REPLACE INTO scan VALUES(?,?,?,?,?,?,?,?,?,?)", it.k, it.modified, it.print, it.q.sharp, it.q.light, it.q.spread, if (it.q.paper) 1 else 0, it.city,
        it.lat.takeIf { v -> !v.isNaN() }, it.lon.takeIf { v -> !v.isNaN() }) } }

    fun lessons() = list("SELECT f,kind FROM lesson ORDER BY id DESC LIMIT 200") { Smart.Lesson(it.getString(0).split(",").map(String::toDouble).toDoubleArray(), it.getString(1)) }
    fun addLesson(f: DoubleArray, kind: String) = run("INSERT INTO lesson(f,kind) VALUES(?,?)", f.joinToString(","), kind)
    fun seenEvents(): HashSet<String> = HashSet(list("SELECT k FROM seenevent") { it.getString(0) })
    fun seeEvent(keys: List<String>) = together { keys.forEach { run("INSERT OR IGNORE INTO seenevent VALUES(?)", it) } }

    companion object {
        /** Opens the database. If its key is lost it stops with an error and never starts an empty one silently. */
        fun open(ctx: Context): Db {
            System.loadLibrary("sqlcipher")
            ctx.getDatabasePath("memory.db").parentFile?.mkdirs()
            val keyFile = File(ctx.filesDir, "keys/db.key").apply { parentFile!!.mkdirs() }
            if (!keyFile.exists()) {
                check(!ctx.getDatabasePath("memory.db").exists()) { "The database key is missing." }
                keyFile.writeSafely(Hardware.wrap("db", Seal.bytes(32)))
            }
            val key = Hardware.unwrap("db", keyFile.readBytes())
            return Db(ctx, ("x'" + Pairing.hex(key) + "'").toByteArray()).also { it.readableDatabase }
        }
    }
}
