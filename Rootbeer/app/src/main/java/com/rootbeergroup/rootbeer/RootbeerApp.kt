package com.rootbeergroup.rootbeer

import android.app.Application
import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.ai.AiConversationStore
import com.rootbeergroup.rootbeer.ai.AiKeyStore
import com.rootbeergroup.rootbeer.core.ActivityLog
import com.rootbeergroup.rootbeer.core.RootOps
import com.rootbeergroup.rootbeer.core.RootStatus
import com.rootbeergroup.rootbeer.cpu.CpuManager
import com.rootbeergroup.rootbeer.data.SettingsStore
import com.rootbeergroup.rootbeer.frida.FridaDoctor
import com.rootbeergroup.rootbeer.frida.FridaManager
import com.rootbeergroup.rootbeer.mods.ModManager
import com.rootbeergroup.rootbeer.root.MagiskDoctor
import com.rootbeergroup.rootbeer.root.RootSession
import com.rootbeergroup.rootbeer.update.Updater
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class RootbeerApp : Application() {
    lateinit var settings: SettingsStore
        private set

    lateinit var adb: AdbController
        private set

    lateinit var rootSession: RootSession
        private set

    lateinit var updater: Updater
        private set

    lateinit var activity: ActivityLog
        private set

    lateinit var cpu: CpuManager
        private set

    lateinit var mods: ModManager
        private set

    lateinit var aiKeys: AiKeyStore
        private set

    lateinit var conversations: AiConversationStore
        private set

    lateinit var frida: FridaManager
        private set

    lateinit var fridaDoctor: FridaDoctor
        private set

    lateinit var doctor: MagiskDoctor
        private set

    // One cached root probe for every screen that needs a capability answer.
    // Screens that show diagnostics still re-probe through DeviceInfo/RootOps.
    private val _rootStatus = MutableStateFlow<RootStatus?>(null)
    val rootStatus: StateFlow<RootStatus?> = _rootStatus.asStateFlow()

    suspend fun probeRoot(): RootStatus {
        val status = RootOps.detect(adb)
        _rootStatus.value = status
        return status
    }

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        adb = AdbController(this, settings)
        activity = ActivityLog(this)
        rootSession = RootSession(this, adb, settings, activity)
        updater = Updater(this, adb, activity)
        cpu = CpuManager(this, activity, adb)
        mods = ModManager(this, activity)
        aiKeys = AiKeyStore(this)
        conversations = AiConversationStore(this)
        frida = FridaManager(this, adb, activity)
        fridaDoctor = FridaDoctor(adb, frida, activity)
        doctor = MagiskDoctor(this, adb, activity)
    }
}
