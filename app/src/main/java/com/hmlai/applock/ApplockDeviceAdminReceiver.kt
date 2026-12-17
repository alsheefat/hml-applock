package com.hmlai.applock

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Optional Device Administrator protection so Android blocks direct uninstallation
 * while active. Deactivating requires unlocking HML Applock when Anti-Uninstall is on.
 */
class ApplockDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        return "HML Applock Anti-Uninstall is active. Unlock HML Applock to disable."
    }

    companion object {
        fun componentName(context: Context): ComponentName =
            ComponentName(context, ApplockDeviceAdminReceiver::class.java)
    }
}
