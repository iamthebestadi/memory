package com.symbiux.memory

import android.content.Intent
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs on an emulator or a phone with the test app only. It makes its own sample photos. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class DeviceTest {
    private val run = InstrumentationRegistry.getInstrumentation(); private val ctx = run.targetContext
    private val lib get() = (ctx.applicationContext as MemoryApp).library
    private fun shell(c: String) { run.uiAutomation.executeShellCommand(c).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }

    @Before fun permissions() {
        assertTrue("Only for the test app", ctx.packageName.endsWith(".test"))
        for (p in newer.mediaPermissions() + "android.permission.ACCESS_MEDIA_LOCATION") shell("pm grant ${ctx.packageName} $p")
    }

    private fun load(): List<Item> { val l = CountDownLatch(1); ui { lib.load { l.countDown() } }; assertTrue(l.await(30, TimeUnit.SECONDS)); return lib.items }
    private fun sample(n: Int): Item {
        val b = Bitmap.createBitmap(900, 700, Bitmap.Config.ARGB_8888); for (y in 0 until 700) for (x in 0 until 900) b.setPixel(x, y, 0xFF000000.toInt() or ((x * 255 / 900) shl 16) or ((y * 255 / 700) shl 8) or (n * 37 % 255))
        val time = System.currentTimeMillis() - n * 40_000_000L
        val u = lib.save("memory_test_$n.jpg", "image/jpeg", false, "DCIM/Camera/", time) { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }; lib.publish(u, time)
        return load().first { it.uri == u }
    }

    @Test fun a_trashAndRestoreKeepEveryByte() {
        val i = sample(1); val before = Seal.copy(lib.original(i.uri!!), null)
        val id = lib.sealed.add(i, "device", lib.clock(), Task())
        val row = lib.db.rows("id=?", id).first(); assertEquals(1, row.state)
        assertFalse("encrypted file must not contain a normal photo", java.io.File(ctx.filesDir, "sealed/$id.bin").readBytes().copyOf(3).contentEquals(byteArrayOf(-1, -40, -1)))
        lib.sealed.done(id, i); ctx.contentResolver.delete(i.uri!!, null, null)
        val back = lib.sealed.restore(lib.sealed.item(lib.db.rows("id=?", id).first())!!, Task())
        assertArrayEquals(before, Seal.copy(lib.original(back), null)); assertTrue(lib.db.rows("id=?", id).isEmpty())
    }

    @Test fun b_unfinishedCopiesAreCleanedUp() {
        lib.db.addRow(Row("half", "device", ByteArray(0), 0, 5, "content://media/external/images/media/1", 0)); java.io.File(ctx.filesDir, "sealed/half.part").writeText("x")
        lib.sealed.recover(); assertTrue(lib.db.rows("id='half'").isEmpty()); assertFalse(java.io.File(ctx.filesDir, "sealed/half.part").exists())
    }

    @Test fun c_pinRecoveryAndWaiting() {
        val s = Space(ctx, "try"); s.delete(); val code = s.setup("482915"); val note = s.lock("hello".toByteArray(), "x"); s.close()
        assertFalse(s.tryPin("111222")); assertTrue(s.tryPin("482915")); assertEquals("hello", String(s.unlock(note, "x"))); s.close()
        val again = Space(ctx, "try"); repeat(5) { again.tryPin("999111") }; assertTrue(again.wait() > 0); assertFalse("no guessing while waiting", again.tryPin("482915"))
        assertTrue(again.tryRecovery(code)); assertEquals("hello", String(again.unlock(note, "x"))); again.changePin("739164"); again.close(); assertTrue(again.tryPin("739164")); again.delete()
    }

    @Test fun d_noInternetPermission() { assertFalse(ctx.packageManager.getPackageInfo(ctx.packageName, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions!!.contains("android.permission.INTERNET")) }

    @Test fun e_everyScreenOpens() {
        repeat(6) { sample(it + 2) }; Look.guide = -1; shell("mkdir -p /data/local/tmp/memory")
        val app = run.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun picture(n: String) { Thread.sleep(1500); shell("screencap -p /data/local/tmp/memory/$n.png") }
        fun open(n: String, make: () -> Screen) { run.runOnMainSync { app.push(make()) }; picture(n); run.runOnMainSync { while (app.stack.size > 1) app.pop() }; Thread.sleep(400) }
        Thread.sleep(3000); picture("01-photos"); val i = load().first()
        open("02-viewer") { ViewerScreen(app, { lib.items }, i, null, false) }; open("03-settings") { SettingsScreen(app) }; open("04-customize") { CustomizeScreen(app) }; open("05-about") { AboutScreen(app) }; open("06-licences") { LicenceScreen(app) }
        open("07-clean") { CleanScreen(app) }; open("08-trash") { TrashScreen(app, false) }; open("09-organize") { OrganizeScreen(app) }; open("10-encryption") { EncryptionScreen(app) }; open("11-backup") { BackupScreen(app, false) }
        open("12-editor") { PhotoEditor(app, i, false) }; open("13-share-app") { ShareAppScreen(app) }; open("14-vault-setup") { VaultSetup(app) }
        for (g in 0..4) { Look.guide = g; open("2$g-guide") { GuideScreen(app) } }; Look.guide = -1
        for (t in listOf("Dark", "Light")) { Look.theme = t; run.runOnMainSync { app.goHome() }; picture("30-photos-$t") }
    }
}
