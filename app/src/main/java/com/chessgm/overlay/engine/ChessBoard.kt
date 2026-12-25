package com.chessgm.overlay.engine

/**
 * Biểu diễn bàn cờ vua đầy đủ luật (nhẹ, không cấp phát rác thừa khi tìm kiếm Alpha-Beta).
 * Chỉ số ô: 0 = a8, 7 = h8, ..., 56 = a1, 63 = h1.
 */
class ChessBoard {
    val squares = CharArray(64) { EMPTY }
    var sideToMove: Side = Side.WHITE
    var castlingRights: Int = 0 // 1=K, 2=Q, 4=k, 8=q
    var enPassantSquare: Int = -1
    var halfMoveClock: Int = 0
    var fullMoveNumber: Int = 1

    private var whiteKingSq: Int = 60
    private var blackKingSq: Int = 4

    // Zobrist hash nhẹ để tra cứu Transposition Table
    var zobristHash: Long = 0L
        private set

    data class UndoState(
        val captured: Char,
        val castlingRights: Int,
        val enPassantSquare: Int,
        val halfMoveClock: Int,
        val fullMoveNumber: Int,
        val whiteKingSq: Int,
        val blackKingSq: Int,
        val zobristHash: Long,
        val isEnPassantCapture: Boolean,
        val isCastling: Boolean
    )

    companion object {
        const val EMPTY = '.'
        const val CASTLE_WK = 1
        const val CASTLE_WQ = 2
        const val CASTLE_BK = 4
        const val CASTLE_BQ = 8
        const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

        private val KNIGHT_DIRS = arrayOf(
            intArrayOf(-2, -1), intArrayOf(-2, 1),
            intArrayOf(-1, -2), intArrayOf(-1, 2),
            intArrayOf(1, -2), intArrayOf(1, 2),
            intArrayOf(2, -1), intArrayOf(2, 1)
        )
        private val KING_DIRS = arrayOf(
            intArrayOf(-1, -1), intArrayOf(-1, 0), intArrayOf(-1, 1),
            intArrayOf(0, -1),                     intArrayOf(0, 1),
            intArrayOf(1, -1),  intArrayOf(1, 0),  intArrayOf(1, 1)
        )
        private val BISHOP_DIRS = arrayOf(
            intArrayOf(-1, -1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(1, 1)
        )
        private val ROOK_DIRS = arrayOf(
            intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1)
        )

        private val ZOBRIST_PIECE = Array(12) { LongArray(64) }
        private val ZOBRIST_CASTLE = LongArray(16)
        private val ZOBRIST_EP = LongArray(9)
        private val ZOBRIST_SIDE: Long

        init {
            var seed = 0x9E3779B97F4A7C15UL.toLong()
            fun nextRand(): Long {
                var z = seed
                seed += 0x9E3779B97F4A7C15UL.toLong()
                z = (z xor (z ushr 30)) * (-0x40A7B892E31B1A47L)
                z = (z xor (z ushr 27)) * (-0x6B2FB644ECCEEE15L)
                return z xor (z ushr 31)
            }
            for (p in 0 until 12) {
                for (sq in 0 until 64) {
                    ZOBRIST_PIECE[p][sq] = nextRand()
                }
            }
            for (c in 0 until 16) ZOBRIST_CASTLE[c] = nextRand()
            for (e in 0 until 9) ZOBRIST_EP[e] = nextRand()
            ZOBRIST_SIDE = nextRand()
        }

        fun pieceIndex(c: Char): Int = when (c) {
            'P' -> 0; 'N' -> 1; 'B' -> 2; 'R' -> 3; 'Q' -> 4; 'K' -> 5
            'p' -> 6; 'n' -> 7; 'b' -> 8; 'r' -> 9; 'q' -> 10; 'k' -> 11
            else -> -1
        }

        fun isWhitePiece(c: Char): Boolean = c in 'A'..'Z'
        fun isBlackPiece(c: Char): Boolean = c in 'a'..'z'

        fun fromFen(fen: String): ChessBoard {
            val board = ChessBoard()
            board.loadFen(fen)
            return board
        }
    }

    fun copy(): ChessBoard {
        val b = ChessBoard()
        squares.copyInto(b.squares)
        b.sideToMove = sideToMove
        b.castlingRights = castlingRights
        b.enPassantSquare = enPassantSquare
        b.halfMoveClock = halfMoveClock
        b.fullMoveNumber = fullMoveNumber
        b.whiteKingSq = whiteKingSq
        b.blackKingSq = blackKingSq
        b.zobristHash = zobristHash
        return b
    }

    fun loadFen(fen: String) {
        squares.fill(EMPTY)
        whiteKingSq = -1
        blackKingSq = -1
        val parts = fen.trim().split(Regex("\\s+"))
        val placement = parts.getOrNull(0) ?: START_FEN.split(" ")[0]
        var idx = 0
        for (ch in placement) {
            when {
                ch == '/' -> continue
                ch in '1'..'8' -> idx += (ch - '0')
                idx in 0..63 -> {
                    squares[idx] = ch
                    if (ch == 'K') whiteKingSq = idx
                    if (ch == 'k') blackKingSq = idx
                    idx++
                }
            }
        }
        sideToMove = if (parts.getOrNull(1) == "b") Side.BLACK else Side.WHITE
        val castleStr = parts.getOrNull(2) ?: "-"
        castlingRights = 0
        if ('K' in castleStr) castlingRights = castlingRights or CASTLE_WK
        if ('Q' in castleStr) castlingRights = castlingRights or CASTLE_WQ
        if ('k' in castleStr) castlingRights = castlingRights or CASTLE_BK
        if ('q' in castleStr) castlingRights = castlingRights or CASTLE_BQ

        val epStr = parts.getOrNull(3) ?: "-"
        enPassantSquare = if (epStr.length == 2 && epStr[0] in 'a'..'h' && epStr[1] in '1'..'8') {
            ('8' - epStr[1]) * 8 + (epStr[0] - 'a')
        } else {
            -1
        }
        halfMoveClock = parts.getOrNull(4)?.toIntOrNull() ?: 0
        fullMoveNumber = parts.getOrNull(5)?.toIntOrNull() ?: 1
        recomputeZobrist()
    }

    fun toFen(): String {
        val sb = StringBuilder(64)
        for (r in 0..7) {
            var empty = 0
            for (f in 0..7) {
                val p = squares[r * 8 + f]
                if (p == EMPTY) {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(p)
                }
            }
            if (empty > 0) sb.append(empty)
            if (r < 7) sb.append('/')
        }
        sb.append(' ').append(sideToMove.fenChar).append(' ')
        val c = StringBuilder()
        if ((castlingRights and CASTLE_WK) != 0) c.append('K')
        if ((castlingRights and CASTLE_WQ) != 0) c.append('Q')
        if ((castlingRights and CASTLE_BK) != 0) c.append('k')
        if ((castlingRights and CASTLE_BQ) != 0) c.append('q')
        sb.append(if (c.isEmpty()) "-" else c.toString()).append(' ')
        if (enPassantSquare in 0..63) {
            sb.append(('a' + (enPassantSquare % 8)))
            sb.append(('8' - (enPassantSquare / 8)))
        } else {
            sb.append('-')
        }
        sb.append(' ').append(halfMoveClock).append(' ').append(fullMoveNumber)
        return sb.toString()
    }

    private fun recomputeZobrist() {
        var h = 0L
        for (sq in 0..63) {
            val pi = pieceIndex(squares[sq])
            if (pi >= 0) h = h xor ZOBRIST_PIECE[pi][sq]
        }
        if (sideToMove == Side.BLACK) h = h xor ZOBRIST_SIDE
        h = h xor ZOBRIST_CASTLE[castlingRights and 0xF]
        val epFile = if (enPassantSquare in 0..63) enPassantSquare % 8 else 8
        h = h xor ZOBRIST_EP[epFile]
        zobristHash = h
    }

    fun isSquareAttacked(sq: Int, bySide: Side): Boolean {
        val r = sq / 8
        val f = sq % 8
        val byWhite = bySide == Side.WHITE

        // Tốt
        val pawnChar = if (byWhite) 'P' else 'p'
        val pawnRow = if (byWhite) r + 1 else r - 1
        if (pawnRow in 0..7) {
            if (f - 1 >= 0 && squares[pawnRow * 8 + (f - 1)] == pawnChar) return true
            if (f + 1 <= 7 && squares[pawnRow * 8 + (f + 1)] == pawnChar) return true
        }

        // Mã
        val knightChar = if (byWhite) 'N' else 'n'
        for (d in KNIGHT_DIRS) {
            val nr = r + d[0]; val nf = f + d[1]
            if (nr in 0..7 && nf in 0..7 && squares[nr * 8 + nf] == knightChar) return true
        }

        // Vua
        val kingChar = if (byWhite) 'K' else 'k'
        for (d in KING_DIRS) {
            val nr = r + d[0]; val nf = f + d[1]
            if (nr in 0..7 && nf in 0..7 && squares[nr * 8 + nf] == kingChar) return true
        }

        // Tượng / Hậu
        val bishopChar = if (byWhite) 'B' else 'b'
        val queenChar = if (byWhite) 'Q' else 'q'
        for (d in BISHOP_DIRS) {
            var nr = r + d[0]; var nf = f + d[1]
            while (nr in 0..7 && nf in 0..7) {
                val p = squares[nr * 8 + nf]
                if (p != EMPTY) {
                    if (p == bishopChar || p == queenChar) return true
                    break
                }
                nr += d[0]; nf += d[1]
            }
        }

        // Xe / Hậu
        val rookChar = if (byWhite) 'R' else 'r'
        for (d in ROOK_DIRS) {
            var nr = r + d[0]; var nf = f + d[1]
            while (nr in 0..7 && nf in 0..7) {
                val p = squares[nr * 8 + nf]
                if (p != EMPTY) {
                    if (p == rookChar || p == queenChar) return true
                    break
                }
                nr += d[0]; nf += d[1]
            }
        }
        return false
    }

    fun isInCheck(side: Side): Boolean {
        val kSq = if (side == Side.WHITE) whiteKingSq else blackKingSq
        if (kSq !in 0..63) return false
        return isSquareAttacked(kSq, side.opposite())
    }

    fun generateLegalMoves(capturesOnly: Boolean = false): List<ChessMove> {
        val pseudo = ArrayList<ChessMove>(if (capturesOnly) 16 else 40)
        val white = sideToMove == Side.WHITE

        for (sq in 0..63) {
            val p = squares[sq]
            if (p == EMPTY) continue
            if (white && !isWhitePiece(p)) continue
            if (!white && !isBlackPiece(p)) continue

            val r = sq / 8
            val f = sq % 8

            when (p.lowercaseChar()) {
                'p' -> generatePawnMoves(sq, r, f, white, capturesOnly, pseudo)
                'n' -> generateLeapMoves(sq, r, f, white, KNIGHT_DIRS, capturesOnly, pseudo)
                'k' -> {
                    generateLeapMoves(sq, r, f, white, KING_DIRS, capturesOnly, pseudo)
                    if (!capturesOnly) generateCastlingMoves(white, pseudo)
                }
                'b' -> generateSlideMoves(sq, r, f, white, BISHOP_DIRS, capturesOnly, pseudo)
                'r' -> generateSlideMoves(sq, r, f, white, ROOK_DIRS, capturesOnly, pseudo)
                'q' -> {
                    generateSlideMoves(sq, r, f, white, BISHOP_DIRS, capturesOnly, pseudo)
                    generateSlideMoves(sq, r, f, white, ROOK_DIRS, capturesOnly, pseudo)
                }
            }
        }

        val legal = ArrayList<ChessMove>(pseudo.size)
        val mover = sideToMove
        for (m in pseudo) {
            val undo = makeMove(m)
            if (!isInCheck(mover)) {
                legal.add(m)
            }
            unmakeMove(m, undo)
        }
        return legal
    }

    private fun generatePawnMoves(
        sq: Int, r: Int, f: Int, white: Boolean, capturesOnly: Boolean, out: MutableList<ChessMove>
    ) {
        val dir = if (white) -1 else 1
        val startRow = if (white) 6 else 1
        val promoRow = if (white) 0 else 7
        val nextRow = r + dir
        if (nextRow !in 0..7) return

        // Đi thẳng
        if (!capturesOnly) {
            val forward1 = nextRow * 8 + f
            if (squares[forward1] == EMPTY) {
                if (nextRow == promoRow) {
                    out.add(ChessMove(sq, forward1, 'q'))
                    out.add(ChessMove(sq, forward1, 'r'))
                    out.add(ChessMove(sq, forward1, 'b'))
                    out.add(ChessMove(sq, forward1, 'n'))
                } else {
                    out.add(ChessMove(sq, forward1))
                    if (r == startRow) {
                        val forward2 = (r + 2 * dir) * 8 + f
                        if (squares[forward2] == EMPTY) {
                            out.add(ChessMove(sq, forward2))
                        }
                    }
                }
            }
        }

        // Bắt chéo + En passant
        for (df in intArrayOf(-1, 1)) {
            val nf = f + df
            if (nf !in 0..7) continue
            val targetSq = nextRow * 8 + nf
            val target = squares[targetSq]
            val isCapture = target != EMPTY && (if (white) isBlackPiece(target) else isWhitePiece(target))
            val isEp = targetSq == enPassantSquare
            if (isCapture || isEp) {
                if (nextRow == promoRow) {
                    out.add(ChessMove(sq, targetSq, 'q'))
                    out.add(ChessMove(sq, targetSq, 'r'))
                    out.add(ChessMove(sq, targetSq, 'b'))
                    out.add(ChessMove(sq, targetSq, 'n'))
                } else {
                    out.add(ChessMove(sq, targetSq))
                }
            }
        }
    }

    private fun generateLeapMoves(
        sq: Int, r: Int, f: Int, white: Boolean, dirs: Array<IntArray>,
        capturesOnly: Boolean, out: MutableList<ChessMove>
    ) {
        for (d in dirs) {
            val nr = r + d[0]; val nf = f + d[1]
            if (nr !in 0..7 || nf !in 0..7) continue
            val to = nr * 8 + nf
            val target = squares[to]
            if (target == EMPTY) {
                if (!capturesOnly) out.add(ChessMove(sq, to))
            } else if (if (white) isBlackPiece(target) else isWhitePiece(target)) {
                out.add(ChessMove(sq, to))
            }
        }
    }

    private fun generateSlideMoves(
        sq: Int, r: Int, f: Int, white: Boolean, dirs: Array<IntArray>,
        capturesOnly: Boolean, out: MutableList<ChessMove>
    ) {
        for (d in dirs) {
            var nr = r + d[0]; var nf = f + d[1]
            while (nr in 0..7 && nf in 0..7) {
                val to = nr * 8 + nf
                val target = squares[to]
                if (target == EMPTY) {
                    if (!capturesOnly) out.add(ChessMove(sq, to))
                } else {
                    if (if (white) isBlackPiece(target) else isWhitePiece(target)) {
                        out.add(ChessMove(sq, to))
                    }
                    break
                }
                nr += d[0]; nf += d[1]
            }
        }
    }

    private fun generateCastlingMoves(white: Boolean, out: MutableList<ChessMove>) {
        val enemy = if (white) Side.BLACK else Side.WHITE
        if (white && whiteKingSq == 60) {
            if ((castlingRights and CASTLE_WK) != 0 &&
                squares[61] == EMPTY && squares[62] == EMPTY && squares[63] == 'R' &&
                !isSquareAttacked(60, enemy) && !isSquareAttacked(61, enemy) && !isSquareAttacked(62, enemy)
            ) {
                out.add(ChessMove(60, 62))
            }
            if ((castlingRights and CASTLE_WQ) != 0 &&
                squares[59] == EMPTY && squares[58] == EMPTY && squares[57] == EMPTY && squares[56] == 'R' &&
                !isSquareAttacked(60, enemy) && !isSquareAttacked(59, enemy) && !isSquareAttacked(58, enemy)
            ) {
                out.add(ChessMove(60, 58))
            }
        } else if (!white && blackKingSq == 4) {
            if ((castlingRights and CASTLE_BK) != 0 &&
                squares[5] == EMPTY && squares[6] == EMPTY && squares[7] == 'r' &&
                !isSquareAttacked(4, enemy) && !isSquareAttacked(5, enemy) && !isSquareAttacked(6, enemy)
            ) {
                out.add(ChessMove(4, 6))
            }
            if ((castlingRights and CASTLE_BQ) != 0 &&
                squares[3] == EMPTY && squares[2] == EMPTY && squares[1] == EMPTY && squares[0] == 'r' &&
                !isSquareAttacked(4, enemy) && !isSquareAttacked(3, enemy) && !isSquareAttacked(2, enemy)
            ) {
                out.add(ChessMove(4, 2))
            }
        }
    }

    fun makeMove(move: ChessMove): UndoState {
        val moving = squares[move.from]
        val captured = squares[move.to]
        val isEp = moving.lowercaseChar() == 'p' && move.to == enPassantSquare && captured == EMPTY
        val isCastle = moving.lowercaseChar() == 'k' && kotlin.math.abs(move.to - move.from) == 2

        val undo = UndoState(
            captured = if (isEp) squares[if (sideToMove == Side.WHITE) move.to + 8 else move.to - 8] else captured,
            castlingRights = castlingRights,
            enPassantSquare = enPassantSquare,
            halfMoveClock = halfMoveClock,
            fullMoveNumber = fullMoveNumber,
            whiteKingSq = whiteKingSq,
            blackKingSq = blackKingSq,
            zobristHash = zobristHash,
            isEnPassantCapture = isEp,
            isCastling = isCastle
        )

        var h = zobristHash
        // Bỏ EP và quyền nhập thành cũ khỏi hash
        val oldEpFile = if (enPassantSquare in 0..63) enPassantSquare % 8 else 8
        h = h xor ZOBRIST_EP[oldEpFile]
        h = h xor ZOBRIST_CASTLE[castlingRights and 0xF]

        // Xóa quân ở ô xuất phát
        val mIdx = pieceIndex(moving)
        if (mIdx >= 0) h = h xor ZOBRIST_PIECE[mIdx][move.from]
        squares[move.from] = EMPTY

        // Xóa quân bị bắt
        if (isEp) {
            val epCapSq = if (sideToMove == Side.WHITE) move.to + 8 else move.to - 8
            val epIdx = pieceIndex(squares[epCapSq])
            if (epIdx >= 0) h = h xor ZOBRIST_PIECE[epIdx][epCapSq]
            squares[epCapSq] = EMPTY
        } else if (captured != EMPTY) {
            val cIdx = pieceIndex(captured)
            if (cIdx >= 0) h = h xor ZOBRIST_PIECE[cIdx][move.to]
        }

        // Đặt quân đến (hỗ trợ phong cấp)
        val placedPiece = if (move.promotion != '\u0000') {
            if (sideToMove == Side.WHITE) move.promotion.uppercaseChar() else move.promotion.lowercaseChar()
        } else {
            moving
        }
        squares[move.to] = placedPiece
        val pIdx = pieceIndex(placedPiece)
        if (pIdx >= 0) h = h xor ZOBRIST_PIECE[pIdx][move.to]

        // Cập nhật vị trí vua và nhập thành
        if (moving == 'K') {
            whiteKingSq = move.to
            castlingRights = castlingRights and (CASTLE_WK or CASTLE_WQ).inv()
        } else if (moving == 'k') {
            blackKingSq = move.to
            castlingRights = castlingRights and (CASTLE_BK or CASTLE_BQ).inv()
        }
        if (isCastle) {
            when (move.to) {
                62 -> { moveRook(63, 61, 'R').let { h = h xor it } }
                58 -> { moveRook(56, 59, 'R').let { h = h xor it } }
                6 -> { moveRook(7, 5, 'r').let { h = h xor it } }
                2 -> { moveRook(0, 3, 'r').let { h = h xor it } }
            }
        }

        // Mất quyền nhập thành nếu xe di chuyển hoặc bị bắt
        if (move.from == 63 || move.to == 63) castlingRights = castlingRights and CASTLE_WK.inv()
        if (move.from == 56 || move.to == 56) castlingRights = castlingRights and CASTLE_WQ.inv()
        if (move.from == 7 || move.to == 7) castlingRights = castlingRights and CASTLE_BK.inv()
        if (move.from == 0 || move.to == 0) castlingRights = castlingRights and CASTLE_BQ.inv()

        // En passant mới
        enPassantSquare = if (moving.lowercaseChar() == 'p' && kotlin.math.abs(move.to - move.from) == 16) {
            (move.from + move.to) / 2
        } else {
            -1
        }

        halfMoveClock = if (moving.lowercaseChar() == 'p' || captured != EMPTY || isEp) 0 else halfMoveClock + 1
        if (sideToMove == Side.BLACK) fullMoveNumber++
        sideToMove = sideToMove.opposite()

        h = h xor ZOBRIST_SIDE
        h = h xor ZOBRIST_CASTLE[castlingRights and 0xF]
        val newEpFile = if (enPassantSquare in 0..63) enPassantSquare % 8 else 8
        h = h xor ZOBRIST_EP[newEpFile]
        zobristHash = h

        return undo
    }

    private fun moveRook(from: Int, to: Int, rookChar: Char): Long {
        val idx = pieceIndex(rookChar)
        squares[from] = EMPTY
        squares[to] = rookChar
        return ZOBRIST_PIECE[idx][from] xor ZOBRIST_PIECE[idx][to]
    }

    fun unmakeMove(move: ChessMove, undo: UndoState) {
        sideToMove = sideToMove.opposite()
        val movedPiece = if (move.promotion != '\u0000') {
            if (sideToMove == Side.WHITE) 'P' else 'p'
        } else {
            squares[move.to]
        }

        squares[move.from] = movedPiece
        if (undo.isEnPassantCapture) {
            squares[move.to] = EMPTY
            val epCapSq = if (sideToMove == Side.WHITE) move.to + 8 else move.to - 8
            squares[epCapSq] = undo.captured
        } else {
            squares[move.to] = undo.captured
        }

        if (undo.isCastling) {
            when (move.to) {
                62 -> { squares[63] = 'R'; squares[61] = EMPTY }
                58 -> { squares[56] = 'R'; squares[59] = EMPTY }
                6 -> { squares[7] = 'r'; squares[5] = EMPTY }
                2 -> { squares[0] = 'r'; squares[3] = EMPTY }
            }
        }

        castlingRights = undo.castlingRights
        enPassantSquare = undo.enPassantSquare
        halfMoveClock = undo.halfMoveClock
        fullMoveNumber = undo.fullMoveNumber
        whiteKingSq = undo.whiteKingSq
        blackKingSq = undo.blackKingSq
        zobristHash = undo.zobristHash
    }

    fun formatSan(move: ChessMove): String {
        val piece = squares[move.from]
        if (piece == EMPTY) return move.toUci()
        val lower = piece.lowercaseChar()
        if (lower == 'k' && kotlin.math.abs(move.to - move.from) == 2) {
            val base = if (move.to > move.from) "O-O" else "O-O-O"
            return appendCheckSuffix(move, base)
        }
        val sb = StringBuilder()
        val isCapture = squares[move.to] != EMPTY || (lower == 'p' && move.to == enPassantSquare)
        if (lower != 'p') {
            sb.append(piece.uppercaseChar())
        } else if (isCapture) {
            sb.append('a' + (move.from % 8))
        }
        if (isCapture) sb.append('x')
        sb.append('a' + (move.to % 8))
        sb.append('8' - (move.to / 8))
        if (move.promotion != '\u0000') {
            sb.append('=').append(move.promotion.uppercaseChar())
        }
        return appendCheckSuffix(move, sb.toString())
    }

    private fun appendCheckSuffix(move: ChessMove, base: String): String {
        val undo = makeMove(move)
        val suffix = when {
            isInCheck(sideToMove) && generateLegalMoves().isEmpty() -> "#"
            isInCheck(sideToMove) -> "+"
            else -> ""
        }
        unmakeMove(move, undo)
        return base + suffix
    }
}
