package com.hmlai.applock

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import androidx.biometric.BiometricManager

/**
 * Device capability gate: only offer lock methods the hardware actually supports.
 * PIN / Password / Pattern work everywhere. Camera methods need a front camera,
 * Voice needs a microphone, Fingerprint needs biometric hardware.
 *
 * Hardware facts never change at runtime, so they are cached. Enrollment can change
 * (user adds a fingerprint in Android settings) so it is cached only briefly.
 */
object LockSupport {

    private const val ENROLLED_TTL_MS = 2000L

    @Volatile private var biometricHardware: Boolean? = null
    @Volatile private var frontCamera: Boolean? = null
    @Volatile private var microphone: Boolean? = null
    @Volatile private var enrolledValue = false
    @Volatile private var enrolledAt = 0L

    /** Forget the short-lived enrollment answer (call from onResume). */
    fun invalidate() {
        enrolledAt = 0L
    }

    fun isSupported(context: Context, method: LockMethod): Boolean = when (method) {
        LockMethod.PIN, LockMethod.PASSWORD, LockMethod.PATTERN -> true
        LockMethod.FINGERPRINT -> hasBiometricHardware(context)
        LockMethod.FACE, LockMethod.EYE -> hasFrontCamera(context)
        LockMethod.VOICE -> hasMicrophone(context)
    }

    fun supportedMethods(context: Context): List<LockMethod> =
        LockMethod.entries.filter { isSupported(context, it) }

    /** Supported AND ready to authenticate (fingerprint must be enrolled in Android). */
    fun isUsable(context: Context, method: LockMethod): Boolean =
        isSupported(context, method) &&
            (method != LockMethod.FINGERPRINT || hasEnrolledBiometric(context))

    fun hasBiometricHardware(context: Context): Boolean {
        biometricHardware?.let { return it }
        val result = BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK
        )
        // NO_HARDWARE means no sensor. NONE_ENROLLED means hardware exists (user can enroll in system).
        val has = result != BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
        biometricHardware = has
        return has
    }

    /** True only when biometric hardware exists AND the user has enrolled a fingerprint/face. */
    fun hasEnrolledBiometric(context: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (enrolledAt != 0L && now - enrolledAt < ENROLLED_TTL_MS) return enrolledValue
        val ok = BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK
        ) == BiometricManager.BIOMETRIC_SUCCESS
        enrolledValue = ok
        enrolledAt = now
        return ok
    }

    fun hasFrontCamera(context: Context): Boolean {
        frontCamera?.let { return it }
        val has = if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)) {
            true
        } else {
            try {
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                cm.cameraIdList.any { id ->
                    cm.getCameraCharacteristics(id)[CameraCharacteristics.LENS_FACING] ==
                        CameraCharacteristics.LENS_FACING_FRONT
                }
            } catch (_: Exception) {
                false
            }
        }
        frontCamera = has
        return has
    }

    fun hasMicrophone(context: Context): Boolean {
        microphone?.let { return it }
        val has = context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
        microphone = has
        return has
    }
}
