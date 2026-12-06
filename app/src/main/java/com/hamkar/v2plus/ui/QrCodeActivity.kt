package com.hamkar.v2plus.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.TokenParser
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.data.SettingsStore
import java.util.concurrent.Executors

/**
 * QR import: CameraX preview + ZXing analysis, plus a gallery picker.
 * (The original reached the same result through obfuscated CameraX
 * internals; this is the clean equivalent.)
 */
class QrCodeActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private val cameraExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var importInFlight = false

    /**
     * Last rejected scan text. The camera analyzer sees the same code
     * every frame; without this latch an invalid/offline code would
     * spam a toast per frame. One toast per distinct text.
     */
    @Volatile
    private var lastRejectedText: String? = null

    /**
     * Reused reader (a fresh one per frame is wasteful). TRY_HARDER +
     * QR-only hints materially help rotated / low-light codes.
     */
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            )
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = AppState.isDarkMode
        setTheme(
            if (dark) com.hamkar.v2plus.R.style.Theme_V2PLUS_Dark
            else com.hamkar.v2plus.R.style.Theme_V2PLUS
        )
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        setContentView(if (dark) R.layout.activity_qrcode_dark else R.layout.activity_qrcode_light)
        applyEdgeToEdge()
        with(Motion) { applyWindowMotion() }

        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(
            if (dark) R.id.qrcode_toolbar_dark else R.id.qrcode_toolbar_light
        )
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        previewView = findViewById(R.id.activity_main_previewView)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                toast(getString(R.string.qr_camera_permission_denied), kind = Notifier.Kind.ERROR)
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(
            if (AppState.isDarkMode) R.menu.qrcode_items_dark else R.menu.qrcode_items_light,
            menu,
        )
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> {
                finish()
                return true
            }
            R.id.top_galley -> {
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" }
                @Suppress("DEPRECATION")
                startActivityForResult(
                    Intent.createChooser(intent, getString(R.string.qr_select_image)), REQUEST_GALLERY
                )
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    @Deprecated("Kept for parity with the original's request codes")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_GALLERY && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            // Decoding a full-size photo on the main thread janks (and
            // can OOM); sample + decode on a worker instead. The whole
            // block is guarded against Throwable, not just Exception:
            // OutOfMemoryError is an Error, and an unguarded OOM on
            // this bare thread (large gallery image, low-RAM device)
            // would kill the process instead of degrading to a toast.
            Thread {
                try {
                    val bitmap = loadBitmapSampled(uri)
                    if (bitmap == null) {
                        runOnUiThread {
                            toast(getString(R.string.qr_read_image_failed), kind = Notifier.Kind.ERROR)
                        }
                        return@Thread
                    }
                    try {
                        val text = decodeBitmap(bitmap)
                        if (text != null) {
                            handleScannedText(text)
                        } else {
                            // Previously this failure was silent.
                            runOnUiThread {
                                toast(getString(R.string.qr_no_code_in_image))
                            }
                        }
                    } finally {
                        bitmap.recycle()
                    }
                } catch (t: Throwable) {
                    AppLog.w(
                        "QR",
                        "gallery decode failed: ${t.javaClass.simpleName}",
                    )
                    runOnUiThread {
                        toast(getString(R.string.qr_read_image_failed), kind = Notifier.Kind.ERROR)
                    }
                }
            }.start()
        }
    }

    override fun onDestroy() {
        cameraExecutor.shutdown()
        super.onDestroy()
    }

    /**
     * Loads a gallery image downsampled to at most ~1024 px on the
     * long edge (ample for QR decode; the previous ~2048 px ceiling
     * quadrupled the decode pass's pixel-array and bitmap memory)
     * with EXIF orientation applied, so rotated phone photos decode
     * upright.
     */
    private fun loadBitmapSampled(uri: Uri): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 512) {
                sample *= 2
            }
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            } ?: return null
            val rotation = try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    when (ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                    )) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            } catch (e: Exception) {
                0f
            }
            if (rotation == 0f) {
                bitmap
            } else {
                val rotated = rotateBitmap(bitmap, rotation)
                // Free the un-rotated original before the decode
                // pass allocates its pixel array.
                if (rotated !== bitmap) bitmap.recycle()
                rotated
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun rotateBitmap(bitmap: Bitmap, degrees: Float): Bitmap {
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build()
                preview.surfaceProvider = previewView.surfaceProvider
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { image -> analyzeImage(image) }
                provider.unbindAll()
                provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
                )
            } catch (e: Exception) {
                toast(getString(R.string.qr_camera_start_failed, e.message), kind = Notifier.Kind.ERROR)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeImage(image: ImageProxy) {
        try {
            if (!importInFlight) {
                val source = luminanceFromFrame(image)
                if (source != null) {
                    val text = decodeSource(source)
                    if (text != null) handleScannedText(text)
                }
            }
        } catch (e: Exception) {
            // Bad frame; the next one is already queued.
        } finally {
            image.close()
        }
    }

    /**
     * Builds an upright luminance source from a YUV_420_888 frame.
     * The old code fed the raw plane buffer to ZXing as if rows were
     * tightly packed and the frame upright: on devices where
     * rowStride > width the image was garbled, and the sensor's
     * landscape frame was never rotated for the portrait screen —
     * both make real codes undecodable.
     */
    private fun luminanceFromFrame(image: ImageProxy): LuminanceSource? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val buffer = plane.buffer
        val bytes = ByteArray(width * height)
        if (pixelStride == 1 && rowStride == width) {
            buffer.get(bytes, 0, minOf(bytes.size, buffer.remaining()))
        } else {
            val row = ByteArray(rowStride)
            for (y in 0 until height) {
                val offset = y * rowStride
                if (offset >= buffer.capacity()) break
                buffer.position(offset)
                buffer.get(row, 0, minOf(rowStride, buffer.remaining()))
                if (pixelStride == 1) {
                    System.arraycopy(row, 0, bytes, y * width, width)
                } else {
                    for (x in 0 until width) {
                        bytes[y * width + x] = row[x * pixelStride]
                    }
                }
            }
        }
        val rotated = rotateLuminance(bytes, width, height, image.imageInfo.rotationDegrees)
        val sourceWidth = if (image.imageInfo.rotationDegrees % 180 == 0) width else height
        val sourceHeight = if (image.imageInfo.rotationDegrees % 180 == 0) height else width
        return PlanarYUVLuminanceSource(
            rotated, sourceWidth, sourceHeight, 0, 0, sourceWidth, sourceHeight, false
        )
    }

    /** Rotates packed luminance bytes by 0/90/180/270 degrees. */
    private fun rotateLuminance(
        bytes: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int,
    ): ByteArray {
        return when ((rotationDegrees % 360 + 360) % 360) {
            90 -> ByteArray(bytes.size).also { out ->
                for (y in 0 until height) for (x in 0 until width) {
                    out[x * height + (height - 1 - y)] = bytes[y * width + x]
                }
            }
            180 -> ByteArray(bytes.size).also { out ->
                for (i in bytes.indices) out[bytes.size - 1 - i] = bytes[i]
            }
            270 -> ByteArray(bytes.size).also { out ->
                for (y in 0 until height) for (x in 0 until width) {
                    out[(width - 1 - x) * height + y] = bytes[y * width + x]
                }
            }
            else -> bytes
        }
    }

    /** Decodes one source, retrying inverted (light-on-dark codes). */
    private fun decodeSource(source: LuminanceSource): String? {
        // MultiFormatReader is not thread-safe; camera and gallery
        // decode on different threads.
        synchronized(reader) {
            try {
                return reader.decode(BinaryBitmap(HybridBinarizer(source))).text
            } catch (e: NotFoundException) {
                // Fall through to inverted.
            } catch (e: Exception) {
                return null
            } finally {
                reader.reset()
            }
            return try {
                reader.decode(BinaryBitmap(HybridBinarizer(source.invert()))).text
            } catch (e: Exception) {
                null
            } finally {
                reader.reset()
            }
        }
    }

    private fun decodeBitmap(bitmap: Bitmap): String? {
        // EXIF orientation is already applied at load; still try the
        // quarter turns for screenshots/photos without EXIF data.
        // The turns rotate the extracted pixel array, not the
        // Bitmap: the old code allocated up to three extra full-size
        // bitmaps and never recycled the intermediates, which could
        // OOM the process on a large gallery image.
        var width = bitmap.width
        var height = bitmap.height
        var pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        repeat(4) { attempt ->
            val text = decodeSource(RGBLuminanceSource(width, height, pixels))
            if (text != null) return text
            if (attempt < 3) {
                pixels = QrPixelRotation.rotate90Clockwise(pixels, width, height)
                val swap = width
                width = height
                height = swap
            }
        }
        return null
    }

    /** Shared handler for camera and gallery results (the original d/u0 case 22). */
    private fun handleScannedText(text: String) {
        if (importInFlight) return
        // Same rejected code still in view: don't re-toast/re-validate.
        if (text == lastRejectedText) return
        // QR content may be the bare token, a v2plus://import/<token>
        // link, or surrounding text — TokenParser handles all three.
        val token = TokenParser.extract(text)
        if (token.isEmpty()) {
            rejectOnce(text, getString(R.string.qr_no_token))
            return
        }
        if (!isOnline()) {
            rejectOnce(text, getString(R.string.qr_check_connection))
            return
        }
        lastRejectedText = null
        importInFlight = true
        Thread {
            runOnUiThread { toast(getString(R.string.token_checking)) }
            when (CoreBridge.validateToken(token)) {
                CoreBridge.INVALID -> runOnUiThread {
                    importInFlight = false
                    lastRejectedText = text
                    toast(getString(R.string.qr_invalid_token), kind = Notifier.Kind.ERROR)
                }
                CoreBridge.SERVER_ERROR -> runOnUiThread {
                    importInFlight = false
                    lastRejectedText = text
                    toast(getString(R.string.qr_server_unreachable), kind = Notifier.Kind.ERROR)
                }
                else -> {
                    if (token.equals(AppState.subToken, ignoreCase = true)) {
                        runOnUiThread {
                            toast(getString(R.string.qr_already_saved))
                            finish()
                        }
                    } else {
                        AppState.subToken = token
                        SettingsStore.subToken = token
                        runOnUiThread {
                            // MainActivity wipes + auto-updates on RESULT_OK.
                            toast(getString(R.string.qr_saved), kind = Notifier.Kind.SUCCESS)
                            setResult(Activity.RESULT_OK, Intent())
                            finish()
                        }
                    }
                }
            }
        }.start()
    }

    /** Reports a rejection once per distinct scanned text (no per-frame spam). */
    private fun rejectOnce(text: String, message: String) {
        if (lastRejectedText == text) return
        lastRejectedText = text
        runOnUiThread { toast(message, kind = Notifier.Kind.ERROR) }
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun toast(message: String, kind: Notifier.Kind = Notifier.Kind.INFO) {
        Notifier.show(this, kind, message, long = true)
    }

    companion object {
        private const val REQUEST_CAMERA_PERMISSION = 0
        private const val REQUEST_GALLERY = 33
    }
}
