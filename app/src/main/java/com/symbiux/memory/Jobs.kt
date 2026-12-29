package com.symbiux.memory

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Work done while Memory is closed: empties old Trash and encrypts new photos in chosen folders. */
class Jobs : JobService() {
    private var task: Task? = null
    override fun onStartJob(p: JobParameters): Boolean {
        val t = Task(); task = t
        Thread {
            try { val lib = (application as MemoryApp).library; lib.sealed.purge(); if (lib.db["auto"] == "1") encrypt(lib, p.jobId == 2, t) } catch (e: Throwable) { android.util.Log.w("Memory", "Background work stopped: ${e.javaClass.simpleName}") }
            jobFinished(p, false)
        }.start()
        return true
    }
    override fun onStopJob(p: JobParameters): Boolean { task?.stop = true; return true }

    companion object {
        private const val BIG = 50L shl 20
        fun schedule(c: Context) {
            val s = c.getSystemService(JobScheduler::class.java); val name = ComponentName(c, Jobs::class.java)
            if (s.allPendingJobs.size >= 2) return
            s.schedule(JobInfo.Builder(1, name).setPeriodic(6 * 3600_000L).setPersisted(true).build())
            s.schedule(JobInfo.Builder(2, name).setPeriodic(24 * 3600_000L).setRequiresCharging(true).setPersisted(true).build()) // large videos
        }
        fun folders(lib: Library): Set<String> = (lib.db["folders"] ?: "").split("\n").filter { it.isNotEmpty() }.toSet()
        fun folder(lib: Library, p: String, on: Boolean) { val f = folders(lib).toMutableSet(); if (on) f += p else f -= p; lib.db["folders"] = f.joinToString("\n") }

        private val one = Any()
        /** Makes encrypted copies with the public key, so it works while the gallery is locked. Originals always stay. */
        fun encrypt(lib: Library, big: Boolean, t: Task): Int = synchronized(one) {
            val f = folders(lib); if (f.isEmpty() || !lib.gallery.exists) return 0
            if (lib.items.isEmpty()) { val l = java.util.concurrent.CountDownLatch(1); ui { lib.load { l.countDown() } }; l.await(60, java.util.concurrent.TimeUnit.SECONDS) }
            val have = lib.db.rows("space='gallery'").map { it.origin }.toHashSet()
            val todo = lib.items.filter { it.uri != null && it.path in f && it.uri.toString() !in have && (big || it.size < BIG) }
            var n = 0
            for ((q, i) in todo.withIndex()) { t.check(); val sub = Task(); sub.show = { p, s -> t.show((q * 100 + p) / todo.size, s); if (t.stop) sub.stop = true }; try { lib.sealed.add(i, "gallery", 0, sub); n++ } catch (e: java.io.IOException) { if (t.stop || n == 0) throw e } }
            n
        }
    }
}

/**
 * Hands a chosen file to another app, only after you tap Share.
 * Encrypted items are decrypted in memory while the other app reads. No unlocked copy is written to storage.
 */
class SharedFiles : ContentProvider() {
    override fun onCreate() = true
    override fun getType(u: Uri): String = if (u.pathSegments[0] == "app") "application/vnd.android.package-archive" else shared[u.pathSegments[1]]?.mime ?: "application/octet-stream"
    override fun query(u: Uri, cols: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor {
        val isApp = u.pathSegments[0] == "app"; val i = if (isApp) null else shared[u.pathSegments[1]]
        val c = cols ?: arrayOf("_display_name", "_size"); val m = MatrixCursor(c, 1)
        if (isApp || i != null) m.addRow(c.map { when (it) { "_display_name" -> u.lastPathSegment; "_size" -> if (isApp) File(context!!.applicationInfo.sourceDir).length() else i!!.size; "mime_type" -> getType(u); else -> null } })
        return m
    }
    override fun openFile(u: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw java.io.FileNotFoundException("Read only")
        if (u.pathSegments[0] == "app") return ParcelFileDescriptor.open(File(context!!.applicationInfo.sourceDir), ParcelFileDescriptor.MODE_READ_ONLY)
        val i = shared[u.pathSegments[1]] ?: throw java.io.FileNotFoundException("No longer shared")
        return newer.proxy(context!!, VideoBytes((context!!.applicationContext as MemoryApp).library.sealed.channel(i.row!!.id, i.meta!!)))
    }
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        private val shared = ConcurrentHashMap<String, Item>()
        private val WHO get() = "content://${Look.ctx.packageName}.files"
        /** A random address that cannot be guessed. It works until Memory is closed. */
        fun link(i: Item): Uri { val t = Pairing.hex(Seal.bytes(16)); shared[t] = i; return Uri.parse(WHO).buildUpon().appendPath("item").appendPath(t).appendPath(i.name).build() }
        fun app(c: Context): Uri = Uri.parse(WHO).buildUpon().appendPath("app").appendPath("Memory-${newer.version(c).first}.apk").build()
    }
}
