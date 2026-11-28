package com.timestamp.pro

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var cameraExecutor: ExecutorService
    private lateinit var rootContainer: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var webView: WebView

    private var imageCapture: ImageCapture? = null
    private var cameraControlCamera: Camera? = null
    private var lensFacing: Int = CameraSelector.LENS_FACING_BACK
    private var isLicenseVerified: Boolean = false
    private var isCameraLiveActive: Boolean = false
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var cameraChooserPhotoUri: Uri? = null

    private var pendingCamLeft: Int = -1
    private var pendingCamTop: Int = -1
    private var pendingCamWidth: Int = -1
    private var pendingCamHeight: Int = -1

    private val prefsName = "timestamp_license_prefs"
    private val keyLicenseCode = "saved_license_key"

    // Isi dengan URL Web App Google Apps Script kamu jika ingin verifikasi online ke Spreadsheet
    private val licenseScriptUrl = "MASUKKAN_URL_WEB_APP_APPS_SCRIPT_KAMU_DI_SINI"

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val cameraGranted = result[Manifest.permission.CAMERA] == true
        if (cameraGranted) {
            isCameraLiveActive = true
            setCameraLiveSurface(true)
            requestCanvasRectFromWeb()
            startCamera()
        } else {
            isCameraLiveActive = false
            setCameraLiveSurface(false)
            notifyWebStatus("Izin kamera ditolak. Kamu tetap bisa pilih foto/video dari galeri.")
        }
    }

    private val webFileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val cb = filePathCallback
        filePathCallback = null
        val capturedPhotoUri = cameraChooserPhotoUri
        cameraChooserPhotoUri = null

        if (cb == null) return@registerForActivityResult

        if (result.resultCode == RESULT_OK) {
            val parsed = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            if (parsed != null && parsed.isNotEmpty()) {
                cb.onReceiveValue(parsed)
                return@registerForActivityResult
            }
            val dataUri = result.data?.data
            if (dataUri != null) {
                cb.onReceiveValue(arrayOf(dataUri))
                return@registerForActivityResult
            }
            if (capturedPhotoUri != null) {
                cb.onReceiveValue(arrayOf(capturedPhotoUri))
                return@registerForActivityResult
            }
        }
        cb.onReceiveValue(null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()

        setupUi()

        val deviceId = getUniqueDeviceId()
        val savedKey = getSavedLicenseKey()

        if (savedKey.isNotEmpty() && verifyLicenseLocally(deviceId, savedKey)) {
            isLicenseVerified = true
            loadWebApp()
        } else {
            showLicenseDialog(deviceId, savedKey)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupUi() {
        rootContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0B1120"))
        }

        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            visibility = View.GONE
        }
        rootContainer.addView(previewView)

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0B1120"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            }
            addJavascriptInterface(NativeBridge(), "NativeBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    setCameraLiveSurface(isCameraLiveActive)
                    if (isCameraLiveActive) {
                        requestCanvasRectFromWeb()
                    }
                    notifyWebStatus("UI Web aktif.")
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.let {
                        runOnUiThread { it.grant(it.resources) }
                    }
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {
                    callback?.invoke(origin, true, false)
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    isCameraLiveActive = false
                    setCameraLiveSurface(false)

                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback
                    cameraChooserPhotoUri = null

                    val extraIntents = mutableListOf<Intent>()

                    val capturePhotoIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                    if (capturePhotoIntent.resolveActivity(packageManager) != null) {
                        try {
                            val photoFile = File(cacheDir, "chooser_${System.currentTimeMillis()}.jpg")
                            val authority = "${packageName}.fileprovider"
                            val uri = FileProvider.getUriForFile(this@MainActivity, authority, photoFile)
                            cameraChooserPhotoUri = uri
                            capturePhotoIntent.putExtra(MediaStore.EXTRA_OUTPUT, uri)
                            capturePhotoIntent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                            extraIntents.add(capturePhotoIntent)
                        } catch (ex: Exception) {
                            Log.w("MainActivity", "FileProvider foto tidak tersedia, lanjut tanpa EXTRA_OUTPUT", ex)
                            extraIntents.add(capturePhotoIntent)
                        }
                    }

                    val captureVideoIntent = Intent(MediaStore.ACTION_VIDEO_CAPTURE)
                    if (captureVideoIntent.resolveActivity(packageManager) != null) {
                        extraIntents.add(captureVideoIntent)
                    }

                    val pickIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                    }

                    val docIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                    }
                    extraIntents.add(docIntent)

                    val chooserIntent = Intent.createChooser(pickIntent, "Pilih Foto / Video / Kamera").apply {
                        putExtra(Intent.EXTRA_INITIAL_INTENTS, extraIntents.toTypedArray())
                    }

                    return try {
                        webFileChooserLauncher.launch(chooserIntent)
                        true
                    } catch (ex: Exception) {
                        Log.e("MainActivity", "Gagal membuka file chooser", ex)
                        this@MainActivity.filePathCallback = null
                        cameraChooserPhotoUri = null
                        false
                    }
                }
            }
        }
        rootContainer.addView(webView)

        setContentView(rootContainer)
    }

    private fun applyPreviewRectPx(left: Int, top: Int, width: Int, height: Int) {
        if (width <= 10 || height <= 10) return
        val params = FrameLayout.LayoutParams(width, height).apply {
            leftMargin = left
            topMargin = top
        }
        previewView.layoutParams = params
        previewView.requestLayout()
    }

    private fun requestCanvasRectFromWeb() {
        runOnUiThread {
            if (!::webView.isInitialized) return@runOnUiThread
            webView.evaluateJavascript(
                """
                (function() {
                  var c = document.getElementById('outputCanvas');
                  if (!c || !window.NativeBridge || !window.NativeBridge.updateCameraRect) return;
                  var r = c.getBoundingClientRect();
                  var dpr = window.devicePixelRatio || 1;
                  window.NativeBridge.updateCameraRect(
                    Math.round(r.left * dpr),
                    Math.round(r.top * dpr),
                    Math.round(r.width * dpr),
                    Math.round(r.height * dpr)
                  );
                })();
                """.trimIndent(),
                null
            )
        }
    }

    private fun setCameraLiveSurface(active: Boolean) {
        runOnUiThread {
            if (active) {
                previewView.visibility = View.VISIBLE
                if (pendingCamWidth > 10 && pendingCamHeight > 10) {
                    applyPreviewRectPx(pendingCamLeft, pendingCamTop, pendingCamWidth, pendingCamHeight)
                }
                webView.setBackgroundColor(Color.TRANSPARENT)
                webView.evaluateJavascript(
                    "document.documentElement.classList.add('cam-live-mode'); document.body.classList.add('cam-live-mode');",
                    null
                )
            } else {
                previewView.visibility = View.GONE
                webView.setBackgroundColor(Color.parseColor("#0B1120"))
                webView.evaluateJavascript(
                    "document.documentElement.classList.remove('cam-live-mode'); document.body.classList.remove('cam-live-mode');",
                    null
                )
            }
        }
    }

    private fun resolveWebAssetUrl(): String {
        val candidates = listOf(
            "web/index.html",
            "aplikasi/src/utama/aset/web/index.html",
            "index.html"
        )
        for (path in candidates) {
            try {
                assets.open(path).close()
                return "file:///android_asset/$path"
            } catch (_: Exception) {
            }
        }
        return "file:///android_asset/web/index.html"
    }

    private fun loadWebApp() {
        val targetUrl = resolveWebAssetUrl()
        runOnUiThread {
            if (webView.url != targetUrl) {
                webView.loadUrl(targetUrl)
            }
        }
    }

    private fun notifyWebStatus(message: String) {
        val safeMsg = message.replace("\\", "\\\\").replace("'", "\\'")
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "if (typeof window.onNativeStatus === 'function') window.onNativeStatus('$safeMsg');",
                    null
                )
            }
        }
    }

    private fun notifyWebLampState(isOn: Boolean) {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "if (typeof window.onNativeLampState === 'function') window.onNativeLampState($isOn);",
                    null
                )
            }
        }
    }

    inner class NativeBridge {
        @JavascriptInterface
        fun updateCameraRect(left: Int, top: Int, width: Int, height: Int) {
            pendingCamLeft = left
            pendingCamTop = top
            pendingCamWidth = width
            pendingCamHeight = height
            runOnUiThread {
                if (isCameraLiveActive) {
                    applyPreviewRectPx(left, top, width, height)
                }
            }
        }

        @JavascriptInterface
        fun openCamera(facing: String? = null) {
            runOnUiThread {
                if (!isLicenseVerified) {
                    showLicenseDialog(getUniqueDeviceId(), getSavedLicenseKey())
                    return@runOnUiThread
                }
                if (facing == "user") {
                    lensFacing = CameraSelector.LENS_FACING_FRONT
                } else if (facing == "environment") {
                    lensFacing = CameraSelector.LENS_FACING_BACK
                }
                isCameraLiveActive = true
                setCameraLiveSurface(true)
                requestCanvasRectFromWeb()
                ensurePermissionsAndCamera()
            }
        }

        @JavascriptInterface
        fun switchCamera(facing: String? = null) {
            runOnUiThread {
                if (!isLicenseVerified) return@runOnUiThread
                lensFacing = when (facing) {
                    "user" -> CameraSelector.LENS_FACING_FRONT
                    "environment" -> CameraSelector.LENS_FACING_BACK
                    else -> if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                        CameraSelector.LENS_FACING_FRONT
                    } else {
                        CameraSelector.LENS_FACING_BACK
                    }
                }
                isCameraLiveActive = true
                setCameraLiveSurface(true)
                requestCanvasRectFromWeb()
                ensurePermissionsAndCamera()
            }
        }

        @JavascriptInterface
        fun setTorch(enabled: Boolean) {
            runOnUiThread {
                try {
                    cameraControlCamera?.cameraControl?.enableTorch(enabled)
                    notifyWebLampState(enabled)
                } catch (ex: Exception) {
                    Log.e("MainActivity", "Gagal mengatur torch", ex)
                }
            }
        }

        @JavascriptInterface
        fun capturePhoto() {
            runOnUiThread {
                if (!isLicenseVerified) return@runOnUiThread
                takePhotoWithTimestamp()
            }
        }
    }

    private fun getUniqueDeviceId(): String {
        val androidId = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID)
        return if (androidId.isNullOrBlank()) "UNKNOWN-DEVICE" else androidId.uppercase(Locale.ROOT)
    }

    private fun getSavedLicenseKey(): String {
        val prefs = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        return prefs.getString(keyLicenseCode, "").orEmpty()
    }

    private fun storeLicenseKey(key: String) {
        val prefs = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        prefs.edit().putString(keyLicenseCode, key).apply()
    }

    private fun verifyLicenseLocally(deviceId: String, key: String): Boolean {
        val cleanKey = key.trim().uppercase(Locale.ROOT)
        if (cleanKey.isEmpty()) return false
        val expectedSuffix = deviceId.takeLast(4)
        return cleanKey == "TS-BUDI-001" || (cleanKey.startsWith("TS-") && cleanKey.endsWith(expectedSuffix))
    }

    private fun runLicenseVerification(
        inputKey: String,
        onResult: (valid: Boolean, message: String) -> Unit
    ) {
        cameraExecutor.execute {
            val deviceId = getUniqueDeviceId()
            val trimmedUrl = licenseScriptUrl.trim()

            if (trimmedUrl.startsWith("http://") || trimmedUrl.startsWith("https://")) {
                try {
                    val encodedKey = URLEncoder.encode(inputKey.trim(), "UTF-8")
                    val encodedDevice = URLEncoder.encode(deviceId, "UTF-8")
                    val sep = if (trimmedUrl.contains("?")) "&" else "?"
                    val fullUrl = "$trimmedUrl${sep}key=$encodedKey&license_key=$encodedKey&deviceId=$encodedDevice&device_id=$encodedDevice"

                    val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 10000
                        readTimeout = 10000
                    }

                    val code = conn.responseCode
                    val body = if (code in 200..299) {
                        conn.inputStream.bufferedReader().use { it.readText() }
                    } else {
                        conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    }
                    conn.disconnect()

                    val clean = body.trim()
                    val lower = clean.lowercase(Locale.ROOT)
                    val isOnlineValid = code in 200..299 && (
                        lower.contains("\"valid\":true") ||
                            lower.contains("\"valid\": true") ||
                            lower.contains("\"status\":\"active\"") ||
                            lower.contains("\"status\": \"active\"") ||
                            lower == "valid" ||
                            lower == "active" ||
                            lower == "ok"
                        )

                    if (isOnlineValid) {
                        onResult(true, "Lisensi aktif")
                        return@execute
                    }

                    if (verifyLicenseLocally(deviceId, inputKey)) {
                        onResult(true, "Lisensi aktif (lokal)")
                        return@execute
                    }

                    val errMsg = if (clean.isNotEmpty() && clean.length < 120) {
                        clean
                    } else {
                        "Kode lisensi tidak valid untuk perangkat ini"
                    }
                    onResult(false, errMsg)
                    return@execute
                } catch (ex: Exception) {
                    Log.e("MainActivity", "Gagal cek lisensi online", ex)
                }
            }

            val isLocalValid = verifyLicenseLocally(deviceId, inputKey)
            if (isLocalValid) {
                onResult(true, "Lisensi valid")
            } else {
                onResult(false, "Kode lisensi tidak valid untuk perangkat ini")
            }
        }
    }

    private fun showLicenseDialog(deviceId: String, currentKey: String) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_license, null)
        val deviceIdLabel = dialogView.findViewById<TextView>(R.id.tvDeviceIdInfo)
        val licenseKeyField = dialogView.findViewById<EditText>(R.id.etLicenseKey)
        val licenseStatusLabel = dialogView.findViewById<TextView>(R.id.tvLicenseStatus)
        val activateBtn = dialogView.findViewById<Button>(R.id.btnVerifyLicense)

        deviceIdLabel?.text = "Device ID: $deviceId"
        licenseKeyField?.setText(currentKey)
        licenseStatusLabel?.text = ""

        val dialog = AlertDialog.Builder(this)
            .setTitle("Aktivasi Lisensi Aplikasi")
            .setView(dialogView)
            .setCancelable(false)
            .create()

        activateBtn?.setOnClickListener {
            val inputKey = licenseKeyField?.text?.toString()?.trim().orEmpty()
            if (inputKey.isEmpty()) {
                licenseStatusLabel?.text = "Masukkan kode lisensi terlebih dahulu"
                return@setOnClickListener
            }

            activateBtn.isEnabled = false
            activateBtn.text = "Memeriksa..."
            licenseStatusLabel?.text = ""

            runLicenseVerification(inputKey) { valid: Boolean, message: String ->
                runOnUiThread {
                    activateBtn.isEnabled = true
                    activateBtn.text = "Aktifkan"
                    if (valid) {
                        storeLicenseKey(inputKey)
                        isLicenseVerified = true
                        dialog.dismiss()
                        Toast.makeText(this, "Lisensi aktif", Toast.LENGTH_SHORT).show()
                        loadWebApp()
                    } else {
                        licenseStatusLabel?.text = message
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        dialog.show()
    }

    private fun ensurePermissionsAndCamera() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

        if (needed.isEmpty()) {
            startCamera()
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            try {
                val cameraProvider = cameraProviderFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                imageCapture = ImageCapture.Builder().build()

                cameraProvider.unbindAll()
                val selector = CameraSelector.Builder()
                    .requireLensFacing(lensFacing)
                    .build()
                cameraControlCamera = cameraProvider.bindToLifecycle(
                    this,
                    selector,
                    preview,
                    imageCapture
                )
                val label = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                    "Kamera depan native aktif."
                } else {
                    "Kamera belakang native aktif."
                }
                notifyWebStatus(label)
            } catch (ex: Exception) {
                Log.e("MainActivity", "Gagal mengikat kamera", ex)
                isCameraLiveActive = false
                setCameraLiveSurface(false)
                notifyWebStatus("Kamera native gagal dibuka (${ex.javaClass.simpleName}).")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhotoWithTimestamp() {
        val capture = imageCapture ?: return
        val tempFile = File(cacheDir, "raw_${System.currentTimeMillis()}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    val bitmap = BitmapFactory.decodeFile(tempFile.absolutePath)
                    tempFile.delete()
                    if (bitmap != null) {
                        val formatter = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())
                        val stamped = stampBitmap(bitmap, "TIMESTAMP CAMERA\nWaktu : ${formatter.format(Date())}")
                        saveAndShowBitmap(stamped)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.e("MainActivity", "Gagal mengambil foto", exception)
                    notifyWebStatus("Gagal mengambil foto.")
                }
            }
        )
    }

    private fun stampBitmap(source: Bitmap, timestampText: String): Bitmap {
        val mutableBitmap = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(mutableBitmap)
        val lines = timestampText.lines()

        val textSizePx = (mutableBitmap.width * 0.032f).coerceIn(24f, 64f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = textSizePx
            typeface = Typeface.MONOSPACE
        }

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#99000000")
        }

        val padding = textSizePx * 0.5f
        val lineHeight = paint.fontSpacing
        val maxLineWidth = lines.maxOfOrNull { paint.measureText(it) } ?: 0f
        val boxHeight = lineHeight * lines.size + padding * 2f
        val boxWidth = maxLineWidth + padding * 2f

        val left = padding
        val bottom = mutableBitmap.height - padding
        val top = bottom - boxHeight
        val right = left + boxWidth

        canvas.drawRect(left, top, right, bottom, bgPaint)

        var currentY = top + padding - paint.ascent()
        for (line in lines) {
            canvas.drawText(line, left + padding, currentY, paint)
            currentY += lineHeight
        }

        return mutableBitmap
    }

    private fun saveAndShowBitmap(bitmap: Bitmap) {
        cameraExecutor.execute {
            try {
                val outFile = File(cacheDir, "stamped_${System.currentTimeMillis()}.jpg")
                FileOutputStream(outFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 92, fos)
                }
                MediaStore.Images.Media.insertImage(
                    contentResolver,
                    outFile.absolutePath,
                    outFile.name,
                    "Timestamp Photo"
                )
                runOnUiThread {
                    notifyWebStatus("Foto tersimpan ke Galeri: ${outFile.name}")
                }
            } catch (ex: Exception) {
                Log.e("MainActivity", "Gagal menyimpan foto", ex)
                runOnUiThread {
                    notifyWebStatus("Gagal menyimpan foto ke Galeri.")
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
