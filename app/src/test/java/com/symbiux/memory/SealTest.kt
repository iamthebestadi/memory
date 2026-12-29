package com.symbiux.memory

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** Checks the encryption with made-up data. Never uses real photos. */
class SealTest {
    private val key = Seal.bytes(32)
    private fun lock(plain: ByteArray, id: String = "a", k: ByteArray = key) =
        ByteArrayOutputStream().also { o -> Seal.writer(o, k, id).use { it.write(plain) } }.toByteArray()
    private fun open(sealed: ByteArray, id: String = "a", k: ByteArray = key) = Seal.reader(ByteArrayInputStream(sealed), k, id).readBytes()
    private fun fails(what: String, f: () -> Unit) { try { f() } catch (e: Exception) { return }; fail("$what was accepted") }
    private fun meta(size: Long) = Meta(Seal.bytes(32), "IMG_1.jpg", "DCIM/Camera/", "image/jpeg", false, 5, 6, size, 7, 8, 0, Seal.bytes(32), true, "Pune")

    @Test fun everySizeComesBackTheSame() {
        for (n in intArrayOf(0, 1, Seal.CHUNK - 1, Seal.CHUNK, Seal.CHUNK + 1, 3 * Seal.CHUNK + 77)) {
            val p = Seal.bytes(n)
            assertArrayEquals("size $n", p, open(lock(p)))
        }
    }

    @Test fun damageIsRejected() {
        val p = Seal.bytes(3 * Seal.CHUNK + 500); val s = lock(p)
        fails("changed byte") { open(s.clone().also { it[2_000_000] = (it[2_000_000] + 1).toByte() }) }
        fails("cut file") { open(s.copyOf(s.size - 600)) }
        fails("cut at a chunk") { open(s.copyOf(2 * Seal.CHUNK)) }
        fails("extra data") { open(s + ByteArray(40)) }
        fails("swapped chunks") {
            val x = s.clone(); System.arraycopy(s, Seal.CHUNK, x, 2 * Seal.CHUNK, Seal.CHUNK); System.arraycopy(s, 2 * Seal.CHUNK, x, Seal.CHUNK, Seal.CHUNK); open(x)
        }
        fails("another item's file") { open(s, id = "b") }
        fails("another key") { open(s, k = Seal.bytes(32)) }
    }

    @Test fun videoCanJumpToAnyPlace() {
        val p = Seal.bytes(5 * Seal.CHUNK + 9); val f = File.createTempFile("mem", ".bin")
        try {
            f.writeBytes(lock(p))
            val c = Seal.channel(FileChannel.open(f.toPath(), StandardOpenOption.READ), key, "a")
            assertEquals(p.size.toLong(), c.size())
            for (at in intArrayOf(4 * Seal.CHUNK, 10, 2_500_000, p.size - 5)) {
                val b = ByteBuffer.allocate(5); c.position(at.toLong()); while (b.hasRemaining() && c.read(b) >= 0) Unit
                assertArrayEquals(p.copyOfRange(at, at + 5), b.array())
            }
        } finally { f.delete() }
    }

    @Test fun publicKeyLocksOnlyPrivateKeyOpens() {
        val gallery = Seal.newPair(); val vault = Seal.newPair()
        val s = Seal.lockFor(Seal.publicBytes(gallery), "hello".toByteArray(), "id1")
        assertEquals("hello", String(Seal.unlockWith(Seal.privateBytes(gallery), s, "id1")))
        fails("the wrong vault key") { Seal.unlockWith(Seal.privateBytes(vault), s, "id1") }
        fails("another item") { Seal.unlockWith(Seal.privateBytes(gallery), s, "id2") }
        fails("the public key") { Seal.unlockWith(Seal.publicBytes(gallery), s, "id1") }
    }

    @Test fun pinAndRecoveryCode() {
        val salt = Seal.bytes(16)
        assertArrayEquals(Seal.argon("482915", salt, 8192, 2), Seal.argon("482915", salt, 8192, 2))
        assertFalse(Seal.argon("482915", salt, 8192, 2).contentEquals(Seal.argon("482916", salt, 8192, 2)))
        repeat(200) {
            val c = Recovery.create()
            assertTrue(Recovery.valid(c)); assertTrue(Recovery.valid(c.lowercase().replace("-", " ")))
            assertFalse(Recovery.valid(c.dropLast(1)))
        }
    }

    @Test fun detailsSurvive() {
        val m = meta(9); val n = Meta.unpack(m.pack())
        assertEquals(m.name, n.name); assertEquals(m.city, n.city); assertArrayEquals(m.key, n.key); assertArrayEquals(m.sha, n.sha); assertTrue(n.favourite)
    }

    private fun pack(files: List<ByteArray>, k: ByteArray): ByteArray {
        val o = ByteArrayOutputStream(); val w = PackWriter(o, k, "t")
        w.start(files.size, files.sumOf { it.size.toLong() }, "Goa trip")
        files.forEach { w.add(meta(it.size.toLong()), "x", ByteArrayInputStream(it)) {} }
        w.finish(); return o.toByteArray()
    }
    private fun unpack(b: InputStream, k: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>(); val r = PackReader(b, k, "t"); r.start(); assertEquals("Goa trip", r.title)
        while (r.next { _, _, s -> val o = ByteArrayOutputStream(); val h = Seal.copy(s, o); out += o.toByteArray(); h }) Unit
        return out
    }

    @Test fun transferToAnotherPhone() {
        val offer = Pairing.offer(); val scanned = Pairing.scan(offer.qr())!!
        val session = Seal.bytes(32); val hello = Pairing.hello(scanned, session)
        val got = Pairing.open(offer, hello)
        assertArrayEquals(session, got); assertEquals(Pairing.digits(session), Pairing.digits(got))
        val files = listOf(Seal.bytes(0), Seal.bytes(12345), Seal.bytes(2 * Seal.CHUNK + 3))
        val sent = pack(files, session)
        unpack(ByteArrayInputStream(sent), got).forEachIndexed { i, b -> assertArrayEquals(files[i], b) }
        fails("a lost connection") { unpack(ByteArrayInputStream(sent.copyOf(sent.size / 2)), got) }
        fails("changed data") { unpack(ByteArrayInputStream(sent.clone().also { it[900] = 1; it[901] = 2; it[902] = 3 }), got) }
        // A phone that knows the public key but never saw the QR secret
        val spy = Pairing.Scanned(scanned.name, Seal.bytes(16), scanned.publicKey)
        fails("a phone that did not scan") { Pairing.open(offer, Pairing.hello(spy, session)) }
        fails("an old code") { Pairing.open(Pairing.offer(), hello) }
        assertNull(Pairing.scan("https://example.com")); assertNull(Pairing.scan("MEMORY1:zz:1:2"))
    }
}
