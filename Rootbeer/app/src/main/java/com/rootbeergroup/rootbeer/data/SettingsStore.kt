package com.rootbeergroup.rootbeer.data

import android.content.Context
import com.rootbeergroup.rootbeer.root.QuestModel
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
    DYNAMIC("Material You"),
    MAGENTA("Magenta"),
    BLUE("Blue"),
    GREEN("Green"),
    ORANGE("Orange"),
}

/** Root engines shown in the Root tab. Lantern is the shipping one. */
enum class RootMethod(val label: String, val detail: String) {
    LANTERN("Lantern", "CVE-2026-98260 · runtime uid 0"),
}

data class AppSettings(
    // Fresh installs start light with the blue accent.  Existing installs keep
    // whatever theme/accent they already saved.
    val themeMode: ThemeMode = ThemeMode.LIGHT,
    val accent: Accent = Accent.BLUE,
    val rootMethod: RootMethod = RootMethod.LANTERN,
    /**
     * One clear status on the Root tab, with the technical log folded away
     * behind "Details". Off restores the full terminal.
     */
    val simpleMode: Boolean = true,
    val adbHost: String = "127.0.0.1",
    val adbPort: Int = 5555,
    val useMdns: Boolean = true,
    val autoConnect: Boolean = true,
    val softReboot: Boolean = true,
    val openMagisk: Boolean = true,
    val keepScreenOn: Boolean = true,
    /**
     * Quest 3 / Quest 3S method switch. Defaults to the tag this app is
     * running on; the pre-flight gate still refuses a selection that does not
     * match `ro.product.device`.
     */
    val questModel: QuestModel = QuestModel.detected() ?: QuestModel.QUEST3,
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
        fun <T : Enum<T>> enum(key: String, default: T): T {
            val raw = prefs.getString(key, null) ?: return default
            return runCatching { java.lang.Enum.valueOf(default.declaringJavaClass, raw) }
                .getOrDefault(default)
        }
        return AppSettings(
            themeMode = enum("theme_mode", ThemeMode.LIGHT),
            accent = enum("accent", Accent.BLUE),
            rootMethod = enum("root_method", RootMethod.LANTERN),
            simpleMode = prefs.getBoolean("simple_mode", true),
            adbHost = prefs.getString("adb_host", "127.0.0.1") ?: "127.0.0.1",
            adbPort = prefs.getInt("adb_port", 5555).coerceIn(1, 65535),
            useMdns = prefs.getBoolean("use_mdns", true),
            autoConnect = prefs.getBoolean("auto_connect", true),
            softReboot = prefs.getBoolean("soft_reboot", true),
            openMagisk = prefs.getBoolean("open_magisk", true),
            keepScreenOn = prefs.getBoolean("keep_screen_on", true),
            questModel = QuestModel.named(prefs.getString("quest_model", null))
                ?: QuestModel.detected()
                ?: QuestModel.QUEST3,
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
            .putString("root_method", s.rootMethod.name)
            .putBoolean("simple_mode", s.simpleMode)
            .putString("adb_host", s.adbHost)
            .putInt("adb_port", s.adbPort)
            .putBoolean("use_mdns", s.useMdns)
            .putBoolean("auto_connect", s.autoConnect)
            .putBoolean("soft_reboot", s.softReboot)
            .putBoolean("open_magisk", s.openMagisk)
            .putBoolean("keep_screen_on", s.keepScreenOn)
            .putString("quest_model", s.questModel.name)
            .apply()
    }
}
