package com.hmlai.applock

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.WindowManager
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
    }

    private var targetPkg: String = ""
    private var mode: String = MODE_APP_LOCK

    private lateinit var lockTitle: TextView
    private lateinit var lockSubtitle: TextView
    private lateinit var lockStatusText: TextView
    private lateinit var targetAppIcon: ImageView
    private lateinit var methodChipsContainer: LinearLayout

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Hide lock screen content from screenshots & Recents close-tab previews
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_lock_screen)
        LockVault.lockScreenVisible = true

        targetPkg = intent.getStringExtra(EXTRA_TARGET_PACKAGE).orEmpty()
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_APP_LOCK

        lockTitle = findViewById(R.id.lockTitle)
        lockSubtitle = findViewById(R.id.lockSubtitle)
        lockStatusText = findViewById(R.id.lockStatusText)
        targetAppIcon = findViewById(R.id.targetAppIcon)
        methodChipsContainer = findViewById(R.id.methodChipsContainer)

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
            grantAccess()
            return
        }
        switchToMethod(LockVault.getPrimaryMethod(this))
    }

    override fun onDestroy() {
        stopActiveSensors()
        LockVault.lockScreenVisible = false
        super.onDestroy()
    }

    private fun bindHeaderInfo() {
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
                panelFingerprint.visibility = View.VISIBLE
                launchFingerprintPrompt()
            }
            LockMethod.PIN -> {
                enteredPin.clear()
                updatePinDots()
                panelPin.visibility = View.VISIBLE
            }
            LockMethod.PATTERN -> {
                patternView.reset()
                panelPattern.visibility = View.VISIBLE
            }
            LockMethod.PASSWORD -> {
                passwordInput.setText("")
                panelPassword.visibility = View.VISIBLE
            }
            LockMethod.FACE -> {
                panelCamera.visibility = View.VISIBLE
                startOfflineCamera(eyeMode = false)
            }
            LockMethod.EYE -> {
                panelCamera.visibility = View.VISIBLE
                startOfflineCamera(eyeMode = true)
            }
            LockMethod.VOICE -> {
                panelVoice.visibility = View.VISIBLE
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
        findViewById<View>(R.id.btnTriggerFingerprint).setOnClickListener { launchFingerprintPrompt() }
        findViewById<View>(R.id.btnRetryBio).setOnClickListener { launchFingerprintPrompt() }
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
        when (key) {
            "C" -> enteredPin.clear()
            "⌫" -> if (enteredPin.isNotEmpty()) enteredPin.deleteCharAt(enteredPin.length - 1)
            else -> if (enteredPin.length < 8) enteredPin.append(key)
        }
        updatePinDots()
        val current = enteredPin.toString()
        if (current.length >= 4 && LockVault.verifyPin(this, current)) {
            grantAccess()
        } else if (current.length >= 6) {
            setStatusError("Wrong PIN")
            enteredPin.clear()
            updatePinDots()
        }
    }

    private fun updatePinDots() {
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
        findViewById<View>(R.id.btnUnlockPassword).setOnClickListener { check() }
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
        findViewById<View>(R.id.btnStartVoice).setOnClickListener {
            val enrolled = LockVault.getFloatTemplate(this, LockMethod.VOICE)
            if (enrolled == null) {
                setStatusError("Voice lock not enrolled")
                return@setOnClickListener
            }
            voiceCanceller?.invoke()
            voiceCanceller = OfflineVoiceEngine.recordAndExtract(
                context = this,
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

    // --------------------------------------------------------- Unlock Result

    private fun setStatusError(msg: String) {
        lockStatusText.setTextColor(ContextCompat.getColor(this, R.color.accent_rose))
        lockStatusText.text = msg
    }

    private fun grantAccess() {
        stopActiveSensors()
        when (mode) {
            MODE_UNINSTALL_GUARD -> LockVault.grantAdminBypass(25_000L)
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
        finish()
        overridePendingTransition(0, 0)
    }
}
