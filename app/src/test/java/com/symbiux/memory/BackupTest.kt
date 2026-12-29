package com.symbiux.memory

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/** A backup split over several small parts, with made-up files. */
class BackupTest {
    private fun fails(what: String, f: () -> Unit) { try { f() } catch (e: IOException) { return } catch (e: java.security.GeneralSecurityException) { return }; fail("$what was accepted") }
    private val files = listOf(Seal.bytes(0), Seal.bytes(700_000), Seal.bytes(2_300_000))

    private fun make(password: String): List<ByteArray> {
        val parts = ArrayList<ByteArrayOutputStream>()
        Backup.Parts(1_000_000) { ByteArrayOutputStream().also { o -> parts.add(o) } }.use { out ->
            val w = PackWriter(out, Backup.header(out, password), "backup"); w.start(files.size, 1, "backup")
            files.forEachIndexed { n, b -> w.add(Meta(Seal.bytes(32), "$n.jpg", "DCIM/", "image/jpeg", false, 1, 2, b.size.toLong(), 3, 4, 0, Seal.sha256().digest(b), false, ""), "vault|0|Trip", ByteArrayInputStream(b)) {} }
            w.finish()
        }
        return parts.map { it.toByteArray() }
    }
    private fun read(p: List<ByteArray>, password: String): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        Backup.Joined(p.size) { ByteArrayInputStream(p[it - 1]) }.use { s -> val r = PackReader(s, Backup.readHeader(s, password), "backup"); r.start(); while (r.next { m, x, i -> assertEquals("vault|0|Trip", x); val o = ByteArrayOutputStream(); val h = Seal.copy(i, o); assertArrayEquals(m.sha, h); out += o.toByteArray(); h }) Unit }
        return out
    }

    @Test fun partsComeBackTogetherAndProblemsAreRefused() {
        val p = make("a long password 1"); assertEquals(4, p.size); assertTrue(p.dropLast(1).all { it.size == 1_000_000 })
        read(p, "a long password 1").forEachIndexed { n, b -> assertArrayEquals(files[n], b) }
        fails("a wrong password") { read(p, "a long password 2") }
        fails("a missing last part") { read(p.dropLast(1), "a long password 1") }
        fails("a missing middle part") { read(listOf(p[0], p[2], p[3]), "a long password 1") }
        fails("a damaged part") { read(p.mapIndexed { n, b -> if (n == 1) b.clone().also { it[500] = (it[500] + 1).toByte() } else b }, "a long password 1") }
        fails("another file") { read(listOf(ByteArray(500)), "a long password 1") }
    }
}
