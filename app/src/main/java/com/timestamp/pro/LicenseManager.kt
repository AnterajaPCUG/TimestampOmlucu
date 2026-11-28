package com.timestamp.pro

import android.content.Context
import android.provider.Settings
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

object LicenseManager {

    // GANTI DENGAN URL WEB APP GOOGLE APPS SCRIPT KAMU
    private const val SCRIPT_URL = "https://script.google.com/macros/s/AKfycbyqmOzIRRSeLvlztUfR1ZILmSfJZ4gf8rvf9kGJPfP2DPzCwfNl-EtuhdOA18HRsYidTg/exec"

    private const val PREFS_NAME = "ts_license_prefs"
    private const val KEY_SAVED_LICENSE = "saved_license_key"
    private const val KEY_IS_VERIFIED = "is_verified"

    private val executor = Executors.newSingleThreadExecutor()

    data class VerifyResult(
        val allowed: Boolean,
        val message: String
    )

    fun getDeviceId(context: Context): String {
        val androidId = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ANDROID_ID
        ) ?: "unknown_device"
        return "DEV-$androidId".uppercase()
    }

    fun getSavedLicenseKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SAVED_LICENSE, "") ?: ""
    }

    fun isLocallyVerified(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_IS_VERIFIED, false) && getSavedLicenseKey(context).isNotBlank()
    }

    fun saveVerification(context: Context, licenseKey: String, verified: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_SAVED_LICENSE, licenseKey.trim().uppercase())
            .putBoolean(KEY_IS_VERIFIED, verified)
            .apply()
    }

    fun verifyLicenseOnline(
        context: Context,
        licenseKey: String,
        onResult: (VerifyResult) -> Unit
    ) {
        val cleanKey = licenseKey.trim().uppercase()
        val deviceId = getDeviceId(context)

        if (cleanKey.isBlank()) {
            onResult(VerifyResult(false, "Silakan masukkan kode lisensi terlebih dahulu."))
            return
        }

        executor.execute {
            try {
                val encodedKey = URLEncoder.encode(cleanKey, "UTF-8")
                val encodedDevice = URLEncoder.encode(deviceId, "UTF-8")
                val fullUrl = "$SCRIPT_URL?action=verify&license_key=$encodedKey&device_id=$encodedDevice"

                val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10000
                    readTimeout = 10000
                }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val reader = BufferedReader(InputStreamReader(stream))
                val responseText = reader.readText()
                reader.close()
                conn.disconnect()

                val json = JSONObject(responseText)
                val allowed = json.optBoolean("allowed", false)
                val message = json.optString(
                    "message",
                    if (allowed) "Lisensi aktif." else "Lisensi tidak valid."
                )

                saveVerification(context, cleanKey, allowed)
                onResult(VerifyResult(allowed, message))
            } catch (e: Exception) {
                // Jika sudah pernah terverifikasi lokal dan internet sedang putus, tetap izinkan sementara
                if (isLocallyVerified(context)) {
                    onResult(VerifyResult(true, "Mode offline (lisensi tersimpan)."))
                } else {
                    onResult(VerifyResult(false, "Gagal cek lisensi: ${e.message}"))
                }
            }
        }
    }
}
