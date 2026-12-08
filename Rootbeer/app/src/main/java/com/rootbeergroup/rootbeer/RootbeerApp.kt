package com.rootbeergroup.rootbeer

import android.app.Application
import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.data.SettingsStore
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

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        adb = AdbController(this, settings)
        rootSession = RootSession(this, adb, settings)
        updater = Updater(this, adb)
    }
}
