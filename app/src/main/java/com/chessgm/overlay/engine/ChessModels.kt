package com.chessgm.overlay.engine

/**
 * Các mô hình dữ liệu cốt lõi cho cờ vua và kết quả phân tích AI.
 */
data class ChessMove(
    val from: Int, // 0 = a8 ... 63 = h1
    val to: Int,   // 0 = a8 ... 63 = h1
    val promotion: Char = '\u0000' // 'q', 'r', 'b', 'n' hoặc '\u0000'
) {
    fun toUci(): String {
        val fromFile = ('a' + (from % 8))
        val fromRank = ('8' - (from / 8))
        val toFile = ('a' + (to % 8))
        val toRank = ('8' - (to / 8))
        return if (promotion != '\u0000') {
            "$fromFile$fromRank$toFile$toRank${promotion.lowercaseChar()}"
        } else {
            "$fromFile$fromRank$toFile$toRank"
        }
    }

    val fromFile: Int get() = from % 8
    val fromRank: Int get() = from / 8
    val toFile: Int get() = to % 8
    val toRank: Int get() = to / 8

    companion object {
        fun fromUci(uci: String): ChessMove? {
            if (uci.length < 4) return null
            val f1 = uci[0] - 'a'
            val r1 = '8' - uci[1]
            val f2 = uci[2] - 'a'
            val r2 = '8' - uci[3]
            if (f1 !in 0..7 || r1 !in 0..7 || f2 !in 0..7 || r2 !in 0..7) return null
            val promo = if (uci.length >= 5) uci[4].lowercaseChar() else '\u0000'
            return ChessMove(r1 * 8 + f1, r2 * 8 + f2, promo)
        }
    }
}

enum class Side(val fenChar: Char, val labelVi: String) {
    WHITE('w', "Trắng"),
    BLACK('b', "Đen");

    fun opposite(): Side = if (this == WHITE) BLACK else WHITE
}

data class EngineEval(
    val bestMove: ChessMove?,
    val bestMoveSan: String,
    val scoreCpWhite: Int, // Dương = Trắng lợi thế, Âm = Đen lợi thế
    val mateIn: Int? = null,
    val depth: Int = 0,
    val nodes: Long = 0L,
    val elapsedMs: Long = 0L,
    val pvLine: String = "",
    val sourceName: String = "Local Kotlin Engine"
)

data class MaiaSuggestion(
    val move: ChessMove?,
    val moveSan: String,
    val confidence: Float, // 0..1
    val sourceName: String,
    val isModelLoaded: Boolean
)

data class AnalysisResult(
    val fen: String,
    val sideToMove: Side,
    val maiaMove: MaiaSuggestion,
    val engineEval: EngineEval,
    val centipawnLoss: Int, // CPL của nước đi Maia so với nước đi tối ưu tuyệt đối của Engine
    val totalMs: Long
)

data class DemoPosition(
    val id: String,
    val title: String,
    val subtitle: String,
    val fen: String,
    val suggestedHumanUci: String,
    val note: String
)

object FamousPositions {
    val ALL: List<DemoPosition> = listOf(
        DemoPosition(
            id = "opera_game",
            title = "Opera Game (1858)",
            subtitle = "Paul Morphy — Đòn hy sinh Hậu 16. Qb8+!",
            fen = "4kb1r/p2n1ppp/4q3/4p1B1/4P3/1Q6/PPP2PPP/2KR4 w - - 0 16",
            suggestedHumanUci = "b3b8",
            note = "Morphy hy sinh Hậu 16. Qb8+ Nxb8 17. Rd8# chiếu hết kinh điển."
        ),
        DemoPosition(
            id = "immortal_game",
            title = "Immortal Game (1851)",
            subtitle = "Adolf Anderssen — Sát cục 22. Qf6+!",
            fen = "r1bk2nr/p2p1pNp/n2B4/1p1NP2P/6P1/3P1Q2/P1P1K3/q5b1 w - - 1 22",
            suggestedHumanUci = "f3f6",
            note = "Anderssen hy sinh Hậu 22. Qf6+ Nxf6 23. Be7# chiếu hết bất tử."
        ),
        DemoPosition(
            id = "century_game",
            title = "Game of the Century (1956)",
            subtitle = "Bobby Fischer — Phản công 17... Be6!!",
            fen = "r3r1k1/pp3pbp/1qp3p1/2B5/2BP2b1/Q1n2N2/P4PPP/3R1K1R b - - 1 17",
            suggestedHumanUci = "g4e6",
            note = "Fischer 13 tuổi bỏ Hậu chơi 17... Be6!! mở cuộc phản công thắng tuyệt đối."
        )
    )
}
