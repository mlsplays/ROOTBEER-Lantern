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

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accent: Accent = Accent.GREEN,
    val adbHost: String = "127.0.0.1",
    val adbPort: Int = 5555,
    val useMdns: Boolean = true,
    val autoConnect: Boolean = true,
    val softReboot: Boolean = true,
    val openMagisk: Boolean = true,
    val keepScreenOn: Boolean = true,
    val aiBaseUrl: String = "https://api.openai.com/v1",
    val aiModel: String = "gpt-4o-mini",
    val aiSystemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val aiStream: Boolean = true,
    val aiTemperature: Float = 0.3f,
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
            aiBaseUrl = prefs.getString("ai_base_url", "https://api.openai.com/v1")
                ?: "https://api.openai.com/v1",
            aiModel = prefs.getString("ai_model", "gpt-4o-mini") ?: "gpt-4o-mini",
            aiSystemPrompt = prefs.getString("ai_system_prompt", DEFAULT_SYSTEM_PROMPT)
                ?: DEFAULT_SYSTEM_PROMPT,
            aiStream = prefs.getBoolean("ai_stream", true),
            aiTemperature = prefs.getFloat("ai_temperature", 0.3f).coerceIn(0f, 2f),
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
            .putString("ai_base_url", s.aiBaseUrl)
            .putString("ai_model", s.aiModel)
            .putString("ai_system_prompt", s.aiSystemPrompt)
            .putBoolean("ai_stream", s.aiStream)
            .putFloat("ai_temperature", s.aiTemperature)
            .apply()
    }
}
