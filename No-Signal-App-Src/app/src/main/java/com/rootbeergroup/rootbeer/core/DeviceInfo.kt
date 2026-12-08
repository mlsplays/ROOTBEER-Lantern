package com.rootbeergroup.rootbeer.core

import android.app.ActivityManager
import android.content.Context
import com.rootbeergroup.rootbeer.adb.AdbController
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class StorageVolume(
    val label: String,
    val path: String,
    val totalBytes: Long,
    val freeBytes: Long,
    val removable: Boolean,
) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0)
    val usedFraction: Float
        get() = if (totalBytes > 0) (usedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

data class DeviceSnapshot(
    val manufacturer: String = "",
    val model: String = "",
    val device: String = "",
    val product: String = "",
    val board: String = "",
    val hardware: String = "",
    val androidRelease: String = "",
    val sdkInt: Int = 0,
    val buildId: String = "",
    val fingerprint: String = "",
    val securityPatch: String = "",
    val abis: List<String> = emptyList(),
    val socModel: String = "",
    val socManufacturer: String = "",
    val totalRamBytes: Long = 0,
    val availableRamBytes: Long = 0,
    val lowRamDevice: Boolean = false,
    val storage: List<StorageVolume> = emptyList(),
    val uptimeMillis: Long = 0,
    val selinuxEnforcing: Boolean? = null,
    val kernel: String = "",
    val root: RootStatus = RootStatus(),
) {
    val isQuest: Boolean
        get() = manufacturer.equals("Oculus", ignoreCase = true) ||
            manufacturer.equals("Meta", ignoreCase = true) ||
            model.contains("Quest", ignoreCase = true)

    val platformLabel: String
        get() = if (isQuest) "Meta Quest" else "Android"
}

object DeviceInfo {

    suspend fun snapshot(
        context: Context,
        includeRoot: Boolean = true,
        adb: AdbController? = null,
    ): DeviceSnapshot =
        withContext(Dispatchers.IO) {
            val activity = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memory = ActivityManager.MemoryInfo().also { activity?.getMemoryInfo(it) }

            val storage = buildList {
                add(
                    volumeOf(
                        label = "Internal",
                        path = context.filesDir.absolutePath,
                        removable = false,
                    )
                )
                runCatching {
                    val external = context.getExternalFilesDir(null)
                    if (external != null) {
                        add(
                            volumeOf(
                                label = "App storage",
                                path = external.absolutePath,
                                removable = Environment.isExternalStorageRemovable(external),
                            )
                        )
                    }
                }
                runCatching {
                    val shared = Environment.getExternalStorageDirectory()
                    if (shared != null && shared.exists()) {
                        add(
                            volumeOf(
                                label = "Shared storage",
                                path = shared.absolutePath,
                                removable = Environment.isExternalStorageRemovable(),
                            )
                        )
                    }
                }
            }.distinctBy { it.path }

            DeviceSnapshot(
                manufacturer = Build.MANUFACTURER.orEmpty(),
                model = Build.MODEL.orEmpty(),
                device = Build.DEVICE.orEmpty(),
                product = Build.PRODUCT.orEmpty(),
                board = Build.BOARD.orEmpty(),
                hardware = Build.HARDWARE.orEmpty(),
                androidRelease = Build.VERSION.RELEASE.orEmpty(),
                sdkInt = Build.VERSION.SDK_INT,
                buildId = Build.ID.orEmpty(),
                fingerprint = Build.FINGERPRINT.orEmpty(),
                securityPatch = Build.VERSION.SECURITY_PATCH.orEmpty(),
                abis = Build.SUPPORTED_ABIS?.toList().orEmpty(),
                socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Build.SOC_MODEL.orEmpty()
                } else {
                    ""
                },
                socManufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Build.SOC_MANUFACTURER.orEmpty()
                } else {
                    ""
                },
                totalRamBytes = memory?.totalMem ?: 0L,
                availableRamBytes = memory?.availMem ?: 0L,
                lowRamDevice = memory?.lowMemory == true,
                storage = storage,
                uptimeMillis = SystemClock.elapsedRealtime(),
                selinuxEnforcing = Shell.readText("/sys/fs/selinux/enforce")?.let {
                    when (it.trim()) {
                        "1" -> true
                        "0" -> false
                        else -> null
                    }
                },
                kernel = System.getProperty("os.version").orEmpty(),
                root = if (includeRoot) RootOps.detect(adb) else RootStatus(),
            )
        }

    private fun volumeOf(label: String, path: String, removable: Boolean): StorageVolume {
        val stat = runCatching { StatFs(path) }.getOrNull()
        val total = stat?.let { it.blockCountLong * it.blockSizeLong } ?: 0L
        val free = stat?.let { it.availableBlocksLong * it.blockSizeLong } ?: 0L
        return StorageVolume(label, path, total, free, removable)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "—"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        return if (unit == 0) {
            "${bytes} ${units[unit]}"
        } else {
            String.format(Locale.US, "%.1f %s", value, units[unit])
        }
    }

    fun formatUptime(millis: Long): String {
        val minutes = millis / 60_000
        val hours = minutes / 60
        val days = hours / 24
        return when {
            days > 0 -> "${days}d ${hours % 24}h"
            hours > 0 -> "${hours}h ${minutes % 60}m"
            else -> "${minutes}m"
        }
    }

    fun appDataBytes(context: Context): Long {
        fun size(dir: File?): Long {
            if (dir == null || !dir.exists()) return 0
            if (dir.isFile) return dir.length()
            return dir.listFiles()?.sumOf { size(it) } ?: 0
        }
        return size(context.filesDir) + size(context.cacheDir) + size(context.codeCacheDir)
    }
}
