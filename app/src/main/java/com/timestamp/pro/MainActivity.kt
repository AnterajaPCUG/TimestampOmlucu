package com.timestamp.pro

import android.Manifest
import android.app.AlertDialog
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var webView: WebView

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing: Int = CameraSelector.LENS_FACING_BACK
    private var torchEnabled: Boolean = false
    private var licenseDialog: AlertDialog? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        if (cameraGranted && LicenseManager.isLocallyVerified(this)) {
            startNativeCamera()
        } else if (!cameraGranted) {
            notifyJsStatus("Izin kamera ditolak. Aktifkan izin Kamera di pengaturan aplikasi.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        webView = findViewById(R.id.webView)

        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER

        setupWebView()
        requestNeededPermissions()
        checkLicenseGate()
    }

    private fun requestNeededPermissions() {
        val needed = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun checkLicenseGate() {
        val savedKey = LicenseManager.getSavedLicenseKey(this)
        if (savedKey.isNotBlank()) {
            LicenseManager.verifyLicenseOnline(this, savedKey) { result ->
                runOnUiThread {
                    if (result.allowed) {
                        licenseDialog?.dismiss()
                        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            startNativeCamera()
                        } else {
                            requestNeededPermissions()
                        }
                    } else {
                        showLicenseDialog(result.message)
                    }
                }
            }
        } else {
            showLicenseDialog("Masukkan kode lisensi resmi dari penjual.")
        }
    }

    private fun showLicenseDialog(initialMessage: String) {
        if (licenseDialog?.isShowing == true) {
            licenseDialog?.findViewById<TextView>(R.id.tvLicenseStatus)?.text = initialMessage
            return
        }

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_license, null)
        val tvDevice = view.findViewById<TextView>(R.id.tvDeviceIdInfo)
        val etKey = view.findViewById<EditText>(R.id.etLicenseKey)
        val tvStatus = view.findViewById<TextView>(R.id.tvLicenseStatus)
        val btnVerify = view.findViewById<Button>(R.id.btnVerifyLicense)

        tvDevice.text = "Device ID: ${LicenseManager.getDeviceId(this)}"
        etKey.setText(LicenseManager.getSavedLicenseKey(this))
        tvStatus.text = initialMessage

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()

        btnVerify.setOnClickListener {
            val entered = etKey.text.toString().trim()
            btnVerify.isEnabled = false
            tvStatus.text = "Memeriksa lisensi ke server..."

            LicenseManager.verifyLicenseOnline(this, entered) { result ->
                runOnUiThread {
                    btnVerify.isEnabled = true
                    tvStatus.text = result.message
                    if (result.allowed) {
                        dialog.dismiss()
                        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            startNativeCamera()
                        } else {
                            requestNeededPermissions()
                        }
                    }
                }
            }
        }

        licenseDialog = dialog
        dialog.show()
    }

    private fun setupWebView() {
        webView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        webView.addJavascriptInterface(NativeBridge(), "NativeBridge")

        webView.webViewClient = WebViewClient()
        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.grant(request.resources)
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, true, false)
            }
        }

        webView.loadUrl("file:///android_asset/web/index.html")
    }

    private fun startNativeCamera() {
        val hasCamPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasCamPerm) {
            requestNeededPermissions()
            return
        }

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()
                bindCameraUseCases()
            } catch (e: Exception) {
                notifyJsStatus("Gagal membuka kamera native: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }

        imageCapture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()

        val selector = CameraSelector.Builder()
            .requireLensFacing(lensFacing)
            .build()

        try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, imageCapture)
            if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                torchEnabled = false
                notifyJsLampState(false)
            } else {
                camera?.cameraControl?.enableTorch(torchEnabled)
            }
            val label = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                "Kamera Depan aktif."
            } else {
                "Kamera Belakang aktif."
            }
            notifyJsStatus(label)
        } catch (e: Exception) {
            notifyJsStatus("Gagal pindah kamera: ${e.message}")
        }
    }

    private fun takeNativePhotoToGallery() {
        val capture = imageCapture ?: run {
            notifyJsStatus("Kamera belum siap memotret.")
            return
        }

        val fileName = "Timestamp_${System.currentTimeMillis()}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/TimestampLicenseApp")
            }
        }

        val outputOptions = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ).build()

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    notifyJsStatus("Foto tersimpan ke Galeri: $fileName")
                }

                override fun onError(exception: ImageCaptureException) {
                    notifyJsStatus("Gagal menyimpan foto: ${exception.message}")
                }
            }
        )
    }

    private fun notifyJsStatus(msg: String) {
        val safe = msg.replace("'", "\\'")
        webView.post {
            webView.evaluateJavascript("if (window.onNativeStatus) window.onNativeStatus('$safe');", null)
        }
    }

    private fun notifyJsLampState(isOn: Boolean) {
        webView.post {
            webView.evaluateJavascript("if (window.onNativeLampState) window.onNativeLampState($isOn);", null)
        }
    }

    inner class NativeBridge {
        @JavascriptInterface
        fun switchCamera() {
            runOnUiThread {
                lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                    CameraSelector.LENS_FACING_FRONT
                } else {
                    CameraSelector.LENS_FACING_BACK
                }
                bindCameraUseCases()
            }
        }

        @JavascriptInterface
        fun setTorch(enable: Boolean) {
            runOnUiThread {
                torchEnabled = enable
                try {
                    if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                        camera?.cameraControl?.enableTorch(enable)
                    }
                } catch (_: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun capturePhoto() {
            runOnUiThread {
                takeNativePhotoToGallery()
            }
        }
    }
}
