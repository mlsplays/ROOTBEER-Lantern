package com.rootbeergroup.rootbeer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Debug-only entry point so the ADB + root pipeline can be exercised from a PC
 * (`adb shell am broadcast -a com.rootbeergroup.rootbeer.DEBUG_ROOT`) while the
 * headset UI is asleep. This class is compiled only into the debug APK.
 */
class DebugRootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i("RootbeerDebug", "debug root broadcast: ${intent.action}")
        val app = context.applicationContext as RootbeerApp
        app.rootSession.start()
    }
}
