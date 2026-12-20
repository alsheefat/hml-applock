package com.hmlai.applock

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.util.Log
import android.widget.Toast
import java.io.File
import kotlin.system.exitProcess

/**
 * Catches any crash, saves the stack trace and shows it on a readable "crash screen"
 * (own process, so it still works when the main app is broken). The report can be copied
 * and sent to get the exact bug fixed instead of guessing.
 */
object CrashReporter {

    private const val FILE = "last_crash.txt"
    private const val MAX_CHARS = 24_000

    fun install(app: Application) {
        // The crash screen runs in its own process; never hook it, so it can't loop.
        if (processName(app).endsWith(":crash")) return

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val report = buildReport(thread, throwable)
                File(app.filesDir, FILE).writeText(report)
                val intent = Intent(app, CrashActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    putExtra(CrashActivity.EXTRA_REPORT, report)
                }
                app.startActivity(intent)
            } catch (_: Throwable) {
                // Nothing more we can do; fall through and end the process.
            }
            Process.killProcess(Process.myPid())
            exitProcess(10)
        }
    }

    /** A crash saved earlier that the user has not seen yet (e.g. crash in a background service). */
    fun readPending(context: Context): String? {
        return try {
            val f = File(context.filesDir, FILE)
            if (f.exists()) f.readText().takeIf { it.isNotBlank() } else null
        } catch (_: Exception) {
            null
        }
    }

    fun clear(context: Context) {
        try {
            File(context.filesDir, FILE).delete()
        } catch (_: Exception) {
        }
    }

    fun copy(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("HML Applock crash report", text))
        Toast.makeText(context, "Error copied", Toast.LENGTH_SHORT).show()
    }

    private fun buildReport(thread: Thread, throwable: Throwable): String {
        val header = buildString {
            append("HML Applock build ").append(BuildConfig.BUILD_NUMBER).append('\n')
            append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            append(" | Android ").append(Build.VERSION.RELEASE)
            append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            append("Thread: ").append(thread.name).append("\n\n")
        }
        val trace = Log.getStackTraceString(throwable)
        return (header + trace).take(MAX_CHARS)
    }

    private fun processName(app: Application): String {
        return try {
            if (Build.VERSION.SDK_INT >= 28) {
                Application.getProcessName()
            } else {
                File("/proc/self/cmdline").readText().trim { it <= ' ' || it == '\u0000' }
            }
        } catch (_: Throwable) {
            ""
        }
    }
}
