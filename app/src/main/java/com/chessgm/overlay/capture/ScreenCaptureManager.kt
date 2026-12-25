package com.chessgm.overlay.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Chụp màn hình nền bằng MediaProjection API (chuẩn Android 14–16 với MediaProjection.Callback bắt buộc).
 * Tối ưu bộ nhớ RAM 4–6GB:
 * - ImageReader maxImages = 2
 * - Tái sử dụng duy nhất 1 fullFrameBitmap, 1 downscaledDetectBitmap, 1 board384Bitmap.
 * - Luôn gọi image.close() ngay trong khối finally.
 */
class ScreenCaptureManager(
    private val context: Context,
    private val onProjectionStopped: () -> Unit
) {
    private val tag = "ScreenCaptureManager"
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var captureW = 0
    private var captureH = 0
    private var screenFullW = 0
    private var screenFullH = 0

    // Bộ đệm Bitmap tái sử dụng cố định
    private var rawFrameBitmap: Bitmap? = null
    private var detectBitmap: Bitmap? = null
    private var board384Bitmap: Bitmap? = null
    private var detectCanvas: Canvas? = null
    private var boardCanvas: Canvas? = null
    private val srcRect = Rect()
    private val dstRect = Rect()

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(tag, "MediaProjection đã dừng bởi hệ thống.")
            stop()
            onProjectionStopped()
        }
    }

    val isActive: Boolean get() = mediaProjection != null && virtualDisplay != null

    fun start(resultCode: Int, data: Intent): Boolean {
        stop()
        return try {
            val metrics = context.resources.displayMetrics
            screenFullW = metrics.widthPixels
            screenFullH = metrics.heightPixels

            // Thu nhỏ khung capture xuống ~720px ngang để nhẹ GPU/RAM máy tầm trung
            val scale = (720f / screenFullW.coerceAtLeast(1)).coerceAtMost(1f)
            captureW = ((screenFullW * scale).toInt() and 0xFFFE).coerceAtLeast(360)
            captureH = ((screenFullH * scale).toInt() and 0xFFFE).coerceAtLeast(640)

            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mgr.getMediaProjection(resultCode, data) ?: return false

            // Bắt buộc trên Android 14+ trước khi gọi createVirtualDisplay()
            mp.registerCallback(projectionCallback, mainHandler)

            val reader = ImageReader.newInstance(captureW, captureH, PixelFormat.RGBA_8888, 2)
            val vd = mp.createVirtualDisplay(
                "ChessGM_CaptureDisplay",
                captureW,
                captureH,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                mainHandler
            )

            mediaProjection = mp
            imageReader = reader
            virtualDisplay = vd

            // Cấp phát sẵn bộ bitmap dùng chung cho mọi vòng quét
            detectBitmap = Bitmap.createBitmap(180, (180f * captureH / captureW).toInt().coerceAtLeast(240), Bitmap.Config.ARGB_8888)
            board384Bitmap = Bitmap.createBitmap(384, 384, Bitmap.Config.ARGB_8888)
            detectCanvas = Canvas(detectBitmap!!)
            boardCanvas = Canvas(board384Bitmap!!)

            Log.i(tag, "Bắt đầu MediaProjection thành công (${captureW}x$captureH)")
            true
        } catch (e: Exception) {
            Log.e(tag, "Lỗi khởi động MediaProjection: ${e.message}")
            stop()
            false
        }
    }

    data class CapturedFrame(
        val detectBitmap: Bitmap,
        val fullScreenW: Int,
        val fullScreenH: Int,
        val captureW: Int,
        val captureH: Int
    )

    /**
     * Lấy frame mới nhất và copy vào bộ đệm Bitmap tái sử dụng (giải phóng Image ngay lập tức).
     */
    fun acquireLatestFrame(): CapturedFrame? {
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return null

        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val paddedWidth = image.width + rowPadding / pixelStride

            val raw = rawFrameBitmap
            if (raw == null || raw.isRecycled || raw.width != paddedWidth || raw.height != image.height) {
                raw?.recycle()
                rawFrameBitmap = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            }
            rawFrameBitmap!!.copyPixelsFromBuffer(buffer)

            val dBmp = detectBitmap ?: return null
            val dCanvas = detectCanvas ?: return null
            srcRect.set(0, 0, image.width, image.height)
            dstRect.set(0, 0, dBmp.width, dBmp.height)
            dCanvas.drawBitmap(rawFrameBitmap!!, srcRect, dstRect, null)

            return CapturedFrame(
                detectBitmap = dBmp,
                fullScreenW = screenFullW,
                fullScreenH = screenFullH,
                captureW = image.width,
                captureH = image.height
            )
        } catch (e: Exception) {
            Log.w(tag, "Bỏ qua frame lỗi: ${e.message}")
            return null
        } finally {
            image.close()
        }
    }

    /**
     * Cắt phẳng vùng bàn cờ phát hiện được về đúng 384x384px trên bộ đệm cố định.
     */
    fun cropBoardTo384(boardScreenRect: RectF, frame: CapturedFrame): Bitmap? {
        val raw = rawFrameBitmap ?: return null
        val b384 = board384Bitmap ?: return null
        val bCanvas = boardCanvas ?: return null

        val sx = frame.captureW.toFloat() / frame.fullScreenW.coerceAtLeast(1)
        val sy = frame.captureH.toFloat() / frame.fullScreenH.coerceAtLeast(1)

        val l = (boardScreenRect.left * sx).toInt().coerceIn(0, frame.captureW - 1)
        val t = (boardScreenRect.top * sy).toInt().coerceIn(0, frame.captureH - 1)
        val r = (boardScreenRect.right * sx).toInt().coerceIn(l + 1, frame.captureW)
        val b = (boardScreenRect.bottom * sy).toInt().coerceIn(t + 1, frame.captureH)

        srcRect.set(l, t, r, b)
        dstRect.set(0, 0, 384, 384)
        bCanvas.drawBitmap(raw, srcRect, dstRect, null)
        return b384
    }

    fun stop() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Exception) {}

        virtualDisplay = null
        imageReader = null
        mediaProjection = null

        rawFrameBitmap?.recycle(); rawFrameBitmap = null
        detectBitmap?.recycle(); detectBitmap = null
        board384Bitmap?.recycle(); board384Bitmap = null
        detectCanvas = null
        boardCanvas = null
    }
}
