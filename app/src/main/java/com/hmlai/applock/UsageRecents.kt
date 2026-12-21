package com.hmlai.applock

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.SystemClock

/**
 * Works out which apps still have a live activity, i.e. a card in Recents, without needing to
 * read the Recents screen. Uses Android's usage events (needs the Usage access permission):
 * an activity counts as alive from the moment it resumes until Android reports it destroyed
 * (which is what happens when the card is swiped away).
 */
object UsageRecents {

    // UsageEvents.Event.ACTIVITY_RESUMED (== MOVE_TO_FOREGROUND) and ACTIVITY_DESTROYED (API 29+)
    private const val EVENT_RESUMED = 1
    private const val EVENT_DESTROYED = 24
    private const val MAX_LOOKBACK_MS = 14L * 24L * 60L * 60L * 1000L

    /** Packages with at least one live activity, or null when it cannot be determined. */
    fun alivePackages(context: Context): Set<String>? {
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val end = System.currentTimeMillis()
            // Nothing survives a reboot, so only look back to boot time.
            val sinceBoot = SystemClock.elapsedRealtime()
            val begin = end - minOf(sinceBoot, MAX_LOOKBACK_MS)
            val events = usm.queryEvents(begin, end) ?: return null

            val alive = HashMap<String, HashSet<String>>()
            val event = UsageEvents.Event()
            var sawAny = false
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val pkg = event.packageName ?: continue
                val cls = event.className ?: ""
                when (event.eventType) {
                    EVENT_RESUMED -> {
                        alive.getOrPut(pkg) { HashSet() }.add(cls)
                        sawAny = true
                    }
                    EVENT_DESTROYED -> {
                        alive[pkg]?.remove(cls)
                        sawAny = true
                    }
                }
            }
            if (!sawAny) return null // no permission or no data: unknown, not "empty"
            alive.filter { it.value.isNotEmpty() }.keys.toSet()
        } catch (_: Throwable) {
            null
        }
    }
}
