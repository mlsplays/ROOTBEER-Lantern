package com.rootbeergroup.rootbeer.mods

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.rootbeergroup.rootbeer.core.ActivityLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

data class PackageEntry(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val installTime: Long,
    val updateTime: Long,
    val apkPath: String,
    val apkBytes: Long,
    val isSystem: Boolean,
    val isEnabled: Boolean,
    val installer: String?,
    val signer: String,
    val abis: List<String>,
    val category: AppCategory,
    val splitApks: List<String>,
) {
    val versionLabel: String get() = if (versionName.isBlank()) "v$versionCode" else versionName
}

enum class AppCategory(val label: String) {
    GAME("Games"),
    AUDIO("Audio"),
    VIDEO("Video"),
    IMAGE("Images"),
    SOCIAL("Social"),
    NEWS("News"),
    MAPS("Maps"),
    PRODUCTIVITY("Productivity"),
    ACCESSIBILITY("Accessibility"),
    OTHER("Other"),
}

enum class TrustClass(val label: String) {
    VERIFIED("Verified"),
    COMMUNITY("Community"),
    EXPERIMENTAL("Experimental"),
}

data class ArchiveInfo(
    val path: String,
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val signer: String,
    val abis: List<String>,
    val bytes: Long,
    val category: AppCategory,
    val installedVersionCode: Long?,
    val installedSigner: String?,
    val classification: TrustClass,
    val classificationReason: String,
    val compatibility: List<CompatibilityItem>,
    val parseError: String? = null,
    /** Optional, read from assets/rootbeer/mod.json inside the archive. */
    val developer: String = "",
) {
    val isUpdate: Boolean get() = installedVersionCode != null
    val hasBlockingIssue: Boolean get() = compatibility.any { it.severity == Severity.BLOCKER }
}

data class CompatibilityItem(
    val label: String,
    val detail: String,
    val severity: Severity,
)

enum class Severity { OK, WARN, BLOCKER }

data class ModBackup(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val dir: File,
    val bytes: Long,
    val createdAt: Long,
    val apks: List<File>,
)

/**
 * Rules are pure so they can be tested without a device.
 *
 * The classification is deliberately *local and mechanical*: it says whether the
 * archive continues the installed signing identity and whether the device can run
 * it. It is not a remote trust score and the UI says so.
 */
object ModRules {

    fun classify(
        installedSigner: String?,
        archiveSigner: String,
        deviceSdk: Int,
        minSdk: Int,
        archiveAbis: List<String>,
        deviceAbis: List<String>,
    ): Pair<TrustClass, String> {
        if (minSdk > deviceSdk) {
            return TrustClass.EXPERIMENTAL to
                "Requires API $minSdk; this device is API $deviceSdk."
        }
        if (archiveAbis.isNotEmpty() && deviceAbis.isNotEmpty() &&
            archiveAbis.none { it in deviceAbis }
        ) {
            return TrustClass.EXPERIMENTAL to
                "Ships ${archiveAbis.joinToString(", ")}; this device runs " +
                deviceAbis.joinToString(", ") + "."
        }
        if (installedSigner == null) {
            return TrustClass.COMMUNITY to
                "New package: no installed copy to compare its signing certificate with."
        }
        if (installedSigner != archiveSigner) {
            return TrustClass.EXPERIMENTAL to
                "The signing certificate differs from the installed copy, so Android will " +
                "refuse to update over it. Uninstall the installed copy first."
        }
        return TrustClass.VERIFIED to
            "Same signing certificate as the installed copy, so this is a genuine update."
    }

    fun compatibility(
        deviceSdk: Int,
        deviceAbis: List<String>,
        minSdk: Int,
        targetSdk: Int,
        archiveAbis: List<String>,
        installedSigner: String?,
        archiveSigner: String,
    ): List<CompatibilityItem> = buildList {
        add(
            if (minSdk <= deviceSdk) {
                CompatibilityItem("Minimum SDK", "API $minSdk ≤ device API $deviceSdk", Severity.OK)
            } else {
                CompatibilityItem(
                    "Minimum SDK",
                    "API $minSdk is newer than this device (API $deviceSdk)",
                    Severity.BLOCKER,
                )
            }
        )
        add(
            if (targetSdk >= 30) {
                CompatibilityItem("Target SDK", "API $targetSdk", Severity.OK)
            } else {
                CompatibilityItem(
                    "Target SDK",
                    "API $targetSdk is old; Android 14 may restrict installation",
                    Severity.WARN,
                )
            }
        )
        if (archiveAbis.isEmpty()) {
            add(CompatibilityItem("Native ABI", "No native libraries shipped", Severity.OK))
        } else if (archiveAbis.any { it in deviceAbis }) {
            add(
                CompatibilityItem(
                    "Native ABI",
                    archiveAbis.joinToString(", ") + " includes " +
                        archiveAbis.first { it in deviceAbis },
                    Severity.OK,
                )
            )
        } else {
            add(
                CompatibilityItem(
                    "Native ABI",
                    "None of ${archiveAbis.joinToString(", ")} matches " +
                        deviceAbis.joinToString(", "),
                    Severity.BLOCKER,
                )
            )
        }
        if (installedSigner != null && installedSigner != archiveSigner) {
            add(
                CompatibilityItem(
                    "Signing identity",
                    "Differs from the installed copy; Android will reject the update",
                    Severity.BLOCKER,
                )
            )
        }
        add(
            CompatibilityItem(
                "Dependencies (not verifiable)",
                "ROOTBEER cannot read another app's runtime dependencies without executing " +
                    "it. Shared libraries and services are checked by Android at install time.",
                Severity.WARN,
            )
        )
    }
}

class ModManager(
    private val context: Context,
    private val log: ActivityLog,
) {

    private val pm: PackageManager get() = context.packageManager
    private val backupRoot: File get() = File(context.filesDir, "backups")

    suspend fun installed(includeSystem: Boolean): List<PackageEntry> = withContext(Dispatchers.IO) {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        runCatching {
            pm.getInstalledPackages(flags)
                .asSequence()
                .filter { info -> includeSystem || info.applicationInfo?.let {
                    (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0
                } == true }
                .mapNotNull { it.toEntry() }
                .sortedBy { it.label.lowercase() }
                .toList()
        }.getOrElse { emptyList() }
    }

    suspend fun inspect(file: File): ArchiveInfo = withContext(Dispatchers.IO) {
        val bytes = file.length()
        val archive = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(
                file.absolutePath,
                PackageManager.GET_SIGNING_CERTIFICATES,
            )
        }.getOrNull()
        if (archive == null || archive.packageName == null) {
            return@withContext ArchiveInfo(
                path = file.absolutePath,
                packageName = "",
                label = file.name,
                versionName = "",
                versionCode = 0,
                minSdk = 0,
                targetSdk = 0,
                signer = "",
                abis = emptyList(),
                bytes = bytes,
                category = AppCategory.OTHER,
                installedVersionCode = null,
                installedSigner = null,
                classification = TrustClass.EXPERIMENTAL,
                classificationReason = "",
                compatibility = emptyList(),
                parseError = "Android could not read this file as an APK. It may be split, " +
                    "corrupted, or not a package at all.",
            )
        }
        val installed = runCatching {
            pm.getPackageInfo(archive.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }.getOrNull()

        val archiveSigner = signerOf(archive).ifBlank { "unknown" }
        val installedSigner = installed?.let { signerOf(it) }?.takeIf { it.isNotBlank() }
        val minSdk = archive.applicationInfo?.minSdkVersion ?: 0
        val abis = abisFromApk(file)
        val (classification, reason) = ModRules.classify(
            installedSigner = installedSigner,
            archiveSigner = archiveSigner,
            deviceSdk = android.os.Build.VERSION.SDK_INT,
            minSdk = minSdk,
            archiveAbis = abis,
            deviceAbis = android.os.Build.SUPPORTED_ABIS.toList(),
        )
        ArchiveInfo(
            path = file.absolutePath,
            packageName = archive.packageName,
            label = runCatching {
                val appInfo = archive.applicationInfo!!
                appInfo.sourceDir = file.absolutePath
                appInfo.publicSourceDir = file.absolutePath
                pm.getApplicationLabel(appInfo).toString()
            }.getOrDefault(archive.packageName),
            versionName = archive.versionName.orEmpty(),
            versionCode = archive.longVersionCode,
            minSdk = minSdk,
            targetSdk = archive.applicationInfo?.targetSdkVersion ?: 0,
            signer = archiveSigner,
            abis = abis,
            bytes = bytes,
            category = categoryOf(archive.applicationInfo),
            installedVersionCode = installed?.longVersionCode,
                            installedSigner = installedSigner,
                developer = developerFromApk(file),
                classification = classification,
            classificationReason = reason,
            compatibility = ModRules.compatibility(
                deviceSdk = android.os.Build.VERSION.SDK_INT,
                deviceAbis = android.os.Build.SUPPORTED_ABIS.toList(),
                minSdk = minSdk,
                targetSdk = archive.applicationInfo?.targetSdkVersion ?: 0,
                archiveAbis = abis,
                installedSigner = installedSigner,
                archiveSigner = archiveSigner,
            ),
        )
    }

    suspend fun backup(entry: PackageEntry): ModBackup? = withContext(Dispatchers.IO) {
        val target = File(backupRoot, "${entry.packageName}/${entry.versionCode}")
        if (!target.isDirectory && !target.mkdirs()) return@withContext null
        val sources = (listOf(entry.apkPath) + entry.splitApks).distinct()
        val copied = mutableListOf<File>()
        for (path in sources) {
            val source = File(path)
            if (!source.isFile) {
                target.deleteRecursively()
                return@withContext null
            }
            val dest = File(target, source.name)
            val ok = runCatching { source.copyTo(dest, overwrite = true) }.isSuccess
            if (!ok) {
                target.deleteRecursively()
                return@withContext null
            }
            copied.add(dest)
        }
        if (copied.isEmpty()) return@withContext null

        val meta = JSONObject()
            .put("packageName", entry.packageName)
            .put("label", entry.label)
            .put("versionName", entry.versionName)
            .put("versionCode", entry.versionCode)
            .put("createdAt", System.currentTimeMillis())
            .put(
                "apks",
                JSONArray().apply { copied.forEach { put(it.name) } },
            )
        File(target, "meta.json").writeText(meta.toString())

        val backup = ModBackup(
            packageName = entry.packageName,
            label = entry.label,
            versionName = entry.versionName,
            versionCode = entry.versionCode,
            dir = target,
            bytes = copied.sumOf { it.length() },
            createdAt = System.currentTimeMillis(),
            apks = copied,
        )
        log.record(
            "MODS",
            "Backed up ${entry.label}",
            "${entry.packageName} ${entry.versionLabel} · ${copied.size} APK(s)",
        )
        backup
    }

    fun backups(): List<ModBackup> {
        val dirs = backupRoot.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return dirs.flatMap { packageDir ->
            packageDir.listFiles()?.filter { it.isDirectory }?.mapNotNull { versionDir ->
                val metaFile = File(versionDir, "meta.json")
                if (!metaFile.isFile) return@mapNotNull null
                val meta = runCatching { JSONObject(metaFile.readText()) }.getOrNull()
                    ?: return@mapNotNull null
                val names = meta.optJSONArray("apks") ?: JSONArray()
                val apks = (0 until names.length()).mapNotNull { index ->
                    File(versionDir, names.optString(index)).takeIf { it.isFile }
                }
                if (apks.isEmpty()) return@mapNotNull null
                ModBackup(
                    packageName = meta.optString("packageName"),
                    label = meta.optString("label", meta.optString("packageName")),
                    versionName = meta.optString("versionName"),
                    versionCode = meta.optLong("versionCode"),
                    dir = versionDir,
                    bytes = apks.sumOf { it.length() },
                    createdAt = meta.optLong("createdAt"),
                    apks = apks,
                )
            }.orEmpty()
        }.sortedByDescending { it.createdAt }
    }

    fun deleteBackup(backup: ModBackup): Boolean {
        val ok = backup.dir.deleteRecursively()
        if (ok) log.record("MODS", "Deleted backup of ${backup.label}", backup.packageName)
        return ok
    }

    suspend fun setEnabled(packageName: String, enabled: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                pm.setApplicationEnabledSetting(
                    packageName,
                    if (enabled) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                    0,
                )
                true
            }.getOrDefault(false)
        }

    private fun PackageInfo.toEntry(): PackageEntry? {
        val app = applicationInfo ?: return null
        val sourceDir = app.sourceDir ?: return null
        return PackageEntry(
            packageName = packageName,
            label = runCatching { pm.getApplicationLabel(app).toString() }
                .getOrDefault(packageName),
            versionName = versionName.orEmpty(),
            versionCode = longVersionCode,
            minSdk = app.minSdkVersion,
            targetSdk = app.targetSdkVersion,
            installTime = firstInstallTime,
            updateTime = lastUpdateTime,
            apkPath = sourceDir,
            apkBytes = runCatching { File(sourceDir).length() }.getOrDefault(0L),
            isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
            isEnabled = app.enabled,
            installer = runCatching { pm.getInstallSourceInfo(packageName).installingPackageName }
                .getOrNull(),
            signer = signerOf(this),
            // primaryCpuAbi/secondaryCpuAbi are hidden APIs. The installed
            // native library directory is the public, reliable equivalent.
            abis = buildList {
                val libDir = app.nativeLibraryDir
                if (!libDir.isNullOrBlank()) add(File(libDir).name)
            }.distinct(),
            category = categoryOf(app),
            splitApks = app.splitSourceDirs?.toList().orEmpty(),
        )
    }

    private fun signerOf(info: PackageInfo): String {
        val signing = info.signingInfo ?: return ""
        val certificate = signing.apkContentsSigners.firstOrNull() ?: return ""
        return MessageDigest.getInstance("SHA-256")
            .digest(certificate.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(32)
    }

    /**
     * Mod archives may declare their author in assets/rootbeer/mod.json. When
     * the key is absent the UI says so rather than guessing from the package
     * name or the signing certificate.
     */
    private fun developerFromApk(file: File): String = runCatching {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("assets/rootbeer/mod.json") ?: return@use ""
            val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
            JSONObject(text).optString("developer").trim()
        }
    }.getOrDefault("")

    private fun abisFromApk(file: File): List<String> = runCatching {
        ZipFile(file).use { zip ->
            zip.entries().asSequence()
                .mapNotNull { entry ->
                    val name = entry.name
                    if (!name.startsWith("lib/")) return@mapNotNull null
                    name.removePrefix("lib/").substringBefore('/').ifBlank { null }
                }
                .distinct()
                .sorted()
                .toList()
        }
    }.getOrDefault(emptyList())

    private fun categoryOf(app: ApplicationInfo?): AppCategory {
        val raw = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            app?.category ?: ApplicationInfo.CATEGORY_UNDEFINED
        } else {
            ApplicationInfo.CATEGORY_UNDEFINED
        }
        return when (raw) {
            ApplicationInfo.CATEGORY_GAME -> AppCategory.GAME
            ApplicationInfo.CATEGORY_AUDIO -> AppCategory.AUDIO
            ApplicationInfo.CATEGORY_VIDEO -> AppCategory.VIDEO
            ApplicationInfo.CATEGORY_IMAGE -> AppCategory.IMAGE
            ApplicationInfo.CATEGORY_SOCIAL -> AppCategory.SOCIAL
            ApplicationInfo.CATEGORY_NEWS -> AppCategory.NEWS
            ApplicationInfo.CATEGORY_MAPS -> AppCategory.MAPS
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> AppCategory.PRODUCTIVITY
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> AppCategory.ACCESSIBILITY
            else -> AppCategory.OTHER
        }
    }
}
