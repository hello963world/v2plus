package com.hamkar.v2plus.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.provider.MediaStore
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.TokenParser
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

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = AppState.isDarkMode
        setTheme(
            if (dark) com.google.android.material.R.style.Theme_Material3_Dark_NoActionBar
            else com.google.android.material.R.style.Theme_Material3_Light_NoActionBar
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
                toast("Camera Permission Denied")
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
                    Intent.createChooser(intent, "Select QRCode image"), REQUEST_GALLERY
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
            try {
                val bitmap = MediaStore.Images.Media.getBitmap(contentResolver, uri)
                    ?: BitmapFactory.decodeStream(contentResolver.openInputStream(uri))
                val text = decodeBitmap(bitmap)
                if (text != null) handleScannedText(text)
            } catch (e: Exception) {
                toast("Invalid image")
            }
        }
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
                toast("Error starting camera ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeImage(image: ImageProxy) {
        try {
            if (!importInFlight) {
                val plane = image.planes.firstOrNull()
                if (plane != null) {
                    val buffer = plane.buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    val source = PlanarYUVLuminanceSource(
                        bytes, image.width, image.height, 0, 0, image.width, image.height, false
                    )
                    val bitmap = BinaryBitmap(HybridBinarizer(source))
                    try {
                        val result = MultiFormatReader().decode(bitmap)
                        handleScannedText(result.text)
                    } catch (e: NotFoundException) {
                        // No code in this frame.
                    }
                }
            }
        } catch (e: Exception) {
            // Bad frame; the next one is already queued.
        } finally {
            image.close()
        }
    }

    private fun decodeBitmap(bitmap: Bitmap?): String? {
        if (bitmap == null) return null
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val source = RGBLuminanceSource(width, height, pixels)
        val binary = BinaryBitmap(HybridBinarizer(source))
        return try {
            MultiFormatReader().decode(binary).text
        } catch (e: Exception) {
            null
        }
    }

    /** Shared handler for camera and gallery results (the original d/u0 case 22). */
    private fun handleScannedText(text: String) {
        if (importInFlight) return
        val token = TokenParser.extract(text)
        if (token.isEmpty()) {
            runOnUiThread { toast("Invalid token") }
            return
        }
        if (!isOnline()) {
            runOnUiThread { toast("Please check your internet connection") }
            return
        }
        importInFlight = true
        Thread {
            runOnUiThread { toast("Checking subscription...") }
            when (CoreBridge.validateToken(token)) {
                CoreBridge.INVALID -> runOnUiThread {
                    importInFlight = false
                    toast("Invalid subscription")
                }
                CoreBridge.SERVER_ERROR -> runOnUiThread {
                    importInFlight = false
                    toast("Server connection error")
                }
                else -> {
                    if (token == AppState.subToken) {
                        runOnUiThread {
                            toast("This subscription is already saved")
                            finish()
                        }
                    } else {
                        AppState.subToken = token
                        SettingsStore.subToken = token
                        runOnUiThread {
                            toast("Subscription saved, please update")
                            setResult(Activity.RESULT_OK, Intent())
                            finish()
                        }
                    }
                }
            }
        }.start()
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val REQUEST_CAMERA_PERMISSION = 0
        private const val REQUEST_GALLERY = 33
    }
}
