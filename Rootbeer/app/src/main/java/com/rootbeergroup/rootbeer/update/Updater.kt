package com.rootbeergroup.rootbeer.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-app updater for the GitHub release channel.
 *
 * The release page is the source of truth: a newer `tag_name`/`name` than the
 * installed `versionName`, together with an `.apk` asset, means an update is
 * available. The APK is downloaded into the app cache, checked for the right
 * package name, then handed to Android's package installer through a
 * FileProvider. Android itself refuses the install if the signing key differs,
 * so the app can never be "updated" to a foreign build.
 */
class Updater(private val context: Context) {

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class UpToDate(val current: String, val latest: String) : State
        data class Available(
            val version: String,
            val notes: String,
            val url: String,
            val size: Long,
        ) : State
        data class Downloading(
            val version: String,
            val copied: Long,
            val total: Long,
        ) : State {
            val progress: Float
                get() = if (total > 0) (copied.toFloat() / total).coerceIn(0f, 1f) else 0f
        }
        data class Ready(val version: String, val apk: File) : State
        data class Error(val message: String) : State
    }

    enum class InstallResult { STARTED, NEEDS_PERMISSION, NOT_READY, FAILED }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val busy = AtomicBoolean(false)

    fun currentVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull().orEmpty().ifBlank { "1.0" }

    /** Checks GitHub. Safe to call on every app open; a no-op while one runs. */
    fun check() {
        if (!busy.compareAndSet(false, true)) return
        _state.value = State.Checking
        scope.launch {
            try {
                val release = fetchLatestRelease()
                val latest = release.version
                val current = currentVersion()
                Log.i(TAG, "latest=$latest current=$current apk=${release.apkUrl != null}")
                if (!isNewer(latest, current)) {
                    _state.value = State.UpToDate(current, latest)
                } else if (release.apkUrl == null) {
                    _state.value = State.Error(
                        "Release ${release.version} has no APK asset yet. Try again in a minute."
                    )
                } else {
                    _state.value = State.Available(
                        version = release.version,
                        notes = release.notes,
                        url = release.apkUrl,
                        size = release.apkSize,
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "update check failed", e)
                _state.value = State.Error(describe(e))
            } finally {
                busy.set(false)
            }
        }
    }

    /** Downloads the asset announced by [State.Available]. */
    fun download() {
        val available = _state.value as? State.Available ?: return
        if (!busy.compareAndSet(false, true)) return
        scope.launch {
            try {
                val dir = File(context.cacheDir, "updates")
                if (!dir.isDirectory && !dir.mkdirs()) {
                    throw IOException("Could not create the update directory")
                }
                // Only the newest download is kept.
                dir.listFiles()?.forEach { runCatching { it.delete() } }

                val apk = File(dir, "Rootbeer-${safeName(available.version)}.apk")
                val conn = open(available.url)
                try {
                    val total = conn.contentLengthLong
                    var copied = 0L
                    var lastReport = 0L
                    _state.value = State.Downloading(available.version, 0L, total)
                    conn.inputStream.use { input ->
                        FileOutputStream(apk).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                copied += read
                                if (copied - lastReport >= 512 * 1024 || copied == total) {
                                    lastReport = copied
                                    _state.value = State.Downloading(available.version, copied, total)
                                }
                            }
                        }
                    }
                    if (total > 0 && apk.length() != total) {
                        throw IOException(
                            "Download stopped at ${apk.length()} of $total bytes"
                        )
                    }
                } finally {
                    conn.disconnect()
                }

                verifyPackage(apk)
                Log.i(TAG, "downloaded V${available.version} (${apk.length()} bytes)")
                _state.value = State.Ready(available.version, apk)
            } catch (e: Exception) {
                Log.w(TAG, "update download failed", e)
                _state.value = State.Error(describe(e))
            } finally {
                busy.set(false)
            }
        }
    }

    /**
     * Hands a downloaded APK to the package installer. When Android has not
     * granted "install unknown apps" for Rootbeer yet, the relevant settings
     * page is opened and the caller can retry.
     */
    fun install(): InstallResult {
        val ready = _state.value as? State.Ready ?: return InstallResult.NOT_READY
        if (!context.packageManager.canRequestPackageInstalls()) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return InstallResult.NEEDS_PERMISSION
        }
        return try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.updates",
                ready.apk,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                clipData = ClipData.newRawUri("Rootbeer update", uri)
            }
            context.startActivity(intent)
            InstallResult.STARTED
        } catch (e: Exception) {
            Log.w(TAG, "could not start installer", e)
            _state.value = State.Error("Could not start the installer: ${describe(e)}")
            InstallResult.FAILED
        }
    }

    /** Opens the GitHub release page, e.g. when install permission is blocked. */
    fun openReleases() {
        val url = "https://github.com/$REPO/releases"
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private data class Release(
        val version: String,
        val notes: String,
        val apkUrl: String?,
        val apkSize: Long,
    )

    private fun fetchLatestRelease(): Release {
        val conn = open(API_LATEST)
        val body = try {
            if (conn.responseCode !in 200..299) {
                throw IOException("GitHub returned HTTP ${conn.responseCode}")
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val json = JSONObject(body)
        val tag = json.optString("tag_name").ifBlank { json.optString("name") }
        val version = normalizeVersion(tag.ifBlank { "0" })
        val notes = json.optString("body").trim().take(1200)

        var apkUrl: String? = null
        var apkSize = 0L
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            var fallback: Pair<String, Long>? = null
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                if (!name.endsWith(".apk", ignoreCase = true)) continue
                val url = asset.optString("browser_download_url")
                val size = asset.optLong("size")
                if (url.isBlank()) continue
                if (name.contains("release", ignoreCase = true) || name.contains("rootbeer", ignoreCase = true)) {
                    apkUrl = url
                    apkSize = size
                    break
                }
                if (fallback == null) fallback = url to size
            }
            if (apkUrl == null && fallback != null) {
                apkUrl = fallback.first
                apkSize = fallback.second
            }
        }
        return Release(version, notes, apkUrl, apkSize)
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream")
            setRequestProperty("User-Agent", "Rootbeer-Android/${currentVersion()}")
        }

    /**
     * Refuses an APK that is not the same package. Signature compatibility is
     * enforced by the platform installer itself.
     */
    private fun verifyPackage(apk: File) {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw IOException("The downloaded file is not a valid APK")
        if (info.packageName != context.packageName) {
            throw IOException(
                "The downloaded APK belongs to ${info.packageName}, not ${context.packageName}"
            )
        }
    }

    private fun describe(e: Exception): String {
        val text = e.message?.trim().orEmpty()
        return when {
            text.isNotEmpty() -> text
            e is java.net.UnknownHostException -> "No internet connection"
            else -> e.javaClass.simpleName
        }
    }

    private fun safeName(version: String): String =
        version.replace(Regex("[^0-9A-Za-z._-]"), "_")

    companion object {
        private const val TAG = "RootbeerUpdate"
        private const val REPO = "mlsplays/ROOTBEER-Lantern"
        const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"
        const val RELEASES_PAGE = "https://github.com/$REPO/releases"

        fun normalizeVersion(raw: String): String {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V")
            return cleaned.ifBlank { raw.trim() }
        }

        /** Numeric, dot-tolerant comparison so "1.10" is newer than "1.9". */
        fun isNewer(latest: String, current: String): Boolean {
            val a = parts(latest)
            val b = parts(current)
            val size = maxOf(a.size, b.size)
            for (i in 0 until size) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }

        private fun parts(version: String): List<Int> =
            normalizeVersion(version)
                .split(Regex("[^0-9]+"))
                .filter { it.isNotEmpty() }
                .map { it.toIntOrNull() ?: 0 }

        fun formatSize(bytes: Long): String = when {
            bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
            bytes >= 1024L -> "${bytes / 1024} KB"
            bytes > 0 -> "$bytes B"
            else -> ""
        }
    }
}
