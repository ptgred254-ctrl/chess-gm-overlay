package com.chessgm.overlay

import android.content.Intent
import com.chessgm.overlay.engine.AnalysisResult
import com.chessgm.overlay.engine.Side
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lưu trữ trạng thái runtime gọn nhẹ trong tiến trình (tránh Binder overhead trên máy 4–6GB RAM).
 */
object AppRuntimeState {
    // Cache tạm Intent kết quả MediaProjection trong phiên (xóa khi dừng hẳn)
    var mediaProjectionResultCode: Int = 0
    var mediaProjectionResultData: Intent? = null

    data class LiveStatus(
        val isServiceRunning: Boolean = false,
        val isOverlayVisible: Boolean = false,
        val isAutoWatchEnabled: Boolean = false,
        val isArrowsVisible: Boolean = true,
        val isBatterySaverEnabled: Boolean = true,
        val isBlackPerspective: Boolean = false,
        val activeTurn: Side = Side.WHITE,
        val currentScanIntervalMs: Long = 1500L,
        val lastFrameDelta: Float = 0f,
        val lastFen: String = "",
        val lastClassifierMode: String = "Chưa chạy",
        val lastAnalysis: AnalysisResult? = null,
        val statusMessage: String = "Sẵn sàng (100% offline)"
    )

    private val _status = MutableStateFlow(LiveStatus())
    val status: StateFlow<LiveStatus> = _status.asStateFlow()

    fun update(transform: (LiveStatus) -> LiveStatus) {
        _status.value = transform(_status.value)
    }

    fun hasMediaProjectionToken(): Boolean =
        mediaProjectionResultCode != 0 && mediaProjectionResultData != null

    fun clearMediaProjectionToken() {
        mediaProjectionResultCode = 0
        mediaProjectionResultData = null
    }
}
