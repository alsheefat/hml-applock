package com.hmlai.applock

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import org.json.JSONArray
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

enum class LockMethod(val id: String, val label: String, val iconRes: Int) {
    FINGERPRINT("fingerprint", "Fingerprint", R.drawable.ic_logo_fingerprint),
    PIN("pin", "PIN", R.drawable.ic_method_pin),
    PATTERN("pattern", "Pattern", R.drawable.ic_method_pattern),
    PASSWORD("password", "Password", R.drawable.ic_method_password),
    FACE("face", "Face Lock", R.drawable.ic_method_face),
    EYE("eye", "Eye Lock", R.drawable.ic_method_eye),
    VOICE("voice", "Voice Lock", R.drawable.ic_method_voice);

    companion object {
        fun fromId(id: String?): LockMethod? = entries.firstOrNull { it.id == id }
    }
}

enum class LogoPreset(
    val aliasClass: String,
    val title: String,
    val subtitle: String,
    val previewRes: Int
) {
    HML_CLASSIC("com.hmlai.applock.LauncherHml", "HML Classic", "Original HML logo", R.mipmap.ic_launcher),
    NEON_SHIELD("com.hmlai.applock.LauncherCyber", "Neon Shield", "GenZ cyber glass lock", R.drawable.ic_logo_cyber),
    DISGUISE_CALC("com.hmlai.applock.LauncherCalc", "Calculator", "Stealth disguise icon", R.drawable.ic_logo_calc),
    DISGUISE_NOTES("com.hmlai.applock.LauncherNotes", "Quick Notes", "Stealth notes icon", R.drawable.ic_logo_notes),
    DISGUISE_CLOCK("com.hmlai.applock.LauncherClock", "World Clock", "Stealth clock icon", R.drawable.ic_logo_clock);

    companion object {
        fun fromAlias(alias: String?): LogoPreset =
            entries.firstOrNull { it.aliasClass == alias } ?: HML_CLASSIC
    }
}

/**
 * Central encrypted-style local vault for HML Applock.
 * Stores salted SHA-256 credentials (PIN/Password/Pattern), offline biometric templates
 * (Face/Eye/Voice), locked package list, security toggles, and active session unlocks.
 */
object LockVault {
    private const val PREFS = "hml_applock_vault_v1"
    private const val KEY_LOCKED_APPS = "locked_apps"
    private const val KEY_ENABLED_METHODS = "enabled_methods"
    private const val KEY_PRIMARY_METHOD = "primary_method"
    private const val KEY_SALT = "cred_salt"
    private const val KEY_PIN_HASH = "pin_hash"
    private const val KEY_PASS_HASH = "pass_hash"
    private const val KEY_PATTERN_HASH = "pattern_hash"
    private const val KEY_FACE_TEMPLATE = "face_template"
    private const val KEY_EYE_TEMPLATE = "eye_template"
    private const val KEY_VOICE_TEMPLATE = "voice_template"
    private const val KEY_VOICE_PHRASE = "voice_phrase"
    private const val KEY_ANTI_UNINSTALL = "anti_uninstall"
    private const val KEY_HIDE_RECENTS = "hide_recents"
    private const val KEY_LOCK_SELF = "lock_self"
    private const val KEY_LOGO_ALIAS = "logo_alias"

    private val unlockedApps = ConcurrentHashMap<String, Long>()
    @Volatile var adminGuardBypassUntil: Long = 0L
        private set
    @Volatile var lockScreenVisible: Boolean = false

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun getOrCreateSalt(p: SharedPreferences): String {
        val existing = p.getString(KEY_SALT, null)
        if (!existing.isNullOrEmpty()) return existing
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val hex = bytes.joinToString("") { "%02x".format(it) }
        p.edit().putString(KEY_SALT, hex).apply()
        return hex
    }

    private fun hashCredential(salt: String, secret: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$salt::$secret".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    // --------------------------------------------------------- Setup & Methods

    fun isSetupComplete(context: Context): Boolean = getConfiguredMethods(context).isNotEmpty()

    fun getEnabledMethods(context: Context): List<LockMethod> {
        val saved = prefs(context).getStringSet(KEY_ENABLED_METHODS, emptySet()).orEmpty()
        return LockMethod.entries.filter {
            it.id in saved && isMethodEnrolled(context, it) && LockSupport.isSupported(context, it)
        }
    }

    fun getConfiguredMethods(context: Context): List<LockMethod> =
        LockMethod.entries.filter { isMethodEnrolled(context, it) && LockSupport.isSupported(context, it) }

    fun isMethodEnrolled(context: Context, method: LockMethod): Boolean {
        val p = prefs(context)
        return when (method) {
            LockMethod.FINGERPRINT -> true // Hardware sensor check is handled by BiometricPrompt
            LockMethod.PIN -> !p.getString(KEY_PIN_HASH, null).isNullOrEmpty()
            LockMethod.PASSWORD -> !p.getString(KEY_PASS_HASH, null).isNullOrEmpty()
            LockMethod.PATTERN -> !p.getString(KEY_PATTERN_HASH, null).isNullOrEmpty()
            LockMethod.FACE -> !p.getString(KEY_FACE_TEMPLATE, null).isNullOrEmpty()
            LockMethod.EYE -> !p.getString(KEY_EYE_TEMPLATE, null).isNullOrEmpty()
            LockMethod.VOICE -> !p.getString(KEY_VOICE_TEMPLATE, null).isNullOrEmpty()
        }
    }

    fun isMethodEnabled(context: Context, method: LockMethod): Boolean {
        val saved = prefs(context).getStringSet(KEY_ENABLED_METHODS, emptySet()).orEmpty()
        return method.id in saved && isMethodEnrolled(context, method)
    }

    fun setMethodEnabled(context: Context, method: LockMethod, enabled: Boolean) {
        val p = prefs(context)
        val set = p.getStringSet(KEY_ENABLED_METHODS, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (enabled) set.add(method.id) else set.remove(method.id)
        p.edit().putStringSet(KEY_ENABLED_METHODS, set).apply()
    }

    fun getPrimaryMethod(context: Context): LockMethod {
        val enabled = getEnabledMethods(context)
        val preferred = LockMethod.fromId(prefs(context).getString(KEY_PRIMARY_METHOD, null))
        if (preferred != null && preferred in enabled) return preferred
        return enabled.firstOrNull() ?: LockMethod.PIN
    }

    fun setPrimaryMethod(context: Context, method: LockMethod) {
        prefs(context).edit().putString(KEY_PRIMARY_METHOD, method.id).apply()
    }

    // --------------------------------------------------------- Credentials

    fun savePin(context: Context, pin: String) {
        val p = prefs(context)
        val hash = hashCredential(getOrCreateSalt(p), pin)
        p.edit().putString(KEY_PIN_HASH, hash).apply()
        setMethodEnabled(context, LockMethod.PIN, true)
    }

    fun verifyPin(context: Context, pin: String): Boolean {
        val p = prefs(context)
        val stored = p.getString(KEY_PIN_HASH, null) ?: return false
        return stored == hashCredential(getOrCreateSalt(p), pin)
    }

    fun savePassword(context: Context, password: String) {
        val p = prefs(context)
        val hash = hashCredential(getOrCreateSalt(p), password)
        p.edit().putString(KEY_PASS_HASH, hash).apply()
        setMethodEnabled(context, LockMethod.PASSWORD, true)
    }

    fun verifyPassword(context: Context, password: String): Boolean {
        val p = prefs(context)
        val stored = p.getString(KEY_PASS_HASH, null) ?: return false
        return stored == hashCredential(getOrCreateSalt(p), password)
    }

    fun savePattern(context: Context, patternCode: String) {
        val p = prefs(context)
        val hash = hashCredential(getOrCreateSalt(p), patternCode)
        p.edit().putString(KEY_PATTERN_HASH, hash).apply()
        setMethodEnabled(context, LockMethod.PATTERN, true)
    }

    fun verifyPattern(context: Context, patternCode: String): Boolean {
        val p = prefs(context)
        val stored = p.getString(KEY_PATTERN_HASH, null) ?: return false
        return stored == hashCredential(getOrCreateSalt(p), patternCode)
    }

    fun saveFloatTemplate(context: Context, method: LockMethod, template: FloatArray, extraPhrase: String = "") {
        val key = when (method) {
            LockMethod.FACE -> KEY_FACE_TEMPLATE
            LockMethod.EYE -> KEY_EYE_TEMPLATE
            LockMethod.VOICE -> KEY_VOICE_TEMPLATE
            else -> return
        }
        val arr = JSONArray()
        for (v in template) arr.put(v.toDouble())
        val edit = prefs(context).edit().putString(key, arr.toString())
        if (method == LockMethod.VOICE) {
            edit.putString(KEY_VOICE_PHRASE, extraPhrase.trim().lowercase())
        }
        edit.apply()
        setMethodEnabled(context, method, true)
    }

    fun getFloatTemplate(context: Context, method: LockMethod): FloatArray? {
        val key = when (method) {
            LockMethod.FACE -> KEY_FACE_TEMPLATE
            LockMethod.EYE -> KEY_EYE_TEMPLATE
            LockMethod.VOICE -> KEY_VOICE_TEMPLATE
            else -> return null
        }
        val raw = prefs(context).getString(key, null) ?: return null
        return try {
            val arr = JSONArray(raw)
            FloatArray(arr.length()) { idx -> arr.getDouble(idx).toFloat() }
        } catch (_: Exception) {
            null
        }
    }

    fun getVoicePhrase(context: Context): String =
        prefs(context).getString(KEY_VOICE_PHRASE, "") ?: ""

    // --------------------------------------------------------- Locked Apps

    fun getLockedApps(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_LOCKED_APPS, emptySet())?.toSet() ?: emptySet()

    fun isAppLocked(context: Context, pkg: String): Boolean =
        pkg in getLockedApps(context)

    fun setAppLocked(context: Context, pkg: String, locked: Boolean) {
        val p = prefs(context)
        val set = p.getStringSet(KEY_LOCKED_APPS, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (locked) set.add(pkg) else set.remove(pkg)
        p.edit().putStringSet(KEY_LOCKED_APPS, set).apply()
        if (!locked) unlockedApps.remove(pkg)
    }

    // --------------------------------------------------------- Unlock Session

    fun markUnlocked(pkg: String, durationMs: Long = 10 * 60_000L) {
        unlockedApps[pkg] = System.currentTimeMillis() + durationMs
    }

    fun isTemporarilyUnlocked(pkg: String): Boolean {
        val until = unlockedApps[pkg] ?: return false
        if (System.currentTimeMillis() > until) {
            unlockedApps.remove(pkg)
            return false
        }
        return true
    }

    fun clearAllUnlocks() {
        unlockedApps.clear()
    }

    fun grantAdminBypass(durationMs: Long = 20_000L) {
        adminGuardBypassUntil = System.currentTimeMillis() + durationMs
    }

    fun isAdminBypassActive(): Boolean = System.currentTimeMillis() < adminGuardBypassUntil

    // --------------------------------------------------------- Security Toggles

    fun isAntiUninstallEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ANTI_UNINSTALL, true)

    fun setAntiUninstallEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ANTI_UNINSTALL, enabled).apply()
    }

    fun isHideRecentsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HIDE_RECENTS, true)

    fun setHideRecentsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_HIDE_RECENTS, enabled).apply()
    }

    fun isLockSelfEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCK_SELF, true)

    fun setLockSelfEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCK_SELF, enabled).apply()
    }

    // --------------------------------------------------------- Custom Logo

    fun getActiveLogo(context: Context): LogoPreset =
        LogoPreset.fromAlias(prefs(context).getString(KEY_LOGO_ALIAS, null))

    fun applyLogoPreset(context: Context, preset: LogoPreset) {
        val pm = context.packageManager
        for (item in LogoPreset.entries) {
            val state = if (item == preset) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            pm.setComponentEnabledSetting(
                ComponentName(context, item.aliasClass),
                state,
                PackageManager.DONT_KILL_APP
            )
        }
        prefs(context).edit().putString(KEY_LOGO_ALIAS, preset.aliasClass).apply()
    }
}
