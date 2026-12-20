package com.hmlai.applock

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Plain framework UI on purpose (no theme / layout / library dependencies) so it can still
 * show up when the rest of the app is the thing that is broken. Runs in the ":crash" process.
 */
class CrashActivity : Activity() {

    companion object {
        const val EXTRA_REPORT = "report"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val report = intent.getStringExtra(EXTRA_REPORT)
            ?: CrashReporter.readPending(this)
            ?: "No crash report found."
        // Shown now, so don't show it again as a dialog on the next normal launch.
        CrashReporter.clear(this)

        val d = resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()

        val title = TextView(this).apply {
            text = "HML Applock crashed"
            textSize = 22f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        }
        val hint = TextView(this).apply {
            text = "Tap Copy and send the error text so it can be fixed."
            textSize = 13f
            setTextColor(Color.parseColor("#B8C4D6"))
            setPadding(0, px(6), 0, px(12))
        }
        val body = TextView(this).apply {
            text = report
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#D7E3F5"))
            setTextIsSelectable(true)
            setPadding(px(12), px(12), px(12), px(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#141B2B"))
                cornerRadius = 14f * d
            }
        }
        val scroll = ScrollView(this).apply { addView(body) }

        fun button(label: String, accent: Boolean, onClick: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(12), px(12), px(12), px(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (accent) "#248CFF" else "#26334D"))
                cornerRadius = 999f
            }
            setOnClickListener { onClick() }
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(12), 0, 0)
        }
        fun addButton(b: View) {
            buttons.addView(
                b,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = px(8)
                }
            )
        }
        addButton(button("Copy", true) { CrashReporter.copy(this, report) })
        addButton(button("Share", false) {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, report)
            }
            startActivity(Intent.createChooser(send, "Send error"))
        })
        addButton(button("Restart", false) {
            packageManager.getLaunchIntentForPackage(packageName)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                startActivity(it)
            }
            finish()
        })

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B101B"))
            setPadding(px(18), px(36), px(18), px(18))
            addView(title)
            addView(hint)
            addView(scroll, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            ))
            addView(buttons)
        }
        setContentView(root)
    }
}
