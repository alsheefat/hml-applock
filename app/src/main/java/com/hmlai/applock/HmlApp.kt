package com.hmlai.applock

import android.app.Application

class HmlApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        try {
            val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            Fx.lite = am.isLowRamDevice
        } catch (_: Exception) {
        }
    }
}
