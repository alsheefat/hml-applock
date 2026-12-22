package com.hmlai.applock

import android.content.Context
import android.os.Build
import android.provider.Settings

/** Small wrappers so the app also runs on old Android versions (5.0 and up). */
object Compat {

    /** "Display over other apps" only exists from Android 6; before that it is always allowed. */
    fun canDrawOverlays(context: Context): Boolean =
        Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context)

    /** PendingIntent immutability flag, only understood by Android 6+. */
    fun immutableFlag(): Int =
        if (Build.VERSION.SDK_INT >= 23) android.app.PendingIntent.FLAG_IMMUTABLE else 0

    /** PendingIntent mutability flag, required by Android 12+ for install-session callbacks. */
    fun mutableFlag(): Int =
        if (Build.VERSION.SDK_INT >= 31) android.app.PendingIntent.FLAG_MUTABLE else 0
}
