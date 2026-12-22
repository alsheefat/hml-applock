package com.hmlai.applock

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat

/**
 * Frosted glass multi-lock gate.
 * Unlocks immediately when ANY enabled lock (Fingerprint, PIN, Pattern, Password,
 * Offline Face, Offline Eye, or Offline Voice) matches.
 */
class LockScreenActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TARGET_PACKAGE = "target_package"
        const val EXTRA_MODE = "mode"
        const val MODE_APP_LOCK = "app_lock"
        const val MODE_UNINSTALL_GUARD = "uninstall_guard"
        const val MODE_SELF_OPEN = "self_open"
        const val MODE_RECENTS = "recents"
    }

    private var targetPkg: String = ""
    private var mode: String = MODE_APP_LOCK
    private var granted = false

    private lateinit var lockTitle: TextView
    private lateinit var lockSubtitle: TextView
    private lateinit var lockStatusText: TextView
    private lateinit var targetAppIcon: ImageView
    private lateinit var methodChipsContainer: LinearLayout
    private lateinit var glassCard: View

    private lateinit var panelFingerprint: View
    private lateinit var panelPin: View
    private lateinit var panelPattern: View
    private lateinit var panelPassword: View
    private lateinit var panelCamera: View
    private lateinit var panelVoice: View

    private lateinit var pinDotsRow: LinearLayout
    private lateinit var patternView: PatternLockView
    private lateinit var passwordInput: EditText
    private lateinit var cameraPreview: TextureView
    private lateinit var cameraHintText: TextView
    private lateinit var voiceHintText: TextView

    private val enteredPin = StringBuilder()
    private var activeMethod: LockMethod = LockMethod.PIN
    private var faceEyeEngine: OfflineFaceEyeEngine? = null
    private var voiceCanceller: (() -> Unit)? = null

    private val resetStatusRunnable = Runnable {
        lockStatusText.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
        lockStatusText.text = "Protected by HML Applock"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Hide lock screen content from screenshots & Recents close-tab previews
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_lock_screen)
        LockVault.lockScreenVisible = true

        // paddingHorizontal / paddingVertical in the layout only exist on Android 8+.
        if (Build.VERSION.SDK_INT < 26) {
            val d = resources.displayMetrics.density
            findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                ?.setPadding((20 * d).toInt(), (36 * d).toInt(), (20 * d).toInt(), (36 * d).toInt())
        }

        targetPkg = intent.getStringExtra(EXTRA_TARGET_PACKAGE).orEmpty()
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_APP_LOCK

        lockTitle = findViewById(R.id.lockTitle)
        lockSubtitle = findViewById(R.id.lockSubtitle)
        lockStatusText = findViewById(R.id.lockStatusText)
        targetAppIcon = findViewById(R.id.targetAppIcon)
        methodChipsContainer = findViewById(R.id.methodChipsContainer)
        glassCard = findViewById(R.id.lockGlassCard)

        panelFingerprint = findViewById(R.id.panelFingerprint)
        panelPin = findViewById(R.id.panelPin)
        panelPattern = findViewById(R.id.panelPattern)
        panelPassword = findViewById(R.id.panelPassword)
        panelCamera = findViewById(R.id.panelCamera)
        panelVoice = findViewById(R.id.panelVoice)

        pinDotsRow = findViewById(R.id.pinDotsRow)
        patternView = findViewById(R.id.patternView)
        passwordInput = findViewById(R.id.passwordInput)
        cameraPreview = findViewById(R.id.cameraPreview)
        cameraHintText = findViewById(R.id.cameraHintText)
        voiceHintText = findViewById(R.id.voiceHintText)

        bindHeaderInfo()
        setupPinKeypad()
        setupPattern()
        setupPassword()
        setupFingerprintButtons()
        setupVoiceButton()
        buildMethodChips()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Pressing back on a locked app returns safely to Home instead of bypassing!
                if (mode == MODE_SELF_OPEN) {
                    finishAffinity()
                } else {
                    startActivity(
                        Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                    )
                    finish()
                }
            }
        })

        val enabled = LockVault.getEnabledMethods(this)
        if (enabled.isEmpty()) {
            grantAccess(animate = false)
            return
        }
        playEntrance()
        glassCard.post { adaptPanels() }
        switchToMethod(LockVault.getPrimaryMethod(this))
    }

    /**
     * Small phones (e.g. 5" Nokia models) do not have room for a full-size keypad, pattern grid
     * or camera frame, so the bottom row or top dots would be cut off. Fit them to the card.
     */
    private fun adaptPanels() {
        val d = resources.displayMetrics.density
        val availablePx = glassCard.height - glassCard.paddingTop - glassCard.paddingBottom
        if (availablePx <= 0) return

        // PIN keypad: four rows plus the dots row above it
        val grid = findViewById<GridLayout>(R.id.pinKeypadGrid)
        val margin = (5 * d).toInt()
        val perRow = (availablePx - (14 + 20) * d) / 4f
        val key = (perRow - 2 * margin).coerceIn(38 * d, 68 * d).toInt()
        for (i in 0 until grid.childCount) {
            val child = grid.getChildAt(i)
            val lp = child.layoutParams as? GridLayout.LayoutParams ?: continue
            lp.width = key
            lp.height = key
            lp.setMargins(margin, margin, margin, margin)
            child.layoutParams = lp
        }

        // Pattern grid (square) below its hint line
        val side = (availablePx - 34 * d).coerceIn(150 * d, 270 * d).toInt()
        patternView.layoutParams = patternView.layoutParams.apply {
            width = side
            height = side
        }

        // Face / eye camera frame (portrait) above its hint line
        val frame = cameraPreview.parent as? View
        if (frame != null) {
            val h = (availablePx - 56 * d).coerceIn(140 * d, 260 * d).toInt()
            frame.layoutParams = frame.layoutParams.apply {
                width = (h * 220f / 260f).toInt()
                height = h
            }
        }
    }

    /**
     * The activity is single-instance. If another locked app opens while this screen is still
     * up, Android delivers the new request here instead of creating a new screen. Without this
     * the old target stayed set and unlocking marked the WRONG app as unlocked.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        targetPkg = intent.getStringExtra(EXTRA_TARGET_PACKAGE).orEmpty()
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_APP_LOCK
        granted = false
        LockVault.lockScreenVisible = true
        findViewById<View>(android.R.id.content).apply {
            animate().cancel()
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
        }
        bindHeaderInfo()
        Fx.pop(targetAppIcon)
        if (LockVault.getEnabledMethods(this).isNotEmpty()) {
            switchToMethod(LockVault.getPrimaryMethod(this))
        }
    }

    override fun onDestroy() {
        lockStatusText.removeCallbacks(resetStatusRunnable)
        stopActiveSensors()
        LockVault.lockScreenVisible = false
        super.onDestroy()
    }

    // --------------------------------------------------------- Animations

    private fun playEntrance() {
        val content = findViewById<View>(android.R.id.content)
        content.alpha = 0f
        content.animate().alpha(1f).setDuration(170L).setInterpolator(DecelerateInterpolator()).start()
        Fx.enter(findViewById(R.id.lockHeader), 30L, 14f)
        Fx.enter(findViewById(R.id.methodSwitcherScroll), 60L, 18f)
        Fx.enter(glassCard, 90L, 28f)
        Fx.pop(targetAppIcon)
    }

    /** Fades a panel in when its lock method is selected. */
    private fun showPanel(panel: View) {
        panel.visibility = View.VISIBLE
        panel.alpha = 0f
        panel.translationY = 12f * resources.displayMetrics.density
        panel.animate().alpha(1f).translationY(0f).setDuration(200L)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    // --------------------------------------------------------- Header & chips

    private fun bindHeaderInfo() {
        if (mode == MODE_RECENTS) {
            targetAppIcon.setImageResource(R.drawable.ic_lock_shield)
            lockTitle.text = "Recents Locked"
            lockSubtitle.text = "Unlock to view your recent apps"
            return
        }
        if (mode == MODE_UNINSTALL_GUARD) {
            targetAppIcon.setImageResource(R.drawable.ic_lock_shield)
            lockTitle.text = "Uninstall Protection"
            lockSubtitle.text = "Verify identity to modify or uninstall HML Applock"
            return
        }
        if (mode == MODE_SELF_OPEN || targetPkg == packageName) {
            targetAppIcon.setImageResource(LockVault.getActiveLogo(this).previewRes)
            lockTitle.text = "HML Applock"
            lockSubtitle.text = "Unlock vault with any active lock"
            return
        }
        lockSubtitle.text = "Match any active lock to continue"
        try {
            val info = packageManager.getApplicationInfo(targetPkg, 0)
            targetAppIcon.setImageDrawable(packageManager.getApplicationIcon(info))
            val label = packageManager.getApplicationLabel(info).toString()
            lockTitle.text = "Unlock $label"
        } catch (_: Exception) {
            targetAppIcon.setImageResource(R.drawable.ic_lock_shield)
            lockTitle.text = "Locked App"
        }
    }

    private fun buildMethodChips() {
        methodChipsContainer.removeAllViews()
        val methods = LockVault.getEnabledMethods(this)
        val density = resources.displayMetrics.density
        for (m in methods) {
            val chip = TextView(this).apply {
                text = m.label
                setCompoundDrawablesWithIntrinsicBounds(m.iconRes, 0, 0, 0)
                compoundDrawablePadding = (6 * density).toInt()
                textSize = 13f
                setPadding((14 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
                tag = m.id
                setOnClickListener { switchToMethod(m) }
            }
            Fx.pressable(chip)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8 * density).toInt() }
            methodChipsContainer.addView(chip, lp)
        }
    }

    private fun refreshChipStyles() {
        for (i in 0 until methodChipsContainer.childCount) {
            val chip = methodChipsContainer.getChildAt(i) as? TextView ?: continue
            val selected = chip.tag == activeMethod.id
            chip.setBackgroundResource(if (selected) R.drawable.glass_chip_selected else R.drawable.glass_pill)
            chip.setTextColor(
                if (selected) Color.WHITE else Color.parseColor("#B8C4D6")
            )
        }
    }

    private fun switchToMethod(method: LockMethod) {
        stopActiveSensors()
        activeMethod = method
        refreshChipStyles()

        panelFingerprint.visibility = View.GONE
        panelPin.visibility = View.GONE
        panelPattern.visibility = View.GONE
        panelPassword.visibility = View.GONE
        panelCamera.visibility = View.GONE
        panelVoice.visibility = View.GONE

        when (method) {
            LockMethod.FINGERPRINT -> {
                showPanel(panelFingerprint)
                launchFingerprintPrompt()
            }
            LockMethod.PIN -> {
                enteredPin.clear()
                updatePinDots()
                showPanel(panelPin)
            }
            LockMethod.PATTERN -> {
                patternView.reset()
                showPanel(panelPattern)
            }
            LockMethod.PASSWORD -> {
                passwordInput.setText("")
                showPanel(panelPassword)
            }
            LockMethod.FACE -> {
                showPanel(panelCamera)
                startOfflineCamera(eyeMode = false)
            }
            LockMethod.EYE -> {
                showPanel(panelCamera)
                startOfflineCamera(eyeMode = true)
            }
            LockMethod.VOICE -> {
                showPanel(panelVoice)
                voiceHintText.text = "Tap below and speak your secret phrase"
            }
        }
    }

    private fun stopActiveSensors() {
        faceEyeEngine?.stop()
        faceEyeEngine = null
        voiceCanceller?.invoke()
        voiceCanceller = null
    }

    // --------------------------------------------------------- Fingerprint

    private fun setupFingerprintButtons() {
        findViewById<View>(R.id.btnTriggerFingerprint).apply {
            Fx.pressable(this)
            setOnClickListener { launchFingerprintPrompt() }
        }
        findViewById<View>(R.id.btnRetryBio).apply {
            Fx.pressable(this)
            setOnClickListener { launchFingerprintPrompt() }
        }
    }

    private fun launchFingerprintPrompt() {
        val manager = BiometricManager.from(this)
        val canAuth = manager.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
        )
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            setStatusError("Fingerprint unavailable on this screen — pick another lock tab")
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                grantAccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                    errorCode != BiometricPrompt.ERROR_USER_CANCELED
                ) {
                    setStatusError(errString.toString())
                }
            }

            override fun onAuthenticationFailed() {
                setStatusError("Fingerprint not recognized — try again")
            }
        })

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("HML Applock")
            .setSubtitle("Verify fingerprint to unlock")
            .setNegativeButtonText("Use another lock")
            .build()
        prompt.authenticate(info)
    }

    // --------------------------------------------------------- PIN

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPinKeypad() {
        val grid = findViewById<GridLayout>(R.id.pinKeypadGrid)
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "C", "0", "⌫")
        val density = resources.displayMetrics.density
        val size = (68 * density).toInt()
        val margin = (8 * density).toInt()

        for (label in keys) {
            val btn = TextView(this).apply {
                text = label
                textSize = 22f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setBackgroundResource(R.drawable.glass_keypad_btn)
                setOnClickListener { onPinKeyPressed(label) }
                // Quick squish on touch so every key press feels responsive.
                setOnTouchListener { v, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN ->
                            v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(60L).start()
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                            v.animate().scaleX(1f).scaleY(1f).setDuration(150L)
                                .setInterpolator(OvershootInterpolator(2.5f)).start()
                    }
                    false
                }
            }
            val lp = GridLayout.LayoutParams().apply {
                width = size
                height = size
                setMargins(margin, margin, margin, margin)
            }
            grid.addView(btn, lp)
        }
        updatePinDots()
    }

    private fun onPinKeyPressed(key: String) {
        window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        clearStatusError()
        var added = false
        when (key) {
            "C" -> enteredPin.clear()
            "⌫" -> if (enteredPin.isNotEmpty()) enteredPin.deleteCharAt(enteredPin.length - 1)
            else -> if (enteredPin.length < 8) {
                enteredPin.append(key)
                added = true
            }
        }
        updatePinDots(if (added) enteredPin.length - 1 else -1)
        val current = enteredPin.toString()
        if (current.length >= 4 && LockVault.verifyPin(this, current)) {
            grantAccess()
        } else if (current.length >= 6) {
            setStatusError("Wrong PIN")
            enteredPin.clear()
            updatePinDots()
        }
    }

    private fun updatePinDots(popIndex: Int = -1) {
        pinDotsRow.removeAllViews()
        val density = resources.displayMetrics.density
        val dotSize = (14 * density).toInt()
        val count = maxOf(4, enteredPin.length)
        for (i in 0 until count) {
            val dot = View(this).apply {
                setBackgroundResource(if (i < enteredPin.length) R.drawable.pin_dot_filled else R.drawable.pin_dot_empty)
            }
            val lp = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                marginEnd = (10 * density).toInt()
            }
            pinDotsRow.addView(dot, lp)
            if (i == popIndex) Fx.pop(dot)
        }
    }

    // --------------------------------------------------------- Pattern

    private fun setupPattern() {
        patternView.onPatternComplete = { code ->
            if (LockVault.verifyPattern(this, code)) {
                grantAccess()
            } else {
                setStatusError("Incorrect pattern")
                patternView.showErrorAndReset()
            }
        }
    }

    // --------------------------------------------------------- Password

    private fun setupPassword() {
        val check = {
            val pw = passwordInput.text.toString()
            if (LockVault.verifyPassword(this, pw)) {
                grantAccess()
            } else {
                setStatusError("Incorrect password")
                passwordInput.setText("")
            }
        }
        findViewById<View>(R.id.btnUnlockPassword).apply {
            Fx.pressable(this)
            setOnClickListener { check() }
        }
        passwordInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                check()
                true
            } else false
        }
    }

    // --------------------------------------------------------- Face / Eye

    private fun startOfflineCamera(eyeMode: Boolean) {
        cameraHintText.text = if (eyeMode) "Look into the camera & blink gently…" else "Scanning face offline…"
        faceEyeEngine = OfflineFaceEyeEngine(
            context = this,
            textureView = cameraPreview,
            eyeMode = eyeMode,
            isEnrollment = false,
            onProgress = { msg -> cameraHintText.text = msg },
            onSuccess = { grantAccess() },
            onError = { err -> setStatusError(err) }
        ).also { it.start() }
    }

    // --------------------------------------------------------- Voice

    private fun setupVoiceButton() {
        findViewById<View>(R.id.btnStartVoice).apply {
            Fx.pressable(this)
            setOnClickListener {
                val enrolled = LockVault.getFloatTemplate(this@LockScreenActivity, LockMethod.VOICE)
                if (enrolled == null) {
                    setStatusError("Voice lock not enrolled")
                    return@setOnClickListener
                }
                voiceCanceller?.invoke()
                voiceCanceller = OfflineVoiceEngine.recordAndExtract(
                    context = this@LockScreenActivity,
                    onStatus = { msg -> voiceHintText.text = msg },
                    onSuccess = { candidate ->
                        if (OfflineVoiceEngine.matchVoiceprint(candidate, enrolled)) {
                            grantAccess()
                        } else {
                            setStatusError("Voice didn't match — try speaking clearly")
                            voiceHintText.text = "No match. Tap to try again."
                        }
                    },
                    onError = { err ->
                        setStatusError(err)
                        voiceHintText.text = err
                    }
                )
            }
        }
    }

    // --------------------------------------------------------- Unlock Result

    private fun setStatusError(msg: String) {
        lockStatusText.removeCallbacks(resetStatusRunnable)
        lockStatusText.setTextColor(ContextCompat.getColor(this, R.color.accent_rose))
        lockStatusText.text = msg
        Fx.shake(glassCard)
        window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        // Don't leave the red error on screen forever.
        lockStatusText.postDelayed(resetStatusRunnable, 2500L)
    }

    private fun clearStatusError() {
        lockStatusText.removeCallbacks(resetStatusRunnable)
        resetStatusRunnable.run()
    }

    private fun grantAccess(animate: Boolean = true) {
        if (granted) return
        granted = true
        stopActiveSensors()
        when (mode) {
            MODE_UNINSTALL_GUARD -> LockVault.grantAdminBypass(25_000L)
            MODE_RECENTS -> ApplockAccessibilityService.instance?.onRecentsUnlocked()
            MODE_SELF_OPEN -> {
                LockVault.markUnlocked(packageName, 10 * 60_000L)
                setResult(RESULT_OK)
            }
            else -> {
                if (targetPkg.isNotEmpty()) {
                    LockVault.markUnlocked(targetPkg, 10 * 60_000L)
                }
            }
        }
        LockVault.lockScreenVisible = false

        if (!animate) {
            finish()
            overridePendingTransition(0, 0)
            return
        }
        // Soft zoom-fade so the unlocked app appears smoothly instead of popping in.
        val content = findViewById<View>(android.R.id.content)
        content.animate().alpha(0f).scaleX(1.04f).scaleY(1.04f).setDuration(150L).start()
        content.postDelayed({
            if (!isFinishing) {
                finish()
                overridePendingTransition(0, 0)
            }
        }, 160L)
    }
}
