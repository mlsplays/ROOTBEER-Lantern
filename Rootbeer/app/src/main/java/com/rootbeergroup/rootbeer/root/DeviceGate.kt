package com.rootbeergroup.rootbeer.root

import android.os.Build

/**
 * The two headsets Rootbeer 1.12 supports.  The full model tag is the value of
 * `ro.product.device` (`Build.DEVICE`), not the marketing model name:
 * `eureka` is the Quest 3 and `panther` is the Quest 3S.  Each build carries
 * its own kernel image addresses, so a Quest 3S payload must never run on a
 * Quest 3 (and vice versa).
 */
enum class QuestModel(
    val label: String,
    val codename: String,
    val asset: String,
    /** Too-old threshold: an incremental equal to or below this is refused. */
    val minIncremental: Long,
    /**
     * Fully-patched threshold: an incremental equal to or above this is
     * refused.  HorizonOS `5314533.3470.520` ships the CVE-2026-98260 fix, so
     * the erasure primitive no longer plants.  `null` means no patched build
     * has been reported for the model yet.
     */
    val maxIncrementalExclusive: Long? = null,
) {
    QUEST3(
        label = "Quest 3",
        codename = "eureka",
        asset = "Lantern-3",
        minIncremental = 53_145_330_020_900_520L,
        // 5314533.03470.00520 -> 53145330347000520
        maxIncrementalExclusive = 53_145_330_347_000_520L,
    ),
    QUEST3S(
        label = "Quest 3S",
        codename = "panther",
        asset = "Lantern-3s",
        // Oldest calibrated 3S build is 4183210015200610, so the block line
        // sits one below it.  (Applying the Quest 3 floor here would refuse
        // every Quest 3S build, whose incrementals are an order smaller.)
        minIncremental = 4_183_210_015_200_609L,
        // 4183210.02250.0610 -> 4183210022500610, fully patched on 3S.
        maxIncrementalExclusive = 4_183_210_022_500_610L,
    );

    companion object {
        fun detected(): QuestModel? {
            val tag = Build.DEVICE.trim()
            return values().firstOrNull { it.codename == tag }
        }

        fun named(raw: String?): QuestModel? =
            values().firstOrNull { it.name == raw }

        fun forCodename(tag: String): QuestModel? =
            values().firstOrNull { it.codename == tag.trim() }
    }
}

/**
 * Result of the pre-flight check.  [problem] is null only when the headset is
 * a Meta Quest with a supported full model tag, the selected method matches
 * that tag, and the installed OS build sits between the model's floor (too
 * old) and ceiling (fully patched).
 *
 * [kernelVerified] is deliberately not a failure: 1.12 allows any kernel so
 * users are no longer stopped by a mismatch, but the UI must ask for an
 * explicit acknowledgement before an uncalibrated kernel is used.
 */
data class DeviceCheck(
    val selected: QuestModel,
    val detected: QuestModel?,
    val device: String,
    val manufacturer: String,
    val incremental: String,
    val incrementalValue: Long?,
    val kernel: String,
    val kernelVerified: Boolean,
    val problem: String?,
) {
    val ok: Boolean get() = problem == null

    val buildLabel: String
        get() = if (incremental.isBlank()) "unreadable" else incremental
}

object DeviceGate {
    /** 2.10 kernels whose image addresses this payload is calibrated for. */
    val VERIFIED_KERNELS = setOf(
        "5.10.252-g6deb404545b9",
        "5.10.252-g5f77d6a0d7d3",
    )

    fun currentKernel(): String =
        System.getProperty("os.version").orEmpty().trim()

    fun check(selected: QuestModel): DeviceCheck = evaluate(
        selected = selected,
        device = Build.DEVICE,
        manufacturer = Build.MANUFACTURER,
        incremental = Build.VERSION.INCREMENTAL,
        kernel = currentKernel(),
    )

    /**
     * Pure form used by the unit tests.  The manufacturer/tag check comes
     * first: a non-Quest device is reported as the same "too old" failure the
     * user sees for an outdated firmware, rather than as an unrelated error.
     */
    fun evaluate(
        selected: QuestModel,
        device: String,
        manufacturer: String,
        incremental: String,
        kernel: String,
    ): DeviceCheck {
        val tag = device.trim()
        val maker = manufacturer.trim()
        val build = incremental.trim()
        val buildValue = build.toLongOrNull()
        val detected = QuestModel.forCodename(tag)
        val isMeta = maker.equals("Oculus", ignoreCase = true) ||
            maker.equals("Meta", ignoreCase = true)
        val kernelOk = kernel.trim() in VERIFIED_KERNELS

        val problem = when {
            !isMeta || detected == null ->
                "This is not a supported Meta Quest build (device '$tag', maker '$maker'). " +
                    "Rootbeer's exploit is unsupported for too old an update."
            selected != detected ->
                "This headset reports '$tag' (${detected.label}); the " +
                    "${selected.label} method cannot run here."
            buildValue == null ->
                "Rootbeer could not read ro.build.version.incremental ('$build'). " +
                    "The exploit is unsupported for too old an update."
            buildValue <= selected.minIncremental ->
                "Rootbeer's exploit is unsupported for too old an update " +
                    "(build $build, needs newer than ${selected.minIncremental}). " +
                    "Update HorizonOS and try again."
            selected.maxIncrementalExclusive != null &&
                buildValue >= selected.maxIncrementalExclusive ->
                "Build $build is fully patched against CVE-2026-98260, so " +
                    "Rootbeer cannot root it. Downgrading is not supported."
            else -> null
        }

        return DeviceCheck(
            selected = selected,
            detected = detected,
            device = tag,
            manufacturer = maker,
            incremental = build,
            incrementalValue = buildValue,
            kernel = kernel.trim(),
            kernelVerified = kernelOk,
            problem = problem,
        )
    }
}
