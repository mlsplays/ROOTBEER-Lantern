package com.rootbeergroup.rootbeer.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}

enum class Accent(val label: String) {
    GREEN("Lantern"),
    DYNAMIC("Material You"),
    MAGENTA("Magenta"),
    BLUE("Blue"),
    ORANGE("Orange"),
}

/**
 * Which Lantern binary the root flow stages. AUTO asks the connected headset
 * for ro.product.device; the two explicit choices exist so a headset whose
 * codename cannot be read can still be rooted with a payload the user picked.
 * The binary itself re-checks the device and the build and refuses a mismatch.
 */
enum class RootPayload(
    val label: String,
    val asset: String,
    val codename: String,
    val device: String,
) {
    AUTO("Auto", "", "", "Match the headset"),
    LANTERN_3("Lantern-3", "Lantern-3", "eureka", "Quest 3"),
    LANTERN_3S("Lantern-3s", "Lantern-3s", "panther", "Quest 3S");

    val summary: String
        get() = when (this) {
            AUTO -> "Auto · detect headset"
            else -> "$label · $device"
        }

    val description: String
        get() = when (this) {
            AUTO -> "Read ro.product.device and pick Lantern-3 or Lantern-3s automatically. " +
                "If the codename cannot be read, choose a payload manually."
            LANTERN_3 -> "Quest 3 (eureka). The payload refuses to run on a Quest 3S."
            LANTERN_3S -> "Quest 3S (panther). The payload refuses to run on a Quest 3."
        }
}

enum class DefaultSuPolicy(val label: String, val description: String) {
    DENY_SAFE(
        "Deny new apps (safe for VR)",
        "Seeds unlisted third-party apps as Deny so they cannot freeze Magisk on the unrenderable VR prompt.",
    ),
    LEAVE_ASK(
        "Leave Magisk default",
        "Does not pre-seed Deny rows for third-party apps; manage policies manually in Root Apps or Magisk.",
    ),
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accent: Accent = Accent.GREEN,
    val adbHost: String = "127.0.0.1",
    val adbPort: Int = 5555,
    val useMdns: Boolean = true,
    val autoConnect: Boolean = true,
    val softReboot: Boolean = false,
    val openMagisk: Boolean = true,
    val keepScreenOn: Boolean = true,
    val rootPayload: RootPayload = RootPayload.AUTO,
    val enableSupervisor: Boolean = true,
    val supervisorHours: Int = 12,
    val autoResetMagiskUi: Boolean = true,
    val publishTmpSuLink: Boolean = true,
    val relaxLedPerms: Boolean = true,
    val waitForBootSettle: Boolean = true,
    val autoRetryTracefs: Boolean = true,
    val defaultSuPolicy: DefaultSuPolicy = DefaultSuPolicy.DENY_SAFE,
    val aiModel: String = DEFAULT_FREE_MODEL,
    val aiSystemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val aiStream: Boolean = true,
    val aiTemperature: Float = 0.3f,
    val rootySpeakReplies: Boolean = true,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("rootbeer_settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state.asStateFlow()

    private fun load(): AppSettings {
        // V1.11 made auto-connect the default. Older installs persisted the
        // previous `false` default, so flip it once; a later manual opt-out is
        // still respected because this migration only runs one time.
        if (!prefs.getBoolean("auto_connect_default_on", false)) {
            prefs.edit()
                .putBoolean("auto_connect", true)
                .putBoolean("auto_connect_default_on", true)
                .apply()
        }
        // V1.20 is the green-branded release. Apply the Lantern accent once so an
        // existing 1.x install matches the new design; later choices are kept.
        if (!prefs.getBoolean("branding_v120", false)) {
            prefs.edit()
                .putString("accent", Accent.GREEN.name)
                .putBoolean("branding_v120", true)
                .apply()
        }
        // V1.22 removes every assistant provider except OpenRouter and moves the
        // default to a free model. Reset the old defaults once; a key the user
        // saves later still takes precedence over the build-time key.
        if (!prefs.getBoolean("ai_openrouter_v122", false)) {
            prefs.edit()
                .putString("ai_model", DEFAULT_FREE_MODEL)
                .putBoolean("ai_openrouter_v122", true)
                .apply()
        }
        fun <T : Enum<T>> enum(key: String, default: T): T {
            val raw = prefs.getString(key, null) ?: return default
            return runCatching { java.lang.Enum.valueOf(default.declaringJavaClass, raw) }
                .getOrDefault(default)
        }
        return AppSettings(
            themeMode = enum("theme_mode", ThemeMode.SYSTEM),
            accent = enum("accent", Accent.GREEN),
            adbHost = prefs.getString("adb_host", "127.0.0.1") ?: "127.0.0.1",
            adbPort = prefs.getInt("adb_port", 5555).coerceIn(1, 65535),
            useMdns = prefs.getBoolean("use_mdns", true),
            autoConnect = prefs.getBoolean("auto_connect", true),
            softReboot = prefs.getBoolean("soft_reboot", true),
            openMagisk = prefs.getBoolean("open_magisk", true),
            keepScreenOn = prefs.getBoolean("keep_screen_on", true),
            rootPayload = enum("root_payload", RootPayload.AUTO),
            enableSupervisor = prefs.getBoolean("enable_supervisor", true),
            supervisorHours = prefs.getInt("supervisor_hours", 12).coerceIn(1, 48),
            autoResetMagiskUi = prefs.getBoolean("auto_reset_magisk_ui", true),
            publishTmpSuLink = prefs.getBoolean("publish_tmp_su_link", true),
            relaxLedPerms = prefs.getBoolean("relax_led_perms", true),
            waitForBootSettle = prefs.getBoolean("wait_for_boot_settle", true),
            autoRetryTracefs = prefs.getBoolean("auto_retry_tracefs", true),
            defaultSuPolicy = enum("default_su_policy", DefaultSuPolicy.DENY_SAFE),
            // OpenRouter is the only backend in 1.22, so the endpoint is the
            // constant in AiDefaults and has no preference entry any more.
            aiModel = prefs.getString("ai_model", DEFAULT_FREE_MODEL) ?: DEFAULT_FREE_MODEL,
            aiSystemPrompt = prefs.getString("ai_system_prompt", DEFAULT_SYSTEM_PROMPT)
                ?: DEFAULT_SYSTEM_PROMPT,
            aiStream = prefs.getBoolean("ai_stream", true),
            aiTemperature = prefs.getFloat("ai_temperature", 0.3f).coerceIn(0f, 2f),
            rootySpeakReplies = prefs.getBoolean("rooty_speak_replies", true),
        )
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        _state.update { current ->
            transform(current).also { save(it) }
        }
    }

    private fun save(s: AppSettings) {
        prefs.edit()
            .putString("theme_mode", s.themeMode.name)
            .putString("accent", s.accent.name)
            .putString("adb_host", s.adbHost)
            .putInt("adb_port", s.adbPort)
            .putBoolean("use_mdns", s.useMdns)
            .putBoolean("auto_connect", s.autoConnect)
            .putBoolean("soft_reboot", s.softReboot)
            .putBoolean("open_magisk", s.openMagisk)
            .putBoolean("keep_screen_on", s.keepScreenOn)
            .putString("root_payload", s.rootPayload.name)
            .putBoolean("enable_supervisor", s.enableSupervisor)
            .putInt("supervisor_hours", s.supervisorHours)
            .putBoolean("auto_reset_magisk_ui", s.autoResetMagiskUi)
            .putBoolean("publish_tmp_su_link", s.publishTmpSuLink)
            .putBoolean("relax_led_perms", s.relaxLedPerms)
            .putBoolean("wait_for_boot_settle", s.waitForBootSettle)
            .putBoolean("auto_retry_tracefs", s.autoRetryTracefs)
            .putString("default_su_policy", s.defaultSuPolicy.name)
            .putString("ai_model", s.aiModel)
            .putString("ai_system_prompt", s.aiSystemPrompt)
            .putBoolean("ai_stream", s.aiStream)
            .putFloat("ai_temperature", s.aiTemperature)
            .putBoolean("rooty_speak_replies", s.rootySpeakReplies)
            .apply()
    }
}
