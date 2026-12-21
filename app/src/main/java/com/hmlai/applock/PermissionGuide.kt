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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Step-by-step permission setup shared by the main screen and Settings.
 *
 * Order: restricted settings (Android 13+) -> accessibility -> usage access -> overlay ->
 * notifications -> device admin. Restricted settings comes first because Android blocks the
 * other special permissions for apps installed outside the Play Store until it is allowed.
 *
 * Behaviour:
 * - Every time the user returns from a system screen and something is still missing, the same
 *   step is shown again, so the flow never silently stops half way.
 * - On every app launch the essentials are checked again (see [maybeAutoStart]).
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
        val ESSENTIAL = setOf("restricted", "accessibility", "usage", "overlay")
    }

    private class Step(
        val key: String,
        val title: String,
        val reason: String,
        val positive: String,
        val isGranted: () -> Boolean,
        val open: () -> Unit,
        val extraLabel: String? = null,
        val extraOpen: (() -> Unit)? = null
    )

    // Not available while the activity is still being constructed, so resolve lazily.
    private val prefs by lazy { activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private var flowActive = false
    private var lastShownStep = -1
    private var hintShown = false
    private var dialog: AlertDialog? = null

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

    /** User pressed "Set up permissions": always start, beginning with restricted settings again. */
    fun start() {
        if (Build.VERSION.SDK_INT >= 33 && !ApplockAccessibilityService.isEnabledInSettings(activity)) {
            prefs.edit().putBoolean(KEY_RESTRICTED_ACK, false).apply()
        }
        beginFlow()
    }

    /** Launch-time check: if any essential permission is still missing, continue the setup. */
    fun maybeAutoStart() {
        if (flowActive) return
        if (hasEssentialMissing()) beginFlow()
    }

    fun hasEssentialMissing(): Boolean =
        steps().any { it.key in ESSENTIAL && !it.isGranted() }

    fun hasMissing(): Boolean = steps().any { !it.isGranted() }

    /** Call from onResume of the host activity. */
    fun onResume() {
        if (!flowActive) return
        if (dialog?.isShowing == true) return

        val list = steps()
        val next = list.indexOfFirst { !it.isGranted() }
        when {
            next == -1 -> finishFlow()
            list[next].key == "accessibility" && Build.VERSION.SDK_INT >= 33 &&
                lastShownStep == next && !hintShown -> {
                // Came back from Accessibility without enabling it: very likely greyed out.
                hintShown = true
                showRestrictedHint()
            }
            else -> advance()
        }
    }

    fun summary(): String = buildString {
        append("Accessibility: ").append(onOff(ApplockAccessibilityService.isEnabledInSettings(activity)))
        append("   Usage: ").append(onOff(hasUsageAccess()))
        append("   Overlay: ").append(onOff(Settings.canDrawOverlays(activity)))
        append('\n')
        append("Device admin: ").append(onOff(isDeviceAdminActive()))
        append("   Notifications: ").append(onOff(hasNotificationPermission()))
        if (!restrictedDone()) {
            append('\n')
            append("Android 13+: allow restricted settings first, or Accessibility stays greyed out.")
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

    private fun beginFlow() {
        flowActive = true
        lastShownStep = -1
        hintShown = false
        advance()
    }

    private fun onOff(v: Boolean) = if (v) "on" else "off"

    private fun needsNotificationPrompt(): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            !hasNotificationPermission() &&
            !prefs.getBoolean(KEY_NOTIF_ASKED, false)

    /**
     * Android 13+ blocks Accessibility for apps installed outside the Play Store ("restricted
     * settings"). Done when the user has been sent to App info, or Accessibility already works.
     */
    private fun restrictedDone(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            prefs.getBoolean(KEY_RESTRICTED_ACK, false) ||
            ApplockAccessibilityService.isEnabledInSettings(activity)

    private fun openAppInfo() {
        prefs.edit().putBoolean(KEY_RESTRICTED_ACK, true).apply()
        activity.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun openAccessibilitySettings() {
        activity.startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun steps(): List<Step> {
        val list = ArrayList<Step>()

        if (Build.VERSION.SDK_INT >= 33) {
            list += Step(
                key = "restricted",
                title = "Allow restricted settings",
                reason = "Android blocks Accessibility and other special permissions for apps " +
                    "installed outside the Play Store, so they stay greyed out until you allow this.\n\n" +
                    "1. Tap \"Try Accessibility\", then tap HML Applock once. It will say " +
                    "\"Restricted setting\". That is expected. Go back.\n\n" +
                    "2. Tap \"Open App info\", then the \u22EE menu (top right), then " +
                    "\"Allow restricted settings\".\n\n" +
                    "Then come back here and the setup continues.",
                positive = "Open App info",
                isGranted = { restrictedDone() },
                open = { openAppInfo() },
                extraLabel = "Try Accessibility",
                extraOpen = { openAccessibilitySettings() }
            )
        }

        list += Step(
            key = "accessibility",
            title = "Accessibility",
            reason = "Powers instant locking, recents protection and the uninstall guard.\n\n" +
                "Find HML Applock in the list and turn it on. Come back here afterwards.",
            positive = "Open settings",
            isGranted = { ApplockAccessibilityService.isEnabledInSettings(activity) },
            open = { openAccessibilitySettings() }
        )

        list += Step(
            key = "usage",
            title = "Usage access",
            reason = "Lets HML Applock notice when a protected app opens and which apps are in Recents.\n\n" +
                "Pick HML Applock and allow it. Come back here afterwards.",
            positive = "Open settings",
            isGranted = { hasUsageAccess() },
            open = {
                activity.startActivity(
                    Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        )

        list += Step(
            key = "overlay",
            title = "Display over other apps",
            reason = "Shows the lock screen on top of the protected app.\n\n" +
                "Turn it on for HML Applock, then come back here.",
            positive = "Open settings",
            isGranted = { Settings.canDrawOverlays(activity) },
            open = {
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        )

        if (Build.VERSION.SDK_INT >= 33) {
            list += Step(
                key = "notif",
                title = "Notifications",
                reason = "Needed for the small \"HML Applock active\" guard notification.",
                positive = "Allow",
                isGranted = { !needsNotificationPrompt() },
                open = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            )
        }

        list += Step(
            key = "admin",
            title = "Device admin",
            reason = "Helps block uninstall or tampering with HML Applock.",
            positive = "Continue",
            isGranted = { isDeviceAdminActive() },
            open = { requestDeviceAdmin() }
        )
        return list
    }

    private fun advance() {
        if (activity.isFinishing || activity.isDestroyed) return
        if (dialog?.isShowing == true) return

        val list = steps()
        val index = list.indexOfFirst { !it.isGranted() }
        if (index == -1) {
            finishFlow()
            return
        }
        lastShownStep = index
        val step = list[index]

        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle("Step ${index + 1} of ${list.size}: ${step.title}")
            .setMessage(step.reason)
            .setPositiveButton(step.positive) { _, _ -> step.open() }
            .setNegativeButton("Later") { _, _ -> flowActive = false }
            .setCancelable(false)

        val extraLabel = step.extraLabel
        val extraOpen = step.extraOpen
        if (extraLabel != null && extraOpen != null) {
            builder.setNeutralButton(extraLabel) { _, _ -> extraOpen() }
        }
        dialog = builder.show()
    }

    private fun finishFlow() {
        if (flowActive) {
            flowActive = false
            Toast.makeText(activity, "All permissions are granted.", Toast.LENGTH_SHORT).show()
        }
        onChanged()
    }

    private fun showRestrictedHint() {
        if (activity.isFinishing || activity.isDestroyed) return
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Accessibility greyed out?")
            .setMessage(
                "Android restricts Accessibility for apps installed outside the Play Store.\n\n" +
                    "1. Tap \"Open App info\"\n" +
                    "2. Tap the \u22EE menu (top right)\n" +
                    "3. Choose \"Allow restricted settings\"\n" +
                    "4. Come back and turn on HML Applock in Accessibility."
            )
            .setPositiveButton("Open App info") { _, _ ->
                lastShownStep = -1 // show the Accessibility step again when we return
                openAppInfo()
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
