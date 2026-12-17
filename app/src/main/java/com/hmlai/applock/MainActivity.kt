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
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var permSummaryText: TextView
    private lateinit var methodListContainer: LinearLayout
    private lateinit var appListContainer: LinearLayout
    private lateinit var appsProgress: ProgressBar
    private lateinit var appsCountText: TextView
    private lateinit var switchAntiUninstall: Switch
    private lateinit var switchHideRecents: Switch
    private lateinit var switchLockSelf: Switch
    private lateinit var logoContainer: LinearLayout
    private lateinit var updateStatusText: TextView
    private lateinit var btnCheckUpdate: TextView

    private val apps = mutableListOf<AppRow>()
    private var returnedFromUnlock = false

    private val enrollLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshAll()
    }

    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        refreshAll()
    }

    data class AppRow(
        val label: String,
        val packageName: String,
        val icon: android.graphics.drawable.Drawable?,
        var locked: Boolean
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        permSummaryText = findViewById(R.id.permSummaryText)
        methodListContainer = findViewById(R.id.methodListContainer)
        appListContainer = findViewById(R.id.appListContainer)
        appsProgress = findViewById(R.id.appsProgress)
        appsCountText = findViewById(R.id.appsCountText)
        switchAntiUninstall = findViewById(R.id.switchAntiUninstall)
        switchHideRecents = findViewById(R.id.switchHideRecents)
        switchLockSelf = findViewById(R.id.switchLockSelf)
        logoContainer = findViewById(R.id.logoContainer)
        updateStatusText = findViewById(R.id.updateStatusText)
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate)


        findViewById<View>(R.id.btnGrantUsage).setOnClickListener { openUsageAccess() }
        findViewById<View>(R.id.btnGrantAccessibility).setOnClickListener { openAccessibilitySettings() }
        findViewById<View>(R.id.btnGrantOverlay).setOnClickListener { openOverlaySettings() }
        findViewById<View>(R.id.btnGrantDeviceAdmin).setOnClickListener { requestDeviceAdmin() }
        findViewById<View>(R.id.btnGrantNotifications).setOnClickListener { requestNotificationPermission() }
        findViewById<View>(R.id.btnLockNow).setOnClickListener { lockNowSelfDemo() }
        btnCheckUpdate.setOnClickListener { checkForUpdates() }

        switchAntiUninstall.setOnCheckedChangeListener { _, checked ->
            LockVault.setAntiUninstallEnabled(this, checked)
            if (checked) requestDeviceAdmin()
        }
        switchHideRecents.setOnCheckedChangeListener { _, checked ->
            LockVault.setHideRecentsEnabled(this, checked)
            if (checked && !ApplockAccessibilityService.isEnabledInSettings(this)) {
                Toast.makeText(this, "Enable Accessibility for full recents/close-tab hiding", Toast.LENGTH_LONG).show()
            }
        }
        switchLockSelf.setOnCheckedChangeListener { _, checked ->
            LockVault.setLockSelfEnabled(this, checked)
            LockVault.setAppLocked(this, packageName, checked)
            refreshAppsCount()
        }

        buildMethodList()
        buildLogoPicker()
        loadAppsAsync()
        refreshAll()
        maybePromptInitialSetup()

        AppGuardService.ensureRunning(this)
    }

    override fun onResume() {
        super.onResume()
        // If self-lock is enabled and vault is configured, gate entry (best-effort).
        // Only trigger on a fresh launch, not after returning from the unlock screen.
        if (!returnedFromUnlock && LockVault.isSetupComplete(this) &&
            LockVault.isLockSelfEnabled(this) && !LockVault.isTemporarilyUnlocked(packageName)) {
            returnedFromUnlock = true
            val i = Intent(this, LockScreenActivity::class.java).apply {
                putExtra(LockScreenActivity.EXTRA_TARGET_PACKAGE, packageName)
                putExtra(LockScreenActivity.EXTRA_MODE, LockScreenActivity.MODE_SELF_OPEN)
            }
            startActivity(i)
        } else {
            returnedFromUnlock = false
        }
        refreshAll()
    }

    private fun maybePromptInitialSetup() {
        if (!LockVault.isSetupComplete(this)) {
            statusText.text = "Set up at least one lock to activate protection."
            Toast.makeText(this, "Welcome to HML Applock — set up a lock method first.", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshAll() {
        val configured = LockVault.getConfiguredMethods(this)
        val enabled = LockVault.getEnabledMethods(this)
        statusText.text = when {
            configured.isEmpty() -> "Stage 1: No lock configured yet. Add a lock method below."
            enabled.isEmpty() -> "Locks configured but none enabled. Enable at least one."
            else -> "Protected • ${enabled.size} active lock${if (enabled.size > 1) "s" else ""} • ${LockVault.getLockedApps(this).size} apps locked"
        }

        val usage = hasUsageAccess()
        val acc = ApplockAccessibilityService.isEnabledInSettings(this)
        val overlay = Settings.canDrawOverlays(this)
        val admin = isDeviceAdminActive()
        val notif = hasNotificationPermission()
        permSummaryText.text = buildString {
            append(if (usage) "✓ Usage" else "• Usage")
            append("   ")
            append(if (acc) "✓ Accessibility" else "• Accessibility")
            append("   ")
            append(if (overlay) "✓ Overlay" else "• Overlay")
            append("\n")
            append(if (admin) "✓ Device Admin" else "• Device Admin")
            append("   ")
            append(if (notif) "✓ Notifications" else "• Notifications")
        }

        switchAntiUninstall.isChecked = LockVault.isAntiUninstallEnabled(this)
        switchHideRecents.isChecked = LockVault.isHideRecentsEnabled(this)
        switchLockSelf.isChecked = LockVault.isLockSelfEnabled(this)

        refreshMethodRows()
        syncAppLockStates()
        refreshAppsCount()
        highlightActiveLogo()
    }

    private fun refreshAppsCount() {
        val n = LockVault.getLockedApps(this).size
        appsCountText.text = "$n locked"
    }

    // --------------------------------------------------------- Methods

    private fun buildMethodList() {
        methodListContainer.removeAllViews()
        val density = resources.displayMetrics.density
        for (method in LockMethod.entries) {
            val row = layoutInflater.inflate(R.layout.item_lock_method, methodListContainer, false)
            row.tag = method.id
            row.findViewById<TextView>(R.id.methodIcon).text = method.iconEmoji
            row.findViewById<TextView>(R.id.methodName).text = method.label
            val btnSetup = row.findViewById<TextView>(R.id.btnSetupMethod)
            val btnToggle = row.findViewById<TextView>(R.id.btnToggleMethod)

            btnSetup.setOnClickListener { onSetupMethod(method) }
            btnToggle.setOnClickListener { onToggleMethod(method) }
            row.findViewById<View>(R.id.methodRowRoot).setOnClickListener { onSetupMethod(method) }

            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = (10 * density).toInt()
            methodListContainer.addView(row, lp)
        }
        refreshMethodRows()
    }

    private fun refreshMethodRows() {
        val bioOk = canUseBiometric()
        for (i in 0 until methodListContainer.childCount) {
            val row = methodListContainer.getChildAt(i)
            val method = LockMethod.fromId(row.tag as? String) ?: continue
            val enrolled = LockVault.isMethodEnrolled(this, method)
            val enabled = LockVault.isMethodEnabled(this, method)
            val status = row.findViewById<TextView>(R.id.methodStatus)
            val btnSetup = row.findViewById<TextView>(R.id.btnSetupMethod)
            val btnToggle = row.findViewById<TextView>(R.id.btnToggleMethod)

            val statusTextVal = when (method) {
                LockMethod.FINGERPRINT -> when {
                    !bioOk -> "Not available on this device"
                    enabled -> "Enabled (uses device fingerprint)"
                    else -> "Available — tap to enable"
                }
                else -> when {
                    enrolled && enabled -> "Enrolled & active"
                    enrolled -> "Enrolled (off)"
                    else -> "Not set up"
                }
            }
            status.text = statusTextVal
            status.setTextColor(
                when {
                    enabled -> Color.parseColor("#34D399")
                    enrolled -> Color.parseColor("#FBBF24")
                    else -> Color.parseColor("#8B97AA")
                }
            )

            btnSetup.text = when {
                method == LockMethod.FINGERPRINT -> if (enabled) "Ready" else "Enable"
                enrolled -> "Re-set"
                else -> "Set up"
            }
            btnToggle.visibility = if (enrolled || (method == LockMethod.FINGERPRINT && bioOk)) View.VISIBLE else View.GONE
            btnToggle.text = if (enabled) "ON" else "OFF"
            btnToggle.setBackgroundResource(if (enabled) R.drawable.glass_chip_selected else R.drawable.glass_pill)
            btnToggle.alpha = if (method == LockMethod.FINGERPRINT && !bioOk) 0.4f else 1f
        }
    }

    private fun onSetupMethod(method: LockMethod) {
        if (method == LockMethod.FINGERPRINT) {
            if (!canUseBiometric()) {
                Toast.makeText(this, "No fingerprint/biometric enrolled on this device.", Toast.LENGTH_LONG).show()
                return
            }
            val nowEnabled = !LockVault.isMethodEnabled(this, method)
            LockVault.setMethodEnabled(this, method, nowEnabled)
            if (nowEnabled && LockVault.getEnabledMethods(this).size == 1) LockVault.setPrimaryMethod(this, method)
            Toast.makeText(this, if (nowEnabled) "Fingerprint lock enabled" else "Fingerprint lock disabled", Toast.LENGTH_SHORT).show()
            refreshAll()
            return
        }
        val intent = Intent(this, EnrollActivity::class.java).putExtra(EnrollActivity.EXTRA_METHOD_ID, method.id)
        enrollLauncher.launch(intent)
    }

    private fun onToggleMethod(method: LockMethod) {
        if (!LockVault.isMethodEnrolled(this, method) && method != LockMethod.FINGERPRINT) {
            Toast.makeText(this, "Set up ${method.label} first", Toast.LENGTH_SHORT).show()
            return
        }
        if (method == LockMethod.FINGERPRINT && !canUseBiometric()) {
            Toast.makeText(this, "Fingerprint not available", Toast.LENGTH_SHORT).show()
            return
        }
        val newVal = !LockVault.isMethodEnabled(this, method)
        LockVault.setMethodEnabled(this, method, newVal)
        if (newVal && LockVault.getEnabledMethods(this).size == 1) LockVault.setPrimaryMethod(this, method)
        refreshAll()
    }

    private fun canUseBiometric(): Boolean {
        val mgr = BiometricManager.from(this)
        val r = mgr.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK)
        return r == BiometricManager.BIOMETRIC_SUCCESS || r == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
    }

    // --------------------------------------------------------- Apps

    private fun loadAppsAsync() {
        appsProgress.visibility = View.VISIBLE
        Thread {
            val pm = packageManager
            val locked = LockVault.getLockedApps(this)
            val intent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(intent, 0)
            val rows = resolved
                .mapNotNull { ri ->
                    val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == packageName) return@mapNotNull null
                    val label = ri.loadLabel(pm)?.toString() ?: pkg
                    val icon = try { ri.loadIcon(pm) } catch (_: Exception) { null }
                    AppRow(label, pkg, icon, pkg in locked)
                }
                .distinctBy { it.packageName }
                .sortedWith(compareBy({ !it.locked }, { it.label.lowercase() }))

            runOnUiThread {
                apps.clear()
                apps.addAll(rows)
                renderApps()
                appsProgress.visibility = View.GONE
                refreshAppsCount()
            }
        }.start()
    }

    private fun syncAppLockStates() {
        val locked = LockVault.getLockedApps(this)
        var changed = false
        for (row in apps) {
            val should = row.packageName in locked
            if (row.locked != should) { row.locked = should; changed = true }
        }
        if (changed) {
            apps.sortWith(compareBy({ !it.locked }, { it.label.lowercase() }))
            renderApps()
        }
    }

    private fun renderApps() {
        appListContainer.removeAllViews()
        val density = resources.displayMetrics.density
        for (row in apps) {
            val view = layoutInflater.inflate(R.layout.item_app_lock, appListContainer, false)
            view.findViewById<ImageView>(R.id.appIcon).setImageDrawable(row.icon)
            view.findViewById<TextView>(R.id.appLabel).text = row.label
            view.findViewById<TextView>(R.id.appPackage).text = row.packageName
            val sw = view.findViewById<Switch>(R.id.appLockSwitch)
            sw.setOnCheckedChangeListener(null)
            sw.isChecked = row.locked
            sw.setOnCheckedChangeListener { _, isChecked ->
                row.locked = isChecked
                LockVault.setAppLocked(this@MainActivity, row.packageName, isChecked)
                refreshAppsCount()
            }
            view.setOnClickListener { sw.toggle() }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = (8 * density).toInt()
            appListContainer.addView(view, lp)
        }
    }

    // --------------------------------------------------------- Permissions

    private fun hasUsageAccess(): Boolean {
        return try {
            val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                packageName
            )
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) { false }
    }

    private fun openUsageAccess() {
        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun openOverlaySettings() {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        startActivity(intent)
    }

    private fun isDeviceAdminActive(): Boolean {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(ApplockDeviceAdminReceiver.componentName(this))
    }

    private fun requestDeviceAdmin() {
        if (isDeviceAdminActive()) {
            Toast.makeText(this, "Device Admin already active", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, ApplockDeviceAdminReceiver.componentName(this@MainActivity))
            putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Enable to prevent unauthorized uninstall of HML Applock.")
        }
        startActivity(intent)
    }

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            Toast.makeText(this, "Notifications already allowed", Toast.LENGTH_SHORT).show()
        }
    }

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
                layoutParams = LinearLayout.LayoutParams((52 * density).toInt(), (52 * density).toInt())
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

    // --------------------------------------------------------- Lock demo / Update

    private fun lockNowSelfDemo() {
        if (!LockVault.isSetupComplete(this)) {
            Toast.makeText(this, "Set up a lock method first", Toast.LENGTH_SHORT).show()
            return
        }
        LockVault.clearAllUnlocks()
        val i = Intent(this, LockScreenActivity::class.java).apply {
            putExtra(LockScreenActivity.EXTRA_TARGET_PACKAGE, packageName)
            putExtra(LockScreenActivity.EXTRA_MODE, LockScreenActivity.MODE_SELF_OPEN)
        }
        startActivity(i)
    }

    private fun checkForUpdates() {
        updateStatusText.text = "Checking for updates…"
        UpdateManager.checkForUpdate { info, error ->
            when {
                info != null -> {
                    updateStatusText.text = "Update available: build ${info.buildNumber}"
                    UpdateManager.downloadAndInstall(this, info) { status ->
                        updateStatusText.text = status
                    }
                }
                error != null -> updateStatusText.text = error
                else -> updateStatusText.text = "You're on the latest build (${BuildConfig.BUILD_NUMBER})."
            }
        }
    }
}
