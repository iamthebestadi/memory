package com.symbiux.memory

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream

/**
 * Sends photos between two phones without internet. Nearby Connections only carries the data:
 * everything is encrypted by Memory first, with a new key for each transfer (see Pairing in Seal.kt).
 */
private const val SERVICE = "com.symbiux.memory.share"
private const val PURPOSE = "transfer"

/** The page both sides show during a transfer. */
abstract class LinkScreen(app: MainActivity) : Screen(app, true) {
    protected val near: ConnectionsClient = Nearby.getConnectionsClient(app.applicationContext)
    @Volatile protected var over = false
    private var big: android.widget.TextView? = null; private var bar: Bar? = null; private var small: android.widget.TextView? = null; private var last = 0L; private var lastBytes = 0L
    protected fun running(title: String, digits: String): View {
        big = k.text("0%", 72f, Font.heavy); bar = k.progress(); small = k.note("Starting…")
        app.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        return page(k.text(title, 24f, Font.heavy), big, bar, small, k.card(0, k.row(12, k.wide(k.text("Locked so only this phone can open it. Codes must match.", 14f)), k.text(digits, 26f, Font.heavy))), k.button("Cancel", ink.line) { stop("Cancelled"); app.pop() })
    }
    protected fun progress(done: Long, all: Long, n: Int, of: Int) {
        val now = System.currentTimeMillis(); if (now - last < 400 && done < all) return
        val speed = if (last > 0) (done - lastBytes) * 1000 / (now - last).coerceAtLeast(1) else 0; last = now; lastBytes = done
        ui { val p = if (all > 0) (done * 100 / all).toInt() else 100; big?.text = "$p%"; bar?.value = p; small?.text = "$n of $of, ${megabytes(done)} of ${megabytes(all)}" + if (speed > 0) ", ${megabytes(speed)} per second" else "" }
    }
    protected open fun stop(why: String?) { if (over) return; over = true; near.stopAdvertising(); near.stopDiscovery(); near.stopAllEndpoints(); app.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); if (why != null) app.toast(why) }
    override fun back(): Boolean { stop(null); return false }
    protected fun problem(e: Exception?) = ui { if (!over) { stop("The phones could not connect. Turn on Bluetooth, Wi-Fi and location, then try again."); app.pop() } }
}

class ReceiveScreen(app: MainActivity) : LinkScreen(app) {
    private val offer = Pairing.offer(); private var peer = ""; @Volatile private var key: ByteArray? = null; private var used = false
    private lateinit var holder: FrameLayout
    override fun build(): View {
        holder = FrameLayout(app).apply { setBackgroundColor(ink.back) }
        val qr = QRCodeWriter().encode(offer.qr(), BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 2))
        val b = Bitmap.createBitmap(qr.width, qr.height, Bitmap.Config.ARGB_8888); for (y in 0 until qr.height) for (x in 0 until qr.width) b.setPixel(x, y, if (qr.get(x, y)) 0xFF101820.toInt() else -1)
        val pic = Square(app).apply { addView(ImageView(app).apply { setImageDrawable(android.graphics.drawable.BitmapDrawable(app.resources, b).apply { isFilterBitmap = false }); scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = "Code to scan with the other phone" }, FILL, FILL); background = shape(-1, 26f); setPadding(10.dp(), 10.dp(), 10.dp(), 10.dp()) }
        holder.addView(page(k.top("Receive") { back(); app.pop() }, pic, k.text("Scan this with the other phone", 18f, Font.heavy).apply { gravity = Gravity.CENTER }, k.note("New code every time. Expires in 2 minutes.").apply { gravity = Gravity.CENTER },
            k.card(4, k.line(R.drawable.ic_check, "Encrypted on the sending phone", "256-bit, with a new key for each transfer", null, null), k.line(R.drawable.ic_check, "Opens only on this phone", "Anyone nearby sees scrambled data", null, null), k.line(R.drawable.ic_check, "Checked after it arrives", "Damaged or changed files are rejected", null, null))), FILL, FILL)
        app.permit(newer.nearbyPermissions()) { listen() }
        mainThread.postDelayed({ if (!used && !over) { stop("The code expired. Open Receive again for a new one."); if (app.stack.lastOrNull() === this) app.pop() } }, 120_000)
        return holder
    }
    private fun listen() { if (over) return
        near.startAdvertising(offer.name, SERVICE, object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(id: String, i: ConnectionInfo) { if (used) near.rejectConnection(id) else near.acceptConnection(id, payloads) } // the encrypted first message decides who is let in
            override fun onConnectionResult(id: String, r: ConnectionResolution) { if (r.status.isSuccess) peer = id }
            override fun onDisconnected(id: String) { if (id == peer && key != null && !over) { stop("The connection was lost. Files that arrived complete were kept."); app.pop() } }
        }, AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()).addOnFailureListener { problem(it) } }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, p: Payload) {
            if (p.type == Payload.Type.BYTES && !used) {
                val k = try { Pairing.open(offer, p.asBytes()!!) } catch (e: Exception) { near.disconnectFromEndpoint(id); return } // did not scan this code
                used = true; key = k; peer = id; near.stopAdvertising()
                holder.removeAllViews(); holder.addView(running("Receiving", Pairing.digits(k)), FILL, FILL); holder.requestApplyInsets()
                near.sendPayload(id, Payload.fromBytes(Seal.box(Seal.derive(k, "ready"), "ready".toByteArray(), "ready")))
            } else if (p.type == Payload.Type.STREAM && id == peer) { val k = key ?: return; key = k; Thread { take(p, k) }.start() }
        }
        override fun onPayloadTransferUpdate(id: String, u: PayloadTransferUpdate) = Unit
    }

    /** Each file goes to a hidden, unfinished place first. It appears in the gallery only when complete and correct. */
    private fun take(p: Payload, key: ByteArray) {
        val made = ArrayList<String>(); var title = ""
        try {
            val r = PackReader(p.asStream()!!.asInputStream().buffered(1 shl 18), key, PURPOSE); r.start(); title = r.title
            if (app.filesDir.usableSpace < r.bytes + 100_000_000) throw IOException("Not enough free space on this phone")
            var before = 0L; var n = 0
            while (r.next { m, _, s ->
                    n++; var h = ByteArray(0)
                    val uri = lib.save(m.name.replace('/', '_'), m.mime, m.video, if (m.video) "Movies/Memory received/" else "Pictures/Memory received/", m.taken) { o -> h = Seal.copy(s, o) { d -> if (over) throw IOException("Cancelled"); progress(before + d, r.bytes, n, r.count) } }
                    if (!h.contentEquals(m.sha)) { app.contentResolver.delete(uri, null, null); throw IOException("A file arrived damaged") }
                    lib.publish(uri, m.taken); made += "m:" + android.content.ContentUris.parseId(uri); before += m.size; h
                }) Unit
            near.sendPayload(peer, Payload.fromBytes(Seal.box(Seal.derive(key, "done"), "done".toByteArray(), "done")))
            ui { if (title.isNotEmpty()) { val a = lib.db.albums("main").firstOrNull { it.name == title }?.id ?: Albums.create(lib, title, "main"); lib.db.put(a, made); lib.db.seeEvent(made) } // the sender's album name is used, no guessing
                mainThread.postDelayed({ stop(null) }, 1500); app.pop(); app.toast(count(made.size, "item") + " received" + if (title.isNotEmpty()) " in $title" else ""); app.refresh() }
        } catch (e: Exception) { ui { if (!over) { stop((e.message?.takeIf { e is IOException && it.length < 80 } ?: "The transfer stopped") + ". ${made.size} complete files were kept."); app.pop() }; app.refresh() } }
    }
}

class SendScreen(app: MainActivity, private val list: List<Item>) : LinkScreen(app) {
    private val key = Seal.bytes(32); private var peer = ""; private var album = ""; private var found = false
    private lateinit var holder: FrameLayout; private var scanner: Scanner? = null
    override val secret = list.any { it.row?.space == "vault" }

    override fun build(): View {
        holder = FrameLayout(app).apply { setBackgroundColor(ink.back) }
        val name = k.field("", "Album name (optional)")
        val see = Square(app).apply { background = shape(ink.card, 26f); clipToOutline = true }
        holder.addView(page(k.top("Share") { back(); app.pop() }, k.text(count(list.size, "item") + ", " + megabytes(list.sumOf { it.size }), 16f, Font.bold), name, see,
            k.text("Point the camera at the code", 18f, Font.heavy).apply { gravity = Gravity.CENTER }, k.note("On the other phone, open Memory, tap Share, then Receive on this phone.").apply { gravity = Gravity.CENTER }), FILL, FILL)
        app.permit(newer.nearbyPermissions() + arrayOf("android.permission.CAMERA", "android.permission.ACCESS_MEDIA_LOCATION")) {
            if (app.checkSelfPermission("android.permission.CAMERA") != 0) { app.toast("Memory needs the camera to scan the code"); return@permit }
            if (over) return@permit
            scanner = Scanner(app) { t -> val s = Pairing.scan(t) ?: return@Scanner false; album = name.text.toString().trim(); app.keyboard(false); ui { connect(s) }; true }.also { see.addView(it, FILL, FILL) }
        }
        return holder
    }

    private fun connect(s: Pairing.Scanned) {
        if (found) return; found = true; scanner?.close()
        holder.removeAllViews(); holder.addView(running("Sending", Pairing.digits(key)), FILL, FILL); holder.requestApplyInsets()
        near.startDiscovery(SERVICE, object : EndpointDiscoveryCallback() {
            override fun onEndpointFound(id: String, i: DiscoveredEndpointInfo) { if (i.endpointName == s.name && peer.isEmpty()) { peer = id; near.stopDiscovery()
                near.requestConnection("Memory", id, object : ConnectionLifecycleCallback() {
                    override fun onConnectionInitiated(e: String, c: ConnectionInfo) { near.acceptConnection(e, payloads) }
                    override fun onConnectionResult(e: String, r: ConnectionResolution) { if (r.status.isSuccess) near.sendPayload(e, Payload.fromBytes(Pairing.hello(s, key))) else problem(null) }
                    override fun onDisconnected(e: String) { if (!over) { stop("The connection was lost. Your originals are untouched."); app.pop() } }
                }).addOnFailureListener { problem(it) } } }
            override fun onEndpointLost(id: String) = Unit
        }, DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()).addOnFailureListener { problem(it) }
        mainThread.postDelayed({ if (peer.isEmpty() && !over) problem(null) }, 45_000)
    }

    private val payloads = object : PayloadCallback() {
        private var sent = false
        override fun onPayloadReceived(id: String, p: Payload) { val b = p.asBytes() ?: return
            // Only the phone that showed the code can make these answers
            if (!sent) { try { Seal.unbox(Seal.derive(key, "ready"), b, "ready") } catch (e: Exception) { return problem(null) }; sent = true; give(id) }
            else { try { Seal.unbox(Seal.derive(key, "done"), b, "done") } catch (e: Exception) { return }; stop(null); app.pop(); app.toast(count(list.size, "item") + " sent and checked") }
        }
        override fun onPayloadTransferUpdate(id: String, u: PayloadTransferUpdate) = Unit
    }

    private fun give(id: String) {
        val out = PipedOutputStream(); val pipe = PipedInputStream(out, 1 shl 20)
        near.sendPayload(id, Payload.fromStream(pipe))
        Thread {
            try {
                val total = list.sumOf { it.size }; val w = PackWriter(out, key, PURPOSE); w.start(list.size, total, album); var before = 0L
                list.forEachIndexed { n, i ->
                    fun open() = if (i.uri != null) lib.original(i.uri) else lib.input(i)
                    val size = if (i.uri != null) open().use { s -> var c = 0L; val b = ByteArray(1 shl 16); while (true) { val r = s.read(b); if (r < 0) break; c += r }; c } else i.size
                    val sha = i.meta?.sha ?: open().use { Seal.copy(it, null) { if (over) throw IOException("Cancelled") } }
                    open().use { s -> w.add(Meta(ByteArray(0), i.name, "", i.mime, i.video, i.taken, i.modified, size, i.w, i.h, i.duration, sha, false, ""), "", s) { d -> if (over) throw IOException("Cancelled"); progress(before + d, total, n + 1, list.size) } }
                    before += i.size
                }
                w.finish()
            } catch (e: Exception) { try { out.close() } catch (x: Exception) { }; ui { if (!over) { stop((e.message?.takeIf { e is IOException && it.length < 80 } ?: "The transfer stopped") + ". Your originals are untouched."); app.pop() } } }
        }.start()
    }
    override fun stop(why: String?) { scanner?.close(); super.stop(why) }
}

/** Camera view that looks for a QR code. Pictures are only read in memory, never saved. */
class Scanner(private val app: MainActivity, private val found: (String) -> Boolean) : FrameLayout(app) {
    private val tex = TextureView(app); private var cam: CameraDevice? = null; private var reader: ImageReader? = null; private var session: CameraCaptureSession? = null
    private val thread = HandlerThread("scan").apply { start() }; private val h = Handler(thread.looper); @Volatile private var closed = false
    private val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
    init { addView(tex, FILL, FILL); tex.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, hh: Int) = start(s)
        override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, hh: Int) = Unit
        override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { close(); return true }
        override fun onSurfaceTextureUpdated(s: SurfaceTexture) = Unit } }

    @android.annotation.SuppressLint("MissingPermission")
    private fun start(s: SurfaceTexture) { try {
        val m = app.getSystemService(CameraManager::class.java)!!
        val id = m.cameraIdList.firstOrNull { m.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } ?: m.cameraIdList.first()
        val map = m.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val size = map.getOutputSizes(ImageFormat.YUV_420_888).filter { it.width in 900..1950 }.minByOrNull { Math.abs(it.width - 1280) } ?: map.getOutputSizes(ImageFormat.YUV_420_888).first()
        s.setDefaultBufferSize(size.width, size.height)
        // The camera picture is wide while the phone is upright: stretch it back and crop to the square
        val f = size.width.toFloat() / size.height; tex.post { tex.scaleY = f }
        val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2); reader = r
        r.setOnImageAvailableListener({ q ->
            val im = q.acquireLatestImage() ?: return@setOnImageAvailableListener
            try { val p = im.planes[0]; val b = ByteArray(p.buffer.remaining()); p.buffer.get(b); val t = read(b, p.rowStride, im.width, im.height); if (t != null && !closed && found(t)) closed = true } catch (e: Exception) { } finally { im.close() }
        }, h)
        m.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(c: CameraDevice) { if (closed) { c.close(); return }; cam = c; val a = Surface(s); val b = r.surface
                @Suppress("DEPRECATION")
                c.createCaptureSession(listOf(a, b), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(x: CameraCaptureSession) { session = x; try { x.setRepeatingRequest(c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(a); addTarget(b); set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) }.build(), null, h) } catch (e: Exception) { } }
                    override fun onConfigureFailed(x: CameraCaptureSession) = ui { app.toast("The camera could not start") }
                }, h) }
            override fun onDisconnected(c: CameraDevice) = c.close()
            override fun onError(c: CameraDevice, e: Int) { c.close(); ui { app.toast("The camera could not start") } }
        }, h) } catch (e: Exception) { app.toast("The camera could not start") } }

    private fun read(b: ByteArray, stride: Int, w: Int, hh: Int): String? {
        val src = PlanarYUVLuminanceSource(b, stride, b.size / stride, 0, 0, w, minOf(hh, b.size / stride), false)
        for (s in listOf(src, src.invert())) try { return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(s)), hints).text } catch (e: com.google.zxing.ReaderException) { }
        return null
    }
    fun close() { if (!thread.isAlive) return; closed = true; h.post { try { session?.close(); cam?.close(); reader?.close() } catch (e: Exception) { }; thread.quitSafely() } }
}
