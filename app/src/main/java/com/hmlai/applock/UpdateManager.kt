package com.hmlai.applock

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Checks GitHub Releases ("build-<n>", asset "hml-applock.apk") published by
 * .github/workflows/build-debug.yml and installs updates via PackageInstaller.
 */
object UpdateManager {

    data class UpdateInfo(
        val buildNumber: Int,
        val title: String,
        val apkUrl: String,
        val sizeBytes: Long
    )

    private val main = Handler(Looper.getMainLooper())
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun isConfigured(): Boolean = BuildConfig.UPDATE_REPO.contains("/")

    fun checkForUpdate(onResult: (UpdateInfo?, String?) -> Unit) {
        if (!isConfigured()) {
            onResult(null, "Updates available once built via GitHub Actions.")
            return
        }
        Thread {
            var info: UpdateInfo? = null
            var error: String? = null
            try {
                val req = Request.Builder()
                    .url("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
                    .header("Accept", "application/vnd.github+json")
                    .build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string()
                    if (!resp.isSuccessful || body == null) {
                        error = "GitHub returned ${resp.code}"
                    } else {
                        val json = JSONObject(body)
                        val tag = json.optString("tag_name", "")
                        val buildNum = Regex("(\\d+)").find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                        val assets = json.optJSONArray("assets")
                        var apkUrl = ""
                        var size = 0L
                        if (assets != null) {
                            for (i in 0 until assets.length()) {
                                val a = assets.getJSONObject(i)
                                if (a.optString("name").endsWith(".apk")) {
                                    apkUrl = a.optString("browser_download_url")
                                    size = a.optLong("size", 0L)
                                    break
                                }
                            }
                        }
                        if (buildNum > BuildConfig.BUILD_NUMBER && apkUrl.isNotEmpty()) {
                            info = UpdateInfo(buildNum, json.optString("name", tag), apkUrl, size)
                        }
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: "Network error"
            }
            main.post { onResult(info, error) }
        }.start()
    }

    fun downloadAndInstall(context: Context, info: UpdateInfo, onStatus: (String) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            onStatus("Allow 'Install unknown apps' to update HML Applock.")
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        onStatus("Downloading build ${info.buildNumber}…")
        Thread {
            try {
                val req = Request.Builder().url(info.apkUrl).build()
                val apkFile = File(context.cacheDir, "hml-applock-update.apk")
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    resp.body?.byteStream()?.use { input ->
                        apkFile.outputStream().use { out -> input.copyTo(out) }
                    }
                }
                val installer = context.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    session.openWrite("hml-applock.apk", 0, apkFile.length()).use { out ->
                        apkFile.inputStream().use { input -> input.copyTo(out) }
                        session.fsync(out)
                    }
                    // The installer answers on this intent: MainActivity shows the confirmation
                    // screen it asks for, or the reason when the install is refused.
                    val pi = PendingIntent.getActivity(
                        context,
                        sessionId,
                        Intent(context, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_UPDATE_CURRENT or Compat.mutableFlag()
                    )
                    session.commit(pi.intentSender)
                }
                main.post { onStatus("Installing update…") }
            } catch (e: Exception) {
                main.post { onStatus("Update failed: ${e.message}") }
            }
        }.start()
    }

    /** Plain-language explanation for an installer failure code. */
    fun explainInstallFailure(status: Int, message: String?): String {
        val detail = message?.takeIf { it.isNotBlank() }?.let { "\n\nAndroid says: $it" }.orEmpty()
        val why = when (status) {
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                "The installed HML Applock was signed with a different key. Uninstall it once, then install the new APK."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                "This APK is not compatible with this phone (Android version or CPU)."
            PackageInstaller.STATUS_FAILURE_BLOCKED ->
                "Android or a security app (for example Play Protect) blocked the install."
            PackageInstaller.STATUS_FAILURE_INVALID ->
                "The downloaded APK is damaged or invalid. Try the update again."
            PackageInstaller.STATUS_FAILURE_STORAGE ->
                "There is not enough free storage to install the update."
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                "The install was cancelled."
            else -> "The update could not be installed."
        }
        return why + detail
    }
}
