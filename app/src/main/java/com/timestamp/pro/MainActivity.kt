package com.timestamp.pro

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.random.Random

class MainActivity : AppCompatActivity() {

    private lateinit var executor: ExecutorService
    private lateinit var rootContainer: FrameLayout
    private lateinit var previewView: TextureView
    private lateinit var overlayTextView: TextView
    private lateinit var statusTextView: TextView
    private lateinit var btnRecord: Button
    private lateinit var btnSwitchCam: Button
    private lateinit var btnTorch: Button
    private lateinit var btnFakeSettings: Button

    private var isLicenseVerified: Boolean = false

    // Kamera & MediaRecorder native (video + suara mikrofon)
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var mediaRecorder: MediaRecorder? = null
    private var currentVideoFile: File? = null
    private var isRecordingVideo: Boolean = false
    private var isStartingOrStopping: Boolean = false
    private var preferFrontCamera: Boolean = false
    private var isTorchOn: Boolean = false
    private val activeTorchIds = mutableSetOf<String>()

    // Lokasi & Fake GPS
    private var locationManager: LocationManager? = null
    private var useFakeGps: Boolean = false
    private var moveFakeGps: Boolean = false
    private var fakeLat: Double = -6.4167
    private var fakeLng: Double = 107.4567
    private var fakeAlt: Double = 25.0
    private var fakeSpeedKmh: Double = 0.0
    private var realLat: Double = -6.4167
    private var realLng: Double = 107.4567
    private var realAlt: Double = 25.0
    private var realSpeedKmh: Double = 0.0
    private var accuracyMeters: Float = 3.5f
    private var customAddress: String = "Jl. Raya Cikampek, Karawang, Jawa Barat"
    private var customName: String = "Operator Timestamp"

    // Tanggal & Waktu (Asli / Fake Manual)
    private var useFakeTime: Boolean = false
    private var runManualClock: Boolean = true
    private var fakeBaseMillis: Long = System.currentTimeMillis()
    private var fakeAnchorElapsedMs: Long = System.currentTimeMillis()

    private val uiHandler = Handler(Looper.getMainLooper())
    private val prefsName = "timestamp_license_prefs"
    private val keyLicenseCode = "saved_license_key"
    private val licenseScriptUrl = "https://script.google.com/macros/s/AKfycbyqmOzIRRSeLvlztUfR1ZILmSfJZ4gf8rvf9kGJPfP2DPzCwfNl-EtuhdOA18HRsYidTg/exec"

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            realLat = location.latitude
            realLng = location.longitude
            if (location.hasAltitude()) realAlt = location.altitude
            if (location.hasSpeed()) realSpeedKmh = (location.speed * 3.6).toDouble()
            if (location.hasAccuracy()) accuracyMeters = location.accuracy
            refreshOverlayText()
        }

        @Deprecated("Deprecated in API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (useFakeGps && moveFakeGps) {
                fakeLat -= 0.000045 + (Random.nextDouble() - 0.5) * 0.00003
                fakeLng += 0.000055 + (Random.nextDouble() - 0.5) * 0.00003
                fakeSpeedKmh = (fakeSpeedKmh + (Random.nextDouble() - 0.48) * 5.0).coerceIn(5.0, 65.0)
                fakeAlt = (fakeAlt + (Random.nextDouble() - 0.5) * 1.4).coerceIn(5.0, 500.0)
                accuracyMeters = (2.5f + Random.nextFloat() * 2.0f)
            }
            refreshOverlayText()
            uiHandler.postDelayed(this, 1000L)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val camOk = result[Manifest.permission.CAMERA] == true
        val micOk = result[Manifest.permission.RECORD_AUDIO] == true
        val locOk = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true

        if (locOk) {
            startLocationUpdates()
        }

        if (camOk && micOk) {
            setStatus("Izin kamera & mikrofon aktif. Siap merekam.")
            startCameraPreview()
        } else if (camOk) {
            setStatus("Kamera aktif. Aktifkan izin mikrofon agar video ada suaranya.")
            startCameraPreview()
        } else {
            setStatus("Izin kamera belum diberikan. Buka Pengaturan aplikasi untuk mengizinkan.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        executor = Executors.newSingleThreadExecutor()
        startCameraThread()
        setupNativeUi()
        refreshOverlayText()

        val deviceId = getUniqueDeviceId()
        val savedKey = getSavedLicenseKey()

        if (savedKey.isNotEmpty() && verifyLicenseLocally(deviceId, savedKey)) {
            isLicenseVerified = true
            ensurePermissionsAndStart()
        } else {
            showLicenseDialog(deviceId, savedKey)
        }
    }
    private fun makePillButton(text: String, bgHex: String, textHex: String = "#FFFFFF"): Button {
        return Button(this).apply {
            this.text = text
            setTextColor(Color.parseColor(textHex))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setPadding(24, 14, 24, 14)
            background = GradientDrawable().apply {
                cornerRadius = 24f
                setColor(Color.parseColor(bgHex))
            }
        }
    }

    private fun setupNativeUi() {
        rootContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0B1120"))
        }

        previewView = TextureView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    surface.setDefaultBufferSize(1280, 720)
                    if (isLicenseVerified && hasCameraPermission()) {
                        openCameraSession()
                    }
                }

                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
        rootContainer.addView(previewView)

        // Baris status & tombol Fake GPS/Waktu di atas
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            ).apply {
                setMargins(20, 28, 20, 0)
            }
        }

        val topScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }

        val topButtonsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        btnFakeSettings = makePillButton("Fake GPS & Waktu", "#1D4ED8").apply {
            setOnClickListener { showFakeGpsAndTimeDialog() }
        }
        btnSwitchCam = makePillButton("Ganti Kamera", "#334155").apply {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginStart = 12
            layoutParams = lp
            setOnClickListener { switchCameraFacing() }
        }
        btnTorch = makePillButton("Lampu: OFF", "#334155").apply {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginStart = 12
            layoutParams = lp
            setOnClickListener { toggleTorch() }
        }

        topButtonsRow.addView(btnFakeSettings)
        topButtonsRow.addView(btnSwitchCam)
        topButtonsRow.addView(btnTorch)
        topScroll.addView(topButtonsRow)
        topBar.addView(topScroll)

        statusTextView = TextView(this).apply {
            text = "Menyiapkan aplikasi..."
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
            setBackgroundColor(Color.parseColor("#990F172A"))
            setPadding(16, 10, 16, 10)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 12
            layoutParams = lp
        }
        topBar.addView(statusTextView)
        rootContainer.addView(topBar)

        // Overlay teks timestamp di pojok kanan bawah
        overlayTextView = TextView(this).apply {
            gravity = Gravity.END
            setTextColor(Color.WHITE)
            textSize = 13f
            setShadowLayer(4f, 1f, 1f, Color.BLACK)
            setBackgroundColor(Color.parseColor("#66000000"))
            setPadding(18, 12, 18, 12)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                setMargins(20, 20, 20, 160)
            }
        }
        rootContainer.addView(overlayTextView)

        // Tombol utama Rekam Video + Suara di bagian bawah
        btnRecord = Button(this).apply {
            text = "● REKAM VIDEO + SUARA"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setPadding(36, 22, 36, 22)
            background = GradientDrawable().apply {
                cornerRadius = 32f
                setColor(Color.parseColor("#DC2626"))
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                setMargins(24, 24, 24, 48)
            }
            setOnClickListener {
                if (!isRecordingVideo) startNativeRecording()
                else stopNativeRecordingAndSave()
            }
        }
        rootContainer.addView(btnRecord)

        setContentView(rootContainer)
    }

    private fun getCurrentEffectiveMillis(): Long {
        if (!useFakeTime) return System.currentTimeMillis()
        if (!runManualClock) return fakeBaseMillis
        val elapsed = (System.currentTimeMillis() - fakeAnchorElapsedMs).coerceAtLeast(0L)
        return fakeBaseMillis + elapsed
    }

    private fun formatTimestampLine(millis: Long): String {
        val days = arrayOf("Minggu", "Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu")
        val months = arrayOf(
            "Januari", "Februari", "Maret", "April", "Mei", "Juni",
            "Juli", "Agustus", "September", "Oktober", "November", "Desember"
        )
        val cal = Calendar.getInstance(Locale("id", "ID")).apply { timeInMillis = millis }
        val dayName = days.getOrElse(cal.get(Calendar.DAY_OF_WEEK) - 1) { "" }
        val dayNum = cal.get(Calendar.DAY_OF_MONTH)
        val monthName = months.getOrElse(cal.get(Calendar.MONTH)) { "" }
        val yearNum = cal.get(Calendar.YEAR)
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale("id", "ID")).format(Date(millis))
        return "$dayName, $dayNum $monthName $yearNum $timeFmt"
    }

    private fun formatCoordLine(lat: Double, lng: Double, acc: Float): String {
        val latHem = if (lat < 0) "S" else "N"
        val lngHem = if (lng < 0) "W" else "E"
        val latStr = String.format(Locale.US, "%.4f", abs(lat)).replace('.', ',')
        val lngStr = String.format(Locale.US, "%.4f", abs(lng)).replace('.', ',')
        val accStr = String.format(Locale.US, "%.2f", acc).replace('.', ',')
        return "$latStr$latHem $lngStr$lngHem ±${accStr}m"
    }

    private fun refreshOverlayText() {
        val activeLat = if (useFakeGps) fakeLat else realLat
        val activeLng = if (useFakeGps) fakeLng else realLng
        val activeAlt = if (useFakeGps) fakeAlt else realAlt
        val activeSpeed = if (useFakeGps) fakeSpeedKmh else realSpeedKmh
        val modeTag = buildString {
            append(if (useFakeGps) "[FAKE GPS" else "[GPS ASLI")
            if (useFakeGps && moveFakeGps) append(" BERGERAK")
            append(if (useFakeTime) " + WAKTU MANUAL]" else "]")
        }

        val dtLine = formatTimestampLine(getCurrentEffectiveMillis())
        val coordLine = formatCoordLine(activeLat, activeLng, accuracyMeters)
        val altLine = String.format(Locale.US, "Altitude:%.1fmsnm", activeAlt)
        val speedLine = String.format(Locale.US, "Speed:%.1fkm/h", activeSpeed)
        val addrLine = customAddress.trim().ifEmpty { "-" }
        val nameLine = customName.trim().ifEmpty { "-" }

        val combined = listOf(
            modeTag,
            dtLine,
            coordLine,
            addrLine,
            altLine,
            speedLine,
            nameLine
        ).joinToString("\n")

        runOnUiThread {
            if (::overlayTextView.isInitialized) {
                overlayTextView.text = combined
            }
        }
    }

    private fun showFakeGpsAndTimeDialog() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 24)
        }

        val cbUseFakeGps = CheckBox(this).apply {
            text = "Aktifkan Fake Koordinat (GPS)"
            isChecked = useFakeGps
            setTextColor(Color.WHITE)
        }
        val cbMoveFakeGps = CheckBox(this).apply {
            text = "Gerakkan Koordinat Fake Otomatis"
            isChecked = moveFakeGps
            setTextColor(Color.WHITE)
        }
        val etLat = EditText(this).apply {
            hint = "Latitude (contoh: -6.4167)"
            setText(String.format(Locale.US, "%.6f", if (useFakeGps) fakeLat else realLat))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val etLng = EditText(this).apply {
            hint = "Longitude (contoh: 107.4567)"
            setText(String.format(Locale.US, "%.6f", if (useFakeGps) fakeLng else realLng))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val etAlt = EditText(this).apply {
            hint = "Altitude meter (contoh: 25.0)"
            setText(String.format(Locale.US, "%.1f", if (useFakeGps) fakeAlt else realAlt))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val etSpeed = EditText(this).apply {
            hint = "Speed km/h (contoh: 20.0)"
            setText(String.format(Locale.US, "%.1f", if (useFakeGps) fakeSpeedKmh else realSpeedKmh))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }

        val cbUseFakeTime = CheckBox(this).apply {
            text = "Aktifkan Tanggal & Waktu Manual"
            isChecked = useFakeTime
            setTextColor(Color.WHITE)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 18
            layoutParams = lp
        }
        val cbRunClock = CheckBox(this).apply {
            text = "Jam berjalan detik demi detik dari waktu manual"
            isChecked = runManualClock
            setTextColor(Color.WHITE)
        }

        val currentCal = Calendar.getInstance(Locale("id", "ID")).apply {
            timeInMillis = getCurrentEffectiveMillis()
        }
        val etDate = EditText(this).apply {
            hint = "Tanggal YYYY-MM-DD (contoh: 2026-12-01)"
            setText(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(currentCal.time))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val etTime = EditText(this).apply {
            hint = "Jam HH:mm:ss (contoh: 08:30:00)"
            setText(SimpleDateFormat("HH:mm:ss", Locale.US).format(currentCal.time))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val etAddr = EditText(this).apply {
            hint = "Alamat / Lokasi"
            setText(customAddress)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val etName = EditText(this).apply {
            hint = "Nama / Keterangan"
            setText(customName)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }

        listOf(
            cbUseFakeGps, cbMoveFakeGps, etLat, etLng, etAlt, etSpeed,
            cbUseFakeTime, cbRunClock, etDate, etTime, etAddr, etName
        ).forEach { box.addView(it) }

        scroll.addView(box)

        AlertDialog.Builder(this)
            .setTitle("Pengaturan Fake GPS & Tanggal/Waktu")
            .setView(scroll)
            .setPositiveButton("Terapkan") { _, _ ->
                useFakeGps = cbUseFakeGps.isChecked
                moveFakeGps = cbMoveFakeGps.isChecked

                etLat.text.toString().trim().replace(',', '.').toDoubleOrNull()?.let { fakeLat = it }
                etLng.text.toString().trim().replace(',', '.').toDoubleOrNull()?.let { fakeLng = it }
                etAlt.text.toString().trim().replace(',', '.').toDoubleOrNull()?.let { fakeAlt = it }
                etSpeed.text.toString().trim().replace(',', '.').toDoubleOrNull()?.let { fakeSpeedKmh = it }

                useFakeTime = cbUseFakeTime.isChecked
                runManualClock = cbRunClock.isChecked
                if (useFakeTime) {
                    val dateStr = etDate.text.toString().trim()
                    val timeStr = etTime.text.toString().trim()
                    val parsed = parseManualDateTime("$dateStr $timeStr")
                    if (parsed != null) {
                        fakeBaseMillis = parsed
                        fakeAnchorElapsedMs = System.currentTimeMillis()
                    } else {
                        Toast.makeText(
                            this,
                            "Format tanggal/jam pakai YYYY-MM-DD dan HH:mm:ss",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }

                customAddress = etAddr.text.toString().trim()
                customName = etName.text.toString().trim()
                refreshOverlayText()
                setStatus("Pengaturan koordinat & waktu diperbarui.")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun parseManualDateTime(input: String): Long? {
        val patterns = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm")
        for (p in patterns) {
            try {
                val sdf = SimpleDateFormat(p, Locale.US).apply { isLenient = false }
                val dt = sdf.parse(input)
                if (dt != null) return dt.time
            } catch (_: Exception) {
            }
        }
        return null
    }
        private fun startCameraThread() {
        if (cameraThread != null) return
        val thread = HandlerThread("NativeCameraWorker").apply { start() }
        cameraThread = thread
        cameraHandler = Handler(thread.looper)
        uiHandler.post(tickRunnable)
    }

    private fun stopCameraThread() {
        uiHandler.removeCallbacks(tickRunnable)
        try {
            cameraThread?.quitSafely()
            cameraThread?.join(500)
        } catch (_: Exception) {
        }
        cameraThread = null
        cameraHandler = null
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun ensurePermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (!hasCameraPermission()) needed.add(Manifest.permission.CAMERA)
        if (!hasAudioPermission()) needed.add(Manifest.permission.RECORD_AUDIO)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_MEDIA_VIDEO)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            startLocationUpdates()
            startCameraPreview()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            locationManager = lm
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 1f, locationListener)
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 2f, locationListener)
            }
            val lastKnown = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (lastKnown != null) {
                realLat = lastKnown.latitude
                realLng = lastKnown.longitude
                if (lastKnown.hasAltitude()) realAlt = lastKnown.altitude
                if (lastKnown.hasSpeed()) realSpeedKmh = (lastKnown.speed * 3.6).toDouble()
                if (lastKnown.hasAccuracy()) accuracyMeters = lastKnown.accuracy
                refreshOverlayText()
            }
        } catch (ex: Exception) {
            Log.w("MainActivity", "Gagal memulai update lokasi", ex)
        }
    }

    private fun findCameraId(front: Boolean): String? {
        val manager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
        val facing = if (front) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        return try {
            val ids = manager.cameraIdList
            ids.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == facing
            } ?: ids.firstOrNull()
        } catch (ex: Exception) {
            Log.e("MainActivity", "Gagal mencari cameraId", ex)
            null
        }
    }

    private fun startCameraPreview() {
        if (!hasCameraPermission()) return
        if (previewView.isAvailable) {
            openCameraSession()
        } else {
            previewView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    surface.setDefaultBufferSize(1280, 720)
                    openCameraSession()
                }

                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
    }

    private fun closeCameraSessionOnly() {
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
    }

    @SuppressLint("MissingPermission")
    private fun openCameraSession(recordingSurface: Surface? = null) {
        if (!hasCameraPermission()) return
        val texture = previewView.surfaceTexture ?: return
        texture.setDefaultBufferSize(1280, 720)
        val previewSurface = Surface(texture)

        val manager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        val camId = findCameraId(preferFrontCamera)
        if (camId == null) {
            setStatus("Kamera tidak ditemukan.")
            return
        }

        closeCameraSessionOnly()

        try {
            manager.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    try {
                        val surfaces = if (recordingSurface != null) {
                            listOf(previewSurface, recordingSurface)
                        } else {
                            listOf(previewSurface)
                        }

                        device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                captureSession = session
                                try {
                                    val template = if (recordingSurface != null) {
                                        CameraDevice.TEMPLATE_RECORD
                                    } else {
                                        CameraDevice.TEMPLATE_PREVIEW
                                    }
                                    val req = device.createCaptureRequest(template).apply {
                                        addTarget(previewSurface)
                                        if (recordingSurface != null) addTarget(recordingSurface)
                                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                    }
                                    session.setRepeatingRequest(req.build(), null, cameraHandler)

                                    if (recordingSurface != null && mediaRecorder != null && !isRecordingVideo) {
                                        mediaRecorder?.start()
                                        isRecordingVideo = true
                                        runOnUiThread {
                                            btnRecord.text = "■ STOP & SIMPAN (.MP4)"
                                            setStatus("Sedang merekam video + suara mikrofon...")
                                        }
                                    } else if (recordingSurface == null) {
                                        runOnUiThread {
                                            val side = if (preferFrontCamera) "Depan" else "Belakang"
                                            setStatus("Kamera $side aktif. Siap rekam video + suara.")
                                        }
                                    }
                                } catch (ex: Exception) {
                                    Log.e("MainActivity", "Gagal menjalankan repeating request", ex)
                                    setStatus("Gagal menjalankan kamera: ${ex.message}")
                                }
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                setStatus("Gagal mengonfigurasi sesi kamera.")
                            }
                        }, cameraHandler)
                    } catch (ex: Exception) {
                        Log.e("MainActivity", "Gagal membuat capture session", ex)
                        setStatus("Error sesi kamera: ${ex.message}")
                    }
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    cameraDevice = null
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    cameraDevice = null
                    setStatus("Kamera error (kode $error).")
                }
            }, cameraHandler)
        } catch (ex: Exception) {
            Log.e("MainActivity", "Gagal membuka kamera", ex)
            setStatus("Gagal membuka kamera: ${ex.message}")
        }
    }

    private fun switchCameraFacing() {
        if (isRecordingVideo || isStartingOrStopping) {
            Toast.makeText(this, "Hentikan rekaman dulu sebelum ganti kamera", Toast.LENGTH_SHORT).show()
            return
        }
        if (isTorchOn) {
            setTorchState(false)
        }
        preferFrontCamera = !preferFrontCamera
        openCameraSession(recordingSurface = null)
    }

    private fun toggleTorch() {
        setTorchState(!isTorchOn)
    }

    private fun setTorchState(enable: Boolean) {
        val manager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        try {
            if (enable) {
                val targetFacing = if (preferFrontCamera) {
                    CameraCharacteristics.LENS_FACING_FRONT
                } else {
                    CameraCharacteristics.LENS_FACING_BACK
                }
                val ids = manager.cameraIdList.filter { id ->
                    val chars = manager.getCameraCharacteristics(id)
                    val facing = chars.get(CameraCharacteristics.LENS_FACING)
                    val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    facing == targetFacing && hasFlash
                }.ifEmpty {
                    manager.cameraIdList.filter { id ->
                        manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    }
                }

                for (id in ids) {
                    try {
                        manager.setTorchMode(id, true)
                        activeTorchIds.add(id)
                    } catch (_: Exception) {
                    }
                }
                isTorchOn = activeTorchIds.isNotEmpty()
            } else {
                for (id in activeTorchIds.toList()) {
                    try {
                        manager.setTorchMode(id, false)
                    } catch (_: Exception) {
                    }
                }
                activeTorchIds.clear()
                isTorchOn = false
            }

            runOnUiThread {
                btnTorch.text = if (isTorchOn) "Lampu: ON" else "Lampu: OFF"
                setStatus(if (isTorchOn) "Lampu menyala." else "Lampu mati.")
            }
        } catch (ex: Exception) {
            Log.w("MainActivity", "Gagal mengatur lampu", ex)
        }
    }

    @Suppress("DEPRECATION")
    private fun startNativeRecording() {
        if (isRecordingVideo || isStartingOrStopping) return
        if (!hasCameraPermission() || !hasAudioPermission()) {
            ensurePermissionsAndStart()
            return
        }
        if (!previewView.isAvailable || previewView.surfaceTexture == null) {
            setStatus("Pratinjau kamera belum siap.")
            return
        }

        isStartingOrStopping = true
        try {
            val outFile = File(cacheDir, "rec_${System.currentTimeMillis()}.mp4")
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
            recorder.setOrientationHint(if (preferFrontCamera) 270 else 90)
            recorder.setOutputFile(outFile.absolutePath)
            recorder.prepare()

            mediaRecorder = recorder
            currentVideoFile = outFile
            openCameraSession(recordingSurface = recorder.surface)
        } catch (ex: Exception) {
            Log.e("MainActivity", "Gagal memulai MediaRecorder", ex)
            releaseMediaRecorder(deleteFile = true)
            setStatus("Gagal memulai rekaman: ${ex.message}")
        } finally {
            isStartingOrStopping = false
        }
    }

    private fun releaseMediaRecorder(deleteFile: Boolean) {
        val rec = mediaRecorder
        mediaRecorder = null
        val wasRec = isRecordingVideo
        isRecordingVideo = false

        if (rec != null) {
            try {
                if (wasRec) rec.stop()
            } catch (_: Exception) {
            }
            try {
                rec.reset()
                rec.release()
            } catch (_: Exception) {
            }
        }

        if (deleteFile) {
            currentVideoFile?.delete()
            currentVideoFile = null
        }
    }

    private fun stopNativeRecordingAndSave() {
        if (isStartingOrStopping) return
        isStartingOrStopping = true

        releaseMediaRecorder(deleteFile = false)
        val finishedFile = currentVideoFile
        currentVideoFile = null

        runOnUiThread {
            btnRecord.text = "● REKAM VIDEO + SUARA"
            setStatus("Menyimpan video bersuara ke Galeri...")
        }

        openCameraSession(recordingSurface = null)

        if (finishedFile != null && finishedFile.exists() && finishedFile.length() > 0L) {
            executor.execute {
                try {
                    val fileName = "Timestamp_Video_${System.currentTimeMillis()}.mp4"
                    writeMp4ToGallery(finishedFile, fileName)
                } catch (ex: Exception) {
                    Log.e("MainActivity", "Gagal menyimpan MP4", ex)
                    setStatus("Gagal menyimpan video: ${ex.message}")
                } finally {
                    finishedFile.delete()
                    isStartingOrStopping = false
                }
            }
        } else {
            finishedFile?.delete()
            isStartingOrStopping = false
            setStatus("Rekaman kosong atau dibatalkan.")
        }
    }

    private fun writeMp4ToGallery(sourceFile: File, fileName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/TimestampCamera")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(collection, values)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { inp -> inp.copyTo(out) }
                    out.flush()
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
                runOnUiThread {
                    Toast.makeText(this, "Tersimpan di Movies/TimestampCamera: $fileName", Toast.LENGTH_SHORT).show()
                    setStatus("Tersimpan: $fileName (dengan suara)")
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "TimestampCamera"
            ).apply { mkdirs() }
            val dest = File(dir, fileName)
            FileInputStream(sourceFile).use { inp ->
                FileOutputStream(dest).use { out ->
                    inp.copyTo(out)
                    out.flush()
                }
            }
            @Suppress("DEPRECATION")
            sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(dest)))
            runOnUiThread {
                Toast.makeText(this, "Tersimpan di Movies/TimestampCamera: $fileName", Toast.LENGTH_SHORT).show()
                setStatus("Tersimpan: $fileName (dengan suara)")
            }
        }
    }
        private fun setStatus(msg: String) {
        runOnUiThread {
            if (::statusTextView.isInitialized) {
                statusTextView.text = msg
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
        executor.execute {
            val deviceId = getUniqueDeviceId()
            val trimmedUrl = licenseScriptUrl.trim()

            if (trimmedUrl.startsWith("http://") || trimmedUrl.startsWith("https://")) {
                try {
                    val encodedKey = URLEncoder.encode(inputKey.trim(), "UTF-8")
                    val encodedDevice = URLEncoder.encode(deviceId, "UTF-8")
                    val sep = if (trimmedUrl.contains("?")) "&" else "?"
                    val fullUrl =
                        "$trimmedUrl${sep}key=$encodedKey&license_key=$encodedKey&deviceId=$encodedDevice&device_id=$encodedDevice"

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

            if (verifyLicenseLocally(deviceId, inputKey)) {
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
                        ensurePermissionsAndStart()
                    } else {
                        licenseStatusLabel?.text = message
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        dialog.show()
    }

    override fun onPause() {
        super.onPause()
        try {
            locationManager?.removeUpdates(locationListener)
        } catch (_: Exception) {
        }
        if (isRecordingVideo) {
            stopNativeRecordingAndSave()
        } else {
            closeCameraSessionOnly()
        }
        if (isTorchOn) {
            setTorchState(false)
        }
    }

    override fun onDestroy() {
        releaseMediaRecorder(deleteFile = true)
        closeCameraSessionOnly()
        stopCameraThread()
        super.onDestroy()
        executor.shutdown()
    }
}
