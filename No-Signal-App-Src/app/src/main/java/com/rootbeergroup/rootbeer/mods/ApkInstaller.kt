package com.rootbeergroup.rootbeer.mods

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import com.rootbeergroup.rootbeer.RootbeerApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Multi-APK restore through the platform installer.
 *
 * A split app cannot be installed by opening its base APK alone: the installer
 * needs every split in one session. This creates that session and lets Android
 * show its own confirmation UI. The receiver records the real result, so a
 * cancelled or rejected install never looks like a success.
 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirm) }
            }
            return
        }
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val ok = status == PackageInstaller.STATUS_SUCCESS
        val app = context.applicationContext as? RootbeerApp ?: return
        app.activity.record(
            "MODS",
            if (ok) "Package installed" else "Package install failed",
            message.ifBlank { "status $status" },
            ok = ok,
        )
    }
}

object ApkInstaller {

    /** Returns false only when a session could not be created at all. */
    suspend fun installSplits(context: Context, apks: List<File>): Boolean =
        withContext(Dispatchers.IO) {
            if (apks.isEmpty()) return@withContext false
            // The base APK must be the first entry in the session; a split
            // cannot stand in for it. Refuse instead of letting Android fail.
            val base = apks.firstOrNull { it.name == "base.apk" } ?: return@withContext false
            val ordered = listOf(base) + apks.filterNot { it == base }
            var sessionId = -1
            runCatching {
                val installer = context.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL
                )
                sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    ordered.forEachIndexed { index, file ->
                        val name = if (index == 0) "base.apk" else file.name
                        session.openWrite(name, 0, file.length()).use { output ->
                            file.inputStream().use { input -> input.copyTo(output) }
                            session.fsync(output)
                        }
                    }
                    val intent = Intent(context, InstallResultReceiver::class.java)
                        .setPackage(context.packageName)
                    val pending = PendingIntent.getBroadcast(
                        context,
                        sessionId,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                    session.commit(pending.intentSender)
                }
                true
            }.onFailure {
                if (sessionId >= 0) {
                    runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
                }
            }.getOrDefault(false)
        }
}
