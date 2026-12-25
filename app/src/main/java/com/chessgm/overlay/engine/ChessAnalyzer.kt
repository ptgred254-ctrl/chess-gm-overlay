package com.chessgm.overlay.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Điều phối phân tích 100% offline trên Dispatchers.Default:
 * 1) Chạy Stockfish UCI (nếu có binary) hoặc Local Alpha-Beta Kotlin (Hash 16MB, 300–500ms/nước).
 * 2) Chạy Maia ONNX (2 thread, SEQUENTIAL, BASIC_OPT) hoặc GM Heuristic Fallback.
 * 3) Tính toán Centipawn Loss (CPL) giữa nước đi giống Đại kiện tướng và nước tối ưu tuyệt đối của máy.
 */
class ChessAnalyzer(context: Context) {
    private val modelManager = ModelManager(context.applicationContext)
    private val localEngine = LocalSearchEngine(hashSizeMb = 16)
    private val stockfishBridge = StockfishUciBridge(threads = 2, hashMb = 32)
    private val maiaEngine = MaiaOnnxEngine()

    suspend fun analyzeFen(fen: String, moveTimeMs: Long = 400L): AnalysisResult =
        withContext(Dispatchers.Default) {
            val start = System.currentTimeMillis()
            val board = ChessBoard.fromFen(fen)
            val legalMoves = board.generateLegalMoves()

            // Luôn lấy bảng điểm gốc của Local Engine để tính chính xác Centipawn Loss (nhanh, ổn định)
            val kotlinOutput = localEngine.analyze(board, timeBudgetMs = moveTimeMs, maxDepth = 7)

            // Nếu có binary Stockfish hợp lệ, ưu tiên kết quả từ Stockfish UCI
            val stockfishFile = modelManager.getStatus(LocalModelType.STOCKFISH_BIN).file
            val engineEval = if (stockfishFile != null) {
                stockfishBridge.analyze(board, stockfishFile, moveTimeMs) ?: kotlinOutput.eval
            } else {
                kotlinOutput.eval
            }

            // Nạp và chạy Maia ONNX (tự fallback nếu chưa có model)
            val maiaFile = modelManager.getStatus(LocalModelType.MAIA_ONNX).file
            maiaEngine.loadModelIfNeeded(maiaFile)
            val maiaSuggestion = maiaEngine.predictHumanMove(
                board = board,
                legalMoves = legalMoves,
                engineScoresSide = kotlinOutput.rootMoveScoresSideToMove,
                bestEngineMove = engineEval.bestMove
            )

            // Tính Centipawn Loss (CPL) giữa nước Maia và nước tối ưu tuyệt đối của Engine
            val bestSideScore = kotlinOutput.eval.bestMove?.let {
                kotlinOutput.rootMoveScoresSideToMove[it.toUci()]
            } ?: 0
            val maiaSideScore = maiaSuggestion.move?.let {
                kotlinOutput.rootMoveScoresSideToMove[it.toUci()]
            } ?: bestSideScore
            val cpl = if (maiaSuggestion.move == engineEval.bestMove) {
                0
            } else {
                abs(bestSideScore - maiaSideScore).coerceIn(0, 1500)
            }

            AnalysisResult(
                fen = board.toFen(),
                sideToMove = board.sideToMove,
                maiaMove = maiaSuggestion,
                engineEval = engineEval,
                centipawnLoss = cpl,
                totalMs = System.currentTimeMillis() - start
            )
        }

    fun release() {
        stockfishBridge.stop()
        maiaEngine.release()
    }
}
