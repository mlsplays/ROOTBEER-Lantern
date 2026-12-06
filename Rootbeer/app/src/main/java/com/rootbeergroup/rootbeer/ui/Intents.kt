package com.rootbeergroup.rootbeer.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings

fun openWirelessSettings(context: Context) {
    val candidates = listOf(
        Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS"),
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    )
    for (intent in candidates) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
}

fun openMagiskApp(context: Context): Boolean {
    val packages = listOf("com.singularity.magisk", "com.topjohnwu.magisk")
    for (pkg in packages) {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: continue
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isSuccess) return true
    }
    return false
}
