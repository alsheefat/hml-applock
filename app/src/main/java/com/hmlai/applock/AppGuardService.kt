package com.hmlai.applock

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat

/**
 * Lightweight background watchdog for Nokia 3.4 & stock Android devices.
 * - Immediately re-locks all unlocked sessions when the screen turns off.
 * - Acts as a UsageStatsManager fallback if Accessibility is temporarily paused.
 */
class AppGuardService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastCheckedPkg = ""

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                LockVault.clearAllUnlocks()
                lastCheckedPkg = ""
            }
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            val accessibilityUp = ApplockAccessibilityService.isRunning()
            if (!accessibilityUp) {
                val snap = GuardCache.get(this@AppGuardService)
                if (snap.setupComplete) {
                    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                    if (pm.isInteractive) {
                        val top = currentTopPackageUsageStats()
                        if (top != null && top != packageName && top != lastCheckedPkg) {
                            lastCheckedPkg = top
                            if (top in snap.lockedApps && !LockVault.isTemporarilyUnlocked(top)) {
                                val lockIntent = Intent(this@AppGuardService, LockScreenActivity::class.java).apply {
                                    addFlags(
                                        Intent.FLAG_ACTIVITY_NEW_TASK or
                                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                                    )
                                    putExtra(LockScreenActivity.EXTRA_TARGET_PACKAGE, top)
                                    putExtra(LockScreenActivity.EXTRA_MODE, LockScreenActivity.MODE_APP_LOCK)
                                }
                                try {
                                    startActivity(lockIntent)
                                } catch (_: Exception) {
                                }
                            }
                        }
                    }
                }
            }
            // When Accessibility is doing the work this loop only needs to notice it going away.
            handler.postDelayed(this, if (accessibilityUp) 3000L else 550L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        handler.postDelayed(pollRunnable, 600L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(pollRunnable)
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNotification() {
        val channelId = "hml_applock_guard"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                channelId,
                "AppLock Guard",
                NotificationManager.IMPORTANCE_MIN
            ).apply { setShowBadge(false) }
            nm.createNotificationChannel(ch)
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, channelId)
            .setContentTitle("HML Applock Active")
            .setContentText("Protecting locked apps offline")
            .setSmallIcon(R.drawable.ic_lock_shield)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        startForeground(101, notif)
    }

    private fun currentTopPackageUsageStats(): String? {
        return try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val end = System.currentTimeMillis()
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, end - 10_000L, end)
            stats?.maxByOrNull { it.lastTimeUsed }?.packageName
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        fun ensureRunning(context: Context) {
            val intent = Intent(context, AppGuardService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
            }
        }
    }
}
