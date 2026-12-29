package com.symbiux.memory

import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.hybrid.HpkeParameters
import com.google.crypto.tink.hybrid.HybridConfig
import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import com.google.crypto.tink.subtle.AesGcmJce
import com.google.crypto.tink.subtle.Hkdf
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.SeekableByteChannel
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * All encryption lives in this file. It only calls Google Tink and Bouncy Castle:
 * nothing here is a home-made cipher. No Android code, so it can be tested on a computer.
 */
object Seal {
    const val CHUNK = 1 shl 20 // files are encrypted in 1 MB chunks
    private val random = SecureRandom()

    init { HybridConfig.register() }

    fun bytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }
    fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")

    /** One purpose, one key: makes a separate key for [use] from [key]. */
    fun derive(key: ByteArray, use: String, salt: ByteArray = ByteArray(0)): ByteArray =
        Hkdf.computeHkdf("HMACSHA256", key, salt, use.toByteArray(), 32)

    private fun stream(key: ByteArray) = AesGcmHkdfStreaming(derive(key, "file"), "HmacSha256", 32, CHUNK, 0)

    /** Encrypting stream. [id] ties the content to one item, so files cannot be swapped. */
    fun writer(out: OutputStream, key: ByteArray, id: String): OutputStream =
        stream(key).newEncryptingStream(out, id.toByteArray())

    fun reader(input: InputStream, key: ByteArray, id: String): InputStream =
        stream(key).newDecryptingStream(input, id.toByteArray())

    /** Reads any position without opening the whole file. Used to play and seek videos. */
    fun channel(source: SeekableByteChannel, key: ByteArray, id: String): SeekableByteChannel =
        stream(key).newSeekableDecryptingChannel(source, id.toByteArray())

    /** Small pieces such as thumbnails and wrapped keys. */
    fun box(key: ByteArray, plain: ByteArray, id: String): ByteArray = AesGcmJce(key).encrypt(plain, id.toByteArray())
    fun unbox(key: ByteArray, sealed: ByteArray, id: String): ByteArray = AesGcmJce(key).decrypt(sealed, id.toByteArray())

    /** Copies everything and returns the SHA-256 of what was copied. [step] can throw to cancel. */
    fun copy(input: InputStream, out: OutputStream?, step: (Long) -> Unit = {}): ByteArray {
        val sha = sha256()
        val buffer = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            sha.update(buffer, 0, n)
            out?.write(buffer, 0, n)
            total += n
            step(total)
        }
        return sha.digest()
    }

    // ---- Public and private keys: the public half can only lock, the private half unlocks ----

    fun newPair(): KeysetHandle = KeysetHandle.generateNew(
        HpkeParameters.builder()
            .setKemId(HpkeParameters.KemId.DHKEM_X25519_HKDF_SHA256)
            .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
            .setAeadId(HpkeParameters.AeadId.AES_256_GCM)
            .setVariant(HpkeParameters.Variant.NO_PREFIX)
            .build()
    )

    fun publicBytes(pair: KeysetHandle): ByteArray =
        TinkProtoKeysetFormat.serializeKeysetWithoutSecret(pair.publicKeysetHandle)
    fun privateBytes(pair: KeysetHandle): ByteArray =
        TinkProtoKeysetFormat.serializeKeyset(pair, InsecureSecretKeyAccess.get())

    fun lockFor(publicKey: ByteArray, plain: ByteArray, id: String): ByteArray =
        TinkProtoKeysetFormat.parseKeysetWithoutSecret(publicKey)
            .getPrimitive(RegistryConfiguration.get(), HybridEncrypt::class.java)
            .encrypt(plain, id.toByteArray())

    fun unlockWith(privateKey: ByteArray, sealed: ByteArray, id: String): ByteArray =
        TinkProtoKeysetFormat.parseKeyset(privateKey, InsecureSecretKeyAccess.get())
            .getPrimitive(RegistryConfiguration.get(), HybridDecrypt::class.java)
            .decrypt(sealed, id.toByteArray())

    // ---- Passwords ----

    /** Argon2id: slow on purpose, so guessing a PIN or password is slow too. */
    fun argon(secret: String, salt: ByteArray, memoryKb: Int, rounds: Int): ByteArray {
        val g = Argon2BytesGenerator()
        g.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt).withMemoryAsKB(memoryKb).withIterations(rounds).withParallelism(1).build()
        )
        return ByteArray(32).also { g.generateBytes(secret.toCharArray(), it) }
    }
}

/** The recovery code: 130 random bits as 26 letters and digits, plus 2 that catch typing mistakes. */
object Recovery {
    private const val ABC = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no I, O, 0 or 1

    fun create(): String {
        val r = Seal.bytes(26)
        val body = r.map { ABC[it.toInt() and 31] }.joinToString("")
        return pretty(body + check(body))
    }

    fun clean(typed: String) = typed.uppercase().filter { it in ABC }
    fun pretty(code: String) = clean(code).chunked(4).joinToString("-")
    fun valid(typed: String): Boolean {
        val c = clean(typed)
        return c.length == 28 && check(c.take(26)) == c.takeLast(2)
    }
    private fun check(body: String): String {
        val h = Seal.sha256().digest(body.toByteArray())
        return "" + ABC[h[0].toInt() and 31] + ABC[h[1].toInt() and 31]
    }
}

/** What we remember about an encrypted photo or video. This is stored encrypted as well. */
data class Meta(
    val key: ByteArray, val name: String, val path: String, val mime: String, val video: Boolean,
    val taken: Long, val modified: Long, val size: Long, val w: Int, val h: Int, val duration: Long,
    val sha: ByteArray, val favourite: Boolean, val city: String
) {
    fun pack(): ByteArray {
        val b = ByteArrayOutputStream()
        DataOutputStream(b).run {
            writeByte(1); writeInt(key.size); write(key); writeUTF(name); writeUTF(path); writeUTF(mime); writeBoolean(video)
            writeLong(taken); writeLong(modified); writeLong(size); writeInt(w); writeInt(h); writeLong(duration)
            writeInt(sha.size); write(sha); writeBoolean(favourite); writeUTF(city)
        }
        return b.toByteArray()
    }

    companion object {
        fun unpack(b: ByteArray): Meta = DataInputStream(ByteArrayInputStream(b)).run {
            if (readByte().toInt() != 1) throw IOException("Unknown item format")
            fun part(): ByteArray {
                val n = readInt()
                if (n !in 0..64) throw IOException("Damaged item details")
                return ByteArray(n).also { readFully(it) }
            }
            Meta(part(), readUTF(), readUTF(), readUTF(), readBoolean(), readLong(), readLong(), readLong(), readInt(), readInt(),
                readLong(), part(), readBoolean(), readUTF())
        }
    }
}

/**
 * The format used to send files to another phone and for backups: a list of files inside one
 * encrypted stream. The encryption notices any change, repeat, new order or missing end.
 */
class PackWriter(out: OutputStream, key: ByteArray, purpose: String) {
    private val data = DataOutputStream(Seal.writer(out, key, purpose))

    fun start(count: Int, bytes: Long, title: String) { data.writeInt(count); data.writeLong(bytes); data.writeUTF(title); data.flush() }

    fun add(meta: Meta, extra: String, content: InputStream, step: (Long) -> Unit): ByteArray {
        data.writeByte(1)
        val m = meta.pack(); data.writeInt(m.size); data.write(m); data.writeUTF(extra); data.writeLong(meta.size)
        var sent = 0L
        val sha = Seal.copy(content, data) { sent = it; step(it) }
        if (sent != meta.size) throw IOException("A file changed while it was being read")
        data.write(sha)
        return sha
    }

    fun finish() { data.writeByte(0); data.close() }
}

class PackReader(input: InputStream, key: ByteArray, purpose: String) {
    private val data = DataInputStream(Seal.reader(input, key, purpose))
    var count = 0; private set
    var bytes = 0L; private set
    var title = ""; private set

    fun start() { count = data.readInt(); bytes = data.readLong(); title = data.readUTF() }

    /** Calls [each] with a stream of exactly one file. Returns false at the proper end of the pack. */
    fun next(each: (Meta, String, InputStream) -> ByteArray): Boolean {
        when (data.readByte().toInt()) {
            0 -> { if (data.read() != -1) throw IOException("Unexpected data after the end"); return false }
            1 -> Unit
            else -> throw IOException("Damaged pack")
        }
        val n = data.readInt()
        if (n !in 1..200_000) throw IOException("Damaged pack")
        val meta = Meta.unpack(ByteArray(n).also { data.readFully(it) })
        val extra = data.readUTF()
        val limited = Limited(data, data.readLong())
        val got = each(meta, extra, limited)
        if (limited.left != 0L) throw IOException("A file was not read completely")
        val expected = ByteArray(32).also { data.readFully(it) }
        if (!MessageDigest.isEqual(got, expected)) throw IOException("A file arrived damaged")
        return true
    }

    private class Limited(val from: InputStream, var left: Long) : InputStream() {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 0L) return -1
            if (len == 0) return 0
            val n = from.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw IOException("The pack ended too early")
            left -= n
            return n
        }
    }
}

/** The first message between two phones. Only the scanned phone can open it, and only the scanner could make it. */
object Pairing {
    class Offer(val pair: KeysetHandle, val secret: ByteArray, val name: String) {
        fun qr(): String = "MEMORY1:$name:" + hex(secret) + ":" + hex(Seal.publicBytes(pair))
    }
    class Scanned(val name: String, val secret: ByteArray, val publicKey: ByteArray)

    fun offer() = Offer(Seal.newPair(), Seal.bytes(16), hex(Seal.bytes(6)))
    fun scan(text: String): Scanned? {
        val p = text.split(":")
        if (p.size != 4 || p[0] != "MEMORY1" || p[1].length != 12) return null
        return Scanned(p[1], unhex(p[2])?.takeIf { it.size == 16 } ?: return null, unhex(p[3]) ?: return null)
    }

    private fun purpose(secret: ByteArray) = "memory-transfer-" + hex(Seal.derive(secret, "pairing"))
    fun hello(to: Scanned, sessionKey: ByteArray) = Seal.lockFor(to.publicKey, sessionKey, purpose(to.secret))
    fun open(offer: Offer, hello: ByteArray) = Seal.unlockWith(Seal.privateBytes(offer.pair), hello, purpose(offer.secret))

    /** Both phones show these 4 digits. */
    fun digits(sessionKey: ByteArray): String {
        val d = Seal.derive(sessionKey, "digits")
        return "%04d".format((((d[0].toInt() and 255) shl 16) or ((d[1].toInt() and 255) shl 8) or (d[2].toInt() and 255)) % 10000)
    }

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 255) }
    fun unhex(s: String): ByteArray? {
        if (s.isEmpty() || s.length % 2 != 0 || s.any { it !in "0123456789abcdef" }) return null
        return ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
