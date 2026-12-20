package com.hmlai.applock

import android.app.Application

class HmlApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
    }
}
