package com.example.scanme

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val hasUpdate: Boolean,
    val latestVersion: String,
    val currentVersion: String,
    val changelog: String,
    val assetApiUrl: String?,
    val errorMessage: String? = null
)

class UpdateManager(private val context: Context) {

    companion object {
        const val GITHUB_REPO = "Chillbroz005/live-face-recognizer"
        private const val API_LATEST_RELEASE = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"
    }

    private fun getToken(): String {
        val prefs = context.getSharedPreferences("scan_me_prefs", Context.MODE_PRIVATE)
        val customToken = prefs.getString("custom_gh_token", "") ?: ""
        return if (customToken.isNotBlank()) customToken else BuildConfig.GITHUB_TOKEN
    }

    suspend fun checkForUpdates(): UpdateInfo = withContext(Dispatchers.IO) {
        val currentVersion = try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pInfo.versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }

        try {
            val token = getToken()
            val url = URL(API_LATEST_RELEASE)
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github.v3+json")
                setRequestProperty("User-Agent", "ScanMe-App")
                if (token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
                connectTimeout = 10000
                readTimeout = 10000
            }

            val code = connection.responseCode
            if (code == 200) {
                val reader = BufferedReader(InputStreamReader(connection.inputStream))
                val response = reader.readText()
                reader.close()

                val json = JSONObject(response)
                val tagName = json.optString("tag_name", "")
                val body = json.optString("body", "Bug fixes and improvements.")
                val assets = json.optJSONArray("assets")

                var assetApiUrl: String? = null
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val name = asset.optString("name", "")
                        if (name.endsWith(".apk")) {
                            assetApiUrl = asset.optString("url")
                            if (name.contains("latest", ignoreCase = true)) {
                                break
                            }
                        }
                    }
                }

                val hasUpdate = isVersionNewer(tagName, currentVersion)

                UpdateInfo(
                    hasUpdate = hasUpdate,
                    latestVersion = tagName,
                    currentVersion = currentVersion,
                    changelog = body,
                    assetApiUrl = assetApiUrl
                )
            } else {
                UpdateInfo(
                    hasUpdate = false,
                    latestVersion = currentVersion,
                    currentVersion = currentVersion,
                    changelog = "",
                    assetApiUrl = null,
                    errorMessage = "GitHub API returned HTTP $code"
                )
            }
        } catch (e: Exception) {
            UpdateInfo(
                hasUpdate = false,
                latestVersion = currentVersion,
                currentVersion = currentVersion,
                changelog = "",
                assetApiUrl = null,
                errorMessage = e.localizedMessage
            )
        }
    }

    private fun isVersionNewer(latest: String, current: String): Boolean {
        if (latest.isBlank() || current.isBlank()) return false
        val cleanLatest = latest.trim().trimStart('v', 'V')
        val cleanCurrent = current.trim().trimStart('v', 'V')

        if (cleanLatest == cleanCurrent) return false

        val latestParts = cleanLatest.split(".").mapNotNull { it.toIntOrNull() }
        val currentParts = cleanCurrent.split(".").mapNotNull { it.toIntOrNull() }

        val length = maxOf(latestParts.size, currentParts.size)
        for (i in 0 until length) {
            val l = latestParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (l > c) return true
            if (l < c) return false
        }

        return false
    }

    fun showUpdateDialog(updateInfo: UpdateInfo, onStartDownload: () -> Unit) {
        val message = "A new version (${updateInfo.latestVersion}) is ready.\n\n" +
                "Changelog:\n${updateInfo.changelog}\n\n" +
                "Current version: ${updateInfo.currentVersion}"

        AlertDialog.Builder(context)
            .setTitle("New Update Available")
            .setMessage(message)
            .setPositiveButton("Download & Install") { _, _ ->
                onStartDownload()
            }
            .setNegativeButton("Later", null)
            .show()
    }

    suspend fun downloadAndInstallApk(
        assetUrl: String?,
        onProgress: (Int) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val targetUrl = assetUrl ?: return@withContext false
        val token = getToken()

        try {
            var connection = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/octet-stream")
                setRequestProperty("User-Agent", "ScanMe-App")
                if (token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 15000
            }

            // Follow redirects (GitHub redirects private asset requests to Azure/Amazon S3 storage)
            var redirectCount = 0
            while ((connection.responseCode == 301 || connection.responseCode == 302 || 
                    connection.responseCode == 307 || connection.responseCode == 308) && redirectCount < 5) {
                val redirectUrl = connection.getHeaderField("Location") ?: break
                connection.disconnect()
                connection = (URL(redirectUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "ScanMe-App")
                    connectTimeout = 20000
                    readTimeout = 20000
                }
                redirectCount++
            }

            if (connection.responseCode !in 200..299) {
                throw Exception("Server returned HTTP ${connection.responseCode}")
            }

            val fileLength = connection.contentLength
            val downloadDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            val apkFile = File(downloadDir, "LiveFaceRecognizer-latest.apk")

            var input: InputStream? = null
            var output: FileOutputStream? = null

            try {
                input = connection.inputStream
                output = FileOutputStream(apkFile)

                val data = ByteArray(8192)
                var total: Long = 0
                var count: Int

                while (input.read(data).also { count = it } != -1) {
                    total += count
                    if (fileLength > 0) {
                        val progress = (total * 100 / fileLength).toInt()
                        withContext(Dispatchers.Main) {
                            onProgress(progress)
                        }
                    }
                    output.write(data, 0, count)
                }
                output.flush()
            } finally {
                output?.close()
                input?.close()
                connection.disconnect()
            }

            withContext(Dispatchers.Main) {
                launchApkInstaller(apkFile)
            }
            true
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                Toast.makeText(context, "Download failed: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
            }
            false
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        if (!apkFile.exists()) {
            Toast.makeText(context, "Downloaded update file not found", Toast.LENGTH_SHORT).show()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!context.packageManager.canRequestPackageInstalls()) {
                AlertDialog.Builder(context)
                    .setTitle("Permission Needed")
                    .setMessage("To install updates directly, ScanMe needs permission to install unknown apps. Please allow ScanMe in the next screen, then tap Update again.")
                    .setPositiveButton("Open Settings") { _, _ ->
                        val settingsIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                            data = Uri.parse("package:${context.packageName}")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(settingsIntent)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
                return
            }
        }

        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "Could not open APK installer: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }
}
