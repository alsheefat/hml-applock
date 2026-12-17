package com.hmlai.applock

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var methodListContainer: LinearLayout
    private lateinit var appListContainer: LinearLayout
    private lateinit var appsProgress: ProgressBar
    private lateinit var appsCountText: TextView
    private lateinit var emptyAppsText: TextView
    private lateinit var searchAppsInput: EditText

    private val apps = mutableListOf<AppRow>()
    private var returnedFromUnlock = false

    private val enrollLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        ensureSelfLocked()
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
        methodListContainer = findViewById(R.id.methodListContainer)
        appListContainer = findViewById(R.id.appListContainer)
        appsProgress = findViewById(R.id.appsProgress)
        appsCountText = findViewById(R.id.appsCountText)
        emptyAppsText = findViewById(R.id.emptyAppsText)
        searchAppsInput = findViewById(R.id.searchAppsInput)

        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<View>(R.id.btnLockNow).setOnClickListener { lockNowSelfDemo() }

        searchAppsInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { renderApps() }
        })

        buildMethodList()
        loadAppsAsync()
        refreshAll()
        maybePromptInitialSetup()

        AppGuardService.ensureRunning(this)
        UpdateUi.checkOnStart(this)
    }

    override fun onResume() {
        super.onResume()
        // Gate entry on a fresh launch only, not when returning from the unlock screen.
        if (!returnedFromUnlock && LockVault.isSetupComplete(this) &&
            LockVault.isLockSelfEnabled(this) && !LockVault.isTemporarilyUnlocked(packageName)
        ) {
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
        UpdateUi.checkOnStart(this)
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
            configured.isEmpty() -> "No lock configured yet. Add a lock method below."
            enabled.isEmpty() -> "Locks configured but none enabled. Enable at least one."
            else -> "Protected | ${enabled.size} active lock${if (enabled.size > 1) "s" else ""} | ${LockVault.getLockedApps(this).size} apps locked"
        }
        refreshMethodRows()
        syncAppLockStates()
        refreshAppsCount()
    }

    private fun refreshAppsCount() {
        appsCountText.text = "${LockVault.getLockedApps(this).size} locked"
    }

    // --------------------------------------------------------- Methods

    private fun buildMethodList() {
        methodListContainer.removeAllViews()
        val density = resources.displayMetrics.density
        for (method in LockSupport.supportedMethods(this)) {
            val row = layoutInflater.inflate(R.layout.item_lock_method, methodListContainer, false)
            row.tag = method.id
            row.findViewById<ImageView>(R.id.methodIcon).setImageResource(method.iconRes)
            row.findViewById<TextView>(R.id.methodName).text = method.label

            row.findViewById<View>(R.id.btnSetupMethod).setOnClickListener { onSetupMethod(method) }
            row.findViewById<View>(R.id.btnToggleMethod).setOnClickListener { onToggleMethod(method) }
            row.findViewById<View>(R.id.methodRowRoot).setOnClickListener { onSetupMethod(method) }

            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = (10 * density).toInt()
            methodListContainer.addView(row, lp)
        }
        refreshMethodRows()
    }

    private fun refreshMethodRows() {
        val bioReady = LockSupport.hasEnrolledBiometric(this)
        for (i in 0 until methodListContainer.childCount) {
            val row = methodListContainer.getChildAt(i)
            val method = LockMethod.fromId(row.tag as? String) ?: continue
            val enrolled = LockVault.isMethodEnrolled(this, method)
            val enabled = LockVault.isMethodEnabled(this, method)
            val status = row.findViewById<TextView>(R.id.methodStatus)
            val btnSetup = row.findViewById<TextView>(R.id.btnSetupMethod)
            val btnToggle = row.findViewById<TextView>(R.id.btnToggleMethod)

            status.text = when {
                enabled -> "Enabled"
                method == LockMethod.FINGERPRINT && !bioReady -> "Enroll a fingerprint in Android settings"
                method == LockMethod.FINGERPRINT -> "Available - tap to enable"
                enrolled -> "Enrolled (off)"
                else -> "Not set up"
            }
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
            btnToggle.visibility = if (enrolled || method == LockMethod.FINGERPRINT) View.VISIBLE else View.GONE
            btnToggle.text = if (enabled) "ON" else "OFF"
            btnToggle.setBackgroundResource(if (enabled) R.drawable.glass_chip_selected else R.drawable.glass_pill)
        }
    }

    private fun onSetupMethod(method: LockMethod) {
        if (!LockSupport.isSupported(this, method)) {
            Toast.makeText(this, "${method.label} is not supported on this device.", Toast.LENGTH_SHORT).show()
            return
        }
        if (method == LockMethod.FINGERPRINT) {
            if (!LockSupport.hasEnrolledBiometric(this)) {
                Toast.makeText(this, "Enroll a fingerprint in Android Settings first.", Toast.LENGTH_LONG).show()
                return
            }
            val nowEnabled = !LockVault.isMethodEnabled(this, method)
            LockVault.setMethodEnabled(this, method, nowEnabled)
            if (nowEnabled && LockVault.getEnabledMethods(this).size == 1) {
                LockVault.setPrimaryMethod(this, method)
            }
            ensureSelfLocked()
            Toast.makeText(
                this,
                if (nowEnabled) "Fingerprint lock enabled" else "Fingerprint lock disabled",
                Toast.LENGTH_SHORT
            ).show()
            refreshAll()
            return
        }
        enrollLauncher.launch(Intent(this, EnrollActivity::class.java).putExtra(EnrollActivity.EXTRA_METHOD_ID, method.id))
    }

    private fun onToggleMethod(method: LockMethod) {
        if (!LockSupport.isSupported(this, method)) {
            Toast.makeText(this, "${method.label} is not supported on this device.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!LockVault.isMethodEnrolled(this, method) && method != LockMethod.FINGERPRINT) {
            Toast.makeText(this, "Set up ${method.label} first", Toast.LENGTH_SHORT).show()
            return
        }
        val newVal = !LockVault.isMethodEnabled(this, method)
        LockVault.setMethodEnabled(this, method, newVal)
        if (newVal && LockVault.getEnabledMethods(this).size == 1) {
            LockVault.setPrimaryMethod(this, method)
        }
        ensureSelfLocked()
        refreshAll()
    }

    /** Once a lock is active, this app is locked with that same lock. */
    private fun ensureSelfLocked() {
        val hasLock = LockVault.getEnabledMethods(this).isNotEmpty()
        LockVault.setLockSelfEnabled(this, hasLock)
        LockVault.setAppLocked(this, packageName, hasLock)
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
            if (row.locked != should) {
                row.locked = should
                changed = true
            }
        }
        if (changed) {
            apps.sortWith(compareBy({ !it.locked }, { it.label.lowercase() }))
            renderApps()
        }
    }

    private fun renderApps() {
        appListContainer.removeAllViews()
        val density = resources.displayMetrics.density
        val query = searchAppsInput.text.toString().trim().lowercase()
        val visible = apps.filter {
            query.isEmpty() || it.label.lowercase().contains(query) || it.packageName.lowercase().contains(query)
        }
        emptyAppsText.visibility = if (visible.isEmpty() && apps.isNotEmpty()) View.VISIBLE else View.GONE

        for (row in visible) {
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
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = (8 * density).toInt()
            appListContainer.addView(view, lp)
        }
    }

    // --------------------------------------------------------- Lock demo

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
}
