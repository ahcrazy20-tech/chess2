package com.chesshelper.app.engine

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import kotlin.math.abs

/**
 * One engine line. Scores are from the point of view of the side to move (UCI convention).
 */
data class EngineLine(
    val move: String,
    val pv: List<String>,
    val cp: Int?,
    val mate: Int?,
    val depth: Int,
) {
    /** Score for the side to move in centipawns, with mates mapped to +-(10000 - distance). */
    val scoreCp: Int get() = when {
        mate != null -> if (mate > 0) 10000 - abs(mate) * 10 else -10000 + abs(mate) * 10
        else -> cp ?: 0
    }
}

/** Anything that can analyse a FEN. Lets the coach and the analyzer be tested off-device. */
interface ChessEngine : AutoCloseable {
    /** Top [multiPv] lines for [fen], best first. Blocking; call off the main thread. */
    fun analyse(fen: String, depth: Int, multiPv: Int = 1, movetimeMs: Int = 0): List<EngineLine>

    /** A move to play at a given strength (0 = weakest, 20 = full strength). Blocking. */
    fun playMove(fen: String, skillLevel: Int, movetimeMs: Int): String?
}

/**
 * Talks UCI to an engine process over stdin/stdout. Synchronous and thread-safe: each call
 * holds the lock until the engine answers "bestmove".
 */
class UciEngine(private val process: Process) : ChessEngine {
    private val writer = BufferedWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8))
    private val reader = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))
    private val lock = Any()
    private var currentMultiPv = -1
    private var currentSkill = -1

    init {
        send("uci"); readUntil("uciok")
        send("setoption name Hash value 64")
        val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)
        send("setoption name Threads value $threads")
        send("isready"); readUntil("readyok")
    }

    private fun send(cmd: String) { writer.write(cmd); writer.newLine(); writer.flush() }

    private fun readUntil(prefix: String, onLine: (String) -> Unit = {}): String {
        while (true) {
            val line = reader.readLine() ?: throw IllegalStateException("engine process ended")
            onLine(line)
            if (line.startsWith(prefix)) return line
        }
    }

    private fun configure(multiPv: Int, skill: Int) {
        if (multiPv != currentMultiPv) { send("setoption name MultiPV value $multiPv"); currentMultiPv = multiPv }
        if (skill != currentSkill) { send("setoption name Skill Level value $skill"); currentSkill = skill }
    }

    override fun analyse(fen: String, depth: Int, multiPv: Int, movetimeMs: Int): List<EngineLine> = synchronized(lock) {
        configure(multiPv, 20)
        send("position fen $fen")
        send(if (movetimeMs > 0) "go depth $depth movetime $movetimeMs" else "go depth $depth")
        val lines = HashMap<Int, EngineLine>()
        val best = readUntil("bestmove") { l -> parseInfo(l)?.let { (k, v) -> lines[k] = v } }
        val out = lines.toSortedMap().values.toMutableList()
        if (out.isEmpty()) {
            val mv = best.split(" ").getOrNull(1)
            if (mv != null && mv != "(none)") out.add(EngineLine(mv, listOf(mv), 0, null, 0))
        }
        out
    }

    override fun playMove(fen: String, skillLevel: Int, movetimeMs: Int): String? = synchronized(lock) {
        configure(1, skillLevel.coerceIn(0, 20))
        send("position fen $fen")
        send("go movetime $movetimeMs")
        val best = readUntil("bestmove")
        best.split(" ").getOrNull(1)?.takeIf { it != "(none)" }
    }

    override fun close() {
        try { send("quit") } catch (_: Exception) {}
        try { writer.close(); reader.close() } catch (_: Exception) {}
        process.destroy()
    }

    companion object {
        /** Parses an "info ... multipv k ... score ... pv ..." line. Returns (multipv index, line). */
        fun parseInfo(line: String): Pair<Int, EngineLine>? {
            if (!line.startsWith("info") || " pv " !in line || " score " !in line) return null
            if (" lowerbound" in line || " upperbound" in line) return null
            val t = line.split(" ").filter { it.isNotEmpty() }
            fun intAfter(key: String): Int? = t.indexOf(key).takeIf { it >= 0 }?.let { t.getOrNull(it + 1)?.toIntOrNull() }
            val depth = intAfter("depth") ?: 0
            val mpv = intAfter("multipv") ?: 1
            val si = t.indexOf("score")
            var cp: Int? = null; var mate: Int? = null
            when (t.getOrNull(si + 1)) {
                "cp" -> cp = t.getOrNull(si + 2)?.toIntOrNull()
                "mate" -> mate = t.getOrNull(si + 2)?.toIntOrNull()
            }
            val pv = t.drop(t.indexOf("pv") + 1)
            if (pv.isEmpty()) return null
            return mpv to EngineLine(pv[0], pv, cp, mate, depth)
        }
    }
}
