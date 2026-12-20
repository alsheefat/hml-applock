package com.hmlai.applock

import android.content.Context
import android.os.SystemClock

/**
 * Tiny in-memory snapshot of the settings the accessibility service reads on every event.
 * Reading these straight from LockVault each time triggered SharedPreferences reads and
 * binder calls (biometric / camera checks) for every UI change on the phone, which made
 * the whole device feel slow.
 */
object GuardCache {

    class Snapshot(
        val lockedApps: Set<String>,
        val hideRecents: Boolean,
        val antiUninstall: Boolean,
        val setupComplete: Boolean,
        val takenAt: Long
    )

    private const val TTL_MS = 1500L

    @Volatile
    private var snapshot: Snapshot? = null

    /** Call after changing locked apps / shields so the guard sees it immediately. */
    fun invalidate() {
        snapshot = null
    }

    fun get(context: Context): Snapshot {
        val now = SystemClock.uptimeMillis()
        val current = snapshot
        if (current != null && now - current.takenAt < TTL_MS) return current
        val app = context.applicationContext
        val fresh = Snapshot(
            lockedApps = LockVault.getLockedApps(app),
            hideRecents = LockVault.isHideRecentsEnabled(app),
            antiUninstall = LockVault.isAntiUninstallEnabled(app),
            setupComplete = LockVault.getEnabledMethods(app).isNotEmpty(),
            takenAt = now
        )
        snapshot = fresh
        return fresh
    }
}
