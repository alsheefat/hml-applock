package com.hmlai.applock

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/** Small shared animation helpers so every screen feels the same. */
object Fx {

    /** Set on low-RAM phones: keeps press/shake feedback but skips decorative entrances. */
    @Volatile
    var lite = false

    /** Press-down squish with a soft bounce back. Clicks still go through normally. */
    @SuppressLint("ClickableViewAccessibility")
    fun pressable(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80L)
                        .setInterpolator(DecelerateInterpolator()).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(170L)
                        .setInterpolator(OvershootInterpolator(2f)).start()
            }
            false
        }
    }

    /** Fade + slide up entrance. */
    fun enter(view: View, delayMs: Long = 0L, dyDp: Float = 18f) {
        if (lite) {
            view.alpha = 1f
            view.translationY = 0f
            return
        }
        val dy = dyDp * view.resources.displayMetrics.density
        view.alpha = 0f
        view.translationY = dy
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(280L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .start()
    }

    /** Horizontal shake used for wrong PIN / pattern / password. */
    fun shake(view: View) {
        val d = view.resources.displayMetrics.density
        ObjectAnimator.ofFloat(
            view, View.TRANSLATION_X,
            0f, -14f * d, 14f * d, -10f * d, 10f * d, -5f * d, 5f * d, 0f
        ).setDuration(360L).start()
    }

    /** Changes text with a soft fade instead of snapping. */
    fun swapText(view: android.widget.TextView, text: CharSequence) {
        if (view.text.toString() == text.toString()) return
        view.animate().cancel()
        view.text = text
        view.alpha = 0.35f
        view.animate().alpha(1f).setDuration(220L).start()
    }

    /** Pop-in with overshoot (PIN dots, icons). */
    fun pop(view: View) {
        view.scaleX = 0.5f
        view.scaleY = 0.5f
        view.animate().scaleX(1f).scaleY(1f).setDuration(220L)
            .setInterpolator(OvershootInterpolator(3f)).start()
    }
}
