package com.hmlai.applock

import android.Manifest
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Step-by-step permission setup shared by the main screen (first launch) and Settings.
 *
 * Order: notifications (runtime popup) -> usage access -> restricted settings (Android 13+)
 * -> accessibility -> overlay -> device admin.
 *
 * Create it as a property of the activity so the permission launcher is registered in time.
 */
class PermissionGuide(
    private val activity: AppCompatActivity,
    private val onChanged: () -> Unit
) {

    private companion object {
        const val PREFS = "hml_applock_ui"
        const val KEY_NOTIF_ASKED = "notif_asked"
        const val KEY_RESTRICTED_ACK = "restricted_ack"
        const val KEY_SNOOZE_UNTIL = "perm_snooze_until"
        const val SNOOZE_MS = 24L * 60L * 60L * 1000L
    }

    private class Step(
        val key: String,
        val title: String,
        val reason: String,
        val positive: String,
        val isGranted: () -> Boolean,
        val open: () -> Unit
    )

    // Not available while the activity is still being constructed, so resolve lazily.
    private val prefs by lazy { activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private var flowActive = false
    private var lastShownStep = -1
    private var hintShown = false

    val isActive: Boolean get() = flowActive

    private val notifLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        // Remember that we asked, so a denial never leaves the flow stuck waiting forever.
        prefs.edit().putBoolean(KEY_NOTIF_ASKED, true).apply()
        if (!granted) {
            Toast.makeText(
                activity,
                "Notifications are needed for the guard notification.",
                Toast.LENGTH_LONG
            ).show()
        }
        onChanged()
        if (flowActive) advance()
    }

    // ------------------------------------------------------------------ Public API

    fun start() {
        flowActive = true
        lastShownStep = -1
        hintShown = false
        advance()
    }

    /**
     * Launch-time prompt: only for the essentials (not device admin), and not again for a day
     * after the user taps "Later", so it never nags on every open.
     */
    fun maybeAutoStart() {
        if (flowActive) return
        if (System.currentTimeMillis() < prefs.getLong(KEY_SNOOZE_UNTIL, 0L)) return
        val essentialMissing = needsNotificationPrompt() ||
            steps().any { it.key != "admin" && !it.isGranted() }
        if (essentialMissing) start()
    }

    fun hasMissing(): Boolean = needsNotificationPrompt() || steps().any { !it.isGranted() }

    /** Call from onResume of the host activity. */
    fun onResume() {
        if (!flowActive) return
        if (needsNotificationPrompt()) return // runtime popup in progress

        val list = steps()
        val next = list.indexOfFirst { !it.isGranted() }
        when {
            next == -1 -> finishFlow()
            next != lastShownStep -> advance()
            list[next].key == "accessibility" && Build.VERSION.SDK_INT >= 33 && !hintShown -> {
                // Came back from Accessibility without enabling it: very likely greyed out.
                hintShown = true
                showRestrictedHint()
            }
        }
    }

    fun summary(): String = buildString {
        append("Usage: ").append(onOff(hasUsageAccess()))
        append("   Accessibility: ").append(onOff(ApplockAccessibilityService.isEnabledInSettings(activity)))
        append("   Overlay: ").append(onOff(Settings.canDrawOverlays(activity)))
        append('\n')
        append("Device admin: ").append(onOff(isDeviceAdminActive()))
        append("   Notifications: ").append(onOff(hasNotificationPermission()))
        if (restrictedPending()) {
            append('\n')
            append("Android 13+: allow restricted settings in App info so Accessibility can be enabled.")
        }
    }

    fun hasUsageAccess(): Boolean = try {
        val appOps = activity.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        appOps.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            activity.packageName
        ) == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) {
        false
    }

    fun isDeviceAdminActive(): Boolean {
        val dpm = activity.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(ApplockDeviceAdminReceiver.componentName(activity))
    }

    fun requestDeviceAdmin() {
        if (isDeviceAdminActive()) return
        activity.startActivity(
            Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(
                    DevicePolicyManager.EXTRA_DEVICE_ADMIN,
                    ApplockDeviceAdminReceiver.componentName(activity)
                )
                .putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Helps prevent unauthorized uninstall of HML Applock."
                )
        )
    }

    fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------------ Flow

    private fun onOff(v: Boolean) = if (v) "on" else "off"

    private fun needsNotificationPrompt(): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            !hasNotificationPermission() &&
            !prefs.getBoolean(KEY_NOTIF_ASKED, false)

    /**
     * Android 13+ blocks Accessibility for apps installed outside the Play Store ("restricted
     * settings"). We ask the user once to allow it, then the flow moves on.
     */
    private fun restrictedPending(): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            !prefs.getBoolean(KEY_RESTRICTED_ACK, false) &&
            !ApplockAccessibilityService.isEnabledInSettings(activity)

    private fun openAppInfo() {
        prefs.edit().putBoolean(KEY_RESTRICTED_ACK, true).apply()
        activity.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun steps(): List<Step> {
        val list = ArrayList<Step>()
        list += Step(
            "usage",
            "Usage access",
            "Lets HML Applock notice when a protected app opens.",
            "Open settings",
            { hasUsageAccess() }
        ) {
            activity.startActivity(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        if (Build.VERSION.SDK_INT >= 33) {
            list += Step(
                "restricted",
                "Allow restricted settings",
                "Android blocks Accessibility for apps installed outside the Play Store, so the " +
                    "Accessibility switch stays greyed out until you allow it.\n\n" +
                    "1. Tap \"Open App info\"\n" +
                    "2. Tap the \u22EE menu (top right)\n" +
                    "3. Choose \"Allow restricted settings\"\n\n" +
                    "If you don't see that option, open Accessibility once, tap HML Applock, " +
                    "then come back to App info.",
                "Open App info",
                { !restrictedPending() }
            ) { openAppInfo() }
        }
        list += Step(
            "accessibility",
            "Accessibility",
            "Powers instant locking, recents hiding and the uninstall guard.",
            "Open settings",
            { ApplockAccessibilityService.isEnabledInSettings(activity) }
        ) {
            activity.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        list += Step(
            "overlay",
            "Display over other apps",
            "Shows the lock screen on top of the protected app.",
            "Open settings",
            { Settings.canDrawOverlays(activity) }
        ) {
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        list += Step(
            "admin",
            "Device admin",
            "Helps block uninstall or tampering with HML Applock.",
            "Continue",
            { isDeviceAdminActive() }
        ) { requestDeviceAdmin() }
        return list
    }

    private fun advance() {
        if (activity.isFinishing || activity.isDestroyed) return
        if (needsNotificationPrompt()) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        val list = steps()
        val index = list.indexOfFirst { !it.isGranted() }
        if (index == -1) {
            finishFlow()
            return
        }
        lastShownStep = index
        val step = list[index]
        MaterialAlertDialogBuilder(activity)
            .setTitle("Step ${index + 1} of ${list.size}: ${step.title}")
            .setMessage(
                step.reason +
                    if (step.key == "restricted") "" else "\n\nYou will be taken to Android settings. Come back to continue automatically."
            )
            .setPositiveButton(step.positive) { _, _ -> step.open() }
            .setNegativeButton("Later") { _, _ ->
                flowActive = false
                prefs.edit().putLong(KEY_SNOOZE_UNTIL, System.currentTimeMillis() + SNOOZE_MS).apply()
            }
            .setCancelable(false)
            .show()
    }

    private fun finishFlow() {
        flowActive = false
        Toast.makeText(activity, "All permissions are granted.", Toast.LENGTH_SHORT).show()
        onChanged()
    }

    private fun showRestrictedHint() {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle("Accessibility greyed out?")
            .setMessage(
                "Android restricts Accessibility for apps installed outside the Play Store.\n\n" +
                    "1. Tap \"Open App info\"\n" +
                    "2. Tap the \u22EE menu (top right)\n" +
                    "3. Choose \"Allow restricted settings\"\n" +
                    "4. Come back and turn on HML Applock in Accessibility."
            )
            .setPositiveButton("Open App info") { _, _ ->
                lastShownStep = -1 // re-show the Accessibility step when we return
                openAppInfo()
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
