@file:Suppress("ClassName")
package com.symbiux.memory

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import android.hardware.biometrics.BiometricManager
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.util.Size
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import java.io.InputStream
import java.nio.ByteBuffer

/** Android features that changed between versions are kept together here. */
object newer {
    fun mediaPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
        Build.VERSION.SDK_INT >= 33 -> arrayOf("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO")
        else -> arrayOf("android.permission.READ_EXTERNAL_STORAGE")
    }
    /** True when Android 14+ was told to show only some photos. */
    fun partial(c: Context) = Build.VERSION.SDK_INT >= 34 && c.checkSelfPermission("android.permission.READ_MEDIA_IMAGES") != 0 && c.checkSelfPermission("android.permission.READ_MEDIA_VISUAL_USER_SELECTED") == 0

    fun nearbyPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 33 -> arrayOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_ADVERTISE", "android.permission.BLUETOOTH_CONNECT", "android.permission.NEARBY_WIFI_DEVICES")
        Build.VERSION.SDK_INT >= 31 -> arrayOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_ADVERTISE", "android.permission.BLUETOOTH_CONNECT", "android.permission.ACCESS_FINE_LOCATION")
        else -> arrayOf("android.permission.ACCESS_FINE_LOCATION")
    }

    private fun limit(max: Int) = ImageDecoder.OnHeaderDecodedListener { d, info, _ ->
        val s = maxOf(info.size.width, info.size.height)
        if (s > max) d.setTargetSize((info.size.width.toLong() * max / s).toInt().coerceAtLeast(1), (info.size.height.toLong() * max / s).toInt().coerceAtLeast(1))
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE // editors need to read the pixels
        d.isMutableRequired = false
    }
    fun decode(r: ContentResolver, u: Uri, max: Int): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(r, u), limit(max))
    fun decode(b: ByteBuffer, max: Int): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(b), limit(max))
    fun moving(b: ByteBuffer): Drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(b)).also { (it as? android.graphics.drawable.Animatable)?.start() }
    fun thumbnail(r: ContentResolver, u: Uri, size: Int): Bitmap = r.loadThumbnail(u, Size(size, size), null)
    fun requireOriginal(u: Uri): Uri = MediaStore.setRequireOriginal(u)
    fun exif(s: InputStream) = ExifInterface(s)
    fun exif(f: java.io.FileDescriptor) = ExifInterface(f)

    fun deleteRequest(r: ContentResolver, u: List<Uri>): PendingIntent = MediaStore.createDeleteRequest(r, u)
    fun canManage(c: Context) = Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(c)

    fun canUseFinger(c: Context) = c.getSystemService(BiometricManager::class.java)?.canAuthenticate(15) == 0
    fun version(c: Context): Pair<String, Long> = c.packageManager.getPackageInfo(c.packageName, 0).let { (it.versionName ?: "") to it.longVersionCode }

    fun fullScreen(w: Window) { w.setDecorFitsSystemWindows(false); w.statusBarColor = 0; w.navigationBarColor = 0; w.isNavigationBarContrastEnforced = false }
    fun barIcons(w: Window, dark: Boolean) {
        val m = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        w.insetsController?.setSystemBarsAppearance(if (dark) 0 else m, m)
    }
    /** Space taken by the status bar, navigation bar, camera hole and keyboard. */
    fun edges(v: View, f: (Int, Int, Int, Int) -> Unit) = v.setOnApplyWindowInsetsListener { _, i ->
        val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()); val k = i.getInsets(WindowInsets.Type.ime())
        f(b.left, b.top, b.right, maxOf(b.bottom, k.bottom)); i
    }

    /** Gives another app a read-only view of an encrypted item, decrypted piece by piece in memory. */
    fun proxy(c: Context, bytes: VideoBytes): ParcelFileDescriptor {
        val t = HandlerThread("share").apply { start() }
        return c.getSystemService(StorageManager::class.java)!!.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, object : ProxyFileDescriptorCallback() {
            override fun onGetSize() = bytes.size
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try { bytes.readAt(offset, data, 0, size).coerceAtLeast(0) } catch (e: Exception) { throw android.system.ErrnoException("read", android.system.OsConstants.EIO) }
            override fun onRelease() { bytes.close(); t.quitSafely() }
        }, Handler(t.looper))
    }
}
