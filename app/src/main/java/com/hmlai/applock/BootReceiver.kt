package com.hmlai.applock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (LockVault.isSetupComplete(context)) {
            AppGuardService.ensureRunning(context)
        }
    }
}
