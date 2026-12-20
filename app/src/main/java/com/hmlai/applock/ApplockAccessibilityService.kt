package com.hmlai.applock

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Lightweight Accessibility guard for HML Applock:
 * 1. Instant lock trigger when a protected app opens.
 * 2. Anti-Uninstall guard over Settings / PackageInstaller / Device Admin screens.
 * 3. Recents / Close-Tab privacy shield that hides locked apps' previews.
 *
 * Performance notes: every event first passes through cheap package / event-type filters and
 * reads settings from [GuardCache] (never straight from SharedPreferences or binder services).
 */
class ApplockAccessibilityService : AccessibilityService() {

    companion object {
        private const val SYSTEM_UI = "com.android.systemui"
        private const val SETTINGS_PKG = "com.android.settings"

        private const val VERDICT_NO = 0
        private const val VERDICT_YES = 1
        private const val VERDICT_UNKNOWN = -1

        @Volatile
        var instance: ApplockAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null

        fun isEnabledInSettings(context: Context): Boolean {
            val expected = "${context.packageName}/${ApplockAccessibilityService::class.java.name}"
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabled)
            while (splitter.hasNext()) {
                if (splitter.next().equals(expected, ignoreCase = true)) return true
            }
            return false
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recentsShieldView: View? = null
    private var windowManager: WindowManager? = null
    private var lastTriggerAt = 0L
    private var lastPkg = ""
    private var imePackages: Set<String> = emptySet()

    // Recents state
    private var recentsActive = false
    private var recentsLastSeen = 0L
    private var recentsEnteredAt = 0L
    private var lastProbeAt = 0L
    private var lastVerdict = VERDICT_UNKNOWN
    private var lastRecentsScanAt = 0L
    private var shieldShownAt = 0L
    private var shieldShowPending = false

    // Uninstall guard state
    private var lastGuardScanAt = 0L
    private var guardRescanPending = false
    private var guardPkg = ""

    // pkg -> lowercase launcher label, used to tell whether a locked app is in Recents
    @Volatile private var labelByPkg: Map<String, String> = emptyMap()
    @Volatile private var labelsBuiltAt = 0L
    @Volatile private var labelsBuilding = false

    private val shieldShowRunnable = Runnable {
        shieldShowPending = false
        showRecentsShieldNow()
    }
    private val shieldHideRunnable = Runnable { hideShieldIfRecentsLeft() }
    private val guardRescanRunnable = Runnable {
        guardRescanPending = false
        val snap = GuardCache.get(this)
        if (snap.setupComplete && snap.antiUninstall && !LockVault.isAdminBypassActive()) {
            scanUninstallGuard(guardPkg, throttled = false)
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF) return
            recentsActive = false
            cancelPendingShield()
            mainHandler.removeCallbacks(shieldHideRunnable)
            hideRecentsShield()
        }
    }

    private val installerPackages = setOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.miui.packageinstaller",
        "com.oplus.packageinstaller"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        refreshImePackages()
        ensureLabels()
        serviceInfo?.let { info ->
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            serviceInfo = info
        }
        try {
            registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(shieldShowRunnable)
        mainHandler.removeCallbacks(shieldHideRunnable)
        mainHandler.removeCallbacks(guardRescanRunnable)
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
        removeShieldNow()
        instance = null
    }

    override fun onInterrupt() {}

    /**
     * Recents key pressed. If the app on screen is locked it WILL be in Recents, so mask it
     * right away. Otherwise wait for the real Recents window and check what it contains.
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_APP_SWITCH || event.keyCode == KeyEvent.KEYCODE_RECENT_APPS)
        ) {
            val snap = GuardCache.get(this)
            if (snap.setupComplete && snap.hideRecents && lastPkg.isNotEmpty() && lastPkg in snap.lockedApps) {
                enterRecents()
                requestShield()
            }
        }
        return false
    }

    private fun refreshImePackages() {
        imePackages = try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.enabledInputMethodList.map { it.packageName }.toSet()
        } catch (_: Exception) {
            emptySet()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        val type = event.eventType
        val isContentChange = type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        val cls = event.className?.toString().orEmpty()

        // Ignore events from our own overlay; only the lock screen should clear the shield.
        if (pkg == packageName) {
            if (cls.contains("LockScreenActivity")) {
                recentsActive = false
                cancelPendingShield()
                hideRecentsShield()
            }
            return
        }
        if (pkg in imePackages) return

        val snap = GuardCache.get(this)

        // 1) Recents / Close-Tab Shield
        if (snap.setupComplete && snap.hideRecents && snap.lockedApps.isNotEmpty() &&
            isRecentsWindow(pkg, cls, isContentChange)
        ) {
            onRecentsVisible(snap)
            return
        }

        // Notification shade, quick settings and the clipboard "copied" popup all live in
        // SystemUI. They are never an app switch, so they must not touch the shield or locks.
        if (pkg == SYSTEM_UI) return

        // Content changes are very frequent. Only the uninstall guard cares about them.
        if (isContentChange) {
            if (snap.setupComplete && snap.antiUninstall && !LockVault.isAdminBypassActive() &&
                (pkg == SETTINGS_PKG || pkg in installerPackages)
            ) {
                scanUninstallGuard(pkg, throttled = true)
            }
            return
        }

        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

        leaveRecents()
        if (!snap.setupComplete) return

        // 2) Anti-Uninstall & Anti-Tamper Guard
        if (snap.antiUninstall && !LockVault.isAdminBypassActive() &&
            (pkg == SETTINGS_PKG || pkg in installerPackages)
        ) {
            if (scanUninstallGuard(pkg, throttled = false)) return
        }

        // 3) Locked App Guard
        if (pkg in snap.lockedApps && !LockVault.isTemporarilyUnlocked(pkg)) {
            launchLockGate(pkg, LockScreenActivity.MODE_APP_LOCK)
        }
        lastPkg = pkg
    }

    // ------------------------------------------------------------------ Recents detection

    private fun isLauncherLike(pkg: String): Boolean =
        pkg.contains("launcher") || pkg == "com.miui.home" || pkg == "com.android.quickstep"

    /**
     * True only for the real Recents / Overview screen. Deliberately NOT true for SystemUI
     * windows in general (notification shade, clipboard overlay, volume panel, ...).
     */
    private fun isRecentsWindow(pkg: String, cls: String, isContentChange: Boolean): Boolean {
        val systemUi = pkg == SYSTEM_UI
        if (!systemUi && !isLauncherLike(pkg)) return false

        val c = cls.lowercase()
        if (c.contains("recents") || c.contains("overview") || c.contains("recentapps")) return true
        if (systemUi) return false

        // Launcher-hosted overview (gesture navigation): look for the "Clear all" control.
        if (isContentChange && recentsActive) return true
        val now = SystemClock.uptimeMillis()
        if (isContentChange && now - lastRecentsScanAt < 450L) return false
        lastRecentsScanAt = now
        return launcherShowsOverviewControls()
    }

    private fun launcherShowsOverviewControls(): Boolean {
        val root = rootInActiveWindow ?: return false
        val texts = try {
            collectTextSample(root, 60)
        } finally {
            root.recycle()
        }
        return texts.any { it.contains("clear all") || it.contains("close all") }
    }

    private fun enterRecents() {
        val now = SystemClock.uptimeMillis()
        recentsLastSeen = now
        if (!recentsActive) {
            recentsActive = true
            recentsEnteredAt = now
            lastVerdict = VERDICT_UNKNOWN
            lastProbeAt = 0L
            LockVault.clearAllUnlocks()
        }
        mainHandler.removeCallbacks(shieldHideRunnable)
    }

    private fun onRecentsVisible(snap: GuardCache.Snapshot) {
        enterRecents()
        val now = SystemClock.uptimeMillis()
        if (now - lastProbeAt >= 250L) {
            lastProbeAt = now
            lastVerdict = probeRecents(snap.lockedApps)
        }
        val settled = now - recentsEnteredAt > 600L
        if (lastVerdict == VERDICT_NO && settled) {
            // Recents shows app names and none of them is locked: nothing to hide.
            cancelPendingShield()
            hideRecentsShield()
        } else {
            requestShield()
        }
    }

    /**
     * Looks at the Recents cards. YES = a locked app is visible, NO = cards are readable and
     * none is locked, UNKNOWN = cannot tell (then we stay on the safe side and show the shield).
     */
    private fun probeRecents(locked: Set<String>): Int {
        val labels = labelByPkg
        if (labels.isEmpty()) {
            ensureLabels()
            return VERDICT_UNKNOWN
        }
        val root = rootInActiveWindow ?: return VERDICT_UNKNOWN
        val texts = try {
            collectTextSample(root, 90)
        } finally {
            root.recycle()
        }
        if (texts.isEmpty()) return VERDICT_UNKNOWN

        val lockedLabels = locked.mapNotNull { labels[it] }.filter { it.length >= 2 }
        if (texts.any { t -> lockedLabels.any { l -> t.contains(l) } }) return VERDICT_YES

        // Only trust "no locked app" when the cards clearly expose app names at all.
        val allLabels = labels.values.filter { it.length >= 3 }
        val cardsReadable = texts.any { t -> allLabels.any { l -> t.startsWith(l) } }
        return if (cardsReadable) VERDICT_NO else VERDICT_UNKNOWN
    }

    private fun ensureLabels() {
        val now = SystemClock.uptimeMillis()
        if (labelsBuilding || (labelsBuiltAt != 0L && now - labelsBuiltAt < 300_000L)) return
        labelsBuilding = true
        Thread {
            try {
                val pm = packageManager
                val map = HashMap<String, String>()
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                for (ri in pm.queryIntentActivities(intent, 0)) {
                    val p = ri.activityInfo?.packageName ?: continue
                    map[p] = ri.loadLabel(pm).toString().trim().lowercase()
                }
                labelByPkg = map
                labelsBuiltAt = SystemClock.uptimeMillis()
            } catch (_: Exception) {
            } finally {
                labelsBuilding = false
            }
        }.start()
    }

    private fun leaveRecents() {
        if (!recentsActive) return
        recentsActive = false
        scheduleShieldHide(900L)
    }

    // ------------------------------------------------------------------ Uninstall guard

    private fun scanUninstallGuard(pkg: String, throttled: Boolean): Boolean {
        val now = SystemClock.uptimeMillis()
        if (throttled && now - lastGuardScanAt < 350L) {
            // Re-check once after the screen settles so a late-loading page is not missed.
            if (!guardRescanPending) {
                guardRescanPending = true
                guardPkg = pkg
                mainHandler.postDelayed(guardRescanRunnable, 400L)
            }
            return false
        }
        lastGuardScanAt = now
        if (isTargetingHmlApplock()) {
            launchLockGate(pkg, LockScreenActivity.MODE_UNINSTALL_GUARD)
            return true
        }
        return false
    }

    private fun isTargetingHmlApplock(): Boolean {
        val root = rootInActiveWindow ?: return false
        val texts = try {
            collectTextSample(root, 90)
        } finally {
            root.recycle()
        }
        if (texts.isEmpty()) return false
        val joined = texts.joinToString(" ")
        val activeTitle = LockVault.getActiveLogo(this).let {
            when (it) {
                LogoPreset.DISGUISE_CALC -> "calculator"
                LogoPreset.DISGUISE_NOTES -> "quick notes"
                LogoPreset.DISGUISE_CLOCK -> "world clock"
                else -> "hml applock"
            }
        }
        val mentionsApp = joined.contains("hml applock") ||
            joined.contains(packageName) ||
            (activeTitle != "hml applock" && joined.contains(activeTitle))
        if (!mentionsApp) return false

        val dangerKeywords = listOf(
            "uninstall", "force stop", "disable", "deactivate",
            "device admin", "accessibility", "app info", "delete"
        )
        return dangerKeywords.any { joined.contains(it) }
    }

    private fun collectTextSample(root: AccessibilityNodeInfo, limit: Int): List<String> {
        val out = ArrayList<String>(limit)
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 16 || out.size >= limit) return
            val t = node.text?.toString()?.trim()?.lowercase()
            if (!t.isNullOrEmpty()) out.add(t)
            val d = node.contentDescription?.toString()?.trim()?.lowercase()
            if (!d.isNullOrEmpty()) out.add(d)
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child, depth + 1)
                child.recycle()
            }
        }
        walk(root, 0)
        return out
    }

    // ------------------------------------------------------------------ Lock gate

    private fun launchLockGate(targetPackage: String, mode: String) {
        val now = SystemClock.uptimeMillis()
        if (LockVault.lockScreenVisible && now - lastTriggerAt < 900L) return
        lastTriggerAt = now

        val intent = Intent(this, LockScreenActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
            putExtra(LockScreenActivity.EXTRA_TARGET_PACKAGE, targetPackage)
            putExtra(LockScreenActivity.EXTRA_MODE, mode)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ Shield

    private fun requestShield() {
        if (recentsShieldView == null && !shieldShowPending) {
            shieldShowPending = true
            mainHandler.removeCallbacks(shieldShowRunnable)
            mainHandler.postDelayed(shieldShowRunnable, 100L)
        }
    }

    private fun cancelPendingShield() {
        mainHandler.removeCallbacks(shieldShowRunnable)
        shieldShowPending = false
    }

    private fun scheduleShieldHide(delayMs: Long) {
        mainHandler.removeCallbacks(shieldHideRunnable)
        mainHandler.postDelayed(shieldHideRunnable, delayMs)
    }

    private fun hideShieldIfRecentsLeft() {
        val now = SystemClock.uptimeMillis()
        if (recentsActive || now - recentsLastSeen < 900L) {
            scheduleShieldHide(900L)
            return
        }
        if (shieldShownAt > 0L && now - shieldShownAt < 1200L) {
            scheduleShieldHide(1200L - (now - shieldShownAt))
            return
        }
        cancelPendingShield()
        hideRecentsShield()
        shieldShownAt = 0L
    }

    private fun showRecentsShieldNow() {
        shieldShowPending = false
        if (recentsShieldView != null) return
        val wm = windowManager ?: return
        val density = resources.displayMetrics.density

        val badge = TextView(this).apply {
            text = "HML APPLOCK PRIVACY SHIELD"
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_lock_shield, 0, 0, 0)
            compoundDrawablePadding = (6 * density).toInt()
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            letterSpacing = 0.08f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val title = TextView(this).apply {
            text = "Locked App Views Hidden"
            setTextColor(Color.WHITE)
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, (10 * density).toInt(), 0, (6 * density).toInt())
        }
        val sub = TextView(this).apply {
            text = "Close-tab previews and thumbnails are masked."
            setTextColor(Color.parseColor("#B8C4D6"))
            textSize = 13f
            gravity = Gravity.CENTER
        }
        val homeBtn = TextView(this).apply {
            text = "Go to Home"
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding((22 * density).toInt(), (11 * density).toInt(), (22 * density).toInt(), (11 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#248CFF"))
                cornerRadius = 999f
            }
            setOnClickListener {
                recentsActive = false
                shieldShownAt = 0L
                hideRecentsShield()
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val pad = (26 * density).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB0B101B"))
                cornerRadius = 26f * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#6673BDFF"))
            }
            addView(badge)
            addView(title)
            addView(sub)
            addView(homeBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (18 * density).toInt() })
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#E805070B"))
            val pad = (24 * density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )

        try {
            root.alpha = 0f
            wm.addView(root, params)
            recentsShieldView = root
            shieldShownAt = SystemClock.uptimeMillis()
            root.animate().alpha(1f).setDuration(120L).start()
        } catch (_: Exception) {
            recentsShieldView = null
        }
    }

    /** Fades the shield out, then removes it. Removal never depends on the animation finishing. */
    private fun hideRecentsShield() {
        mainHandler.post {
            val view = recentsShieldView ?: return@post
            recentsShieldView = null
            shieldShowPending = false
            view.animate().alpha(0f).setDuration(140L).start()
            mainHandler.postDelayed({
                try {
                    windowManager?.removeView(view)
                } catch (_: Exception) {
                }
            }, 180L)
        }
    }

    private fun removeShieldNow() {
        val view = recentsShieldView ?: return
        recentsShieldView = null
        try {
            windowManager?.removeView(view)
        } catch (_: Exception) {
        }
    }
}
