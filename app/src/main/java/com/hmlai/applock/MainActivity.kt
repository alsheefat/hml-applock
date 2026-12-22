package com.hmlai.applock

import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal data class AppRow(
    val label: String,
    val packageName: String,
    val locked: Boolean
) {
    val searchKey: String = "${label.lowercase()} ${packageName.lowercase()}"
}

internal class AppVH(view: View) : RecyclerView.ViewHolder(view) {
    val icon: ImageView = view.findViewById(R.id.appIcon)
    val label: TextView = view.findViewById(R.id.appLabel)
    val pkg: TextView = view.findViewById(R.id.appPackage)
    val toggle: Switch = view.findViewById(R.id.appLockSwitch)
}

internal class HeaderVH(view: View) : RecyclerView.ViewHolder(view)

/** Hosts the existing header card layout as the first item of the main list. */
private class HeaderAdapter(private val header: View) : RecyclerView.Adapter<HeaderVH>() {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = HeaderVH(header)
    override fun onBindViewHolder(holder: HeaderVH, position: Int) = Unit
    override fun getItemCount() = 1
}

private val APP_DIFF = object : DiffUtil.ItemCallback<AppRow>() {
    override fun areItemsTheSame(oldItem: AppRow, newItem: AppRow) =
        oldItem.packageName == newItem.packageName

    override fun areContentsTheSame(oldItem: AppRow, newItem: AppRow) = oldItem == newItem
}

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var methodListContainer: LinearLayout
    private lateinit var appsProgress: ProgressBar
    private lateinit var appsCountText: TextView
    private lateinit var emptyAppsText: TextView
    private lateinit var searchAppsInput: EditText
    private lateinit var permBanner: TextView
    private lateinit var recycler: RecyclerView

    private val allApps = mutableListOf<AppRow>()
    private val appAdapter = AppAdapter()
    private val uiHandler = Handler(Looper.getMainLooper())
    private val filterRunnable = Runnable { applyFilter() }

    // Icons are decoded lazily (only for rows on screen) instead of all at once at startup.
    private val iconCache = LruCache<String, Drawable>(96)
    private val iconExecutor: ExecutorService = Executors.newFixedThreadPool(2)

    private var returnedFromUnlock = false
    private var permissionCheckDone = false
    private var appsLoaded = false

    private val guide = PermissionGuide(this) { refreshAll() }

    private val enrollLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        ensureSelfLocked()
        refreshAll()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        recycler = findViewById(R.id.mainRecycler)
        // The LayoutManager MUST be set before inflating anything with the RecyclerView as its
        // parent, otherwise RecyclerView throws "no LayoutManager" and the app crashes on launch.
        recycler.layoutManager = LinearLayoutManager(this)
        val header = layoutInflater.inflate(R.layout.header_main, recycler, false)

        statusText = header.findViewById(R.id.statusText)
        methodListContainer = header.findViewById(R.id.methodListContainer)
        appsProgress = header.findViewById(R.id.appsProgress)
        appsCountText = header.findViewById(R.id.appsCountText)
        emptyAppsText = header.findViewById(R.id.emptyAppsText)
        searchAppsInput = header.findViewById(R.id.searchAppsInput)
        permBanner = header.findViewById(R.id.permBanner)
        Fx.pressable(permBanner)
        permBanner.setOnClickListener { guide.start() }

        recycler.adapter = ConcatAdapter(HeaderAdapter(header), appAdapter)
        recycler.setItemViewCacheSize(10)
        (recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        recycler.itemAnimator?.apply {
            addDuration = 220L
            removeDuration = 160L
            moveDuration = 240L
        }

        header.findViewById<View>(R.id.btnSettings).apply {
            Fx.pressable(this)
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        header.findViewById<View>(R.id.btnLockNow).apply {
            Fx.pressable(this)
            setOnClickListener { lockNowSelfDemo() }
        }

        searchAppsInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                // Debounce so typing stays smooth on slow phones.
                uiHandler.removeCallbacks(filterRunnable)
                uiHandler.postDelayed(filterRunnable, 120L)
            }
        })

        buildMethodList()
        loadAppsAsync()
        refreshAll()
        maybeWelcome()

        // Staggered entrance for the header cards.
        recycler.post {
            (header as? ViewGroup)?.let { group ->
                for (i in 0 until group.childCount) Fx.enter(group.getChildAt(i), 60L * i)
            }
        }

        recycler.post { showCrashDialogIfAny() }
        handleInstallStatus(intent)

        AppGuardService.ensureRunning(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleInstallStatus(intent)
    }

    /**
     * PackageInstaller answers an in-app update here. Without this the user never saw the
     * "Install" confirmation, so updates silently never installed.
     */
    private fun handleInstallStatus(i: Intent) {
        val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        if (status == Int.MIN_VALUE) return
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm != null) {
                    try { startActivity(confirm) } catch (_: Exception) {}
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                val message = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                MaterialAlertDialogBuilder(this)
                    .setTitle("Update not installed")
                    .setMessage(UpdateManager.explainInstallFailure(status, message))
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
        // Consume it so rotating / resuming does not show the same result again.
        i.removeExtra(PackageInstaller.EXTRA_STATUS)
    }

    private fun showCrashDialogIfAny() {
        val report = CrashReporter.readPending(this) ?: return
        CrashReporter.clear(this)
        if (isFinishing || isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setTitle("HML Applock closed unexpectedly")
            .setMessage("Copy the error and send it so it can be fixed.\n\n" + report.take(500))
            .setPositiveButton("Copy error") { _, _ -> CrashReporter.copy(this, report) }
            .setNegativeButton("Dismiss", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        LockSupport.invalidate()
        GuardCache.invalidate()

        // Gate entry on a fresh launch only, not when returning from the unlock screen.
        if (!returnedFromUnlock && LockVault.getEnabledMethods(this).isNotEmpty() &&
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
            // First open: walk the user through the permissions instead of hiding them in Settings.
            if (!permissionCheckDone) {
                permissionCheckDone = true
                recycler.post { guide.maybeAutoStart() }
            }
            guide.onResume()
        }
        syncAppLockStates()
        refreshAll()
        UpdateUi.checkOnStart(this)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(filterRunnable)
        iconExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun maybeWelcome() {
        if (!LockVault.isSetupComplete(this)) {
            Toast.makeText(this, "Welcome to HML Applock — set up a lock method first.", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshAll() {
        val configured = LockVault.getConfiguredMethods(this)
        val enabled = LockVault.getEnabledMethods(this)
        Fx.swapText(statusText, when {
            configured.isEmpty() -> "No lock configured yet. Add a lock method below."
            enabled.isEmpty() -> "Locks configured but none enabled. Enable at least one."
            else -> "Protected | ${enabled.size} active lock${if (enabled.size > 1) "s" else ""} | ${LockVault.getLockedApps(this).size} apps locked"
        })
        refreshMethodRows()
        refreshAppsCount()
        permBanner.visibility = if (guide.hasEssentialMissing()) View.VISIBLE else View.GONE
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

            row.findViewById<View>(R.id.btnSetupMethod).apply {
                Fx.pressable(this)
                setOnClickListener { onSetupMethod(method) }
            }
            row.findViewById<View>(R.id.btnToggleMethod).apply {
                Fx.pressable(this)
                setOnClickListener { onToggleMethod(method) }
            }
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
            animateMethodChange()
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
        animateMethodChange()
        refreshAll()
    }

    private fun animateMethodChange() {
        TransitionManager.beginDelayedTransition(methodListContainer, AutoTransition().setDuration(200L))
    }

    /** Once a lock is active, this app is locked with that same lock. */
    private fun ensureSelfLocked() {
        val hasLock = LockVault.getEnabledMethods(this).isNotEmpty()
        LockVault.setLockSelfEnabled(this, hasLock)
        LockVault.setAppLocked(this, packageName, hasLock)
        GuardCache.invalidate()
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
                    AppRow(label, pkg, pkg in locked)
                }
                .distinctBy { it.packageName }
                .sortedWith(compareBy({ !it.locked }, { it.label.lowercase() }))

            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                allApps.clear()
                allApps.addAll(rows)
                appsLoaded = true
                appsProgress.visibility = View.GONE
                applyFilter()
                refreshAppsCount()
            }
        }.start()
    }

    /** Keeps rows in sync if lock state changed elsewhere. Order stays stable (no jumping rows). */
    private fun syncAppLockStates() {
        if (!appsLoaded) return
        val locked = LockVault.getLockedApps(this)
        var changed = false
        for (i in allApps.indices) {
            val row = allApps[i]
            val should = row.packageName in locked
            if (row.locked != should) {
                allApps[i] = row.copy(locked = should)
                changed = true
            }
        }
        if (changed) applyFilter()
    }

    private fun applyFilter() {
        val query = searchAppsInput.text.toString().trim().lowercase()
        val visible = if (query.isEmpty()) allApps.toList() else allApps.filter { it.searchKey.contains(query) }
        emptyAppsText.visibility = if (visible.isEmpty() && allApps.isNotEmpty()) View.VISIBLE else View.GONE
        appAdapter.submitList(visible)
    }

    private fun onAppToggled(pkg: String, checked: Boolean) {
        recycler.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        val i = allApps.indexOfFirst { it.packageName == pkg }
        if (i >= 0) allApps[i] = allApps[i].copy(locked = checked)
        LockVault.setAppLocked(this, pkg, checked)
        GuardCache.invalidate()
        refreshAppsCount()
        applyFilter()
    }

    private fun bindIcon(target: ImageView, pkg: String) {
        target.tag = pkg
        val cached = iconCache.get(pkg)
        if (cached != null) {
            target.setImageDrawable(cached)
            return
        }
        target.setImageDrawable(null)
        try {
            iconExecutor.execute {
                val d = try { packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }
                if (d != null) iconCache.put(pkg, d)
                runOnUiThread {
                    if (!isDestroyed && target.tag == pkg) target.setImageDrawable(d)
                }
            }
        } catch (_: Exception) {
            // Executor already shut down (activity closing).
        }
    }

    private inner class AppAdapter : ListAdapter<AppRow, AppVH>(APP_DIFF) {

        private var lastAnimatedPos = -1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppVH {
            val v = layoutInflater.inflate(R.layout.item_app_lock, parent, false)
            Fx.pressable(v)
            return AppVH(v)
        }

        override fun onBindViewHolder(holder: AppVH, position: Int) {
            val row = getItem(position)
            // Reused views must start clean; only the first rows get the slide-in.
            holder.itemView.animate().cancel()
            holder.itemView.alpha = 1f
            holder.itemView.translationY = 0f
            if (position > lastAnimatedPos && position < 14) {
                lastAnimatedPos = position
                Fx.enter(holder.itemView, position * 28L, 14f)
            }
            holder.label.text = row.label
            holder.pkg.text = if (row.locked) "Locked" else row.packageName
            holder.pkg.setTextColor(
                ContextCompat.getColor(
                    this@MainActivity,
                    if (row.locked) R.color.accent_cyan else R.color.text_muted
                )
            )
            bindIcon(holder.icon, row.packageName)
            holder.toggle.setOnCheckedChangeListener(null)
            holder.toggle.isChecked = row.locked
            holder.toggle.jumpDrawablesToCurrentState()
            holder.toggle.setOnCheckedChangeListener { _, isChecked ->
                onAppToggled(row.packageName, isChecked)
            }
            holder.itemView.setOnClickListener { holder.toggle.toggle() }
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
