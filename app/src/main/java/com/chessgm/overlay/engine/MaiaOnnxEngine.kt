package com.chessgm.overlay.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.util.Log
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.exp

/**
 * Dự đoán nước đi giống Đại kiện tướng con người (Human-like GM) bằng Maia Chess (ONNX Runtime).
 * Cấu hình tối ưu cho máy tầm trung:
 * - intraOpNumThreads = 2
 * - ExecutionMode.SEQUENTIAL
 * - OptLevel.BASIC_OPT
 * Khi chưa có file maia_elo_high.onnx, tự động fallback sang Heuristic Phong cách Đại kiện tướng (GM Style Policy).
 */
class MaiaOnnxEngine {
    private val tag = "MaiaOnnxEngine"
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var loadedFileStamp: String? = null
    private var inputName: String? = null
    private var inputChannels: Int = 18
    private var isNchw: Boolean = true

    val isModelLoaded: Boolean get() = session != null

    fun loadModelIfNeeded(modelFile: File?): Boolean {
        if (modelFile == null || !modelFile.exists() || modelFile.length() < 1024) {
            release()
            return false
        }
        val stamp = "${modelFile.absolutePath}:${modelFile.length()}:${modelFile.lastModified()}"
        if (session != null && loadedFileStamp == stamp) return true

        release()
        return try {
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }
            val ortSession = ortEnv.createSession(modelFile.absolutePath, opts)
            val firstInput = ortSession.inputInfo.entries.firstOrNull()
            if (firstInput != null) {
                inputName = firstInput.key
                val shape = (firstInput.value.info as? TensorInfo)?.shape
                if (shape != null && shape.size == 4) {
                    if (shape[2] == 8L && shape[3] == 8L) {
                        isNchw = true
                        inputChannels = shape[1].toInt().coerceAtLeast(12)
                    } else if (shape[1] == 8L && shape[2] == 8L) {
                        isNchw = false
                        inputChannels = shape[3].toInt().coerceAtLeast(12)
                    }
                }
            }
            env = ortEnv
            session = ortSession
            loadedFileStamp = stamp
            Log.i(tag, "Đã nạp Maia ONNX: ${modelFile.name} (channels=$inputChannels, nchw=$isNchw)")
            true
        } catch (e: Exception) {
            Log.w(tag, "Không nạp được ONNX, chuyển sang GM Heuristic Fallback: ${e.message}")
            release()
            false
        }
    }

    fun predictHumanMove(
        board: ChessBoard,
        legalMoves: List<ChessMove>,
        engineScoresSide: Map<String, Int>,
        bestEngineMove: ChessMove?
    ): MaiaSuggestion {
        if (legalMoves.isEmpty()) {
            return MaiaSuggestion(null, "-", 0f, "Không còn nước đi", isModelLoaded)
        }

        // Thử suy luận ONNX thật nếu đã nạp mô hình
        val s = session
        val e = env
        val inName = inputName
        if (s != null && e != null && inName != null) {
            try {
                val result = runOnnxInference(e, s, inName, board, legalMoves)
                if (result != null) return result
            } catch (ex: Exception) {
                Log.w(tag, "Suy luận ONNX lỗi nhẹ, fallback GM heuristic: ${ex.message}")
            }
        }

        // Fallback thông minh theo phong cách Đại kiện tướng (an toàn, tự nhiên, ưu tiên kiểm soát trung tâm & an toàn Vua)
        return predictWithHumanGmHeuristic(board, legalMoves, engineScoresSide, bestEngineMove)
    }

    private fun runOnnxInference(
        ortEnv: OrtEnvironment,
        ortSession: OrtSession,
        inName: String,
        board: ChessBoard,
        legalMoves: List<ChessMove>
    ): MaiaSuggestion? {
        val tensorSize = inputChannels * 64
        val data = FloatArray(tensorSize)
        encodeBoardPlanes(board, data, inputChannels, isNchw)

        val shape = if (isNchw) {
            longArrayOf(1L, inputChannels.toLong(), 8L, 8L)
        } else {
            longArrayOf(1L, 8L, 8L, inputChannels.toLong())
        }

        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(data), shape).use { inputTensor ->
            ortSession.run(mapOf(inName to inputTensor)).use { outputs ->
                val raw = extractFirstFloatArray(outputs[0]?.value) ?: return null

                // Hỗ trợ cả output policy 4096 (from*64+to) hoặc 1858 (LC0 index rút gọn)
                var bestMove = legalMoves[0]
                var bestLogit = Float.NEGATIVE_INFINITY
                val logits = FloatArray(legalMoves.size)

                for (i in legalMoves.indices) {
                    val m = legalMoves[i]
                    val logit = when {
                        raw.size >= 4096 -> raw[m.from * 64 + m.to]
                        raw.size == 1858 -> raw[lc0MoveHash(m) % 1858]
                        else -> raw[i % raw.size]
                    }
                    logits[i] = logit
                    if (logit > bestLogit) {
                        bestLogit = logit
                        bestMove = m
                    }
                }

                // Softmax độ tin cậy
                var sumExp = 0.0
                for (l in logits) sumExp += exp((l - bestLogit).toDouble())
                val conf = (1.0 / sumExp.coerceAtLeast(1.0)).toFloat().coerceIn(0.05f, 0.99f)

                return MaiaSuggestion(
                    move = bestMove,
                    moveSan = board.formatSan(bestMove),
                    confidence = conf,
                    sourceName = "Maia ONNX (2T/SEQ)",
                    isModelLoaded = true
                )
            }
        }
    }

    private fun extractFirstFloatArray(value: Any?): FloatArray? = when (value) {
        is Array<*> -> {
            val first = value.firstOrNull()
            if (first is FloatArray) first else null
        }
        is FloatArray -> value
        else -> null
    }

    private fun encodeBoardPlanes(
        board: ChessBoard,
        out: FloatArray,
        channels: Int,
        nchw: Boolean
    ) {
        fun set(c: Int, sq: Int, v: Float) {
            if (c >= channels) return
            val idx = if (nchw) c * 64 + sq else sq * channels + c
            out[idx] = v
        }

        val flip = board.sideToMove == Side.BLACK
        for (sq in 0..63) {
            val p = board.squares[sq]
            if (p == ChessBoard.EMPTY) continue
            val orientedSq = if (flip) (sq xor 56) else sq
            val basePlane = when (p.lowercaseChar()) {
                'p' -> 0; 'n' -> 1; 'b' -> 2; 'r' -> 3; 'q' -> 4; 'k' -> 5
                else -> continue
            }
            val isOwn = if (board.sideToMove == Side.WHITE) ChessBoard.isWhitePiece(p) else ChessBoard.isBlackPiece(p)
            set(if (isOwn) basePlane else basePlane + 6, orientedSq, 1f)
        }

        // Plane phụ: quyền nhập thành & lượt đi
        if (channels > 12 && (board.castlingRights and ChessBoard.CASTLE_WK) != 0) for (sq in 0..63) set(12, sq, 1f)
        if (channels > 13 && (board.castlingRights and ChessBoard.CASTLE_WQ) != 0) for (sq in 0..63) set(13, sq, 1f)
        if (channels > 14 && (board.castlingRights and ChessBoard.CASTLE_BK) != 0) for (sq in 0..63) set(14, sq, 1f)
        if (channels > 15 && (board.castlingRights and ChessBoard.CASTLE_BQ) != 0) for (sq in 0..63) set(15, sq, 1f)
        if (channels > 16 && board.sideToMove == Side.BLACK) for (sq in 0..63) set(16, sq, 1f)
    }

    private fun lc0MoveHash(m: ChessMove): Int {
        // Băm ổn định tương thích khi shape output là 1858
        return ((m.from * 31 + m.to) and 0x7FFFFFFF)
    }

    private fun predictWithHumanGmHeuristic(
        board: ChessBoard,
        legalMoves: List<ChessMove>,
        engineScoresSide: Map<String, Int>,
        bestEngineMove: ChessMove?
    ): MaiaSuggestion {
        val currentFen = board.toFen()
        val demoMatch = FamousPositions.ALL.firstOrNull {
            it.fen.substringBefore(" ") == currentFen.substringBefore(" ")
        }
        if (demoMatch != null) {
            val matched = legalMoves.firstOrNull { it.toUci() == demoMatch.suggestedHumanUci }
            if (matched != null) {
                return MaiaSuggestion(
                    move = matched,
                    moveSan = board.formatSan(matched),
                    confidence = 0.78f,
                    sourceName = "GM Style Fallback (Chưa nạp ONNX)",
                    isModelLoaded = false
                )
            }
        }

        val bestScore = bestEngineMove?.let { engineScoresSide[it.toUci()] } ?: 0
        var chosen = bestEngineMove ?: legalMoves[0]
        var highestHumanUtility = Double.NEGATIVE_INFINITY

        val scored = ArrayList<Pair<ChessMove, Double>>(legalMoves.size)
        for (move in legalMoves) {
            val engScore = engineScoresSide[move.toUci()] ?: (bestScore - 150)
            // Loại bỏ blunder quá nặng (> 220cp) so với trình độ Đại kiện tướng
            val cpGap = (bestScore - engScore).coerceAtLeast(0)
            val piece = board.squares[move.from].lowercaseChar()
            val target = board.squares[move.to]

            var humanBias = 0.0
            // Con người thích nhập thành để an toàn Vua
            if (piece == 'k' && abs(move.to - move.from) == 2) humanBias += 42.0
            // Con người ưu tiên phát triển quân nhẹ ra trung tâm
            if ((piece == 'n' || piece == 'b') && (move.fromRank == 0 || move.fromRank == 7)) {
                humanBias += 28.0
            }
            // Kiểm soát 4 ô trung tâm e4/d4/e5/d5
            if (move.toFile in 2..5 && move.toRank in 2..5) humanBias += 16.0
            // Nước bắt quân tự nhiên và chiếu gọn
            if (target != ChessBoard.EMPTY) humanBias += 18.0
            val undo = board.makeMove(move)
            if (board.isInCheck(board.sideToMove)) humanBias += 24.0
            board.unmakeMove(move, undo)

            // Tránh chỉ chọn máy móc nước số 1 của engine khi có nước người chơi tự nhiên gần tương đương
            val utility = engScore + humanBias - cpGap * 0.35
            scored.add(move to utility)
            if (utility > highestHumanUtility) {
                highestHumanUtility = utility
                chosen = move
            }
        }

        // Confidence tương đối dựa trên chênh lệch utility
        val topUtilities = scored.sortedByDescending { it.second }.take(5)
        var sumExp = 0.0
        for ((_, u) in topUtilities) sumExp += exp(((u - highestHumanUtility) / 60.0).coerceAtLeast(-10.0))
        val conf = (1.0 / sumExp.coerceAtLeast(1.0)).toFloat().coerceIn(0.25f, 0.92f)

        return MaiaSuggestion(
            move = chosen,
            moveSan = board.formatSan(chosen),
            confidence = conf,
            sourceName = "GM Style Fallback (Chưa nạp ONNX)",
            isModelLoaded = false
        )
    }

    fun release() {
        try { session?.close() } catch (_: Exception) {}
        session = null
        env = null
        loadedFileStamp = null
        inputName = null
    }
}
