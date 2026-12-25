package com.chessgm.overlay.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.chessgm.overlay.engine.ChessBoard

/**
 * Bàn cờ 2D siêu nhẹ cho Chế độ Demo offline (vẽ bằng Canvas + ký tự Unicode quân cờ, không cần ảnh nặng).
 */
class DemoChessBoardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val board = ChessBoard.fromFen(ChessBoard.START_FEN)
    private var flipped = false

    private val lightSquarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#354656")
    }
    private val darkSquarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1D2833")
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#475B6E")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val whitePiecePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F8FAFC")
        textAlign = Paint.Align.CENTER
    }
    private val blackPiecePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0B0F14")
        textAlign = Paint.Align.CENTER
    }
    private val whiteOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        textAlign = Paint.Align.CENTER
    }
    private val coordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 203, 213, 225)
    }

    private val textBounds = Rect()
    private val boardRect = RectF()

    fun setFen(fen: String) {
        board.loadFen(fen)
        invalidate()
    }

    fun setFlipped(isBlackPerspective: Boolean) {
        flipped = isBlackPerspective
        invalidate()
    }

    fun getBoardRect(): RectF = RectF(boardRect)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val size = if (h > 0) minOf(w, h) else w
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        val left = (width - size) / 2f
        val top = (height - size) / 2f
        boardRect.set(left, top, left + size, top + size)
        val cell = size / 8f

        whitePiecePaint.textSize = cell * 0.72f
        blackPiecePaint.textSize = cell * 0.72f
        whiteOutlinePaint.textSize = cell * 0.72f
        coordPaint.textSize = cell * 0.22f

        for (drawRow in 0 until 8) {
            for (drawCol in 0 until 8) {
                val x = left + drawCol * cell
                val y = top + drawRow * cell
                val isLight = (drawRow + drawCol) % 2 == 0
                canvas.drawRect(x, y, x + cell, y + cell, if (isLight) lightSquarePaint else darkSquarePaint)

                val rank = if (flipped) 7 - drawRow else drawRow
                val file = if (flipped) 7 - drawCol else drawCol
                val piece = board.squares[rank * 8 + file]
                if (piece != ChessBoard.EMPTY) {
                    val glyph = unicodeGlyph(piece)
                    whitePiecePaint.getTextBounds(glyph, 0, glyph.length, textBounds)
                    val cx = x + cell / 2f
                    val cy = y + cell / 2f - textBounds.exactCenterY()
                    if (ChessBoard.isWhitePiece(piece)) {
                        canvas.drawText(glyph, cx, cy, whitePiecePaint)
                    } else {
                        canvas.drawText(glyph, cx, cy, whiteOutlinePaint)
                        canvas.drawText(glyph, cx, cy, blackPiecePaint)
                    }
                }

                // Ký hiệu tọa độ cột / hàng gọn nhẹ
                if (drawCol == 0) {
                    val rankLabel = ('8' - rank).toString()
                    canvas.drawText(rankLabel, x + 3f, y + coordPaint.textSize + 2f, coordPaint)
                }
                if (drawRow == 7) {
                    val fileLabel = ('a' + file).toString()
                    canvas.drawText(fileLabel, x + cell - coordPaint.textSize * 0.85f, y + cell - 4f, coordPaint)
                }
            }
        }
        canvas.drawRect(boardRect, borderPaint)
    }

    private fun unicodeGlyph(p: Char): String = when (p) {
        'K' -> "\u265A"; 'Q' -> "\u265B"; 'R' -> "\u265C"
        'B' -> "\u265D"; 'N' -> "\u265E"; 'P' -> "\u265F"
        'k' -> "\u265A"; 'q' -> "\u265B"; 'r' -> "\u265C"
        'b' -> "\u265D"; 'n' -> "\u265E"; 'p' -> "\u265F"
        else -> ""
    }
}
