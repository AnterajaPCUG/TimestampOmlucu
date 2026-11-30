package com.timestamp.pro

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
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
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var executor: ExecutorService
    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var nativePreviewView: TextureView
    private lateinit var nativeOverlayBadge: TextView

    private var isLicenseVerified: Boolean = false
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var directCameraCallback: ((Uri?) -> Unit)? = null
    private var pendingCameraOutputFile: File? = null
    private var chooserLaunchedAtMs: Long = 0L

    private val activeTorchCameraIds = mutableSetOf<String>()
    private var isDeviceTorchOn: Boolean = false

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var nativeMediaRecorder: MediaRecorder? = null
    private var nativeVideoFile: File? = null
    private var isRecordingNativeVideo: Boolean = false
    private var nativePreferFront: Boolean = false
    private var activeOverlayInfo: String = ""

    private val prefsName = "timestamp_license_prefs"
    private val keyLicenseCode = "saved_license_key"

    // Isi dengan URL Web App Google Apps Script kamu jika ingin verifikasi online ke Spreadsheet
    private val licenseScriptUrl = "https://script.google.com/macros/s/AKfycbyqmOzIRRSeLvlztUfR1ZILmSfJZ4gf8rvf9kGJPfP2DPzCwfNl-EtuhdOA18HRsYidTg/exec"

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val cameraGranted = result[Manifest.permission.CAMERA] == true
        val audioGranted = result[Manifest.permission.RECORD_AUDIO] == true
        when {
            cameraGranted && audioGranted ->
                notifyWebStatus("Izin kamera & mikrofon aktif.")
            cameraGranted ->
                notifyWebStatus("Izin kamera aktif. Aktifkan izin mikrofon agar rekaman bersuara.")
            else ->
                notifyWebStatus("Izin kamera belum diberikan. Kamu tetap bisa pilih media dari galeri.")
        }
    }

    private val webFileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val webCb = filePathCallback
        val camCb = directCameraCallback
        val outFile = pendingCameraOutputFile
        filePathCallback = null
        directCameraCallback = null
        pendingCameraOutputFile = null

        var pickedUri: Uri? = null
        if (result.resultCode == RESULT_OK) {
            val resolved = extractUrisFromResult(result.data)
            pickedUri = resolved.firstOrNull()
                ?: if (outFile != null && outFile.exists() && outFile.length() > 0L) {
                    Uri.fromFile(outFile)
                } else {
                    findLatestMediaUriSince(chooserLaunchedAtMs)
                }
        } else {
            outFile?.delete()
        }

        val cachedUri = pickedUri?.let { copyUriToCacheFile(it) } ?: pickedUri

        if (camCb != null) {
            camCb.invoke(cachedUri)
        }

        if (webCb != null) {
            if (cachedUri != null) {
                webCb.onReceiveValue(arrayOf(cachedUri))
            } else {
                webCb.onReceiveValue(null)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        executor = Executors.newSingleThreadExecutor()
        startCameraThread()

        setupUi()

        val deviceId = getUniqueDeviceId()
        val savedKey = getSavedLicenseKey()

        if (savedKey.isNotEmpty() && verifyLicenseLocally(deviceId, savedKey)) {
            isLicenseVerified = true
            loadWebApp()
            ensureBasicPermissions()
        } else {
            showLicenseDialog(deviceId, savedKey)
        }
    }
    private fun startCameraThread() {
        if (cameraThread != null) return
        val thread = HandlerThread("NativeCameraThread").apply { start() }
        cameraThread = thread
        cameraHandler = Handler(thread.looper)
    }

    private fun stopCameraThread() {
        try {
            cameraThread?.quitSafely()
            cameraThread?.join(500)
        } catch (_: Exception) {
        }
        cameraThread = null
        cameraHandler = null
    }

    private fun findCameraId(preferFront: Boolean): String? {
        val manager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
        val targetFacing = if (preferFront) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        return try {
            val ids = manager.cameraIdList
            ids.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetFacing
            } ?: ids.firstOrNull()
        } catch (ex: Exception) {
            Log.w("MainActivity", "Gagal mencari cameraId native", ex)
            null
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun startNativeVideoRecording(overlayInfo: String, preferFront: Boolean) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            ensureBasicPermissions()
            notifyWebStatus("Pastikan izin Kamera & Mikrofon sudah diizinkan.")
            return
        }

        if (isRecordingNativeVideo) return
        nativePreferFront = preferFront
        activeOverlayInfo = overlayInfo

        if (isDeviceTorchOn) {
            setDeviceTorch(false, preferFront = preferFront)
        }

        runOnUiThread {
            nativePreviewView.visibility = View.VISIBLE
            nativeOverlayBadge.visibility = View.VISIBLE
            nativeOverlayBadge.text = if (overlayInfo.isNotBlank()) {
                "REKAM + SUARA NATIVE\n$overlayInfo"
            } else {
                "REKAM VIDEO + SUARA NATIVE..."
            }
            notifyWebStatus("Menyiapkan kamera & suara native...")

            val beginWithTexture = {
                val texture = nativePreviewView.surfaceTexture
                if (texture != null) {
                    texture.setDefaultBufferSize(1280, 720)
                    openCameraAndStartRecorder(Surface(texture))
                } else {
                    notifyWebStatus("Surface pratinjau native belum siap.")
                }
            }

            if (nativePreviewView.isAvailable) {
                beginWithTexture()
            } else {
                nativePreviewView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                        nativePreviewView.surfaceTextureListener = null
                        surface.setDefaultBufferSize(1280, 720)
                        openCameraAndStartRecorder(Surface(surface))
                    }

                    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun openCameraAndStartRecorder(previewSurface: Surface) {
        val manager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        val camId = findCameraId(nativePreferFront)
        if (camId == null) {
            notifyWebStatus("Kamera native tidak ditemukan.")
            stopNativeVideoRecordingAndSave(saveToGallery = false)
            return
        }

        try {
            val outVideo = File(cacheDir, "native_vid_${System.currentTimeMillis()}.mp4")
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                MediaRecorder()
            }

            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            recorder.setAudioSamplingRate(44100)
            recorder.setAudioEncodingBitRate(128000)
            recorder.setVideoEncodingBitRate(4_500_000)
            recorder.setVideoFrameRate(30)
            recorder.setVideoSize(1280, 720)
            if (nativePreferFront) {
                recorder.setOrientationHint(270)
            } else {
                recorder.setOrientationHint(90)
            }
            recorder.setOutputFile(outVideo.absolutePath)
            recorder.prepare()

            nativeMediaRecorder = recorder
            nativeVideoFile = outVideo

            manager.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    try {
                        val recSurface = recorder.surface
                        val targets = listOf(previewSurface, recSurface)
                        device.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                captureSession = session
                                try {
                                    val reqBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                                        addTarget(previewSurface)
                                        addTarget(recSurface)
                                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                    }
                                    session.setRepeatingRequest(reqBuilder.build(), null, cameraHandler)
                                    recorder.start()
                                    isRecordingNativeVideo = true
                                    notifyWebStatus("Merekam video + suara mikrofon aktif...")
                                } catch (ex: Exception) {
                                    Log.e("MainActivity", "Gagal memulai capture/record native", ex)
                                    notifyWebStatus("Gagal memulai rekaman native: ${ex.message}")
                                    stopNativeVideoRecordingAndSave(saveToGallery = false)
                                }
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                notifyWebStatus("Gagal konfigurasi sesi kamera native.")
                                stopNativeVideoRecordingAndSave(saveToGallery = false)
                            }
                        }, cameraHandler)
                    } catch (ex: Exception) {
                        Log.e("MainActivity", "Gagal membuat capture session", ex)
                        stopNativeVideoRecordingAndSave(saveToGallery = false)
                    }
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    cameraDevice = null
                    stopNativeVideoRecordingAndSave(saveToGallery = false)
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    cameraDevice = null
                    notifyWebStatus("Error kamera native (kode $error).")
                    stopNativeVideoRecordingAndSave(saveToGallery = false)
                }
            }, cameraHandler)
        } catch (ex: Exception) {
            Log.e("MainActivity", "Gagal menyiapkan MediaRecorder native", ex)
            notifyWebStatus("Gagal menyiapkan perekam video native: ${ex.message}")
            stopNativeVideoRecordingAndSave(saveToGallery = false)
        }
    }

    private fun stopNativeVideoRecordingAndSave(saveToGallery: Boolean) {
        val wasRecording = isRecordingNativeVideo
        isRecordingNativeVideo = false

        try {
            captureSession?.stopRepeating()
        } catch (_: Exception) {
        }
        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null

        try {
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        cameraDevice = null

        val rec = nativeMediaRecorder
        nativeMediaRecorder = null
        if (rec != null) {
            try {
                if (wasRecording) {
                    rec.stop()
                }
            } catch (_: Exception) {
            }
            try {
                rec.reset()
                rec.release()
            } catch (_: Exception) {
            }
        }

        val outFile = nativeVideoFile
        nativeVideoFile = null

        runOnUiThread {
            nativePreviewView.visibility = View.GONE
            nativeOverlayBadge.visibility = View.GONE
        }

        if (saveToGallery && outFile != null && outFile.exists() && outFile.length() > 0L) {
            executor.execute {
                try {
                    val fileName = "Timestamp_Native_${System.currentTimeMillis()}.mp4"
                    writeVideoFileToGallery(outFile, fileName)
                } catch (ex: Exception) {
                    Log.e("MainActivity", "Gagal menyimpan video native ke galeri", ex)
                    notifyWebStatus("Gagal menyimpan video native: ${ex.message}")
                } finally {
                    outFile.delete()
                }
            }
        } else {
            outFile?.delete()
        }
    }

    private fun writeVideoFileToGallery(sourceFile: File, safeName: String) {
        val mimeType = "video/mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val relDir = "${Environment.DIRECTORY_MOVIES}/TimestampCamera"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val itemUri = contentResolver.insert(collection, values)
            if (itemUri != null) {
                contentResolver.openOutputStream(itemUri)?.use { outStream ->
                    FileInputStream(sourceFile).use { inStream ->
                        inStream.copyTo(outStream)
                    }
                    outStream.flush()
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                contentResolver.update(itemUri, values, null, null)

                runOnUiThread {
                    Toast.makeText(this, "Video bersuara tersimpan: $safeName", Toast.LENGTH_SHORT).show()
                    notifyWebStatus("Video bersuara tersimpan ke Galeri: $safeName")
                }
            } else {
                notifyWebStatus("Gagal membuat entri Galeri untuk video.")
            }
        } else {
            @Suppress("DEPRECATION")
            val baseDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            val targetDir = File(baseDir, "TimestampCamera").apply { mkdirs() }
            val destFile = File(targetDir, safeName)
            FileInputStream(sourceFile).use { inStream ->
                FileOutputStream(destFile).use { outStream ->
                    inStream.copyTo(outStream)
                    outStream.flush()
                }
            }
            @Suppress("DEPRECATION")
            sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(destFile)))

            runOnUiThread {
                Toast.makeText(this, "Video bersuara tersimpan: $safeName", Toast.LENGTH_SHORT).show()
                notifyWebStatus("Video bersuara tersimpan ke Galeri: $safeName")
            }
        }
    }
        private fun findTorchCameraIds(preferFront: Boolean): List<String> {
        val cameraManager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return emptyList()
        return try {
            val ids = cameraManager.cameraIdList.toList()
            val targetFacing = if (preferFront) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }

            val preferred = ids.filter { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                facing == targetFacing && hasFlash
            }

            if (preferred.isNotEmpty()) return preferred

            ids.filter { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (ex: Exception) {
            Log.w("MainActivity", "Gagal mencari ID kamera flash", ex)
            emptyList()
        }
    }

    private fun setDeviceTorch(enable: Boolean, preferFront: Boolean = false) {
        runOnUiThread {
            try {
                val cameraManager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return@runOnUiThread
                if (enable) {
                    val targets = findTorchCameraIds(preferFront)
                    for (camId in targets) {
                        try {
                            cameraManager.setTorchMode(camId, true)
                            activeTorchCameraIds.add(camId)
                        } catch (ex: Exception) {
                            Log.w("MainActivity", "Gagal menyalakan torch pada cameraId=$camId", ex)
                        }
                    }
                    isDeviceTorchOn = activeTorchCameraIds.isNotEmpty()
                } else {
                    val toTurnOff = activeTorchCameraIds.toList().ifEmpty { findTorchCameraIds(preferFront) }
                    for (camId in toTurnOff) {
                        try {
                            cameraManager.setTorchMode(camId, false)
                        } catch (_: Exception) {
                        }
                    }
                    activeTorchCameraIds.clear()
                    isDeviceTorchOn = false
                }

                if (::webView.isInitialized) {
                    val stateStr = if (isDeviceTorchOn || enable) "true" else "false"
                    webView.evaluateJavascript(
                        "if (typeof window.onNativeLampState === 'function') window.onNativeLampState($stateStr);",
                        null
                    )
                }
            } catch (ex: Exception) {
                Log.w("MainActivity", "Torch gagal diatur", ex)
            }
        }
    }

    private fun copyUriToCacheFile(sourceUri: Uri): Uri {
        return try {
            val mime = contentResolver.getType(sourceUri).orEmpty().lowercase(Locale.ROOT)
            val rawStr = sourceUri.toString().lowercase(Locale.ROOT)
            val ext = when {
                mime.contains("mp4") || rawStr.contains(".mp4") -> ".mp4"
                mime.contains("3gp") || rawStr.contains(".3gp") -> ".3gp"
                mime.contains("mkv") || rawStr.contains(".mkv") -> ".mkv"
                mime.contains("webm") || rawStr.contains(".webm") -> ".webm"
                mime.contains("video") -> ".mp4"
                mime.contains("png") || rawStr.contains(".png") -> ".png"
                mime.contains("webp") || rawStr.contains(".webp") -> ".webp"
                else -> ".jpg"
            }
            val outFile = File(cacheDir, "picked_${System.currentTimeMillis()}$ext")
            contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            }
            if (outFile.exists() && outFile.length() > 0L) {
                Uri.fromFile(outFile)
            } else {
                sourceUri
            }
        } catch (ex: Exception) {
            Log.w("MainActivity", "Gagal menyalin URI ke cache, pakai URI asli", ex)
            sourceUri
        }
    }

    private fun extractUrisFromResult(data: Intent?): List<Uri> {
        val list = mutableListOf<Uri>()
        if (data == null) return list

        data.data?.let { list.add(it) }

        val clipData = data.clipData
        if (clipData != null) {
            for (i in 0 until clipData.itemCount) {
                val itemUri = clipData.getItemAt(i)?.uri
                if (itemUri != null && !list.contains(itemUri)) {
                    list.add(itemUri)
                }
            }
        }

        if (list.isEmpty()) {
            val parsed = WebChromeClient.FileChooserParams.parseResult(RESULT_OK, data)
            parsed?.forEach {
                if (!list.contains(it)) list.add(it)
            }
        }

        return list
    }

    private fun findLatestMediaUriSince(sinceMs: Long): Uri? {
        val cutoffSec = ((sinceMs - 10000L) / 1000L).coerceAtLeast(0L)

        val candidates = listOf(
            Pair(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Images.Media._ID),
            Pair(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media._ID)
        )

        var bestUri: Uri? = null
        var bestDateAdded = -1L

        for ((collection, idCol) in candidates) {
            val dateCol = MediaStore.MediaColumns.DATE_ADDED
            val projection = arrayOf(idCol, dateCol)
            val selection = "$dateCol >= ?"
            val selectionArgs = arrayOf(cutoffSec.toString())
            val sortOrder = "$dateCol DESC, $idCol DESC"

            var cursor: Cursor? = null
            try {
                cursor = contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)
                if (cursor != null && cursor.moveToFirst()) {
                    val idIdx = cursor.getColumnIndex(idCol)
                    val dateIdx = cursor.getColumnIndex(dateCol)
                    if (idIdx >= 0) {
                        val id = cursor.getLong(idIdx)
                        val dateAdded = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                        if (dateAdded >= bestDateAdded) {
                            bestDateAdded = dateAdded
                            bestUri = ContentUris.withAppendedId(collection, id)
                        }
                    }
                }
            } catch (ex: Exception) {
                Log.w("MainActivity", "Gagal query media terbaru", ex)
            } finally {
                cursor?.close()
            }
        }

        return bestUri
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

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0B1120"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                allowFileAccessFromFileURLs = true
                allowUniversalAccessFromFileURLs = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            }
            addJavascriptInterface(NativeBridge(), "NativeBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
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
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback
                    chooserLaunchedAtMs = System.currentTimeMillis()

                    val extraIntents = mutableListOf<Intent>()

                    val capturePhotoIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                    if (capturePhotoIntent.resolveActivity(packageManager) != null) {
                        try {
                            val photoFile = File(cacheDir, "chooser_photo_${System.currentTimeMillis()}.jpg")
                            pendingCameraOutputFile = photoFile
                            val photoUri = FileProvider.getUriForFile(
                                this@MainActivity,
                                "${applicationContext.packageName}.fileprovider",
                                photoFile
                            )
                            capturePhotoIntent.putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
                            capturePhotoIntent.addFlags(
                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        } catch (_: Exception) {
                        }
                        extraIntents.add(capturePhotoIntent)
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
                        pendingCameraOutputFile = null
                        false
                    }
                }
            }
        }
        rootContainer.addView(webView)

        nativePreviewView = TextureView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
        }
        rootContainer.addView(nativePreviewView)

        nativeOverlayBadge = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                setMargins(24, 24, 24, 96)
            }
            setBackgroundColor(Color.parseColor("#B30F172A"))
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(16, 12, 16, 12)
            visibility = View.GONE
        }
        rootContainer.addView(nativeOverlayBadge)

        setContentView(rootContainer)
    }

    private fun saveMediaBase64ToGallery(base64Data: String, filename: String, isVideo: Boolean) {
        executor.execute {
            try {
                val cleanBase64 = if (base64Data.contains(",")) {
                    base64Data.substringAfter(",")
                } else {
                    base64Data
                }
                val videoBytes = Base64.decode(cleanBase64, Base64.DEFAULT)
                if (videoBytes.isEmpty()) {
                    notifyWebStatus("Gagal menyimpan: data file kosong.")
                    return@execute
                }

                val safeName = if (filename.isBlank()) {
                    if (isVideo) "Timestamp_Video_${System.currentTimeMillis()}.mp4"
                    else "Timestamp_Foto_${System.currentTimeMillis()}.jpg"
                } else {
                    filename
                }

                val mimeType = if (isVideo) {
                    if (safeName.lowercase(Locale.ROOT).endsWith(".webm")) "video/webm" else "video/mp4"
                } else {
                    if (safeName.lowercase(Locale.ROOT).endsWith(".png")) "image/png" else "image/jpeg"
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val collection = if (isVideo) {
                        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    } else {
                        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    }

                    val relDir = if (isVideo) {
                        "${Environment.DIRECTORY_MOVIES}/TimestampCamera"
                    } else {
                        "${Environment.DIRECTORY_PICTURES}/TimestampCamera"
                    }

                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                        put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }

                    val itemUri = contentResolver.insert(collection, values)
                    if (itemUri != null) {
                        contentResolver.openOutputStream(itemUri)?.use { out ->
                            out.write(videoBytes)
                            out.flush()
                        }
                        values.clear()
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        contentResolver.update(itemUri, values, null, null)

                        runOnUiThread {
                            Toast.makeText(this, "Tersimpan ke Galeri: $safeName", Toast.LENGTH_SHORT).show()
                            notifyWebStatus("Tersimpan ke Galeri: $safeName")
                        }
                    } else {
                        notifyWebStatus("Gagal membuat entri Galeri.")
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val baseDir = if (isVideo) {
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
                    } else {
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                    }
                    val targetDir = File(baseDir, "TimestampCamera").apply { mkdirs() }
                    val outFile = File(targetDir, safeName)
                    FileOutputStream(outFile).use { fos ->
                        fos.write(videoBytes)
                        fos.flush()
                    }
                    @Suppress("DEPRECATION")
                    sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(outFile)))

                    runOnUiThread {
                        Toast.makeText(this, "Tersimpan ke Galeri: $safeName", Toast.LENGTH_SHORT).show()
                        notifyWebStatus("Tersimpan ke Galeri: $safeName")
                    }
                }
            } catch (ex: Exception) {
                Log.e("MainActivity", "Gagal menyimpan media ke Galeri", ex)
                runOnUiThread {
                    notifyWebStatus("Gagal menyimpan ke Galeri: ${ex.message ?: "error"}")
                }
            }
        }
    }
        private fun launchSystemCamera(isVideo: Boolean) {
        if (!isLicenseVerified) {
            showLicenseDialog(getUniqueDeviceId(), getSavedLicenseKey())
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ensureBasicPermissions()
            return
        }

        this@MainActivity.filePathCallback?.onReceiveValue(null)
        this@MainActivity.filePathCallback = null
        this@MainActivity.directCameraCallback = { uri ->
            if (uri != null) {
                val safeUri = uri.toString().replace("\\", "\\\\").replace("'", "\\'")
                val label = if (isVideo) "Video Kamera" else "Foto Kamera"
                val safeLabel = label.replace("'", "\\'")
                runOnUiThread {
                    webView.evaluateJavascript(
                        "if (typeof window.onNativeMediaPicked === 'function') window.onNativeMediaPicked('$safeUri', '$safeLabel');",
                        null
                    )
                }
            } else {
                notifyWebStatus("Pengambilan kamera dibatalkan.")
            }
        }
        chooserLaunchedAtMs = System.currentTimeMillis()

        val intent = Intent(
            if (isVideo) MediaStore.ACTION_VIDEO_CAPTURE else MediaStore.ACTION_IMAGE_CAPTURE
        )
        if (!isVideo) {
            try {
                val photoFile = File(cacheDir, "cam_photo_${System.currentTimeMillis()}.jpg")
                pendingCameraOutputFile = photoFile
                val photoUri = FileProvider.getUriForFile(
                    this,
                    "${applicationContext.packageName}.fileprovider",
                    photoFile
                )
                intent.putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
                intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (ex: Exception) {
                Log.w("MainActivity", "Fallback tanpa EXTRA_OUTPUT kamera", ex)
                pendingCameraOutputFile = null
            }
        } else {
            pendingCameraOutputFile = null
        }

        try {
            webFileChooserLauncher.launch(intent)
        } catch (ex: Exception) {
            Log.e("MainActivity", "Gagal membuka kamera sistem", ex)
            this@MainActivity.directCameraCallback = null
            pendingCameraOutputFile = null
            notifyWebStatus("Gagal membuka kamera sistem.")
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

    inner class NativeBridge {
        @JavascriptInterface
        fun openCamera(facing: String? = null) {
            runOnUiThread {
                launchSystemCamera(isVideo = false)
            }
        }

        @JavascriptInterface
        fun openVideoCamera() {
            runOnUiThread {
                launchSystemCamera(isVideo = true)
            }
        }

        @JavascriptInterface
        fun startNativeVideoRecord(overlayInfo: String = "", preferFront: Boolean = false) {
            startNativeVideoRecording(overlayInfo, preferFront)
        }

        @JavascriptInterface
        fun stopNativeVideoRecord(saveToGallery: Boolean = true) {
            stopNativeVideoRecordingAndSave(saveToGallery)
        }

        @JavascriptInterface
        fun startAudioRecording() {
        }

        @JavascriptInterface
        fun stopAudioRecording() {
        }

        @JavascriptInterface
        fun saveMediaToGallery(base64Data: String, filename: String, isVideo: Boolean) {
            saveMediaBase64ToGallery(base64Data, filename, isVideo)
        }

        @JavascriptInterface
        fun setTorch(enabled: Boolean, preferFront: Boolean = false) {
            setDeviceTorch(enabled, preferFront)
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
        executor.execute {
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
                        ensureBasicPermissions()
                    } else {
                        licenseStatusLabel?.text = message
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        dialog.show()
    }

    private fun ensureBasicPermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_MEDIA_IMAGES)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_MEDIA_VIDEO)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    override fun onDestroy() {
        stopNativeVideoRecordingAndSave(saveToGallery = false)
        stopCameraThread()
        if (isDeviceTorchOn) {
            setDeviceTorch(false, preferFront = false)
        }
        super.onDestroy()
        executor.shutdown()
    }
}
