package com.labib.vrbox.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.labib.vrbox.BuildConfig
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val versionName: String,
    val releaseNotes: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val releasePageUrl: String
)

/**
 * In-app updates from GitHub Releases.
 *
 * On app open (and from the "check for update" button) the latest release of
 * labibmahmud236-alt/VR-BOX-2 is fetched; if its version is newer than the
 * installed one, the user is offered the update inside the app. The APK for
 * this phone's ABI is downloaded with progress and handed to the system
 * installer — no manual GitHub download needed for future versions.
 *
 * Note: Android still shows its own install confirmation, and the first time
 * the user must allow "install unknown apps" for VR Box Player. That is an
 * Android security requirement no app can bypass.
 */
object UpdateManager {
    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/labibmahmud236-alt/VR-BOX-2/releases/latest"

    /** Blocking network call — run on a background thread. Null = no update / error. */
    fun checkForUpdate(): UpdateInfo? {
        return try {
            val conn = URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "VRBoxPlayer/${BuildConfig.VERSION_NAME}")
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            if (conn.responseCode != 200) return null
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val tag = json.optString("tag_name").removePrefix("v").trim()
            if (tag.isEmpty() || !isNewer(tag, BuildConfig.VERSION_NAME)) return null

            val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
            val assets = json.optJSONArray("assets") ?: return null
            var fallback: UpdateInfo? = null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name")
                if (!name.endsWith(".apk")) continue
                val info = UpdateInfo(
                    versionName = tag,
                    releaseNotes = json.optString("body").take(1500),
                    apkUrl = asset.optString("browser_download_url"),
                    apkSizeBytes = asset.optLong("size"),
                    releasePageUrl = json.optString("html_url")
                )
                if (name.contains(abi)) return info
                if (fallback == null) fallback = info
            }
            fallback
        } catch (_: Exception) {
            null
        }
    }

    /** Semantic version compare: is [candidate] newer than [current]? */
    fun isNewer(candidate: String, current: String): Boolean {
        fun parts(v: String) = v.split(".").map { it.takeWhile { c -> c.isDigit() }
            .toIntOrNull() ?: 0 }
        val c = parts(candidate)
        val cur = parts(current)
        for (i in 0 until maxOf(c.size, cur.size)) {
            val a = c.getOrElse(i) { 0 }
            val b = cur.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /**
     * Download the update APK to cacheDir/updates with progress (0..100).
     * Blocking — run on a background thread. Returns the file or null.
     */
    fun downloadUpdate(
        context: Context, info: UpdateInfo, onProgress: (Int) -> Unit
    ): File? {
        return try {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val out = File(dir, "VRBoxPlayer-${info.versionName}.apk")
            if (out.exists() && info.apkSizeBytes > 0 &&
                out.length() == info.apkSizeBytes) {
                onProgress(100)
                return out
            }
            val conn = URL(info.apkUrl).openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "VRBoxPlayer/${BuildConfig.VERSION_NAME}")
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = true
            if (conn.responseCode !in 200..299) return null
            val total = if (info.apkSizeBytes > 0) info.apkSizeBytes
                        else conn.contentLengthLong
            var downloaded = 0L
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (total > 0) {
                            onProgress(((downloaded * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            if (total > 0 && downloaded != total) {
                out.delete()
                return null
            }
            out
        } catch (_: Exception) {
            null
        }
    }

    /** True if Android will let this app start an install right now. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** Open the system screen where the user allows installs from this app. */
    fun requestInstallPermission(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                activity.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                )
            } catch (_: Exception) {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
            }
        }
    }

    /** Hand the downloaded APK to the system installer. */
    fun installApk(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", apk
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
