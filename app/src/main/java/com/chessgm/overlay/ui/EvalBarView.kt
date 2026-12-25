package com.chessgm.overlay.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.tanh

/**
 * Thanh đánh giá thế cờ (Eval Bar) trượt mượt theo giá trị centipawn (góc nhìn Trắng).
 */
class EvalBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var whiteRatio = 0.5f
    private var animator: ValueAnimator? = null
    private val rect = RectF()

    private val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A3441")
    }
    private val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
    }
    private val centerLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22C55E")
        strokeWidth = 3f
    }

    fun setEvalCpWhite(cpWhite: Int, animate: Boolean = true) {
        // Ánh xạ phi tuyến mượt bằng tanh: +300cp ≈ 75%, +600cp ≈ 91%
        val target = (0.5 + 0.48 * tanh(cpWhite / 420.0)).toFloat().coerceIn(0.04f, 0.96f)
        if (!animate) {
            whiteRatio = target
            invalidate()
            return
        }
        animator?.cancel()
        val start = whiteRatio
        animator = ValueAnimator.ofFloat(start, target).apply {
            duration = 280L
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                whiteRatio = va.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = h / 2f

        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, radius, radius, blackPaint)

        val splitX = w * whiteRatio
        rect.set(0f, 0f, splitX, h)
        canvas.drawRoundRect(rect, radius, radius, whitePaint)

        canvas.drawLine(w / 2f, 0f, w / 2f, h, centerLinePaint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
