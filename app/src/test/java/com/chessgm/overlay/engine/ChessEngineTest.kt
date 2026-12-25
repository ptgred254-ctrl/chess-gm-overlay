package com.chessgm.overlay.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChessEngineTest {

    @Test
    fun startFenRoundTrip() {
        val board = ChessBoard.fromFen(ChessBoard.START_FEN)
        assertEquals(ChessBoard.START_FEN, board.toFen())
        assertEquals(20, board.generateLegalMoves().size)
    }

    @Test
    fun famousPositionsAreValidAndSolvable() {
        val engine = LocalSearchEngine(hashSizeMb = 8)
        for (demo in FamousPositions.ALL) {
            val board = ChessBoard.fromFen(demo.fen)
            val legal = board.generateLegalMoves()
            assertTrue("No legal moves for ${demo.id}", legal.isNotEmpty())

            val output = engine.analyze(board, timeBudgetMs = 250L, maxDepth = 4)
            assertNotNull("Engine returned null move for ${demo.id}", output.eval.bestMove)
            assertTrue("Expected non-empty PV for ${demo.id}", output.eval.pvLine.isNotBlank())
        }
    }

    @Test
    fun operaGameFindsMateOrStrongTactic() {
        val board = ChessBoard.fromFen(FamousPositions.ALL[0].fen)
        val engine = LocalSearchEngine(hashSizeMb = 8)
        val output = engine.analyze(board, timeBudgetMs = 600L, maxDepth = 5)
        assertNotNull(output.eval.bestMove)
        assertEquals("Expected Morphy's 16. Qb8+ mate in 2", "b3b8", output.eval.bestMove?.toUci())
        assertTrue("White should have a forced mate or huge advantage in Opera Game", output.eval.scoreCpWhite > 20000)
    }

    @Test
    fun immortalGameFindsQueenSacrificeMate() {
        val board = ChessBoard.fromFen(FamousPositions.ALL[1].fen)
        val engine = LocalSearchEngine(hashSizeMb = 8)
        val output = engine.analyze(board, timeBudgetMs = 600L, maxDepth = 5)
        assertNotNull(output.eval.bestMove)
        assertEquals("Expected Anderssen's 22. Qf6+ mate in 2", "f3f6", output.eval.bestMove?.toUci())
        assertTrue("White should have a forced mate in Immortal Game", output.eval.scoreCpWhite > 20000)
    }

    @Test
    fun castlingAndMakeUnmakePreserveHash() {
        val fen = "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1"
        val board = ChessBoard.fromFen(fen)
        val initialHash = board.zobristHash
        val initialFen = board.toFen()

        val moves = board.generateLegalMoves()
        assertTrue("Expected kingside castling e1g1", moves.any { it.toUci() == "e1g1" })
        assertTrue("Expected queenside castling e1c1", moves.any { it.toUci() == "e1c1" })

        for (m in moves) {
            val undo = board.makeMove(m)
            board.unmakeMove(m, undo)
            assertEquals("Hash mismatch after ${m.toUci()}", initialHash, board.zobristHash)
            assertEquals("FEN mismatch after ${m.toUci()}", initialFen, board.toFen())
        }
    }
}
