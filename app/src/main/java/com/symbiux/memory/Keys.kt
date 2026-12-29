package com.symbiux.memory

import android.content.Context
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keys held by the phone's secure hardware. They can be used by Memory but never copied out. */
object Hardware {
    private val store: KeyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    fun has(alias: String) = store.containsAlias(alias)
    fun remove(alias: String) = try { store.deleteEntry(alias) } catch (e: Exception) { }
    private fun existing(alias: String) = store.getKey(alias, null) as? SecretKey

    /** Tries the extra-secure chip first, then the normal secure hardware. */
    private fun make(algorithm: String, spec: (Boolean) -> KeyGenParameterSpec): SecretKey {
        for (strong in listOf(true, false)) try {
            return KeyGenerator.getInstance(algorithm, "AndroidKeyStore").apply { init(spec(strong)) }.generateKey()
        } catch (e: Exception) { if (!strong) throw e }
        error("unreachable")
    }

    fun aes(alias: String, create: Boolean, fingerprint: Boolean = false): SecretKey =
        existing(alias) ?: if (!create) throw IllegalStateException("The phone's security key is missing") else make(KeyProperties.KEY_ALGORITHM_AES) { strong ->
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256)
                .apply {
                    if (fingerprint) {
                        setUserAuthenticationRequired(true)
                        setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                        setInvalidatedByBiometricEnrollment(true) // a newly added finger cannot open the vault
                    }
                    if (strong) setIsStrongBoxBacked(true)
                }.build()
        }

    fun hmac(alias: String, create: Boolean, data: ByteArray): ByteArray {
        val key = existing(alias) ?: if (!create) throw IllegalStateException("The phone's security key is missing") else make(KeyProperties.KEY_ALGORITHM_HMAC_SHA256) { strong ->
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).apply { if (strong) setIsStrongBoxBacked(true) }.build()
        }
        return Mac.getInstance("HmacSHA256").run { init(key); doFinal(data) }
    }

    fun encryptCipher(key: SecretKey): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
    fun decryptCipher(key: SecretKey, iv: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }
    fun wrap(alias: String, plain: ByteArray): ByteArray = encryptCipher(aes(alias, true)).let { it.iv + it.doFinal(plain) }
    fun unwrap(alias: String, b: ByteArray): ByteArray = decryptCipher(aes(alias, false), b.copyOf(12)).doFinal(b, 12, b.size - 12)
}

/** Writes a small file so that a crash leaves either the old or the new version, never half of one. */
fun File.writeSafely(b: ByteArray) {
    val t = File(path + ".new")
    FileOutputStream(t).use { it.write(b); it.fd.sync() }
    if (!t.renameTo(this)) throw java.io.IOException("Could not save $name")
}

/**
 * One separate set of keys. There are three: "device" (Trash), "gallery" and "vault".
 * Opening one never opens another. The public half can lock new items at any time.
 * The private half is only in memory while the space is open.
 */
class Space(private val ctx: Context, val name: String) {
    private val file = File(ctx.filesDir, "keys/$name.json").apply { parentFile!!.mkdirs() }
    private var j: JSONObject? = if (file.exists()) JSONObject(file.readText()) else null
    @Volatile private var secret: ByteArray? = null

    val exists get() = j != null
    val open get() = secret != null
    val fingerprint get() = j?.has("bio") == true && Hardware.has("$name.bio")
    fun close() { secret?.fill(0); secret = null }

    private fun b(k: String): ByteArray = Base64.decode(j!!.getString(k), Base64.NO_WRAP)
    private fun JSONObject.b(k: String, v: ByteArray) = put(k, Base64.encodeToString(v, Base64.NO_WRAP))
    private fun save() = file.writeSafely(j.toString().toByteArray())

    fun lock(plain: ByteArray, id: String): ByteArray = Seal.lockFor(b("pub"), plain, id)
    fun unlock(sealed: ByteArray, id: String): ByteArray = Seal.unlockWith(secret ?: throw IllegalStateException("Locked"), sealed, id)

    /** The Trash uses a key that opens by itself on this phone only. */
    fun openDevice() {
        if (j == null) {
            val pair = Seal.newPair(); val s = Seal.privateBytes(pair)
            j = JSONObject().b("pub", Seal.publicBytes(pair)).b("dev", Hardware.wrap("$name.dev", s))
            save()
        }
        if (secret == null) secret = Hardware.unwrap("$name.dev", b("dev"))
    }

    /** Creates the keys. Returns the recovery code, which is shown once and never stored. */
    fun setup(pin: String): String {
        check(j == null) { "Already set up" }
        val pair = Seal.newPair(); val s = Seal.privateBytes(pair)
        j = JSONObject().b("pub", Seal.publicBytes(pair))
        putPin(pin, s)
        val code = putRecovery(s)
        save(); secret = s
        return code
    }

    private fun pinKey(pin: String, salt: ByteArray, rounds: Int, create: Boolean): ByteArray {
        // The PIN alone is not enough and the phone's key alone is not enough: both are mixed
        val slow = Seal.argon(pin, salt, 65536, rounds)
        return Seal.derive(slow + Hardware.hmac("$name.pin", create, salt), "pin")
    }

    private fun putPin(pin: String, s: ByteArray) {
        val salt = Seal.bytes(16)
        val t = SystemClock.elapsedRealtime(); Seal.argon("000000", salt, 65536, 1)
        val rounds = (700 / (SystemClock.elapsedRealtime() - t).coerceAtLeast(1)).toInt().coerceIn(2, 8)
        j!!.b("salt", salt).put("rounds", rounds).b("byPin", Seal.box(pinKey(pin, salt, rounds, true), s, name))
        j!!.put("wrong", 0)
    }

    private fun putRecovery(s: ByteArray): String {
        val code = Recovery.create(); val salt = Seal.bytes(16)
        j!!.b("recSalt", salt).b("byRec", Seal.box(Seal.derive(Recovery.clean(code).toByteArray(), "recovery", salt), s, name))
        return code
    }

    fun changePin(pin: String) { putPin(pin, secret!!); save() }
    fun newRecovery(): String = putRecovery(secret!!).also { save() }

    private fun boots() = Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, 0)

    /** Milliseconds to wait before the next try. Uses time since start-up, so changing the clock does not help. */
    fun wait(): Long {
        val o = j ?: return 0
        val w = Smart.pinWait(o.optInt("wrong"))
        if (w == 0L) return 0
        val now = SystemClock.elapsedRealtime()
        // After a restart the full wait begins again
        if (o.optInt("boot") != boots() || o.optLong("at") > now) { o.put("boot", boots()).put("at", now); save() }
        return (o.getLong("at") + w - now).coerceAtLeast(0)
    }

    /** Slow on purpose: call it from the background. */
    fun tryPin(pin: String): Boolean {
        if (wait() > 0) return false
        // Count the try first, so closing the app cannot give free guesses
        j!!.put("wrong", j!!.optInt("wrong") + 1).put("boot", boots()).put("at", SystemClock.elapsedRealtime()); save()
        secret = try { Seal.unbox(pinKey(pin, b("salt"), j!!.getInt("rounds"), false), b("byPin"), name) } catch (e: Exception) { return false }
        j!!.put("wrong", 0); save()
        return true
    }

    /** Works even when the phone's own key is lost. */
    fun tryRecovery(code: String): Boolean {
        if (!Recovery.valid(code)) return false
        secret = try { Seal.unbox(Seal.derive(Recovery.clean(code).toByteArray(), "recovery", b("recSalt")), b("byRec"), name) } catch (e: java.security.GeneralSecurityException) { return false }
        Hardware.remove("$name.pin") // the next PIN gets a fresh phone key
        return true
    }

    /** Step 1 of turning on or using the fingerprint: a cipher that only works after a real scan. */
    fun fingerCipher(enable: Boolean): Cipher? = try {
        if (enable) { Hardware.remove("$name.bio"); Hardware.encryptCipher(Hardware.aes("$name.bio", true, true)) }
        else Hardware.decryptCipher(Hardware.aes("$name.bio", false), b("bioIv"))
    } catch (e: Exception) { if (!enable) dropFinger(); null } // fingerprints changed: ask for the PIN instead

    fun fingerDone(enable: Boolean, c: Cipher): Boolean = try {
        if (enable) { j!!.b("bioIv", c.iv).b("bio", c.doFinal(secret!!)) } else { secret = c.doFinal(b("bio")); j!!.put("wrong", 0) }
        save(); true
    } catch (e: Exception) { false }

    fun dropFinger() { j?.remove("bio"); j?.remove("bioIv"); Hardware.remove("$name.bio"); if (j != null) save() }

    /** Forgets this space completely. Only called when it holds no items. */
    fun delete() { close(); for (k in listOf("pin", "bio", "dev")) Hardware.remove("$name.$k"); file.delete(); j = null }
}

object Finger {
    fun available(ctx: Context) = newer.canUseFinger(ctx)

    fun ask(app: MainActivity, title: String, space: Space, enable: Boolean, done: (Boolean) -> Unit) {
        val cipher = space.fingerCipher(enable) ?: return done(false)
        val stop = android.os.CancellationSignal()
        app.asking = true
        BiometricPrompt.Builder(app).setTitle(title).setNegativeButton("Use PIN", app.mainExecutor) { _, _ -> app.asking = false; done(false) }
            .setAllowedAuthenticators(15) // strong fingerprint or face only
            .build().authenticate(BiometricPrompt.CryptoObject(cipher), stop, app.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    app.asking = false
                    done(result.cryptoObject?.cipher?.let { space.fingerDone(enable, it) } == true)
                }
                override fun onAuthenticationError(code: Int, message: CharSequence) { app.asking = false; if (code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) done(false) }
            })
    }
}
