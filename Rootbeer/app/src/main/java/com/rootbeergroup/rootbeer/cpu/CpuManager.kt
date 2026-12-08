package com.rootbeergroup.rootbeer.cpu

import android.content.Context
import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.core.ActivityLog
import com.rootbeergroup.rootbeer.core.RootOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class CpuPolicy(
    val id: String,
    val path: String,
    val cpus: List<Int>,
    val governor: String,
    val governors: List<String>,
    val hardwareMinKhz: Long,
    val hardwareMaxKhz: Long,
    val minKhz: Long,
    val maxKhz: Long,
    val currentKhz: Long,
    val availableKhz: List<Long>,
) {
    val label: String
        get() = if (cpus.isEmpty()) "Policy ${id}" else "CPUs ${cpus.joinToString(", ")}"

    val rangeLabel: String
        get() = "${CpuRules.mhz(hardwareMinKhz)} – ${CpuRules.mhz(hardwareMaxKhz)}"
}

data class CpuSnapshot(
    val policies: List<CpuPolicy> = emptyList(),
    val scannedAt: Long = 0L,
    val note: String = "",
) {
    val supported: Boolean get() = policies.isNotEmpty()
}

data class CpuApplyResult(
    val ok: Boolean,
    val message: String,
    val governor: String = "",
    val minKhz: Long = 0,
    val maxKhz: Long = 0,
)

/** Pure rules, kept free of Android types so they can be unit-tested. */
object CpuRules {

    private val SAFE_PATH = Regex("""^/sys/devices/system/cpu/cpufreq/policy(\d+)$""")

    fun isSafePolicyPath(path: String): Boolean = SAFE_PATH.matches(path)

    fun mhz(khz: Long): String = if (khz <= 0) "—" else "${khz / 1000} MHz"

    /**
     * Returns null when the request is safe, or the reason it must be refused.
     * Every branch is a real constraint of the kernel interface, not a guess.
     */
    fun validate(
        policy: CpuPolicy,
        governor: String,
        minKhz: Long,
        maxKhz: Long,
    ): String? {
        if (!isSafePolicyPath(policy.path)) {
            return "Refusing to write outside a cpufreq policy directory: ${policy.path}"
        }
        if (policy.governors.isEmpty()) {
            return "The kernel does not list any governors for this policy."
        }
        if (governor !in policy.governors) {
            return "$governor is not an available governor on this policy " +
                "(${policy.governors.joinToString(", ")})."
        }
        if (minKhz <= 0 || maxKhz <= 0) {
            return "Frequency limits must be positive."
        }
        if (minKhz > maxKhz) {
            return "The minimum cannot be higher than the maximum."
        }
        if (minKhz < policy.hardwareMinKhz || maxKhz > policy.hardwareMaxKhz) {
            return "The request is outside the hardware range " +
                "${mhz(policy.hardwareMinKhz)} – ${mhz(policy.hardwareMaxKhz)}."
        }
        val known = policy.availableKhz.toSet()
        if (known.isNotEmpty()) {
            if (minKhz !in known) return "${mhz(minKhz)} is not a frequency this policy advertises."
            if (maxKhz !in known) return "${mhz(maxKhz)} is not a frequency this policy advertises."
        }
        return null
    }

    /** True when the policy already has exactly this configuration. */
    fun isUnchanged(policy: CpuPolicy, governor: String, minKhz: Long, maxKhz: Long): Boolean =
        policy.governor == governor && policy.minKhz == minKhz && policy.maxKhz == maxKhz

    fun parseCpuList(raw: String): List<Int> = raw
        .split(Regex("""[\s,]+"""))
        .mapNotNull { it.trim().toIntOrNull() }
        .distinct()
        .sorted()

    fun parseFreqList(raw: String): List<Long> = raw
        .split(Regex("""\s+"""))
        .mapNotNull { it.trim().toLongOrNull() }
        .filter { it > 0 }
        .distinct()
        .sorted()
}

/**
 * Reads and writes the kernel's cpufreq interface.
 *
 * Reads are plain file reads of world-readable sysfs attributes.  Writes require
 * root and are always verified by reading the attribute back; a write that the
 * kernel ignored is reported as a failure, never as success.  Nothing here
 * touches thermal, cooling devices, regulators or any path outside
 * `/sys/devices/system/cpu/cpufreq/policy<N>`.
 */
class CpuManager(
    context: Context,
    private val log: ActivityLog,
    private val adb: AdbController,
) {

    private val prefs = context.getSharedPreferences("rootbeer_cpu", Context.MODE_PRIVATE)

    suspend fun snapshot(): CpuSnapshot = withContext(Dispatchers.IO) {
        val policies = readPolicies()
        CpuSnapshot(
            policies = policies,
            scannedAt = System.currentTimeMillis(),
            note = when {
                policies.isEmpty() ->
                    "This kernel does not expose /sys/devices/system/cpu/cpufreq/policy*. " +
                        "CPU control is unsupported on this device."
                else -> ""
            },
        )
    }

    suspend fun apply(
        policy: CpuPolicy,
        governor: String,
        minKhz: Long,
        maxKhz: Long,
    ): CpuApplyResult = withContext(Dispatchers.IO) {
        val problem = CpuRules.validate(policy, governor, minKhz, maxKhz)
        if (problem != null) return@withContext CpuApplyResult(false, problem)

        saveOriginalsIfNeeded()
        val command = buildString {
            append("G=").append(shellQuote(governor)).append("; ")
            append("M=").append(minKhz).append("; ")
            append("X=").append(maxKhz).append("; ")
            append("D=").append(shellQuote(policy.path)).append("; ")
            // scaling_min_freq rejects a value above the current maximum, so raise
            // the maximum first when M > curMax, and lower the minimum first otherwise.
            append("if [ \"\$M\" -gt \"\$(cat \$D/scaling_max_freq)\" ]; then ")
            append("echo \$X > \$D/scaling_max_freq && echo \$M > \$D/scaling_min_freq; ")
            append("else echo \$M > \$D/scaling_min_freq && echo \$X > \$D/scaling_max_freq; fi; ")
            append("echo \$G > \$D/scaling_governor; ")
            append("cat \$D/scaling_governor; cat \$D/scaling_min_freq; ")
            append("cat \$D/scaling_max_freq; cat \$D/scaling_cur_freq")
        }
        val result = RootOps.runAsRoot(command, timeoutMs = 12_000, adb = adb)
            ?: return@withContext CpuApplyResult(
                false,
                "Root is not available, so this policy cannot be changed. Reads still work.",
            )

        val lines = result.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (result.exitCode != 0 || lines.size < 4) {
            return@withContext CpuApplyResult(
                false,
                "The kernel rejected the change: ${result.output.ifBlank { "exit ${result.exitCode}" }}",
            )
        }
        val appliedGovernor = lines[0]
        val appliedMin = lines[1].toLongOrNull() ?: 0
        val appliedMax = lines[2].toLongOrNull() ?: 0

        // Read-back is the only proof the kernel accepted anything.
        val mismatch = when {
            appliedGovernor != governor -> "governor is still $appliedGovernor"
            appliedMin != minKhz -> "minimum is ${CpuRules.mhz(appliedMin)}"
            appliedMax != maxKhz -> "maximum is ${CpuRules.mhz(appliedMax)}"
            else -> null
        }
        if (mismatch != null) {
            log.record("CPU", "Change not applied on ${policy.label}", mismatch, ok = false)
            return@withContext CpuApplyResult(
                false,
                "The write did not take effect: $mismatch. The kernel may clamp this " +
                    "policy, or another service changed it back.",
                appliedGovernor,
                appliedMin,
                appliedMax,
            )
        }
        log.record(
            "CPU",
            "Applied $governor on ${policy.label}",
            "${CpuRules.mhz(minKhz)} – ${CpuRules.mhz(maxKhz)}",
        )
        CpuApplyResult(
            true,
            "Applied and verified on ${policy.label}.",
            appliedGovernor,
            appliedMin,
            appliedMax,
        )
    }

    /** True when this boot has a saved pre-change snapshot that can be restored. */
    fun hasOriginals(): Boolean {
        val saved = prefs.getString(KEY_ORIGINALS, null) ?: return false
        val savedUptime = prefs.getLong(KEY_UPTIME, 0L)
        val now = android.os.SystemClock.elapsedRealtime()
        // Sysfs is reset by a reboot, so a snapshot from an earlier boot no longer
        // describes this device; do not offer a restore that would write guesses.
        if (now < savedUptime) return false
        return runCatching { JSONObject(saved).length() > 0 }.getOrDefault(false)
    }

    suspend fun restoreOriginals(): CpuApplyResult = withContext(Dispatchers.IO) {
        if (!hasOriginals()) {
            return@withContext CpuApplyResult(
                false,
                "No pre-change snapshot from this boot. Nothing to restore.",
            )
        }
        val json = runCatching {
            JSONObject(prefs.getString(KEY_ORIGINALS, "{}") ?: "{}")
        }.getOrNull() ?: return@withContext CpuApplyResult(false, "The snapshot is unreadable.")

        val current = readPolicies().associateBy { it.path }
        var restored = 0
        val failures = mutableListOf<String>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val path = keys.next()
            val entry = json.optJSONObject(path) ?: continue
            val policy = current[path] ?: continue
            if (!CpuRules.isSafePolicyPath(path)) continue
            val governor = entry.optString("governor")
            val min = entry.optLong("min")
            val max = entry.optLong("max")
            if (CpuRules.validate(policy, governor, min, max) != null) {
                failures.add("${policy.label}: the saved values are no longer valid")
                continue
            }
            val result = apply(policy, governor, min, max)
            if (result.ok) restored++ else failures.add("${policy.label}: ${result.message}")
        }
        if (failures.isEmpty()) {
            prefs.edit().remove(KEY_ORIGINALS).remove(KEY_UPTIME).apply()
            log.record("CPU", "Restored original CPU settings", "$restored policies")
            CpuApplyResult(true, "Restored $restored policies to their original settings.")
        } else {
            log.record("CPU", "CPU restore incomplete", failures.joinToString("; "), ok = false)
            CpuApplyResult(
                false,
                "Restored $restored policies. ${failures.joinToString("; ")}",
            )
        }
    }

    private fun saveOriginalsIfNeeded() {
        if (hasOriginals()) return
        val policies = readPoliciesBlocking()
        if (policies.isEmpty()) return
        val json = JSONObject()
        policies.forEach { policy ->
            json.put(
                policy.path,
                JSONObject()
                    .put("governor", policy.governor)
                    .put("min", policy.minKhz)
                    .put("max", policy.maxKhz),
            )
        }
        prefs.edit()
            .putString(KEY_ORIGINALS, json.toString())
            .putLong(KEY_UPTIME, android.os.SystemClock.elapsedRealtime())
            .apply()
    }

    private fun readPolicies(): List<CpuPolicy> = readPoliciesBlocking()

    private fun readPoliciesBlocking(): List<CpuPolicy> {
        val root = File("/sys/devices/system/cpu/cpufreq")
        val dirs = root.listFiles { file -> file.isDirectory && file.name.startsWith("policy") }
            ?.sortedBy { it.name.removePrefix("policy").toIntOrNull() ?: Int.MAX_VALUE }
            ?: emptyList()
        return dirs.mapNotNull { dir -> readPolicy(dir) }
    }

    private fun readPolicy(dir: File): CpuPolicy? {
        val path = dir.absolutePath
        if (!CpuRules.isSafePolicyPath(path)) return null
        val governor = read(dir, "scaling_governor") ?: return null
        val hwMin = read(dir, "cpuinfo_min_freq")?.toLongOrNull() ?: 0L
        val hwMax = read(dir, "cpuinfo_max_freq")?.toLongOrNull() ?: 0L
        if (hwMin <= 0 || hwMax <= 0) return null

        val governors = read(dir, "scaling_available_governors")
            ?.split(Regex("""\s+"""))
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            .orEmpty()
        val min = read(dir, "scaling_min_freq")?.toLongOrNull() ?: hwMin
        val max = read(dir, "scaling_max_freq")?.toLongOrNull() ?: hwMax
        val current = read(dir, "scaling_cur_freq")?.toLongOrNull()
            ?: read(dir, "cpuinfo_cur_freq")?.toLongOrNull()
            ?: 0L
        val cpus = CpuRules.parseCpuList(
            read(dir, "affected_cpus") ?: read(dir, "related_cpus").orEmpty()
        )
        val available = CpuRules.parseFreqList(
            read(dir, "scaling_available_frequencies").orEmpty()
        ).ifEmpty { listOf(hwMin, hwMax) }

        return CpuPolicy(
            id = path.substringAfterLast("policy"),
            path = path,
            cpus = cpus,
            governor = governor.trim(),
            governors = governors,
            hardwareMinKhz = hwMin,
            hardwareMaxKhz = hwMax,
            minKhz = min,
            maxKhz = max,
            currentKhz = current,
            availableKhz = available.filter { it in hwMin..hwMax }.ifEmpty { listOf(hwMin, hwMax) },
        )
    }

    private fun read(dir: File, name: String): String? =
        runCatching { File(dir, name).readText().trim() }.getOrNull()?.ifBlank { null }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    companion object {
        private const val KEY_ORIGINALS = "originals"
        private const val KEY_UPTIME = "originals_uptime"
    }
}
