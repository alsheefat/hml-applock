package com.hmlai.applock

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** All optional configuration lives here so the main screen stays focused on locks and apps. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var permSummaryText: TextView
    private lateinit var switchAntiUninstall: Switch
    private lateinit var switchHideRecents: Switch
    private lateinit var switchLockSelf: Switch
    private lateinit var logoContainer: LinearLayout
    private lateinit var updateStatusText: TextView

    private val guide = PermissionGuide(this) { refreshAll() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        permSummaryText = findViewById(R.id.permSummaryText)
        switchAntiUninstall = findViewById(R.id.switchAntiUninstall)
        switchHideRecents = findViewById(R.id.switchHideRecents)
        switchLockSelf = findViewById(R.id.switchLockSelf)
        logoContainer = findViewById(R.id.logoContainer)
        updateStatusText = findViewById(R.id.updateStatusText)

        findViewById<View>(R.id.btnBackSettings).apply {
            Fx.pressable(this)
            setOnClickListener { finish() }
        }
        findViewById<View>(R.id.btnGrantPermissions).apply {
            Fx.pressable(this)
            setOnClickListener { guide.start() }
        }
        findViewById<View>(R.id.btnCheckUpdate).apply {
            Fx.pressable(this)
            setOnClickListener {
                updateStatusText.text = "Checking for updates..."
                UpdateUi.checkNow(this@SettingsActivity) { message -> updateStatusText.text = message }
            }
        }

        updateStatusText.text = "Installed build ${BuildConfig.BUILD_NUMBER}. Updates arrive via GitHub Releases."

        makeLogoPickerScrollable()
        bindSwitchListeners()
        buildLogoPicker()
        refreshAll()

        // Staggered entrance for the setting cards.
        ((findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as? ViewGroup)
            ?.getChildAt(0) as? ViewGroup)?.let { column ->
            for (i in 0 until column.childCount) Fx.enter(column.getChildAt(i), 50L * i, 14f)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
        guide.onResume()
    }

    // --------------------------------------------------------- Toggles

    private fun bindSwitchListeners() {
        switchAntiUninstall.setOnCheckedChangeListener { _, checked ->
            LockVault.setAntiUninstallEnabled(this, checked)
            GuardCache.invalidate()
            if (checked && !guide.isDeviceAdminActive()) guide.requestDeviceAdmin()
        }
        switchHideRecents.setOnCheckedChangeListener { _, checked ->
            LockVault.setHideRecentsEnabled(this, checked)
            GuardCache.invalidate()
            if (checked && !ApplockAccessibilityService.isEnabledInSettings(this)) {
                Toast.makeText(this, "Enable Accessibility for full recents hiding.", Toast.LENGTH_LONG).show()
            }
        }
        switchLockSelf.setOnCheckedChangeListener { _, checked ->
            LockVault.setLockSelfEnabled(this, checked)
            LockVault.setAppLocked(this, packageName, checked)
            GuardCache.invalidate()
        }
    }

    private fun refreshAll() {
        permSummaryText.text = guide.summary()

        switchAntiUninstall.setOnCheckedChangeListener(null)
        switchHideRecents.setOnCheckedChangeListener(null)
        switchLockSelf.setOnCheckedChangeListener(null)
        switchAntiUninstall.isChecked = LockVault.isAntiUninstallEnabled(this)
        switchHideRecents.isChecked = LockVault.isHideRecentsEnabled(this)
        switchLockSelf.isChecked = LockVault.isLockSelfEnabled(this)
        // Don't animate the thumb on screen load / refresh.
        switchAntiUninstall.jumpDrawablesToCurrentState()
        switchHideRecents.jumpDrawablesToCurrentState()
        switchLockSelf.jumpDrawablesToCurrentState()
        bindSwitchListeners()
        highlightActiveLogo()
    }

    // --------------------------------------------------------- Logo

    /**
     * The five logo presets were squeezed into one row (each ~58dp wide). Wrap them in a
     * horizontal scroller with fixed-size tiles so labels stay readable.
     */
    private fun makeLogoPickerScrollable() {
        val parent = logoContainer.parent as? LinearLayout ?: return
        val index = parent.indexOfChild(logoContainer)
        val density = resources.displayMetrics.density
        parent.removeView(logoContainer)
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        scroller.addView(
            logoContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        parent.addView(
            scroller,
            index,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * density).toInt() }
        )
    }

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
            Fx.pressable(item)
            item.setOnClickListener {
                LockVault.applyLogoPreset(this, preset)
                highlightActiveLogo()
                Toast.makeText(this, "Logo set to ${preset.title}. Launcher may refresh shortly.", Toast.LENGTH_SHORT).show()
            }
            val lp = LinearLayout.LayoutParams((88 * density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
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
            v.animate().alpha(if (selected) 1f else 0.78f).setDuration(160L).start()
        }
    }
}
