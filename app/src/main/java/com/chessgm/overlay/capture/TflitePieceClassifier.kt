package com.chessgm.overlay.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import com.chessgm.overlay.engine.ChessBoard
import com.chessgm.overlay.engine.Side
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Nhận diện 64 ô bàn cờ (384x384px -> 64 ô 48x48px) bằng TensorFlow Lite:
 * - Bật sẵn XNNPACK delegate (2 threads) cho CPU tầm trung.
 * - Tự động hỗ trợ cả model lượng tử hóa INT8 / UINT8 lẫn FP16 / FP32.
 * - Tái sử dụng duy nhất 1 ByteBuffer cố định cho cả 64 ô (zero GC allocation).
 * - Nếu chưa có board_classifier.tflite, tự fallback sang chế độ phân tích mẫu/heuristic an toàn (không crash).
 */
class TflitePieceClassifier {
    private val tag = "TflitePieceClassifier"

    private var interpreter: Interpreter? = null
    private var loadedStamp: String? = null
    private var inputWidth = 48
    private var inputHeight = 48
    private var inputDataType: DataType = DataType.FLOAT32
    private var outputDataType: DataType = DataType.FLOAT32
    private var outputClasses = 13

    private var inputBuffer: ByteBuffer? = null
    private var reusableTileBitmap: Bitmap? = null
    private var reusableTileCanvas: Canvas? = null
    private var tilePixels = IntArray(48 * 48)
    private val srcRect = Rect()
    private val dstRect = Rect()

    val isModelLoaded: Boolean get() = interpreter != null

    companion object {
        // Thứ tự 13 lớp chuẩn: ô trống + 6 quân Trắng + 6 quân Đen
        val LABELS = charArrayOf(
            ChessBoard.EMPTY,
            'P', 'N', 'B', 'R', 'Q', 'K',
            'p', 'n', 'b', 'r', 'q', 'k'
        )
    }

    data class ClassificationResult(
        val fen: String,
        val modeLabel: String,
        val usedRealModel: Boolean
    )

    fun loadModelIfNeeded(modelFile: File?): Boolean {
        if (modelFile == null || !modelFile.exists() || modelFile.length() < 1024) {
            release()
            return false
        }
        val stamp = "${modelFile.absolutePath}:${modelFile.length()}:${modelFile.lastModified()}"
        if (interpreter != null && loadedStamp == stamp) return true

        release()
        return try {
            val options = Interpreter.Options().apply {
                setNumThreads(2)
                setUseXNNPACK(true)
            }
            val tfl = Interpreter(modelFile, options)
            val inTensor = tfl.getInputTensor(0)
            val inShape = inTensor.shape() // kỳ vọng [1, H, W, 3]
            if (inShape.size == 4) {
                inputHeight = inShape[1].coerceIn(24, 128)
                inputWidth = inShape[2].coerceIn(24, 128)
            }
            inputDataType = inTensor.dataType()

            val outTensor = tfl.getOutputTensor(0)
            val outShape = outTensor.shape()
            if (outShape.size >= 2) {
                outputClasses = outShape.last().coerceAtLeast(13)
            }
            outputDataType = outTensor.dataType()

            val bytesPerChannel = when (inputDataType) {
                DataType.UINT8, DataType.INT8 -> 1
                else -> 4
            }
            inputBuffer = ByteBuffer.allocateDirect(inputWidth * inputHeight * 3 * bytesPerChannel)
                .order(ByteOrder.nativeOrder())

            reusableTileBitmap?.recycle()
            val bmp = Bitmap.createBitmap(inputWidth, inputHeight, Bitmap.Config.ARGB_8888)
            reusableTileBitmap = bmp
            reusableTileCanvas = Canvas(bmp)
            tilePixels = IntArray(inputWidth * inputHeight)

            interpreter = tfl
            loadedStamp = stamp
            Log.i(tag, "Đã nạp TFLite XNNPACK(2T): ${modelFile.name} (${inputWidth}x$inputHeight, $inputDataType)")
            true
        } catch (e: Exception) {
            Log.w(tag, "Không nạp được TFLite, chuyển sang fallback: ${e.message}")
            release()
            false
        }
    }

    fun classifyBoardToFen(
        board384: Bitmap,
        activeTurn: Side,
        flippedToBlack: Boolean
    ): ClassificationResult {
        val tfl = interpreter
        if (tfl != null && inputBuffer != null && reusableTileBitmap != null && reusableTileCanvas != null) {
            return try {
                val fen = runTfliteGrid(tfl, board384, activeTurn, flippedToBlack)
                ClassificationResult(
                    fen = fen,
                    modeLabel = "TFLite XNNPACK(2T) • ${inputDataType.name}",
                    usedRealModel = true
                )
            } catch (e: Exception) {
                Log.w(tag, "Lỗi suy luận TFLite, fallback an toàn: ${e.message}")
                ClassificationResult(
                    fen = buildFallbackFen(activeTurn),
                    modeLabel = "Fallback (Lỗi model TFLite)",
                    usedRealModel = false
                )
            }
        }

        // Chưa có file board_classifier.tflite -> fallback an toàn sang thế cờ khai cuộc mẫu
        return ClassificationResult(
            fen = buildFallbackFen(activeTurn),
            modeLabel = "Fallback nhẹ (Chưa nạp .tflite)",
            usedRealModel = false
        )
    }

    private fun runTfliteGrid(
        tfl: Interpreter,
        board384: Bitmap,
        activeTurn: Side,
        flippedToBlack: Boolean
    ): String {
        val cellW = board384.width / 8
        val cellH = board384.height / 8
        val grid = CharArray(64) { ChessBoard.EMPTY }
        val buf = inputBuffer!!
        val tileBmp = reusableTileBitmap!!
        val tileCanvas = reusableTileCanvas!!
        dstRect.set(0, 0, inputWidth, inputHeight)

        val outFloat = Array(1) { FloatArray(outputClasses) }
        val outByte = Array(1) { ByteArray(outputClasses) }

        for (drawRow in 0 until 8) {
            for (drawCol in 0 until 8) {
                val cropX = (drawCol * cellW).coerceIn(0, board384.width - 1)
                val cropY = (drawRow * cellH).coerceIn(0, board384.height - 1)
                val actualW = minOf(cellW, board384.width - cropX)
                val actualH = minOf(cellH, board384.height - cropY)

                srcRect.set(cropX, cropY, cropX + actualW, cropY + actualH)
                tileCanvas.drawBitmap(board384, srcRect, dstRect, null)
                fillInputBuffer(tileBmp, buf)

                val bestClassIdx = if (outputDataType == DataType.UINT8 || outputDataType == DataType.INT8) {
                    tfl.run(buf, outByte)
                    argmaxByte(outByte[0])
                } else {
                    tfl.run(buf, outFloat)
                    argmaxFloat(outFloat[0])
                }

                val rank = if (flippedToBlack) 7 - drawRow else drawRow
                val file = if (flippedToBlack) 7 - drawCol else drawCol
                grid[rank * 8 + file] = if (bestClassIdx in LABELS.indices) LABELS[bestClassIdx] else ChessBoard.EMPTY
            }
        }

        // Xây dựng chuỗi FEN chuẩn từ 64 ô vừa phân loại
        val board = ChessBoard()
        grid.copyInto(board.squares)
        board.sideToMove = activeTurn
        return board.toFen()
    }

    private fun fillInputBuffer(bmp: Bitmap, buf: ByteBuffer) {
        buf.rewind()
        val w = bmp.width
        val h = bmp.height
        val pixels = if (w * h == tilePixels.size) tilePixels else IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        when (inputDataType) {
            DataType.UINT8 -> {
                for (p in pixels) {
                    buf.put(Color.red(p).toByte())
                    buf.put(Color.green(p).toByte())
                    buf.put(Color.blue(p).toByte())
                }
            }
            DataType.INT8 -> {
                for (p in pixels) {
                    buf.put((Color.red(p) - 128).toByte())
                    buf.put((Color.green(p) - 128).toByte())
                    buf.put((Color.blue(p) - 128).toByte())
                }
            }
            else -> {
                for (p in pixels) {
                    buf.putFloat(Color.red(p) / 255f)
                    buf.putFloat(Color.green(p) / 255f)
                    buf.putFloat(Color.blue(p) / 255f)
                }
            }
        }
        buf.rewind()
    }

    private fun argmaxFloat(arr: FloatArray): Int {
        var bestIdx = 0
        var bestVal = Float.NEGATIVE_INFINITY
        val limit = minOf(arr.size, LABELS.size)
        for (i in 0 until limit) {
            if (arr[i] > bestVal) {
                bestVal = arr[i]
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun argmaxByte(arr: ByteArray): Int {
        var bestIdx = 0
        var bestVal = Int.MIN_VALUE
        val limit = minOf(arr.size, LABELS.size)
        for (i in 0 until limit) {
            val v = if (outputDataType == DataType.UINT8) (arr[i].toInt() and 0xFF) else arr[i].toInt()
            if (v > bestVal) {
                bestVal = v
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun buildFallbackFen(activeTurn: Side): String {
        val board = ChessBoard.fromFen(ChessBoard.START_FEN)
        board.sideToMove = activeTurn
        return board.toFen()
    }

    fun release() {
        try { interpreter?.close() } catch (_: Exception) {}
        interpreter = null
        loadedStamp = null
        inputBuffer = null
        reusableTileBitmap?.recycle()
        reusableTileBitmap = null
        reusableTileCanvas = null
    }
}
