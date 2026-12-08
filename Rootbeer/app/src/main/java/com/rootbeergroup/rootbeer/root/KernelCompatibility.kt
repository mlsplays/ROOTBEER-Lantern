package com.rootbeergroup.rootbeer.root

import android.os.Build
import android.system.Os

enum class CompatibilityStatus {
    SUPPORTED,
    PATCHED_BUILD,
    UNSUPPORTED_KERNEL,
    UNSUPPORTED_DEVICE,
    UNKNOWN,
}

data class CompatibilityReport(
    val status: CompatibilityStatus,
    val device: String,
    val deviceDisplay: String,
    val kernel: String,
    val osBuild: String,
    val headline: String,
    val summary: String,
    val guidance: List<String>,
) {
    val isSupported: Boolean get() = status == CompatibilityStatus.SUPPORTED

    fun copyableSummary(): String = buildString {
        appendLine("ROOTBEER Compatibility Info")
        appendLine("Device: $deviceDisplay (${device.ifBlank { "unknown" }})")
        appendLine("Kernel: ${kernel.ifBlank { "unknown" }}")
        appendLine("OS Build: ${osBuild.ifBlank { "unknown" }}")
        appendLine("Status: $headline")
        append("Supported kernels: ${RootSession.SUPPORTED_KERNELS.joinToString(", ")}")
    }
}

object KernelCompatibility {

    private val SUPPORTED_DEVICES = mapOf(
        "eureka" to "Quest 3",
        "panther" to "Quest 3S",
    )

    fun detectLocal(): CompatibilityReport {
        val device = runCatching { Build.DEVICE.orEmpty().trim() }.getOrDefault("")
        val kernel = runCatching { Os.uname().release.orEmpty().trim() }
            .getOrElse { System.getProperty("os.version").orEmpty().trim() }
        val osBuild = runCatching { Build.VERSION.INCREMENTAL.orEmpty().trim() }.getOrDefault("")
        return evaluate(device = device, kernel = kernel, osBuild = osBuild)
    }

    fun evaluate(
        device: String,
        kernel: String,
        osBuild: String,
    ): CompatibilityReport {
        val cleanDevice = device.trim()
        val cleanKernel = kernel.trim()
        val cleanBuild = osBuild.trim()
        val display = SUPPORTED_DEVICES[cleanDevice] ?: cleanDevice.ifBlank { "Unknown device" }
        val supportedList = RootSession.SUPPORTED_KERNELS.joinToString(" or ")

        if (cleanDevice.isNotBlank() && cleanDevice !in SUPPORTED_DEVICES) {
            return CompatibilityReport(
                status = CompatibilityStatus.UNSUPPORTED_DEVICE,
                device = cleanDevice,
                deviceDisplay = display,
                kernel = cleanKernel,
                osBuild = cleanBuild,
                headline = "Unsupported headset",
                summary = "Lantern only supports Meta Quest 3 (eureka) and Meta Quest 3S (panther). " +
                    "This device reports '$cleanDevice', so rooting is unavailable here.",
                guidance = listOf(
                    "Use ROOTBEER Lantern on a Meta Quest 3 or Quest 3S running HorizonOS 2.10.",
                    "Other app tools (Device Info, Log Viewer, Package Inspector, and Live System Monitor) still work normally.",
                ),
            )
        }

        if (cleanBuild.isNotBlank() && cleanBuild in RootSession.PATCHED_OS_BUILDS) {
            return CompatibilityReport(
                status = CompatibilityStatus.PATCHED_BUILD,
                device = cleanDevice,
                deviceDisplay = display,
                kernel = cleanKernel,
                osBuild = cleanBuild,
                headline = "Patched firmware detected",
                summary = "This $display is running OS build $cleanBuild, which includes Meta's security fix. " +
                    "Lantern refuses to run on patched builds so your headset stays safe.",
                guidance = listOf(
                    "Factory resetting will not downgrade HorizonOS firmware once updated.",
                    "Tap 'Check app updates' below to stay on the latest ROOTBEER release if new support is added later.",
                    "Tap 'Copy device info' if you want to share your build details when asking for help.",
                ),
            )
        }

        if (cleanKernel.isBlank()) {
            return CompatibilityReport(
                status = CompatibilityStatus.UNKNOWN,
                device = cleanDevice,
                deviceDisplay = display,
                kernel = cleanKernel,
                osBuild = cleanBuild,
                headline = "Kernel version unreadable",
                summary = "Could not read this headset's kernel release locally. Connect Wireless ADB " +
                    "so ROOTBEER can verify your kernel before running.",
                guidance = listOf(
                    "Pair and connect Wireless ADB below, then try checking status again.",
                    "Supported kernels: $supportedList.",
                ),
            )
        }

        if (cleanKernel !in RootSession.SUPPORTED_KERNELS) {
            return CompatibilityReport(
                status = CompatibilityStatus.UNSUPPORTED_KERNEL,
                device = cleanDevice,
                deviceDisplay = display,
                kernel = cleanKernel,
                osBuild = cleanBuild,
                headline = "Kernel not supported yet",
                summary = "Your $display is running kernel '$cleanKernel', while Lantern is verified only for " +
                    "$supportedList. ROOTBEER blocks unverified kernels to prevent crashes or reboots.",
                guidance = listOf(
                    "Your headset likely received a newer or different HorizonOS update than HorizonOS 2.10.",
                    "Do not factory-reset trying to downgrade — Meta Quest firmware cannot be rolled back.",
                    "Tap 'Check app updates' to make sure you have the newest ROOTBEER release.",
                    "Tap 'Copy device info' to share your exact kernel & OS build with the Rootbeer community.",
                ),
            )
        }

        return CompatibilityReport(
            status = CompatibilityStatus.SUPPORTED,
            device = cleanDevice,
            deviceDisplay = display,
            kernel = cleanKernel,
            osBuild = cleanBuild,
            headline = "Compatible kernel detected",
            summary = "$display ($cleanKernel) matches a verified Lantern profile.",
            guidance = listOf(
                "Pair and connect Wireless ADB below, then tap Root to start.",
                "Tip: Avoid installing new HorizonOS system updates if you want to keep Lantern compatibility.",
            ),
        )
    }
}
