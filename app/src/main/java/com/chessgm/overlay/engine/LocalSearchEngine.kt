package com.chessgm.overlay.engine

import kotlin.math.abs

/**
 * Động cơ cờ vua thuần Kotlin tích hợp sẵn (Alpha-Beta + Quiescence + Tapered Evaluation + Transposition Table 16MB).
 * Thiết kế tối ưu cho điện thoại tầm trung (RAM 4–6GB):
 * - Giới hạn Hash ~16MB bằng mảng nguyên thủy (không gây GC giật lag).
 * - Giới hạn thời gian phân tích mặc định 400ms/nước (300–500ms) để không nóng máy.
 */
class LocalSearchEngine(
    hashSizeMb: Int = 16
) {
    private val maxNodes = 350_000L
    private var deadlineMs: Long = 0L
    private var aborted = false
    private var nodes = 0L

    // Bảng băm phẳng ~16MB (1 << 20 = 1,048,576 entries * 16 bytes ≈ 16MB)
    private val ttSize: Int
    private val ttMask: Int
    private val ttKeys: LongArray
    private val ttScores: IntArray
    private val ttMeta: IntArray // bits: depth(8) | flag(2) | moveFrom(6) | moveTo(6) | promo(3)

    private val killerMoves = Array(64) { IntArray(2) { -1 } }

    companion object {
        private const val INF = 30_000
        private const val MATE_SCORE = 29_000

        private const val FLAG_EXACT = 1
        private const val FLAG_ALPHA = 2
        private const val FLAG_BETA = 3

        // Giá trị quân cơ bản (PeSTO-inspired midgame / endgame)
        private val MG_VALUE = intArrayOf(82, 337, 365, 477, 1025, 0)
        private val EG_VALUE = intArrayOf(94, 281, 297, 512, 936, 0)
        private val PHASE_INC = intArrayOf(0, 1, 1, 2, 4, 0)

        // Bảng điểm vị trí cho từng loại quân (góc nhìn Trắng, a8=0 ... h1=63)
        private val PAWN_MG = intArrayOf(
             0,   0,   0,   0,   0,   0,  0,   0,
            98, 134,  61,  95,  68, 126, 34, -11,
            -6,   7,  26,  31,  65,  56, 25, -20,
           -14,  13,   6,  21,  23,  12, 17, -23,
           -27,  -2,  -5,  12,  17,   6, 10, -25,
           -26,  -4,  -4, -10,   3,   3, 33, -12,
           -35,  -1, -20, -23, -15,  24, 38, -22,
             0,   0,   0,   0,   0,   0,  0,   0
        )

        private val PAWN_EG = intArrayOf(
              0,   0,   0,   0,   0,   0,   0,   0,
            178, 173, 158, 134, 147, 132, 165, 187,
             94, 100,  85,  67,  56,  53,  82,  84,
             32,  24,  13,   5,  -2,   4,  17,  17,
             13,   9,  -3,  -7,  -7,  -8,   3,  -1,
              4,   7,  -6,   1,   0,  -5,  -1,  -8,
             13,   8,   8,  10,  13,   0,   2,  -7,
              0,   0,   0,   0,   0,   0,   0,   0
        )

        private val KNIGHT_MG = intArrayOf(
           -167, -89, -34, -49,  61, -97, -15, -107,
            -73, -41,  72,  36,  23,  62,   7,  -17,
            -47,  60,  37,  65,  84, 129,  73,   44,
             -9,  17,  19,  53,  37,  69,  18,   22,
            -13,   4,  16,  13,  28,  19,  21,   -8,
            -23,  -9,  12,  10,  19,  17,  25,  -16,
            -29, -53, -12,  -3,  -1,  18, -14,  -19,
           -105, -21, -58, -33, -17, -28, -19,  -23
        )

        private val BISHOP_MG = intArrayOf(
            -29,   4, -82, -37, -25, -42,   7,  -8,
            -26,  16, -18, -13,  30,  59,  18, -47,
            -16,  37,  43,  40,  35,  50,  37,  -2,
             -4,   5,  19,  50,  37,  37,   7,  -2,
             -6,  13,  13,  26,  34,  12,  10,   4,
              0,  15,  15,  15,  14,  27,  18,  10,
              4,  15,  16,   0,   7,  21,  33,   1,
            -33,  -3, -14, -21, -13, -12, -39, -21
        )

        private val ROOK_MG = intArrayOf(
             32,  42,  32,  51,  63,   9,  31,  43,
             27,  32,  58,  62,  80,  67,  26,  44,
             -5,  19,  26,  36,  17,  45,  61,  16,
            -24, -11,   7,  26,  24,  35,  -8, -20,
            -36, -26, -12,  -1,   9,  -7,   6, -23,
            -45, -25, -16, -17,   3,   0,  -5, -33,
            -44, -16, -20,  -9,  -1,  11,  -6, -71,
            -19, -13,   1,  17,  16,   7, -37, -26
        )

        private val QUEEN_MG = intArrayOf(
            -28,   0,  29,  12,  59,  44,  43,  45,
            -24, -39,  -5,   1, -16,  57,  28,  54,
            -13, -17,   7,   8,  29,  56,  47,  57,
            -27, -27, -16, -16,  -1,  17,  -2,   1,
             -9, -26,  -9, -10,  -2,  -4,   3,  -3,
            -14,   2, -11,  -2,  -5,   2,  14,   5,
            -35,  -8,  11,   2,   8,  15,  -3,   1,
             -1, -18,  -9,  10, -15, -25, -31, -50
        )

        private val KING_MG = intArrayOf(
            -65,  23,  16, -15, -56, -34,   2,  13,
             29,  -1, -20,  -7,  -8,  -4, -38, -29,
             -9,  24,   2, -16, -20,   6,  22, -22,
            -17, -20, -12, -27, -30, -25, -14, -36,
            -49,  -1, -27, -39, -46, -44, -33, -51,
            -14, -14, -22, -46, -44, -30, -15, -27,
              1,   7,  -8, -64, -43, -16,   9,   8,
            -15,  36,  12, -54,   8, -28,  24,  14
        )

        private val KING_EG = intArrayOf(
            -74, -35, -18, -18, -11,  15,   4, -17,
            -12,  17,  14,  17,  17,  38,  23,  11,
             10,  17,  23,  15,  20,  45,  44,  13,
             -8,  22,  24,  27,  26,  33,  26,   3,
            -18,  -4,  21,  24,  27,  23,   9, -11,
            -19,  -3,  11,  21,  23,  16,   7,  -9,
            -27, -11,   4,  13,  14,   4,  -5, -17,
            -53, -34, -21, -11, -28, -14, -24, -43
        )
    }

    init {
        val clampedMb = hashSizeMb.coerceIn(4, 32)
        // Mỗi entry ~20 bytes (Long 8 + Int 4 + Int 4 = 16 bytes) -> tìm lũy thừa 2 gần nhất
        val rawCount = (clampedMb * 1024 * 1024) / 16
        var pow2 = 1
        while (pow2 * 2 <= rawCount) pow2 *= 2
        ttSize = pow2
        ttMask = ttSize - 1
        ttKeys = LongArray(ttSize)
        ttScores = IntArray(ttSize)
        ttMeta = IntArray(ttSize)
    }

    data class SearchOutput(
        val eval: EngineEval,
        val rootMoveScoresSideToMove: Map<String, Int>
    )

    fun analyze(boardInput: ChessBoard, timeBudgetMs: Long = 400L, maxDepth: Int = 7): SearchOutput {
        val start = System.currentTimeMillis()
        val board = boardInput.copy()
        val legalMoves = board.generateLegalMoves()
        if (legalMoves.isEmpty()) {
            val scoreWhite = if (board.isInCheck(board.sideToMove)) {
                if (board.sideToMove == Side.WHITE) -MATE_SCORE else MATE_SCORE
            } else 0
            return SearchOutput(
                eval = EngineEval(
                    bestMove = null,
                    bestMoveSan = "-",
                    scoreCpWhite = scoreWhite,
                    mateIn = if (board.isInCheck(board.sideToMove)) 0 else null,
                    depth = 0,
                    nodes = 0,
                    elapsedMs = System.currentTimeMillis() - start,
                    pvLine = if (board.isInCheck(board.sideToMove)) "Chiếu hết" else "Hòa cờ"
                ),
                rootMoveScoresSideToMove = emptyMap()
            )
        }

        deadlineMs = start + timeBudgetMs.coerceIn(150L, 1200L)
        aborted = false
        nodes = 0L
        for (i in killerMoves.indices) {
            killerMoves[i][0] = -1
            killerMoves[i][1] = -1
        }

        var bestMove: ChessMove = legalMoves[0]
        var bestScoreSide = 0
        var completedDepth = 0
        var lastRootScores = HashMap<String, Int>(legalMoves.size)

        val orderedRoot = legalMoves.toMutableList()

        for (depth in 1..maxDepth) {
            val iterScores = HashMap<String, Int>(orderedRoot.size)
            var alpha = -INF
            val beta = INF
            var iterBestMove = orderedRoot[0]
            var iterBestScore = -INF

            for (move in orderedRoot) {
                val undo = board.makeMove(move)
                val score = -alphaBeta(board, depth - 1, -beta, -alpha, 1)
                board.unmakeMove(move, undo)

                if (aborted) break
                iterScores[move.toUci()] = score
                if (score > iterBestScore) {
                    iterBestScore = score
                    iterBestMove = move
                }
                if (score > alpha) alpha = score
            }

            if (aborted) break
            bestMove = iterBestMove
            bestScoreSide = iterBestScore
            completedDepth = depth
            lastRootScores = iterScores

            // Sắp xếp lại nước đi gốc theo điểm vừa tìm được cho độ sâu tiếp theo
            orderedRoot.sortByDescending { lastRootScores[it.toUci()] ?: -INF }

            // Đã thấy chiếu hết bắt buộc -> dừng sớm để tiết kiệm pin
            if (abs(bestScoreSide) > MATE_SCORE - 50) break
            if (System.currentTimeMillis() >= deadlineMs) break
        }

        val scoreWhite = if (board.sideToMove == Side.WHITE) bestScoreSide else -bestScoreSide
        val mateIn = if (abs(scoreWhite) > MATE_SCORE - 100) {
            val plies = MATE_SCORE - abs(scoreWhite)
            val moves = (plies + 1) / 2
            if (scoreWhite > 0) moves else -moves
        } else null

        val pv = extractPvLine(boardInput.copy(), bestMove, 5)
        val san = boardInput.formatSan(bestMove)
        val elapsed = System.currentTimeMillis() - start

        return SearchOutput(
            eval = EngineEval(
                bestMove = bestMove,
                bestMoveSan = san,
                scoreCpWhite = scoreWhite,
                mateIn = mateIn,
                depth = completedDepth,
                nodes = nodes,
                elapsedMs = elapsed,
                pvLine = pv,
                sourceName = "Local Alpha-Beta (16MB)"
            ),
            rootMoveScoresSideToMove = lastRootScores
        )
    }

    private fun alphaBeta(board: ChessBoard, depth: Int, alphaIn: Int, beta: Int, ply: Int): Int {
        nodes++
        if ((nodes and 2047L) == 0L) {
            if (nodes >= maxNodes || System.currentTimeMillis() >= deadlineMs) {
                aborted = true
                return 0
            }
        }

        var alpha = alphaIn
        val originalAlpha = alpha
        val hash = board.zobristHash
        val ttIdx = (hash and ttMask.toLong()).toInt()
        var ttMoveKey = -1

        if (ttKeys[ttIdx] == hash) {
            val meta = ttMeta[ttIdx]
            val ttDepth = meta and 0xFF
            val ttFlag = (meta ushr 8) and 0x3
            ttMoveKey = (meta ushr 10) and 0xFFF
            if (ttDepth >= depth) {
                var ttScore = ttScores[ttIdx]
                if (ttScore > MATE_SCORE - 100) ttScore -= ply
                else if (ttScore < -MATE_SCORE + 100) ttScore += ply
                when (ttFlag) {
                    FLAG_EXACT -> return ttScore
                    FLAG_ALPHA -> if (ttScore <= alpha) return alpha
                    FLAG_BETA -> if (ttScore >= beta) return beta
                }
            }
        }

        val inCheck = board.isInCheck(board.sideToMove)
        if (depth <= 0 && !inCheck) {
            return quiescence(board, alpha, beta)
        }

        val moves = board.generateLegalMoves()
        if (moves.isEmpty()) {
            return if (inCheck) -MATE_SCORE + ply else 0
        }

        // Sắp xếp nước đi: TT move -> MVV-LVA captures -> Killer moves -> quiet
        val scoredMoves = sortMoves(board, moves, ttMoveKey, ply)
        var bestScore = -INF
        var bestMoveKey = packMoveKey(scoredMoves[0])

        for (move in scoredMoves) {
            val undo = board.makeMove(move)
            val ext = if (inCheck && ply < 10) 1 else 0
            val score = -alphaBeta(board, depth - 1 + ext, -beta, -alpha, ply + 1)
            board.unmakeMove(move, undo)

            if (aborted) return 0
            if (score > bestScore) {
                bestScore = score
                bestMoveKey = packMoveKey(move)
            }
            if (score > alpha) alpha = score
            if (alpha >= beta) {
                // Ghi nhận Killer move cho nước đi yên lặng
                if (board.squares[move.to] == ChessBoard.EMPTY && ply < 64) {
                    val mk = packMoveKey(move)
                    if (killerMoves[ply][0] != mk) {
                        killerMoves[ply][1] = killerMoves[ply][0]
                        killerMoves[ply][0] = mk
                    }
                }
                break
            }
        }

        if (!aborted) {
            val flag = when {
                bestScore <= originalAlpha -> FLAG_ALPHA
                bestScore >= beta -> FLAG_BETA
                else -> FLAG_EXACT
            }
            var storeScore = bestScore
            if (storeScore > MATE_SCORE - 100) storeScore += ply
            else if (storeScore < -MATE_SCORE + 100) storeScore -= ply
            ttKeys[ttIdx] = hash
            ttScores[ttIdx] = storeScore
            ttMeta[ttIdx] = (depth.coerceIn(0, 255)) or (flag shl 8) or (bestMoveKey shl 10)
        }
        return bestScore
    }

    private fun quiescence(board: ChessBoard, alphaIn: Int, beta: Int): Int {
        nodes++
        if ((nodes and 2047L) == 0L) {
            if (nodes >= maxNodes || System.currentTimeMillis() >= deadlineMs) {
                aborted = true
                return 0
            }
        }

        var alpha = alphaIn
        val standPat = evaluateSideToMove(board)
        if (standPat >= beta) return beta
        if (standPat > alpha) alpha = standPat

        val captures = board.generateLegalMoves(capturesOnly = true)
        if (captures.isEmpty()) return alpha

        val sorted = sortMoves(board, captures, -1, 0)
        for (move in sorted) {
            val undo = board.makeMove(move)
            val score = -quiescence(board, -beta, -alpha)
            board.unmakeMove(move, undo)
            if (aborted) return 0
            if (score >= beta) return beta
            if (score > alpha) alpha = score
        }
        return alpha
    }

    private fun sortMoves(
        board: ChessBoard, moves: List<ChessMove>, ttMoveKey: Int, ply: Int
    ): List<ChessMove> {
        if (moves.size <= 1) return moves
        return moves.sortedByDescending { move ->
            val key = packMoveKey(move)
            when {
                key == ttMoveKey -> 1_000_000
                board.squares[move.to] != ChessBoard.EMPTY -> {
                    val victim = pieceBaseValue(board.squares[move.to])
                    val attacker = pieceBaseValue(board.squares[move.from])
                    100_000 + victim * 10 - attacker
                }
                move.promotion != '\u0000' -> 90_000 + pieceBaseValue(move.promotion)
                ply < 64 && key == killerMoves[ply][0] -> 50_000
                ply < 64 && key == killerMoves[ply][1] -> 40_000
                else -> {
                    val toCenter = 14 - (abs(move.toFile * 2 - 7) + abs(move.toRank * 2 - 7))
                    toCenter
                }
            }
        }
    }

    private fun packMoveKey(move: ChessMove): Int = (move.from and 0x3F) or ((move.to and 0x3F) shl 6)

    private fun pieceBaseValue(c: Char): Int = when (c.lowercaseChar()) {
        'p' -> 100; 'n' -> 320; 'b' -> 330; 'r' -> 500; 'q' -> 900; 'k' -> 20000
        else -> 0
    }

    fun evaluateSideToMove(board: ChessBoard): Int {
        var mgWhite = 0
        var mgBlack = 0
        var egWhite = 0
        var egBlack = 0
        var phase = 0

        for (sq in 0..63) {
            val p = board.squares[sq]
            if (p == ChessBoard.EMPTY) continue
            val isWhite = ChessBoard.isWhitePiece(p)
            val pstSq = if (isWhite) sq else (sq xor 56) // lật hàng cho Đen
            val idx = when (p.lowercaseChar()) {
                'p' -> 0; 'n' -> 1; 'b' -> 2; 'r' -> 3; 'q' -> 4; 'k' -> 5
                else -> continue
            }
            phase += PHASE_INC[idx]

            val mgPst = when (idx) {
                0 -> PAWN_MG[pstSq]
                1 -> KNIGHT_MG[pstSq]
                2 -> BISHOP_MG[pstSq]
                3 -> ROOK_MG[pstSq]
                4 -> QUEEN_MG[pstSq]
                else -> KING_MG[pstSq]
            }
            val egPst = when (idx) {
                0 -> PAWN_EG[pstSq]
                1 -> KNIGHT_MG[pstSq] / 2
                2 -> BISHOP_MG[pstSq] / 2
                3 -> ROOK_MG[pstSq] / 2
                4 -> QUEEN_MG[pstSq] / 2
                else -> KING_EG[pstSq]
            }

            if (isWhite) {
                mgWhite += MG_VALUE[idx] + mgPst
                egWhite += EG_VALUE[idx] + egPst
            } else {
                mgBlack += MG_VALUE[idx] + mgPst
                egBlack += EG_VALUE[idx] + egPst
            }
        }

        val clampedPhase = phase.coerceIn(0, 24)
        val mgDiff = mgWhite - mgBlack
        val egDiff = egWhite - egBlack
        val tapered = (mgDiff * clampedPhase + egDiff * (24 - clampedPhase)) / 24
        return if (board.sideToMove == Side.WHITE) tapered else -tapered
    }

    private fun extractPvLine(board: ChessBoard, firstMove: ChessMove, maxPlies: Int): String {
        val sb = StringBuilder()
        var move: ChessMove? = firstMove
        var ply = 0
        while (move != null && ply < maxPlies) {
            if (ply > 0) sb.append(' ')
            sb.append(board.formatSan(move))
            board.makeMove(move)
            ply++

            val ttIdx = (board.zobristHash and ttMask.toLong()).toInt()
            if (ttKeys[ttIdx] == board.zobristHash) {
                val moveKey = (ttMeta[ttIdx] ushr 10) and 0xFFF
                val from = moveKey and 0x3F
                val to = (moveKey ushr 6) and 0x3F
                move = board.generateLegalMoves().firstOrNull { it.from == from && it.to == to }
            } else {
                move = null
            }
        }
        return sb.toString()
    }
}
