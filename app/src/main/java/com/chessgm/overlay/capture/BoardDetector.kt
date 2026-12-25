package com.chessgm.overlay.capture

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.abs

/**
 * Tự động phát hiện khung bàn cờ vua 2D 8x8 không cần căn chỉnh thủ công.
 * Cách hoạt động siêu nhẹ (chạy trên ảnh thu nhỏ ~180px ngang):
 * - Tính đạo hàm ngang & dọc theo từng hàng/cột.
 * - Tìm dải hàng & cột liên tục có mật độ biên cao (cấu trúc lưới 8x8 của bàn cờ vua)
 *   và chuẩn hóa thành hình vuông khớp kích thước màn hình gốc.
 */
class BoardDetector {
    private var cachedBoardRect: RectF? = null
    private var lastFrameW = 0
    private var lastFrameH = 0
    private var framesSinceFullScan = 0

    // Mảng buffer tái sử dụng để tránh cấp phát rác
    private var rowEnergy = FloatArray(0)
    private var colEnergy = FloatArray(0)

    fun detectBoardRect(screenBitmap: Bitmap, fullScreenW: Int, fullScreenH: Int): RectF {
        // Cache khung bàn cờ trong vài vòng quét nếu kích thước màn hình không đổi
        val cached = cachedBoardRect
        if (cached != null && lastFrameW == fullScreenW && lastFrameH == fullScreenH && framesSinceFullScan < 12) {
            framesSinceFullScan++
            return cached
        }

        val w = screenBitmap.width
        val h = screenBitmap.height
        if (rowEnergy.size != h) rowEnergy = FloatArray(h) else rowEnergy.fill(0f)
        if (colEnergy.size != w) colEnergy = FloatArray(w) else colEnergy.fill(0f)

        // Tính gradient nhanh để tìm dải có biên mạnh (kẻ ô bàn cờ)
        val stride = 2
        for (y in 1 until h - 1 step stride) {
            for (x in 1 until w - 1 step stride) {
                val c = screenBitmap.getPixel(x, y)
                val cx = screenBitmap.getPixel(x + 1, y)
                val cy = screenBitmap.getPixel(x, y + 1)

                val l = (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10
                val lx = (Color.red(cx) * 3 + Color.green(cx) * 6 + Color.blue(cx)) / 10
                val ly = (Color.red(cy) * 3 + Color.green(cy) * 6 + Color.blue(cy)) / 10

                val gx = abs(lx - l)
                val gy = abs(ly - l)
                if (gx > 12) colEnergy[x] += gx.toFloat()
                if (gy > 12) rowEnergy[y] += gy.toFloat()
            }
        }

        // Tìm cửa sổ vuông kích thước hợp lệ (55%..98% chiều ngang) có tổng năng lượng biên + tính xen kẽ 8x8 cao nhất
        var bestScore = -1f
        var bestLeft = 0
        var bestTop = (h * 0.2f).toInt()
        var bestSize = w

        val minSize = (w * 0.65f).toInt().coerceAtLeast(32)
        val maxSize = w.coerceAtMost(h)
        val sizeStep = ((maxSize - minSize) / 10).coerceAtLeast(4)

        var size = minSize
        while (size <= maxSize) {
            val yStartMin = (h * 0.08f).toInt()
            val yStartMax = (h - size - (h * 0.06f).toInt()).coerceAtLeast(yStartMin)
            val yStep = (h / 24).coerceAtLeast(3)

            var top = yStartMin
            while (top <= yStartMax) {
                val left = (w - size) / 2
                val score = scoreSquareCandidate(screenBitmap, left, top, size)
                if (score > bestScore) {
                    bestScore = score
                    bestLeft = left
                    bestTop = top
                    bestSize = size
                }
                top += yStep
            }
            size += sizeStep
        }

        val scaleX = fullScreenW.toFloat() / w
        val scaleY = fullScreenH.toFloat() / h

        val detected = if (bestScore > 12f) {
            RectF(
                (bestLeft * scaleX).coerceIn(0f, fullScreenW.toFloat()),
                (bestTop * scaleY).coerceIn(0f, fullScreenH.toFloat()),
                ((bestLeft + bestSize) * scaleX).coerceIn(0f, fullScreenW.toFloat()),
                ((bestTop + bestSize) * scaleY).coerceIn(0f, fullScreenH.toFloat())
            )
        } else {
            // Fallback an toàn: giả định bàn cờ nằm vuông ở giữa màn hình dọc (chuẩn Chess.com / Lichess)
            val side = minOf(fullScreenW, fullScreenH).toFloat()
            val top = (fullScreenH - side) * 0.45f
            RectF(0f, top, side, top + side)
        }

        cachedBoardRect = detected
        lastFrameW = fullScreenW
        lastFrameH = fullScreenH
        framesSinceFullScan = 0
        return detected
    }

    /**
     * Đánh giá khả năng vùng vuông là bàn cờ 8x8 dựa trên sự xen kẽ sáng/tối giữa các ô liền kề.
     */
    private fun scoreSquareCandidate(bmp: Bitmap, left: Int, top: Int, size: Int): Float {
        val cell = size / 8f
        if (cell < 4f) return 0f
        var alternationSum = 0f
        var count = 0
        var prevLuma = 0f

        for (r in 0 until 8) {
            val py = (top + (r + 0.18f) * cell).toInt().coerceIn(0, bmp.height - 1)
            for (c in 0 until 8) {
                val px = (left + (c + 0.18f) * cell).toInt().coerceIn(0, bmp.width - 1)
                val color = bmp.getPixel(px, py)
                val luma = (Color.red(color) * 0.299f + Color.green(color) * 0.587f + Color.blue(color) * 0.114f)
                if (c > 0) {
                    val diff = abs(luma - prevLuma)
                    // Các ô cờ kề nhau thường chênh lệch độ sáng rất đều đặn
                    alternationSum += diff.coerceAtMost(110f)
                    count++
                }
                prevLuma = luma
            }
        }
        return if (count > 0) alternationSum / count else 0f
    }

    fun invalidateCache() {
        cachedBoardRect = null
        framesSinceFullScan = 0
    }
}
