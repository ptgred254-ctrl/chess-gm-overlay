package com.chessgm.overlay.capture

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

/**
 * Pipeline tiết kiệm tài nguyên (Zero-waste Pipeline) + Temporal Smoothing:
 * - Thu nhỏ vùng bàn cờ xuống lưới 32x32 (1.024 điểm ảnh trong mảng Int cố định, không cấp phát rác).
 * - Chỉ cho phép chạy TFLite / Maia / Stockfish khi bàn cờ THỰC SỰ thay đổi và giữ ổn định ~0.5 giây.
 */
class FrameChangeDetector(
    private val changeThreshold: Float = 0.032f,   // Ngưỡng khác biệt so với thế cờ đã phân tích
    private val stabilityThreshold: Float = 0.012f, // Ngưỡng coi là bàn cờ đã đứng yên
    private val stabilityHoldMs: Long = 500L       // Giữ ổn định ~0.5s (Temporal Smoothing)
) {
    private val grid = 32
    private val sampleCount = grid * grid
    private val currentLuma = IntArray(sampleCount)
    private val previousSampleLuma = IntArray(sampleCount)
    private val lastAnalyzedLuma = IntArray(sampleCount)

    private var hasPreviousSample = false
    private var hasAnalyzed = false
    private var pendingChange = false
    private var stableSinceMs = 0L

    data class DetectionVerdict(
        val shouldRunAi: Boolean,
        val deltaFromLastAnalyzed: Float,
        val deltaFromPrevFrame: Float,
        val isStabilizing: Boolean
    )

    fun evaluateFrame(boardBitmap384: Bitmap, nowMs: Long = System.currentTimeMillis()): DetectionVerdict {
        extractLumaSignature(boardBitmap384, currentLuma)

        val deltaPrev = if (hasPreviousSample) computeNormalizedDiff(currentLuma, previousSampleLuma) else 1f
        val deltaAnalyzed = if (hasAnalyzed) computeNormalizedDiff(currentLuma, lastAnalyzedLuma) else 1f

        // Lưu mẫu hiện tại cho vòng so sánh tiếp theo
        currentLuma.copyInto(previousSampleLuma)
        hasPreviousSample = true

        // Chưa từng phân tích -> chờ đứng yên ~500ms rồi chạy lần đầu
        if (!hasAnalyzed) {
            if (!pendingChange) {
                pendingChange = true
                stableSinceMs = nowMs
                return DetectionVerdict(false, deltaAnalyzed, deltaPrev, true)
            }
            if (deltaPrev <= stabilityThreshold) {
                if (nowMs - stableSinceMs >= stabilityHoldMs) {
                    markAnalyzed(currentLuma)
                    return DetectionVerdict(true, deltaAnalyzed, deltaPrev, false)
                }
                return DetectionVerdict(false, deltaAnalyzed, deltaPrev, true)
            } else {
                stableSinceMs = nowMs
                return DetectionVerdict(false, deltaAnalyzed, deltaPrev, true)
            }
        }

        // So sánh với thế cờ đã phân tích gần nhất
        if (deltaAnalyzed < changeThreshold) {
            // Bàn cờ gần như giống hệt lần trước -> bỏ qua hoàn toàn AI!
            pendingChange = false
            return DetectionVerdict(false, deltaAnalyzed, deltaPrev, false)
        }

        // Có thay đổi rõ rệt -> đợi ảnh ổn định ~0.5s để tránh bắt giữa lúc hoạt ảnh di chuyển quân
        if (!pendingChange) {
            pendingChange = true
            stableSinceMs = nowMs
            return DetectionVerdict(false, deltaAnalyzed, deltaPrev, true)
        }

        return if (deltaPrev <= stabilityThreshold) {
            if (nowMs - stableSinceMs >= stabilityHoldMs) {
                markAnalyzed(currentLuma)
                DetectionVerdict(true, deltaAnalyzed, deltaPrev, false)
            } else {
                DetectionVerdict(false, deltaAnalyzed, deltaPrev, true)
            }
        } else {
            // Đang có animation kéo quân -> reset đồng hồ chờ
            stableSinceMs = nowMs
            DetectionVerdict(false, deltaAnalyzed, deltaPrev, true)
        }
    }

    fun forceNextTrigger() {
        hasAnalyzed = false
        pendingChange = false
    }

    fun reset() {
        hasPreviousSample = false
        hasAnalyzed = false
        pendingChange = false
        stableSinceMs = 0L
    }

    private fun markAnalyzed(sig: IntArray) {
        sig.copyInto(lastAnalyzedLuma)
        hasAnalyzed = true
        pendingChange = false
    }

    private fun extractLumaSignature(src: Bitmap, out: IntArray) {
        val w = src.width
        val h = src.height
        val stepX = w.toFloat() / grid
        val stepY = h.toFloat() / grid
        var idx = 0
        for (gy in 0 until grid) {
            val py = ((gy + 0.5f) * stepY).toInt().coerceIn(0, h - 1)
            for (gx in 0 until grid) {
                val px = ((gx + 0.5f) * stepX).toInt().coerceIn(0, w - 1)
                val c = src.getPixel(px, py)
                // Độ sáng nhanh (xấp xỉ BT.601 dùng dịch bit nguyên)
                val luma = (Color.red(c) * 77 + Color.green(c) * 150 + Color.blue(c) * 29) shr 8
                out[idx++] = luma
            }
        }
    }

    private fun computeNormalizedDiff(a: IntArray, b: IntArray): Float {
        var sum = 0L
        for (i in 0 until sampleCount) {
            sum += abs(a[i] - b[i])
        }
        return sum.toFloat() / (sampleCount * 255f)
    }
}
