package com.hmlai.applock

import android.app.Activity
import android.app.ProgressDialog
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** HML Agent-style update popup: quiet on startup, explicit when the user taps Check. */
object UpdateUi {

    private const val PREFS = "hml_applock_updates"
    private const val KEY_LAST_PROMPT = "last_prompt_build"
    private const val AUTO_CHECK_GAP_MS = 10 * 60_000L

    private var promptShowing = false
    private var checking = false
    private var lastAutoCheckAt = 0L

    /**
     * Call from onResume: only shows a dialog when a newer build exists. Throttled so
     * returning from Settings does not hit the network every single time.
     */
    fun checkOnStart(activity: Activity) {
        if (promptShowing || checking) return
        val now = SystemClock.elapsedRealtime()
        if (lastAutoCheckAt != 0L && now - lastAutoCheckAt < AUTO_CHECK_GAP_MS) return
        lastAutoCheckAt = now
        checking = true
        UpdateManager.checkForUpdate { info, _ ->
            checking = false
            if (info != null && !activity.isFinishing && !activity.isDestroyed) {
                showPrompt(activity, info, force = false)
            }
        }
    }

    /** User asked for a check: always answer and show the prompt if an update exists. */
    fun checkNow(activity: Activity, onAnswer: (String) -> Unit) {
        UpdateManager.checkForUpdate { info, error ->
            when {
                info != null -> {
                    onAnswer("A newer build is available: ${info.buildNumber}.")
                    if (!activity.isFinishing) showPrompt(activity, info, force = true)
                }
                error != null -> onAnswer(error)
                else -> onAnswer("You are on the latest build (${BuildConfig.BUILD_NUMBER}).")
            }
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun alreadyPrompted(context: Context, build: Int): Boolean =
        prefs(context).getInt(KEY_LAST_PROMPT, 0) >= build

    private fun markPrompted(context: Context, build: Int) {
        prefs(context).edit().putInt(KEY_LAST_PROMPT, build).apply()
    }

    private fun showPrompt(activity: Activity, info: UpdateManager.UpdateInfo, force: Boolean) {
        if (promptShowing || (!force && alreadyPrompted(activity, info.buildNumber))) return
        promptShowing = true
        markPrompted(activity, info.buildNumber)

        MaterialAlertDialogBuilder(activity)
            .setTitle("Update available")
            .setMessage(
                "HML Applock build ${info.buildNumber} is ready to install. " +
                    "Your settings and locks will be kept."
            )
            .setPositiveButton("Update now") { _, _ -> startDownload(activity, info) }
            .setNegativeButton("Later", null)
            .setOnCancelListener { promptShowing = false }
            .setOnDismissListener { promptShowing = false }
            .show()
    }

    private fun startDownload(activity: Activity, info: UpdateManager.UpdateInfo) {
        val progress = ProgressDialog(activity).apply {
            setMessage("Downloading build ${info.buildNumber}...")
            isIndeterminate = true
            setCancelable(false)
            show()
        }
        UpdateManager.downloadAndInstall(activity, info) { status ->
            if (activity.isFinishing) return@downloadAndInstall
            progress.setMessage(status)
            if (status.startsWith("Update failed") || status.startsWith("Allow") ||
                status.startsWith("Installing")
            ) {
                progress.dismiss()
            }
        }
    }
}
