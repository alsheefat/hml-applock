package com.hmlai.applock

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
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
 * 3. Recents / Close-Tab privacy shield that hides locked apps' close views.
 */
class ApplockAccessibilityService : AccessibilityService() {

    companion object {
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
    }

    override fun onDestroy() {
        super.onDestroy()
        hideRecentsShield()
        instance = null
    }

    override fun onInterrupt() {}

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
        val cls = event.className?.toString().orEmpty()

        // Never lock HML Applock's own lock screen or active IME keyboard
        if (pkg == packageName) {
            hideRecentsShield()
            return
        }
        if (pkg in imePackages) return

        // 1) Recents / Close-Tab Shield
        if (LockVault.isHideRecentsEnabled(this) &&
            LockVault.getLockedApps(this).isNotEmpty() &&
            isRecentsOverview(pkg, cls)
        ) {
            LockVault.clearAllUnlocks()
            showRecentsShield()
            return
        } else if (pkg != "com.android.systemui") {
            hideRecentsShield()
        }

        if (!LockVault.isSetupComplete(this)) return

        // 2) Anti-Uninstall & Anti-Tamper Guard
        if (LockVault.isAntiUninstallEnabled(this) && !LockVault.isAdminBypassActive()) {
            if (pkg in installerPackages || pkg == "com.android.settings") {
                if (isTargetingHmlApplock()) {
                    launchLockGate(pkg, LockScreenActivity.MODE_UNINSTALL_GUARD)
                    return
                }
            }
        }

        // 3) Locked App Guard
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (LockVault.isAppLocked(this, pkg) && !LockVault.isTemporarilyUnlocked(pkg)) {
                launchLockGate(pkg, LockScreenActivity.MODE_APP_LOCK)
            }
            lastPkg = pkg
        }
    }

    private fun isRecentsOverview(pkg: String, cls: String): Boolean {
        val c = cls.lowercase()
        if (c.contains("recentsactivity") || c.contains("overview") || c.contains("recents")) {
            return true
        }
        if (pkg == "com.android.systemui" && (c.contains("framelayout") || c.contains("view"))) {
            val root = rootInActiveWindow ?: return false
            val texts = collectTextSample(root, 40)
            return texts.any {
                it.contains("clear all") || it.contains("close all") || it.contains("split screen")
            }
        }
        return false
    }

    private fun isTargetingHmlApplock(): Boolean {
        val root = rootInActiveWindow ?: return false
        val texts = collectTextSample(root, 90)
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

    private fun launchLockGate(targetPackage: String, mode: String) {
        val now = System.currentTimeMillis()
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

    private fun showRecentsShield() {
        mainHandler.post {
            if (recentsShieldView != null) return@post
            val wm = windowManager ?: return@post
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
                text = "Close-tab previews & thumbnails are masked so nobody can peek at your protected apps."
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
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            )

            try {
                wm.addView(root, params)
                recentsShieldView = root
            } catch (_: Exception) {
                recentsShieldView = null
            }
        }
    }

    private fun hideRecentsShield() {
        mainHandler.post {
            val view = recentsShieldView ?: return@post
            recentsShieldView = null
            try {
                windowManager?.removeView(view)
            } catch (_: Exception) {
            }
        }
    }
}
