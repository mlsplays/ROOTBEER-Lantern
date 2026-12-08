package com.rootbeergroup.rootbeer.core

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.cpu.CpuPolicy
import com.rootbeergroup.rootbeer.data.AI_BASE_URL
import com.rootbeergroup.rootbeer.data.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds the report a user can hand to ROOTBEER staff.
 *
 * Everything here is read from the device at call time.  It intentionally omits
 * the AI key and any other credential; the only AI fact included is whether a
 * key is present.
 */
object DiagnosticReport {

    suspend fun write(
        context: Context,
        version: String,
        device: DeviceSnapshot?,
        settings: AppSettings,
        adbState: AdbState,
        rooted: Boolean,
        activity: List<ActivityEvent>,
        policies: List<CpuPolicy>,
        aiKeyPresent: Boolean,
    ): File? = withContext(Dispatchers.IO) {
        runCatching {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val dir = File(base, "diagnostics").apply { mkdirs() }
            val file = File(dir, "rootbeer-report-$stamp.txt")
            val root = device?.root
            file.writeText(
                buildString {
                    appendLine("ROOTBEER diagnostic report")
                    appendLine("generated: ${Date()}")
                    appendLine("app: $version (${context.packageName})")
                    appendLine()
                    appendLine("== Device ==")
                    appendLine("manufacturer=${device?.manufacturer}")
                    appendLine("model=${device?.model}")
                    appendLine("device=${device?.device}")
                    appendLine("product=${device?.product}")
                    appendLine("android=${device?.androidRelease} api=${device?.sdkInt}")
                    appendLine("build=${device?.buildId}")
                    appendLine("fingerprint=${device?.fingerprint}")
                    appendLine("security_patch=${device?.securityPatch}")
                    appendLine("abi=${device?.abis?.joinToString(",")}")
                    appendLine("kernel=${device?.kernel}")
                    appendLine("selinux_enforcing=${device?.selinuxEnforcing}")
                    appendLine("ram_total=${device?.totalRamBytes}")
                    appendLine("ram_available=${device?.availableRamBytes}")
                    appendLine("uptime_ms=${device?.uptimeMillis}")
                    appendLine()
                    appendLine("== Root ==")
                    appendLine("available=$rooted")
                    appendLine("implementation=${root?.implementation}")
                    appendLine("uid=${root?.uid}")
                    appendLine("su_paths=${root?.suPaths?.joinToString(",")}")
                    appendLine("detail=${root?.detail}")
                    appendLine()
                    appendLine("== Permissions ==")
                    val packageInfo = context.packageManager.getPackageInfo(
                        context.packageName,
                        android.content.pm.PackageManager.GET_PERMISSIONS,
                    )
                    packageInfo.requestedPermissions?.forEach { permission ->
                        val granted = context.checkSelfPermission(permission) ==
                            android.content.pm.PackageManager.PERMISSION_GRANTED
                        appendLine("$permission granted=$granted")
                    }
                    appendLine()
                    appendLine("== ADB ==")
                    appendLine("state=${adbState::class.simpleName}")
                    appendLine()
                    appendLine("== Storage ==")
                    device?.storage?.forEach {
                        appendLine(
                            "${it.label} total=${it.totalBytes} free=${it.freeBytes} path=${it.path}"
                        )
                    }
                    appendLine("app_data=${DeviceInfo.appDataBytes(context)}")
                    appendLine()
                    appendLine("== CPU ==")
                    if (policies.isEmpty()) appendLine("no cpufreq policies exposed")
                    policies.forEach {
                        appendLine(
                            "${it.label} governor=${it.governor} min=${it.minKhz} " +
                                "max=${it.maxKhz} cur=${it.currentKhz} " +
                                "hardware=${it.hardwareMinKhz}-${it.hardwareMaxKhz} " +
                                "governors=${it.governors.joinToString(",")}"
                        )
                    }
                    appendLine()
                    appendLine("== Components ==")
                    appendLine("ai_model=${settings.aiModel}")
                    appendLine("ai_endpoint=$AI_BASE_URL")
                    appendLine("ai_key_present=$aiKeyPresent")
                    appendLine("adb_auto_connect=${settings.autoConnect}")
                    appendLine("adb_host=${settings.adbHost}:${settings.adbPort}")
                    appendLine()
                    appendLine("== Recent operations ==")
                    if (activity.isEmpty()) appendLine("none")
                    activity.take(30).forEach {
                        appendLine(
                            "${Date(it.at)} [${it.category}] ok=${it.ok} ${it.title} ${it.detail}"
                        )
                    }
                }
            )
            file
        }.getOrNull()
    }

    fun share(context: Context, file: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "ROOTBEER diagnostic report")
                clipData = ClipData.newRawUri("ROOTBEER diagnostic report", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Share diagnostic report")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(chooser)
        }
    }
}
