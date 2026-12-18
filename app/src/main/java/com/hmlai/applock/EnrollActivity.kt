package com.hmlai.applock

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.InputType
import android.view.TextureView
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * Enrollment activity for PIN, Password, Pattern, Offline Face, Offline Eye, and Offline Voice.
 */
class EnrollActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_METHOD_ID = "method_id"
    }

    private lateinit var method: LockMethod
    private var faceEyeEngine: OfflineFaceEyeEngine? = null
    private var voiceCanceller: (() -> Unit)? = null
    private var firstPattern: String? = null

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startSensorEnrollment()
        else {
            Toast.makeText(this, "Permission required for ${method.label}", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_enroll)

        method = LockMethod.fromId(intent.getStringExtra(EXTRA_METHOD_ID)) ?: LockMethod.PIN
        if (!LockSupport.isSupported(this, method)) {
            Toast.makeText(this, "${method.label} is not supported on this device.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val title = findViewById<TextView>(R.id.enrollTitle)
        val subtitle = findViewById<TextView>(R.id.enrollSubtitle)
        title.text = "Set Up ${method.label}"

        findViewById<View>(R.id.btnCancelEnroll).setOnClickListener { finish() }

        when (method) {
            LockMethod.PIN -> {
                subtitle.text = "Choose a 4–6 digit PIN stored locally as a salted SHA-256 hash"
                setupTextEnroll(isPin = true)
            }
            LockMethod.PASSWORD -> {
                subtitle.text = "Choose a strong password (4+ characters)"
                setupTextEnroll(isPin = false)
            }
            LockMethod.PATTERN -> {
                subtitle.text = "Draw your unlock pattern twice to confirm"
                setupPatternEnroll()
            }
            LockMethod.FACE -> {
                subtitle.text = "100% offline face capture — stays inside your phone"
                findViewById<View>(R.id.enrollCameraPanel).visibility = View.VISIBLE
                requestAndStartCamera()
            }
            LockMethod.EYE -> {
                subtitle.text = "100% offline eye-region capture with blink liveness"
                findViewById<View>(R.id.enrollCameraPanel).visibility = View.VISIBLE
                requestAndStartCamera()
            }
            LockMethod.VOICE -> {
                subtitle.text = "100% offline acoustic voiceprint — zero internet required"
                setupVoiceEnroll()
            }
            LockMethod.FINGERPRINT -> {
                LockVault.setMethodEnabled(this, LockMethod.FINGERPRINT, true)
                GuardCache.invalidate()
                Toast.makeText(this, "Fingerprint lock enabled", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    override fun onDestroy() {
        faceEyeEngine?.stop()
        voiceCanceller?.invoke()
        super.onDestroy()
    }

    private fun setupTextEnroll(isPin: Boolean) {
        findViewById<View>(R.id.enrollTextPanel).visibility = View.VISIBLE
        val f1 = findViewById<EditText>(R.id.enrollField1)
        val f2 = findViewById<EditText>(R.id.enrollField2)
        if (isPin) {
            f1.hint = "Enter 4–6 digit PIN"
            f2.hint = "Confirm PIN"
            f1.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            f2.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        } else {
            f1.hint = "Enter password"
            f2.hint = "Confirm password"
            f1.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            f2.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        findViewById<View>(R.id.btnSaveTextLock).setOnClickListener {
            val a = f1.text.toString()
            val b = f2.text.toString()
            if (isPin && (a.length !in 4..8 || !a.all { it.isDigit() })) {
                Toast.makeText(this, "PIN must be 4–8 digits", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!isPin && a.length < 4) {
                Toast.makeText(this, "Password must be at least 4 characters", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (a != b) {
                Toast.makeText(this, "Entries do not match", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (isPin) {
                LockVault.savePin(this, a)
            } else {
                LockVault.savePassword(this, a)
            }
            GuardCache.invalidate()
            if (LockVault.getEnabledMethods(this).size == 1) LockVault.setPrimaryMethod(this, method)
            Toast.makeText(this, "${method.label} saved!", Toast.LENGTH_SHORT).show()
            setResult(RESULT_OK)
            finish()
        }
    }

    private fun setupPatternEnroll() {
        findViewById<View>(R.id.enrollPatternPanel).visibility = View.VISIBLE
        val patternView = findViewById<PatternLockView>(R.id.enrollPatternView)
        val prompt = findViewById<TextView>(R.id.enrollPatternPrompt)
        patternView.onPatternComplete = { code ->
            if (code.length < 4) {
                prompt.text = "Connect at least 4 dots"
                patternView.showErrorAndReset()
            } else if (firstPattern == null) {
                firstPattern = code
                prompt.text = "Great! Draw the same pattern again to confirm"
                patternView.reset()
            } else if (firstPattern == code) {
                LockVault.savePattern(this, code); GuardCache.invalidate()
                if (LockVault.getEnabledMethods(this).size == 1) LockVault.setPrimaryMethod(this, LockMethod.PATTERN)
                Toast.makeText(this, "Pattern saved!", Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
                finish()
            } else {
                firstPattern = null
                prompt.text = "Patterns didn't match — draw again"
                patternView.showErrorAndReset()
            }
        }
    }

    private fun requestAndStartCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startSensorEnrollment()
        } else {
            permLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun setupVoiceEnroll() {
        findViewById<View>(R.id.enrollVoicePanel).visibility = View.VISIBLE
        val status = findViewById<TextView>(R.id.enrollVoiceStatus)
        findViewById<View>(R.id.btnRecordVoiceEnroll).setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                permLauncher.launch(Manifest.permission.RECORD_AUDIO)
                return@setOnClickListener
            }
            voiceCanceller?.invoke()
            voiceCanceller = OfflineVoiceEngine.recordAndExtract(
                context = this,
                onStatus = { msg -> status.text = msg },
                onSuccess = { template ->
                    LockVault.saveFloatTemplate(this, LockMethod.VOICE, template); GuardCache.invalidate()
                    Toast.makeText(this, "Voice Lock enrolled offline!", Toast.LENGTH_SHORT).show()
                    setResult(RESULT_OK)
                    finish()
                },
                onError = { err -> status.text = err }
            )
        }
    }

    private fun startSensorEnrollment() {
        if (method == LockMethod.VOICE) {
            findViewById<View>(R.id.btnRecordVoiceEnroll).performClick()
            return
        }
        val preview = findViewById<TextureView>(R.id.enrollCameraPreview)
        val status = findViewById<TextView>(R.id.enrollCameraStatus)
        faceEyeEngine = OfflineFaceEyeEngine(
            context = this,
            textureView = preview,
            eyeMode = (method == LockMethod.EYE),
            isEnrollment = true,
            onProgress = { msg -> status.text = msg },
            onSuccess = { template ->
                LockVault.saveFloatTemplate(this, method, template); GuardCache.invalidate()
                Toast.makeText(this, "${method.label} enrolled offline!", Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
                finish()
            },
            onError = { err -> status.text = err }
        ).also { it.start() }
    }
}
