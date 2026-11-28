package com.timestamp.pro

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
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
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var webView: WebView
    private lateinit var licenseManager: LicenseManager

    private var imageCapture: ImageCapture? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var lensFacing: Int = CameraSelector.LENS_FACING_BACK
    private var torchEnabled: Boolean = false
    private var isLicenseVerified: Boolean = false
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private lateinit var cameraExecutor: ExecutorService

    private val requiredPermissions: Array<String>
        get() = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            } else {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
            }
        }.toTypedArray()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val cameraGranted = grants[Manifest.permission.CAMERA] == true || hasCameraPermission()
        if (cameraGranted && isLicenseVerified) {
            startNativeCamera()
        } else if (!cameraGranted) {
            notifyJsStatus("Izin kamera belum diberikan. Buka Pengaturan untuk mengaktifkannya.")
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        val results: Array<Uri>? = if (result.resultCode == RESULT_OK) {
            val clipData = result.data?.clipData
            val dataUri = result.data?.data
            when {
                clipData != null && clipData.itemCount > 0 -> {
                    Array(clipData.itemCount) { idx -> clipData.getItemAt(idx).uri }
                }
                dataUri != null -> arrayOf(dataUri)
                else -> null
            }
        } else {
            null
        }
        callback.onReceiveValue(results)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        webView = findViewById(R.id.webView)
        licenseManager = createLicenseManager()
        cameraExecutor = Executors.newSingleThreadExecutor()

        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.setBackgroundColor(Color.BLACK)

        setupWebView()
        checkLicenseAndStart()
    }
        private fun createLicenseManager(): LicenseManager {
        return try {
            val ctor = LicenseManager::class.java.getConstructor(Context::class.java)
            ctor.newInstance(this)
        } catch (_: Exception) {
            LicenseManager::class.java.getDeclaredConstructor().newInstance()
        }
    }

    private fun readDeviceId(): String {
        val candidates = listOf("getAndroidId", "getDeviceId", "deviceId")
        for (name in candidates) {
            try {
                val method = licenseManager.javaClass.getMethod(name)
                val value = method.invoke(licenseManager)?.toString()
                if (!value.isNullOrBlank()) return value
            } catch (_: Exception) {
            }
        }
        return Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "UNKNOWN_DEVICE"
    }

    private fun readSavedLicenseKey(): String? {
        val candidates = listOf("getSavedLicenseKey", "getLicenseKey", "loadLicenseKey")
        for (name in candidates) {
            try {
                val method = licenseManager.javaClass.getMethod(name)
                val value = method.invoke(licenseManager)?.toString()
                if (!value.isNullOrBlank()) return value
            } catch (_: Exception) {
            }
        }
        val prefs = getSharedPreferences("timestamp_license_prefs", Context.MODE_PRIVATE)
        return prefs.getString("license_key", null)
    }

    private fun storeLicenseKey(key: String) {
        val candidates = listOf("saveLicenseKey", "setLicenseKey", "storeLicenseKey")
        for (name in candidates) {
            try {
                val method = licenseManager.javaClass.getMethod(name, String::class.java)
                method.invoke(licenseManager, key)
                return
            } catch (_: Exception) {
            }
        }
        val prefs = getSharedPreferences("timestamp_license_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString("license_key", key).apply()
    }

    private fun runLicenseVerification(key: String, onResult: (Boolean, String) -> Unit) {
        val methodNames = listOf("verifyLicense", "validateLicense", "checkLicense")
        for (name in methodNames) {
            try {
                val method = licenseManager.javaClass.methods.firstOrNull {
                    it.name == name && it.parameterTypes.size == 2 && String::class.java.isAssignableFrom(it.parameterTypes[0])
                }
                if (method != null) {
                    val callbackProxy: (Boolean, String) -> Unit = { valid: Boolean, msg: String ->
                        onResult(valid, msg)
                    }
                    method.invoke(licenseManager, key, callbackProxy)
                    return
                }
            } catch (_: Exception) {
            }
        }

        try {
            val singleArgMethod = licenseManager.javaClass.methods.firstOrNull {
                it.name in methodNames && it.parameterTypes.size == 1 && String::class.java.isAssignableFrom(it.parameterTypes[0])
            }
            if (singleArgMethod != null) {
                val res = singleArgMethod.invoke(licenseManager, key)
                val valid = res == true
                onResult(valid, if (valid) "Lisensi aktif" else "Lisensi tidak valid")
                return
            }
        } catch (_: Exception) {
        }

        onResult(false, "Gagal memanggil verifikasi lisensi")
    }

    private fun checkLicenseAndStart() {
        val savedKey = readSavedLicenseKey()
        val deviceId = readDeviceId()

        if (savedKey.isNullOrBlank()) {
            showLicenseDialog(deviceId, "")
            return
        }

        notifyJsStatus("Memverifikasi lisensi perangkat...")
        runLicenseVerification(savedKey) { valid: Boolean, message: String ->
            runOnUiThread {
                if (valid) {
                    isLicenseVerified = true
                    ensurePermissionsAndCamera()
                } else {
                    isLicenseVerified = false
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    showLicenseDialog(deviceId, savedKey)
                }
            }
        }
    }

    private fun showLicenseDialog(deviceId: String, currentKey: String) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_license, null)
        val deviceIdView = dialogView.findViewById<TextView>(R.id.tvDeviceId)
        val licenseKeyInput = dialogView.findViewById<EditText>(R.id.etLicenseKey)
        val activateButton = dialogView.findViewById<Button>(R.id.btnActivate)

        deviceIdView?.text = "ID Perangkat: $deviceId"
        licenseKeyInput?.setText(currentKey)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Aktivasi Lisensi Aplikasi")
            .setView(dialogView)
            .setCancelable(false)
            .create()

        activateButton?.setOnClickListener {
            val inputKey = licenseKeyInput?.text?.toString()?.trim().orEmpty()
            if (inputKey.isEmpty()) {
                licenseKeyInput?.error = "Masukkan kode lisensi terlebih dahulu"
                return@setOnClickListener
            }

            activateButton.isEnabled = false
            activateButton.text = "Memeriksa..."

            runLicenseVerification(inputKey) { valid: Boolean, message: String ->
                runOnUiThread {
                    activateButton.isEnabled = true
                    activateButton.text = "Aktifkan"
                    if (valid) {
                        storeLicenseKey(inputKey)
                        isLicenseVerified = true
                        dialog.dismiss()
                        Toast.makeText(this, "Lisensi aktif", Toast.LENGTH_SHORT).show()
                        ensurePermissionsAndCamera()
                    } else {
                        licenseKeyInput?.error = message
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        dialog.show()
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun ensurePermissionsAndCamera() {
        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startNativeCamera()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.setBackgroundColor(Color.TRANSPARENT)
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.setGeolocationEnabled(true)

        webView.addJavascriptInterface(NativeBridge(), "NativeBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                webView.setBackgroundColor(Color.TRANSPARENT)
                notifyJsCameraState()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, true, false)
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.grant(request.resources)
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                return super.onConsoleMessage(consoleMessage)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                return try {
                    val intent = fileChooserParams?.createIntent()
                        ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (e: Exception) {
                    this@MainActivity.filePathCallback = null
                    notifyJsStatus("Gagal membuka galeri: ${e.message}")
                    false
                }
            }
        }

        webView.loadUrl("file:///android_asset/web/index.html")
    }
        private fun startNativeCamera() {
        if (!hasCameraPermission()) {
            permissionLauncher.launch(requiredPermissions)
            return
        }

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()
                bindCameraUseCases()
            } catch (e: Exception) {
                notifyJsStatus("Gagal inisialisasi kamera: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        provider.unbindAll()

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
            camera = provider.bindToLifecycle(this, selector, preview, imageCapture)
            torchEnabled = false
            notifyJsCameraState()
        } catch (e: Exception) {
            if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                lensFacing = CameraSelector.LENS_FACING_FRONT
                try {
                    val fallbackSelector = CameraSelector.Builder()
                        .requireLensFacing(lensFacing)
                        .build()
                    camera = provider.bindToLifecycle(this, fallbackSelector, preview, imageCapture)
                    notifyJsCameraState()
                } catch (ex: Exception) {
                    notifyJsStatus("Kamera tidak dapat dibuka: ${ex.message}")
                }
            } else {
                notifyJsStatus("Kamera tidak dapat dibuka: ${e.message}")
            }
        }
    }

    private fun toggleCameraLens() {
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        startNativeCamera()
    }

    private fun toggleTorch(): Boolean {
        val cam = camera ?: return false
        return if (cam.cameraInfo.hasFlashUnit()) {
            val nextState = !torchEnabled
            cam.cameraControl.enableTorch(nextState)
            torchEnabled = nextState
            notifyJsCameraState()
            nextState
        } else {
            notifyJsStatus("Perangkat ini tidak memiliki lampu flash kamera")
            false
        }
    }

    private fun capturePhotoToGallery(overlayBase64DataUrl: String?) {
        val capture = imageCapture ?: run {
            notifyJsStatus("Kamera belum siap")
            return
        }

        val name = "Timestamp_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/TimestampCamera")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val outputOptions = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues
        ).build()

        capture.takePicture(
            outputOptions,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    val savedUri = outputFileResults.savedUri
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && savedUri != null) {
                        val finalizeValues = ContentValues().apply {
                            put(MediaStore.Images.Media.IS_PENDING, 0)
                        }
                        contentResolver.update(savedUri, finalizeValues, null, null)
                    }

                    if (!overlayBase64DataUrl.isNullOrBlank() && savedUri != null) {
                        mergeOverlayOntoSavedImage(savedUri, overlayBase64DataUrl, name)
                    } else {
                        runOnUiThread {
                            notifyJsPhotoSaved("$name.jpg", savedUri?.toString() ?: "")
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        notifyJsStatus("Gagal mengambil foto: ${exception.message}")
                    }
                }
            }
        )
    }

    private fun mergeOverlayOntoSavedImage(uri: Uri, dataUrl: String, baseName: String) {
        var sourceBitmap: Bitmap? = null
        var overlayBitmap: Bitmap? = null
        var scaledOverlay: Bitmap? = null
        var mergedBitmap: Bitmap? = null

        try {
            val base64Part = dataUrl.substringAfter(",", "")
            if (base64Part.isBlank()) {
                runOnUiThread { notifyJsPhotoSaved("$baseName.jpg", uri.toString()) }
                return
            }

            val overlayBytes = Base64.decode(base64Part, Base64.DEFAULT)
            overlayBitmap = BitmapFactory.decodeByteArray(overlayBytes, 0, overlayBytes.size)
                ?: run {
                    runOnUiThread { notifyJsPhotoSaved("$baseName.jpg", uri.toString()) }
                    return
                }

            sourceBitmap = contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input)
            } ?: run {
                runOnUiThread { notifyJsPhotoSaved("$baseName.jpg", uri.toString()) }
                return
            }

            mergedBitmap = sourceBitmap.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(mergedBitmap)
            scaledOverlay = Bitmap.createScaledBitmap(
                overlayBitmap,
                mergedBitmap.width,
                mergedBitmap.height,
                true
            )
            canvas.drawBitmap(scaledOverlay, 0f, 0f, null)

            contentResolver.openOutputStream(uri, "wt")?.use { out ->
                mergedBitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                out.flush()
            }

            runOnUiThread {
                notifyJsPhotoSaved("$baseName.jpg", uri.toString())
            }
        } catch (_: Exception) {
            runOnUiThread {
                notifyJsPhotoSaved("$baseName.jpg", uri.toString())
            }
        } finally {
            sourceBitmap?.recycle()
            overlayBitmap?.recycle()
            scaledOverlay?.recycle()
            mergedBitmap?.recycle()
        }
    }

    private fun saveBase64ImageToGallery(dataUrl: String, fileNamePrefix: String) {
        cameraExecutor.execute {
            try {
                val base64Part = dataUrl.substringAfter(",", "")
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                val name = "${fileNamePrefix}_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/TimestampCamera")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }

                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
                    ?: throw IllegalStateException("Gagal membuat entri MediaStore")

                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val finalizeValues = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }
                    contentResolver.update(uri, finalizeValues, null, null)
                }

                runOnUiThread {
                    notifyJsPhotoSaved("$name.jpg", uri.toString())
                }
            } catch (e: Exception) {
                runOnUiThread {
                    notifyJsStatus("Gagal menyimpan gambar: ${e.message}")
                }
            }
        }
    }

    private fun notifyJsCameraState() {
        val lensName = if (lensFacing == CameraSelector.LENS_FACING_BACK) "back" else "front"
        val payload = JSONObject().apply {
            put("cameraActive", camera != null)
            put("lens", lensName)
            put("torch", torchEnabled)
            put("deviceId", readDeviceId())
        }.toString()

        webView.post {
            webView.evaluateJavascript("if(window.onNativeCameraState){window.onNativeCameraState($payload);}", null)
        }
    }

    private fun notifyJsStatus(msg: String) {
        val escaped = JSONObject.quote(msg)
        webView.post {
            webView.evaluateJavascript("if(window.onNativeStatus){window.onNativeStatus($escaped);}", null)
        }
    }

    private fun notifyJsPhotoSaved(fileName: String, uriString: String) {
        val payload = JSONObject().apply {
            put("fileName", fileName)
            put("uri", uriString)
        }.toString()

        webView.post {
            webView.evaluateJavascript("if(window.onNativePhotoSaved){window.onNativePhotoSaved($payload);}", null)
        }
    }

    override fun onDestroy() {
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        super.onDestroy()
        cameraExecutor.shutdown()
    }

    inner class NativeBridge {
        @JavascriptInterface
        fun openCamera() {
            runOnUiThread {
                if (!isLicenseVerified) {
                    checkLicenseAndStart()
                    return@runOnUiThread
                }
                startNativeCamera()
            }
        }

        @JavascriptInterface
        fun switchCamera() {
            runOnUiThread {
                toggleCameraLens()
            }
        }

        @JavascriptInterface
        fun toggleTorch(): Boolean {
            var state = false
            runOnUiThread {
                state = toggleTorch()
            }
            return state
        }

        @JavascriptInterface
        fun capturePhoto(overlayDataUrl: String?) {
            runOnUiThread {
                capturePhotoToGallery(overlayDataUrl)
            }
        }

        @JavascriptInterface
        fun saveImageDataUrl(dataUrl: String, prefix: String?) {
            saveBase64ImageToGallery(dataUrl, prefix ?: "Timestamp")
        }

        @JavascriptInterface
        fun getDeviceId(): String {
            return readDeviceId()
        }

        @JavascriptInterface
        fun openAppSettings() {
            runOnUiThread {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                }
                startActivity(intent)
            }
        }
    }
}
