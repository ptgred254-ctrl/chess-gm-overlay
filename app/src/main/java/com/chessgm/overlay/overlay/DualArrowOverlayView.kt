package com.chessgm.overlay.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.chessgm.overlay.engine.ChessMove
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lớp phủ Canvas trong suốt vẽ đồng thời 2 mũi tên có hiệu ứng trượt mượt (ValueAnimator / Lerp):
 * 1) Mũi tên Xanh lá (nét rõ): Nước đi giống Đại kiện tướng con người nhất (Maia cục bộ).
 * 2) Mũi tên Xanh dương/Đỏ mờ (nét mảnh): Nước đi tối ưu tuyệt đối của máy (Stockfish / Alpha-Beta).
 *
 * Tối ưu cho điện thoại tầm trung: dùng Hardware Acceleration, không dùng BlurMaskFilter nặng.
 */
class DualArrowOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var boardBounds = RectF()
    private var flipped = false
    private var arrowsVisible = true
    private var showDebugBoardFrame = false

    // Mục tiêu và trạng thái nội suy (Lerp) cho 2 mũi tên
    private var maiaMove: ChessMove? = null
    private var engineMove: ChessMove? = null

    private var curMaiaFrom = PointF()
    private var curMaiaTo = PointF()
    private var startMaiaFrom = PointF()
    private var startMaiaTo = PointF()
    private var targetMaiaFrom = PointF()
    private var targetMaiaTo = PointF()

    private var curEngFrom = PointF()
    private var curEngTo = PointF()
    private var startEngFrom = PointF()
    private var startEngTo = PointF()
    private var targetEngFrom = PointF()
    private var targetEngTo = PointF()

    private var animProgress = 1f
    private var animator: ValueAnimator? = null
    private val interp = DecelerateInterpolator()

    private val density = resources.displayMetrics.density

    // Paint tái sử dụng hoàn toàn (zero allocation trong onDraw)
    private val maiaHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 6, 36, 18)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val maiaShaftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 34, 197, 94) // #22C55E - Xanh lá nét rõ
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val maiaHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 34, 197, 94)
        style = Paint.Style.FILL
    }

    private val engineShaftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(155, 56, 189, 248) // #38BDF8 - Xanh dương mờ nét mảnh
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val engineHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 56, 189, 248)
        style = Paint.Style.FILL
    }

    private val boardFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 34, 197, 94)
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }

    private val headPath = Path()

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        setWillNotDraw(false)
    }

    fun setUseEngineRedAccent(useRed: Boolean) {
        if (useRed) {
            engineShaftPaint.color = Color.argb(150, 248, 113, 113)
            engineHeadPaint.color = Color.argb(175, 248, 113, 113)
        } else {
            engineShaftPaint.color = Color.argb(155, 56, 189, 248)
            engineHeadPaint.color = Color.argb(175, 56, 189, 248)
        }
        invalidate()
    }

    fun setArrowsVisible(visible: Boolean) {
        if (arrowsVisible == visible) return
        arrowsVisible = visible
        invalidate()
    }

    fun setBoardFrame(rect: RectF, showFrame: Boolean = false) {
        boardBounds.set(rect)
        showDebugBoardFrame = showFrame
        recomputeTargetCoordinates(snapImmediate = false)
        invalidate()
    }

    fun setFlipped(isBlackPerspective: Boolean) {
        if (flipped == isBlackPerspective) return
        flipped = isBlackPerspective
        recomputeTargetCoordinates(snapImmediate = true)
        invalidate()
    }

    fun setMoves(maia: ChessMove?, engine: ChessMove?, animate: Boolean = true) {
        val hadMaia = maiaMove != null
        val hadEng = engineMove != null
        maiaMove = maia
        engineMove = engine

        if (boardBounds.isEmpty && width > 0 && height > 0) {
            boardBounds.set(0f, 0f, width.toFloat(), height.toFloat())
        }

        if (animate && (hadMaia || hadEng)) {
            startMaiaFrom.set(curMaiaFrom)
            startMaiaTo.set(curMaiaTo)
            startEngFrom.set(curEngFrom)
            startEngTo.set(curEngTo)
            recomputeTargetCoordinates(snapImmediate = false)
            startLerpAnimation()
        } else {
            recomputeTargetCoordinates(snapImmediate = true)
            invalidate()
        }
    }

    fun clearMoves() {
        maiaMove = null
        engineMove = null
        animator?.cancel()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (boardBounds.isEmpty && w > 0 && h > 0) {
            boardBounds.set(0f, 0f, w.toFloat(), h.toFloat())
        }
        recomputeTargetCoordinates(snapImmediate = true)
    }

    private fun recomputeTargetCoordinates(snapImmediate: Boolean) {
        if (boardBounds.isEmpty) return

        val m = maiaMove
        val e = engineMove
        val sameArrow = (m != null && e != null && m.from == e.from && m.to == e.to)

        if (m != null) {
            squareCenter(m.from, targetMaiaFrom)
            squareCenter(m.to, targetMaiaTo)
            if (sameArrow) {
                offsetPerpendicular(targetMaiaFrom, targetMaiaTo, -3.5f * density)
            }
            if (snapImmediate || (startMaiaFrom.x == 0f && startMaiaFrom.y == 0f)) {
                curMaiaFrom.set(targetMaiaFrom)
                curMaiaTo.set(targetMaiaTo)
                startMaiaFrom.set(targetMaiaFrom)
                startMaiaTo.set(targetMaiaTo)
            }
        }

        if (e != null) {
            squareCenter(e.from, targetEngFrom)
            squareCenter(e.to, targetEngTo)
            if (sameArrow) {
                offsetPerpendicular(targetEngFrom, targetEngTo, 3.5f * density)
            }
            if (snapImmediate || (startEngFrom.x == 0f && startEngFrom.y == 0f)) {
                curEngFrom.set(targetEngFrom)
                curEngTo.set(targetEngTo)
                startEngFrom.set(targetEngFrom)
                startEngTo.set(targetEngTo)
            }
        }
    }

    private fun startLerpAnimation() {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = interp
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                animProgress = t
                if (maiaMove != null) {
                    curMaiaFrom.set(lerp(startMaiaFrom.x, targetMaiaFrom.x, t), lerp(startMaiaFrom.y, targetMaiaFrom.y, t))
                    curMaiaTo.set(lerp(startMaiaTo.x, targetMaiaTo.x, t), lerp(startMaiaTo.y, targetMaiaTo.y, t))
                }
                if (engineMove != null) {
                    curEngFrom.set(lerp(startEngFrom.x, targetEngFrom.x, t), lerp(startEngFrom.y, targetEngFrom.y, t))
                    curEngTo.set(lerp(startEngTo.x, targetEngTo.x, t), lerp(startEngTo.y, targetEngTo.y, t))
                }
                invalidate()
            }
            start()
        }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun squareCenter(square: Int, out: PointF) {
        val file = square % 8
        val rank = square / 8
        val drawCol = if (flipped) 7 - file else file
        val drawRow = if (flipped) 7 - rank else rank
        val cellW = boardBounds.width() / 8f
        val cellH = boardBounds.height() / 8f
        out.set(
            boardBounds.left + (drawCol + 0.5f) * cellW,
            boardBounds.top + (drawRow + 0.5f) * cellH
        )
    }

    private fun offsetPerpendicular(p1: PointF, p2: PointF, amount: Float) {
        val dx = p2.x - p1.x
        val dy = p2.y - p1.y
        val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 1f) return
        val nx = -dy / len * amount
        val ny = dx / len * amount
        p1.offset(nx, ny)
        p2.offset(nx, ny)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!arrowsVisible || boardBounds.isEmpty) return

        if (showDebugBoardFrame) {
            canvas.drawRoundRect(boardBounds, 4f * density, 4f * density, boardFramePaint)
        }

        val cellSize = minOf(boardBounds.width(), boardBounds.height()) / 8f

        // 1) Vẽ mũi tên Engine (Xanh dương/Đỏ mờ, nét mảnh) trước để mũi tên Xanh lá nổi bật bên trên
        if (engineMove != null) {
            val shaftW = (cellSize * 0.14f).coerceIn(3f * density, 9f * density)
            val headLen = (cellSize * 0.42f).coerceIn(10f * density, 24f * density)
            engineShaftPaint.strokeWidth = shaftW
            drawArrow(canvas, curEngFrom, curEngTo, engineShaftPaint, engineHeadPaint, null, headLen)
        }

        // 2) Vẽ mũi tên Maia (Xanh lá nét rõ, có viền mảnh tương phản)
        if (maiaMove != null) {
            val shaftW = (cellSize * 0.21f).coerceIn(5f * density, 13f * density)
            val headLen = (cellSize * 0.48f).coerceIn(13f * density, 28f * density)
            maiaShaftPaint.strokeWidth = shaftW
            maiaHaloPaint.strokeWidth = shaftW + 3f * density
            drawArrow(canvas, curMaiaFrom, curMaiaTo, maiaShaftPaint, maiaHeadPaint, maiaHaloPaint, headLen)
        }
    }

    private fun drawArrow(
        canvas: Canvas,
        from: PointF,
        to: PointF,
        shaftPaint: Paint,
        headPaint: Paint,
        haloPaint: Paint?,
        headLen: Float
    ) {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (dist < 4f) return

        val angle = atan2(dy.toDouble(), dx.toDouble())
        val cosA = cos(angle).toFloat()
        val sinA = sin(angle).toFloat()

        val shaftEndX = to.x - cosA * (headLen * 0.72f)
        val shaftEndY = to.y - sinA * (headLen * 0.72f)

        // Đường thân mũi tên
        if (haloPaint != null) {
            canvas.drawLine(from.x, from.y, shaftEndX, shaftEndY, haloPaint)
        }
        canvas.drawLine(from.x, from.y, shaftEndX, shaftEndY, shaftPaint)

        // Đầu mũi tên tam giác sắc nét
        val headAngle = Math.toRadians(28.0)
        val x1 = to.x - (headLen * cos(angle - headAngle)).toFloat()
        val y1 = to.y - (headLen * sin(angle - headAngle)).toFloat()
        val x2 = to.x - (headLen * cos(angle + headAngle)).toFloat()
        val y2 = to.y - (headLen * sin(angle + headAngle)).toFloat()

        headPath.reset()
        headPath.moveTo(to.x, to.y)
        headPath.lineTo(x1, y1)
        headPath.lineTo(x2, y2)
        headPath.close()
        canvas.drawPath(headPath, headPaint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
