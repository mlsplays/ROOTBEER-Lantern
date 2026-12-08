package com.rootbeergroup.rootbeer

import android.app.Application
import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.core.ActivityLog
import com.rootbeergroup.rootbeer.data.SettingsStore
import com.rootbeergroup.rootbeer.frida.FridaManager
import com.rootbeergroup.rootbeer.mods.ModManager
import com.rootbeergroup.rootbeer.root.RootSession
import com.rootbeergroup.rootbeer.update.Updater

class RootbeerApp : Application() {
    lateinit var settings: SettingsStore
        private set

    lateinit var adb: AdbController
        private set

    lateinit var rootSession: RootSession
        private set

    lateinit var updater: Updater
        private set

    /** Durable record of operations the app actually ran. */
    lateinit var activity: ActivityLog
        private set

    /** Package listing, backup and restore. */
    lateinit var mods: ModManager
        private set

    /** frida-server download, install and process control. */
    lateinit var frida: FridaManager
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        adb = AdbController(this, settings)
        rootSession = RootSession(this, adb, settings)
        updater = Updater(this, adb)
        activity = ActivityLog(this)
        mods = ModManager(this, activity)
        frida = FridaManager(this, adb, activity)
    }
}
