package com.hmlai.applock

import android.Manifest
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.ContextCompat

/** All optional configuration lives here so the main screen stays focused on locks and apps. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var permSummaryText: TextView
    private lateinit var switchAntiUninstall: Switch
    private lateinit var switchHideRecents: Switch
    private lateinit var switchLockSelf: Switch
    private lateinit var logoContainer: LinearLayout
    private lateinit var updateStatusText: TextView

    private var flowActive = false
    private var lastShownStep = -1

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) Toast.makeText(this, "Notifications are needed for the guard notification.", Toast.LENGTH_LONG).show()
        refreshAll()
        if (flowActive && granted) advanceFlow()
    }

    private data class PermStep(
        val title: String,
        val reason: String,
        val isGranted: () -> Boolean,
        val open: () -> Unit
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        permSummaryText = findViewById(R.id.permSummaryText)
        switchAntiUninstall = findViewById(R.id.switchAntiUninstall)
        switchHideRecents = findViewById(R.id.switchHideRecents)
        switchLockSelf = findViewById(R.id.switchLockSelf)
        logoContainer = findViewById(R.id.logoContainer)
        updateStatusText = findViewById(R.id.updateStatusText)

        findViewById<View>(R.id.btnBackSettings).setOnClickListener { finish() }
        findViewById<View>(R.id.btnGrantPermissions).setOnClickListener {
            flowActive = true
            lastShownStep = -1
            advanceFlow()
        }
        findViewById<View>(R.id.btnCheckUpdate).setOnClickListener {
            updateStatusText.text = "Checking for updates..."
            UpdateUi.checkNow(this) { message -> updateStatusText.text = message }
        }

        bindSwitchListeners()
        buildLogoPicker()
        refreshAll()

        // Permissions pop up on first open instead of needing a tour of buttons.
        if (hasMissingPermission()) {
            flowActive = true
            advanceFlow()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
        if (!flowActive) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return // Waiting for the runtime permission popup.

        val next = firstMissingStepIndex()
        if (next == -1) {
            flowActive = false
            Toast.makeText(this, "All permissions are granted.", Toast.LENGTH_SHORT).show()
        } else if (next != lastShownStep) {
            advanceFlow()
        }
    }

    // --------------------------------------------------------- Permissions

    private fun permissionSteps(): List<PermStep> = listOf(
        PermStep(
            "Usage access",
            "Lets HML Applock notice when a protected app opens.",
            { hasUsageAccess() }
        ) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        },
        PermStep(
            "Accessibility",
            "Powers instant locking, recents hiding and the uninstall guard.",
            { ApplockAccessibilityService.isEnabledInSettings(this) }
        ) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        },
        PermStep(
            "Display over other apps",
            "Shows the lock screen on top of the protected app.",
            { Settings.canDrawOverlays(this) }
        ) {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        },
        PermStep(
            "Device admin",
            "Helps block uninstall or tampering with HML Applock.",
            { isDeviceAdminActive() }
        ) {
            requestDeviceAdmin()
        }
    )

    private fun firstMissingStepIndex(): Int = permissionSteps().indexOfFirst { !it.isGranted() }

    private fun hasMissingPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return true
        return firstMissingStepIndex() != -1
    }

    private fun advanceFlow() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        val index = firstMissingStepIndex()
        if (index == -1) {
            flowActive = false
            Toast.makeText(this, "All permissions are granted.", Toast.LENGTH_SHORT).show()
            return
        }
        lastShownStep = index
        val step = permissionSteps()[index]
        MaterialAlertDialogBuilder(this)
            .setTitle("Permission ${index + 1} of 4: ${step.title}")
            .setMessage("${step.reason}\n\nYou will be taken to Android settings. Come back to continue automatically.")
            .setPositiveButton("Open settings") { _, _ -> step.open() }
            .setNegativeButton("Later") { _, _ -> flowActive = false }
            .setCancelable(false)
            .show()
    }

    private fun hasUsageAccess(): Boolean = try {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        appOps.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            packageName
        ) == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) {
        false
    }

    private fun isDeviceAdminActive(): Boolean {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(ApplockDeviceAdminReceiver.componentName(this))
    }

    private fun requestDeviceAdmin() {
        if (isDeviceAdminActive()) return
        startActivity(
            Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(
                    DevicePolicyManager.EXTRA_DEVICE_ADMIN,
                    ApplockDeviceAdminReceiver.componentName(this)
                )
                .putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Helps prevent unauthorized uninstall of HML Applock."
                )
        )
    }

    // --------------------------------------------------------- Toggles

    private fun bindSwitchListeners() {
        switchAntiUninstall.setOnCheckedChangeListener { _, checked ->
            LockVault.setAntiUninstallEnabled(this, checked)
            if (checked && !isDeviceAdminActive()) requestDeviceAdmin()
        }
        switchHideRecents.setOnCheckedChangeListener { _, checked ->
            LockVault.setHideRecentsEnabled(this, checked)
            if (checked && !ApplockAccessibilityService.isEnabledInSettings(this)) {
                Toast.makeText(this, "Enable Accessibility for full recents hiding.", Toast.LENGTH_LONG).show()
            }
        }
        switchLockSelf.setOnCheckedChangeListener { _, checked ->
            LockVault.setLockSelfEnabled(this, checked)
            LockVault.setAppLocked(this, packageName, checked)
        }
    }

    private fun refreshAll() {
        permSummaryText.text = buildString {
            append("Usage: ").append(if (hasUsageAccess()) "on" else "off")
            append("   Accessibility: ").append(if (ApplockAccessibilityService.isEnabledInSettings(this@SettingsActivity)) "on" else "off")
            append("   Overlay: ").append(if (Settings.canDrawOverlays(this@SettingsActivity)) "on" else "off")
            append('\n')
            append("Device admin: ").append(if (isDeviceAdminActive()) "on" else "off")
            append("   Notifications: ").append(if (hasNotificationPermission()) "on" else "off")
        }

        switchAntiUninstall.setOnCheckedChangeListener(null)
        switchHideRecents.setOnCheckedChangeListener(null)
        switchLockSelf.setOnCheckedChangeListener(null)
        switchAntiUninstall.isChecked = LockVault.isAntiUninstallEnabled(this)
        switchHideRecents.isChecked = LockVault.isHideRecentsEnabled(this)
        switchLockSelf.isChecked = LockVault.isLockSelfEnabled(this)
        bindSwitchListeners()
        highlightActiveLogo()
    }

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    // --------------------------------------------------------- Logo

    private fun buildLogoPicker() {
        logoContainer.removeAllViews()
        val density = resources.displayMetrics.density
        for (preset in LogoPreset.entries) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val pad = (10 * density).toInt()
                setPadding(pad, pad, pad, pad)
                tag = preset.aliasClass
            }
            val icon = ImageView(this).apply {
                setImageResource(preset.previewRes)
                contentDescription = preset.title
                layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            }
            val label = TextView(this).apply {
                text = preset.title
                setTextColor(Color.parseColor("#D7E3F5"))
                textSize = 11f
                gravity = Gravity.CENTER
                setPadding(0, (6 * density).toInt(), 0, 0)
            }
            val sub = TextView(this).apply {
                text = preset.subtitle
                setTextColor(Color.parseColor("#7E8FA6"))
                textSize = 9f
                gravity = Gravity.CENTER
            }
            item.addView(icon)
            item.addView(label)
            item.addView(sub)
            item.setOnClickListener {
                LockVault.applyLogoPreset(this, preset)
                highlightActiveLogo()
                Toast.makeText(this, "Logo set to ${preset.title}. Launcher may refresh shortly.", Toast.LENGTH_SHORT).show()
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginEnd = (8 * density).toInt()
            logoContainer.addView(item, lp)
        }
        highlightActiveLogo()
    }

    private fun highlightActiveLogo() {
        val active = LockVault.getActiveLogo(this).aliasClass
        for (i in 0 until logoContainer.childCount) {
            val v = logoContainer.getChildAt(i)
            val selected = v.tag == active
            v.setBackgroundResource(if (selected) R.drawable.glass_card_glow else R.drawable.glass_pill)
            v.alpha = if (selected) 1f else 0.78f
        }
    }
}
