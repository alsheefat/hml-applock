package com.hmlai.applock

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * Lightweight 3x3 GenZ neon-glass pattern lock view.
 * Emits a digit string such as "01258" when the user lifts their finger.
 */
class PatternLockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onPatternComplete: ((String) -> Unit)? = null

    private val selected = mutableListOf<Int>()
    private var fingerX = -1f
    private var fingerY = -1f
    private var isDrawing = false
    private var errorMode = false

    private val centersX = FloatArray(9)
    private val centersY = FloatArray(9)
    private var hitRadius = 48f
    private val mainHandler = Handler(Looper.getMainLooper())

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#38BDF8")
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 24f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#33248CFF")
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.parseColor("#4D93C5FD")
    }
    private val dotIdlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#94A3B8")
    }
    private val dotActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#38BDF8")
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#3338BDF8")
    }
    private val linePath = Path()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val size = minOf(w, h).toFloat()
        val pad = size * 0.16f
        val step = (size - 2f * pad) / 2f
        val offsetX = (w - size) / 2f + pad
        val offsetY = (h - size) / 2f + pad
        hitRadius = step * 0.34f
        for (row in 0 until 3) {
            for (col in 0 until 3) {
                val idx = row * 3 + col
                centersX[idx] = offsetX + col * step
                centersY[idx] = offsetY + row * step
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val activeColor = if (errorMode) Color.parseColor("#FB7185") else Color.parseColor("#38BDF8")
        val glowColor = if (errorMode) Color.parseColor("#33FB7185") else Color.parseColor("#33248CFF")
        linePaint.color = activeColor
        dotActivePaint.color = activeColor
        glowPaint.color = glowColor
        haloPaint.color = glowColor

        if (selected.isNotEmpty()) {
            linePath.reset()
            val first = selected[0]
            linePath.moveTo(centersX[first], centersY[first])
            for (i in 1 until selected.size) {
                val idx = selected[i]
                linePath.lineTo(centersX[idx], centersY[idx])
            }
            if (isDrawing && fingerX >= 0f && fingerY >= 0f) {
                linePath.lineTo(fingerX, fingerY)
            }
            canvas.drawPath(linePath, glowPaint)
            canvas.drawPath(linePath, linePaint)
        }

        for (i in 0 until 9) {
            val cx = centersX[i]
            val cy = centersY[i]
            val isHit = i in selected
            if (isHit) {
                canvas.drawCircle(cx, cy, hitRadius * 0.62f, haloPaint)
                canvas.drawCircle(cx, cy, hitRadius * 0.30f, dotActivePaint)
                ringPaint.color = activeColor
                canvas.drawCircle(cx, cy, hitRadius * 0.62f, ringPaint)
            } else {
                ringPaint.color = Color.parseColor("#3D93C5FD")
                canvas.drawCircle(cx, cy, hitRadius * 0.45f, ringPaint)
                canvas.drawCircle(cx, cy, hitRadius * 0.16f, dotIdlePaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mainHandler.removeCallbacksAndMessages(null)
                errorMode = false
                selected.clear()
                isDrawing = true
                fingerX = event.x
                fingerY = event.y
                checkHit(event.x, event.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                fingerX = event.x
                fingerY = event.y
                checkHit(event.x, event.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDrawing = false
                fingerX = -1f
                fingerY = -1f
                if (selected.isNotEmpty()) {
                    val code = selected.joinToString("")
                    invalidate()
                    onPatternComplete?.invoke(code)
                } else {
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun checkHit(x: Float, y: Float) {
        for (i in 0 until 9) {
            if (i in selected) continue
            if (hypot((x - centersX[i]).toDouble(), (y - centersY[i]).toDouble()) <= hitRadius) {
                // Auto-include intermediate skipped dot on straight segments (standard Android behavior)
                if (selected.isNotEmpty()) {
                    val prev = selected.last()
                    val mid = middleDot(prev, i)
                    if (mid != -1 && mid !in selected) {
                        selected.add(mid)
                    }
                }
                selected.add(i)
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
        }
    }

    private fun middleDot(a: Int, b: Int): Int {
        val ar = a / 3
        val ac = a % 3
        val br = b / 3
        val bc = b % 3
        if ((ar + br) % 2 == 0 && (ac + bc) % 2 == 0) {
            val mr = (ar + br) / 2
            val mc = (ac + bc) / 2
            val mid = mr * 3 + mc
            if (mid != a && mid != b) return mid
        }
        return -1
    }

    fun showErrorAndReset() {
        errorMode = true
        invalidate()
        mainHandler.postDelayed({
            errorMode = false
            selected.clear()
            invalidate()
        }, 650)
    }

    fun reset() {
        errorMode = false
        selected.clear()
        invalidate()
    }
}
