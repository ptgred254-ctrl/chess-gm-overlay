package com.chessgm.overlay.engine

import android.util.Log
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * Cầu nối UCI tùy chọn cho binary Stockfish cục bộ (nếu người dùng nạp thêm).
 * Tự động giới hạn Threads = 2, Hash = 32MB, movetime = 400ms để bảo vệ máy tầm trung.
 * Nếu chưa có binary hoặc Android chặn exec, trả về null để tự fallback sang LocalSearchEngine.
 */
class StockfishUciBridge(
    private val threads: Int = 2,
    private val hashMb: Int = 32
) {
    private val tag = "StockfishUciBridge"
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private var activePath: String? = null

    fun ensureStarted(binaryFile: File?): Boolean {
        if (binaryFile == null || !binaryFile.exists() || !binaryFile.canExecute()) {
            stop()
            return false
        }
        if (process != null && activePath == binaryFile.absolutePath) {
            return true
        }
        stop()
        return try {
            val proc = ProcessBuilder(binaryFile.absolutePath)
                .redirectErrorStream(true)
                .start()
            val w = BufferedWriter(OutputStreamWriter(proc.outputStream))
            val r = BufferedReader(InputStreamReader(proc.inputStream))

            w.write("uci\n")
            w.write("setoption name Threads value ${threads.coerceIn(1, 2)}\n")
            w.write("setoption name Hash value ${hashMb.coerceIn(16, 32)}\n")
            w.write("isready\n")
            w.flush()

            var ready = false
            val limit = System.currentTimeMillis() + 2000L
            while (System.currentTimeMillis() < limit) {
                if (r.ready()) {
                    val line = r.readLine() ?: break
                    if (line.trim() == "readyok") {
                        ready = true
                        break
                    }
                } else {
                    Thread.sleep(15)
                }
            }

            if (ready) {
                process = proc
                writer = w
                reader = r
                activePath = binaryFile.absolutePath
                true
            } else {
                proc.destroyForcibly()
                false
            }
        } catch (e: Exception) {
            Log.w(tag, "Không khởi chạy được Stockfish UCI, chuyển sang engine Kotlin: ${e.message}")
            stop()
            false
        }
    }

    suspend fun analyze(
        board: ChessBoard,
        binaryFile: File?,
        moveTimeMs: Long = 400L
    ): EngineEval? = withTimeoutOrNull(moveTimeMs + 900L) {
        if (!ensureStarted(binaryFile)) return@withTimeoutOrNull null
        val w = writer ?: return@withTimeoutOrNull null
        val r = reader ?: return@withTimeoutOrNull null
        val start = System.currentTimeMillis()

        try {
            w.write("position fen ${board.toFen()}\n")
            w.write("go movetime ${moveTimeMs.coerceIn(200L, 600L)}\n")
            w.flush()

            var scoreCpSide = 0
            var mateSide: Int? = null
            var depth = 0
            var nodes = 0L
            var pv = ""
            var bestMoveUci: String? = null

            while (true) {
                val line = r.readLine() ?: break
                if (line.startsWith("info ")) {
                    val tokens = line.split(' ')
                    var i = 0
                    while (i < tokens.size) {
                        when (tokens[i]) {
                            "depth" -> tokens.getOrNull(i + 1)?.toIntOrNull()?.let { depth = it }
                            "nodes" -> tokens.getOrNull(i + 1)?.toLongOrNull()?.let { nodes = it }
                            "cp" -> {
                                tokens.getOrNull(i + 1)?.toIntOrNull()?.let {
                                    scoreCpSide = it
                                    mateSide = null
                                }
                            }
                            "mate" -> {
                                tokens.getOrNull(i + 1)?.toIntOrNull()?.let { mateSide = it }
                            }
                            "pv" -> {
                                pv = tokens.subList(i + 1, minOf(tokens.size, i + 6)).joinToString(" ")
                                i = tokens.size
                            }
                        }
                        i++
                    }
                } else if (line.startsWith("bestmove ")) {
                    bestMoveUci = line.split(' ').getOrNull(1)
                    break
                }
            }

            val move = bestMoveUci?.let { ChessMove.fromUci(it) }
            val scoreWhite = if (board.sideToMove == Side.WHITE) scoreCpSide else -scoreCpSide
            val mateWhite = mateSide?.let { if (board.sideToMove == Side.WHITE) it else -it }
            val san = move?.let { board.formatSan(it) } ?: "-"

            EngineEval(
                bestMove = move,
                bestMoveSan = san,
                scoreCpWhite = scoreWhite,
                mateIn = mateWhite,
                depth = depth,
                nodes = nodes,
                elapsedMs = System.currentTimeMillis() - start,
                pvLine = pv,
                sourceName = "Stockfish UCI (${threads}T/${hashMb}MB)"
            )
        } catch (e: Exception) {
            Log.w(tag, "Lỗi đọc luồng UCI: ${e.message}")
            stop()
            null
        }
    }

    fun stop() {
        try {
            writer?.write("quit\n")
            writer?.flush()
        } catch (_: Exception) {
        }
        try { writer?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { process?.destroyForcibly() } catch (_: Exception) {}
        writer = null
        reader = null
        process = null
        activePath = null
    }
}
