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
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.Log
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
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var executor: ExecutorService
    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView

    private var isLicenseVerified: Boolean = false
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var directCameraCallback: ((Uri?) -> Unit)? = null
    private var pendingCameraOutputFile: File? = null
    private var chooserLaunchedAtMs: Long = 0L

    private val activeTorchCameraIds = mutableSetOf<String>()
    private var isDeviceTorchOn: Boolean = false

    private var nativeAudioRecorder: MediaRecorder? = null
    private var nativeAudioFile: File? = null
    private var isRecordingNativeAudio: Boolean = false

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
    @Suppress("DEPRECATION")
    private fun startNativeMicRecording() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ensureBasicPermissions()
            return
        }
        stopNativeMicRecordingInternal(deleteFile = true)

        try {
            val outAudio = File(cacheDir, "mic_record_${System.currentTimeMillis()}.m4a")
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                MediaRecorder()
            }
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioSamplingRate(44100)
            recorder.setAudioEncodingBitRate(128000)
            recorder.setOutputFile(outAudio.absolutePath)
            recorder.prepare()
            recorder.start()

            nativeAudioRecorder = recorder
            nativeAudioFile = outAudio
            isRecordingNativeAudio = true
            notifyWebStatus("Perekaman suara mikrofon native aktif...")
        } catch (ex: Exception) {
            Log.w("MainActivity", "Gagal memulai perekaman suara native", ex)
            nativeAudioRecorder = null
            nativeAudioFile = null
            isRecordingNativeAudio = false
        }
    }

    private fun stopNativeMicRecordingInternal(deleteFile: Boolean) {
        val rec = nativeAudioRecorder
        nativeAudioRecorder = null
        isRecordingNativeAudio = false
        if (rec != null) {
            try {
                rec.stop()
            } catch (_: Exception) {
            }
            try {
                rec.reset()
                rec.release()
            } catch (_: Exception) {
            }
        }
        if (deleteFile) {
            nativeAudioFile?.delete()
            nativeAudioFile = null
        }
    }

    private fun saveAudioFileToMovies(audioFile: File, baseName: String) {
        if (!audioFile.exists() || audioFile.length() <= 0L) return
        val bytes = audioFile.readBytes()
        val audioName = "$baseName.m4a"
        val mimeType = "audio/mp4"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val relDir = "${Environment.DIRECTORY_RECORDINGS}/TimestampCamera"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, audioName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(collection, values)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
            }
        } else {
            @Suppress("DEPRECATION")
            val baseDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_RECORDINGS)
            val targetDir = File(baseDir, "TimestampCamera").apply { mkdirs() }
            val outFile = File(targetDir, audioName)
            FileOutputStream(outFile).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
            @Suppress("DEPRECATION")
            sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(outFile)))
        }
    }

    private fun muxAudioIntoVideoFile(videoFile: File, audioFile: File, muxedOutFile: File): Boolean {
        var videoExtractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null

        return try {
            videoExtractor = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
            audioExtractor = MediaExtractor().apply { setDataSource(audioFile.absolutePath) }

            var videoTrackIndex = -1
            var videoFormat: MediaFormat? = null
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    videoTrackIndex = i
                    videoFormat = fmt
                    break
                }
            }

            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }

            if (videoTrackIndex < 0 || videoFormat == null) return false

            muxer = MediaMuxer(muxedOutFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxVideoTrack = muxer.addTrack(videoFormat)
            val muxAudioTrack = if (audioTrackIndex >= 0 && audioFormat != null) {
                muxer.addTrack(audioFormat)
            } else {
                -1
            }

            muxer.start()

            val bufferSize = 1024 * 1024
            val buffer = ByteBuffer.allocate(bufferSize)
            val info = MediaCodec.BufferInfo()

            videoExtractor.selectTrack(videoTrackIndex)
            while (true) {
                info.offset = 0
                info.size = videoExtractor.readSampleData(buffer, 0)
                if (info.size < 0) break
                info.presentationTimeUs = videoExtractor.sampleTime
                @Suppress("DEPRECATION")
                info.flags = videoExtractor.sampleFlags
                muxer.writeSampleData(muxVideoTrack, buffer, info)
                videoExtractor.advance()
            }

            if (muxAudioTrack >= 0 && audioTrackIndex >= 0) {
                audioExtractor.selectTrack(audioTrackIndex)
                while (true) {
                    info.offset = 0
                    info.size = audioExtractor.readSampleData(buffer, 0)
                    if (info.size < 0) break
                    info.presentationTimeUs = audioExtractor.sampleTime
                    @Suppress("DEPRECATION")
                    info.flags = audioExtractor.sampleFlags
                    muxer.writeSampleData(muxAudioTrack, buffer, info)
                    audioExtractor.advance()
                }
            }

            muxer.stop()
            muxedOutFile.exists() && muxedOutFile.length() > 0L
        } catch (ex: Exception) {
            Log.w("MainActivity", "Muxing audio/video gagal, simpan audio terpisah", ex)
            false
        } finally {
            try {
                videoExtractor?.release()
            } catch (_: Exception) {
            }
            try {
                audioExtractor?.release()
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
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

        setContentView(rootContainer)
    }

    private fun saveMediaBase64ToGallery(base64Data: String, filename: String, isVideo: Boolean) {
        executor.execute {
            try {
                stopNativeMicRecordingInternal(deleteFile = false)
                val audioFile = nativeAudioFile
                nativeAudioFile = null

                val cleanBase64 = if (base64Data.contains(",")) {
                    base64Data.substringAfter(",")
                } else {
                    base64Data
                }
                val rawBytes = Base64.decode(cleanBase64, Base64.DEFAULT)
                if (rawBytes.isEmpty()) {
                    audioFile?.delete()
                    notifyWebStatus("Gagal menyimpan: data file kosong.")
                    return@execute
                }

                var finalBytes = rawBytes
                var safeName = if (filename.isBlank()) {
                    if (isVideo) "Timestamp_Video_${System.currentTimeMillis()}.mp4"
                    else "Timestamp_Foto_${System.currentTimeMillis()}.jpg"
                } else {
                    filename
                }

                var savedSeparateAudio = false
                if (isVideo && audioFile != null && audioFile.exists() && audioFile.length() > 0L) {
                    val rawVideoFile = File(cacheDir, "raw_vid_${System.currentTimeMillis()}.webm")
                    val muxedFile = File(cacheDir, "muxed_vid_${System.currentTimeMillis()}.mp4")
                    try {
                        FileOutputStream(rawVideoFile).use { it.write(rawBytes) }
                        if (muxAudioIntoVideoFile(rawVideoFile, audioFile, muxedFile)) {
                            finalBytes = muxedFile.readBytes()
                            safeName = safeName.replace(Regex("\\.(webm|mkv|3gp)$", RegexOption.IGNORE_CASE), ".mp4")
                        } else {
                            val baseWithoutExt = safeName.substringBeforeLast(".")
                            saveAudioFileToMovies(audioFile, baseWithoutExt)
                            savedSeparateAudio = true
                        }
                    } finally {
                        rawVideoFile.delete()
                        muxedFile.delete()
                        audioFile.delete()
                    }
                } else {
                    audioFile?.delete()
                }

                val mimeType = if (isVideo) {
                    if (safeName.lowercase(Locale.ROOT).endsWith(".webm")) "video/webm" else "video/mp4"
                } else {
                    if (safeName.lowercase(Locale.ROOT).endsWith(".png")) "image/png" else "image/jpeg"
                }

                val extraInfo = if (savedSeparateAudio) " (+ suara .m4a di Recordings/TimestampCamera)" else ""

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
                            out.write(finalBytes)
                            out.flush()
                        }
                        values.clear()
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        contentResolver.update(itemUri, values, null, null)

                        runOnUiThread {
                            Toast.makeText(this, "Tersimpan ke Galeri: $safeName$extraInfo", Toast.LENGTH_SHORT).show()
                            notifyWebStatus("Tersimpan ke Galeri: $safeName$extraInfo")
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
                        fos.write(finalBytes)
                        fos.flush()
                    }
                    @Suppress("DEPRECATION")
                    sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(outFile)))

                    runOnUiThread {
                        Toast.makeText(this, "Tersimpan ke Galeri: $safeName$extraInfo", Toast.LENGTH_SHORT).show()
                        notifyWebStatus("Tersimpan ke Galeri: $safeName$extraInfo")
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
        fun startAudioRecording() {
            runOnUiThread {
                startNativeMicRecording()
            }
        }

        @JavascriptInterface
        fun stopAudioRecording() {
            runOnUiThread {
                stopNativeMicRecordingInternal(deleteFile = true)
            }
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
        stopNativeMicRecordingInternal(deleteFile = true)
        if (isDeviceTorchOn) {
            setDeviceTorch(false, preferFront = false)
        }
        super.onDestroy()
        executor.shutdown()
    }
}
