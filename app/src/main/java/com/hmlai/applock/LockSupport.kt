package com.hmlai.applock

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.biometric.BiometricManager

/**
 * Device capability gate: only offer lock methods the hardware actually supports.
 * PIN / Password / Pattern work everywhere. Camera methods need a front camera,
 * Voice needs a microphone, Fingerprint needs biometric hardware.
 */
object LockSupport {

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
        val result = BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK
        )
        // NO_HARDWARE means no sensor. NONE_ENROLLED means hardware exists (user can enroll in system).
        return result != BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
    }

    /** True only when biometric hardware exists AND the user has enrolled a fingerprint/face. */
    fun hasEnrolledBiometric(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK
        ) == BiometricManager.BIOMETRIC_SUCCESS

    fun hasFrontCamera(context: Context): Boolean {
        // Front camera declared in features
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)) return true
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            cm.cameraIdList.any { id ->
                cm.getCameraCharacteristics(id)[CameraCharacteristics.LENS_FACING] ==
                    CameraCharacteristics.LENS_FACING_FRONT
            }
        } catch (_: Exception) {
            false
        }
    }

    fun hasMicrophone(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
}
