package com.chesshelper.app.analysis

import com.chesshelper.app.OpeningBook
import com.chesshelper.app.chess.Game
import com.chesshelper.app.chess.Move
import com.chesshelper.app.chess.Position
import com.chesshelper.app.chess.isWhitePiece
import com.chesshelper.app.chess.pieceValue
import com.chesshelper.app.coach.Coach
import com.chesshelper.app.engine.ChessEngine
import com.chesshelper.app.engine.EngineLine
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

enum class MoveClass(val label: String, val symbol: String, val color: Int) {
    BRILLIANT("Brilliant", "!!", 0xFF1BACA6.toInt()),
    GREAT("Great move", "!", 0xFF5C8BB0.toInt()),
    BEST("Best", "★", 0xFF81B64C.toInt()),
    EXCELLENT("Excellent", "👍", 0xFF96BC4B.toInt()),
    GOOD("Good", "✓", 0xFF95AF8A.toInt()),
    BOOK("Book", "📖", 0xFFA88865.toInt()),
    INACCURACY("Inaccuracy", "?!", 0xFFF7C631.toInt()),
    MISTAKE("Mistake", "?", 0xFFE69F00.toInt()),
    MISS("Missed win", "✗", 0xFFEE6B55.toInt()),
    BLUNDER("Blunder", "??", 0xFFCA3431.toInt()),
}

data class MoveReport(
    val ply: Int,                 // 0-based index into the game's moves
    val moveNumber: Int,
    val white: Boolean,           // who played it
    val san: String,
    val uci: String,
    val bestSan: String,
    val bestUci: String,
    val classification: MoveClass,
    val accuracy: Double,         // 0..100
    val winBefore: Double,        // mover's win chance before, 0..100
    val winAfter: Double,         // mover's win chance after
    val cpLoss: Int,
    val evalAfterWhiteCp: Int,    // white POV, for the graph
    val explanation: Coach.Explanation,
    val fenBefore: String,
)

data class PlayerReport(
    val name: String,
    val accuracy: Double,
    val acpl: Int,
    val estimatedRating: Int,
    val counts: Map<MoveClass, Int>,
    val openingAccuracy: Double?,
    val middlegameAccuracy: Double?,
    val endgameAccuracy: Double?,
)

data class GameReport(
    val moves: List<MoveReport>,
    val white: PlayerReport,
    val black: PlayerReport,
    val opening: String,
    val result: String,
    val keyMoments: List<MoveReport>,
    val bestMoveOfGame: MoveReport?,
    val summary: String,
    val whiteWinChanceByPly: List<Double>,   // index 0 = start position
)

/**
 * Post-game review: runs the engine over every position, rates each move
 * (Brilliant ... Blunder), and computes per-player accuracy the same way Lichess does
 * (win-chance based), plus an estimated performance rating, phase accuracy and key moments.
 */
class GameAnalyzer(private val engine: ChessEngine, private val depth: Int = 14) {

    fun interface Progress { fun onProgress(done: Int, total: Int) }

    fun analyze(game: Game, whiteName: String, blackName: String, progress: Progress? = null): GameReport {
        val positions = game.positions
        val n = game.moves.size
        // 1) Engine lines for every position (MultiPV 2 so we can spot "only moves").
        val lines = ArrayList<List<EngineLine>>(positions.size)
        for ((i, pos) in positions.withIndex()) {
            lines.add(if (pos.legalMoves().isEmpty()) emptyList() else engine.analyse(pos.toFen(), depth, 2))
            progress?.onProgress(i + 1, positions.size)
        }
        // 2) Scores from the side-to-move POV for every position.
        val stmScore = positions.indices.map { i -> scoreFor(positions[i], lines[i]) }
        val whiteCp = positions.indices.map { i -> if (positions[i].whiteToMove) stmScore[i] else -stmScore[i] }

        // 3) Book depth: how many plies match the offline opening book.
        var bookPlies = 0
        var openingName = ""
        for (k in 1..minOf(n, 20)) {
            val e = OpeningBook.match(game.sans.take(k)) ?: continue
            if (e.moves.size == k) { bookPlies = k; openingName = e.name }
        }

        // 4) Rate each move.
        val reports = ArrayList<MoveReport>(n)
        var prevClass: MoveClass? = null
        for (i in 0 until n) {
            val pos = positions[i]
            val v = rateMove(pos, game.moves[i], lines[i], lines[i + 1], stmScore[i], stmScore[i + 1], i < bookPlies, prevClass)
            prevClass = v.classification
            reports.add(MoveReport(
                ply = i, moveNumber = pos.fullmoveNumber, white = pos.whiteToMove,
                san = game.sans[i], uci = game.moves[i].uci,
                bestSan = v.bestSan, bestUci = v.bestUci,
                classification = v.classification, accuracy = v.accuracy, winBefore = v.winBefore, winAfter = v.winAfter,
                cpLoss = v.cpLoss, evalAfterWhiteCp = whiteCp[i + 1], explanation = v.explanation, fenBefore = pos.toFen(),
            ))
        }

        val whiteRep = player(whiteName, reports.filter { it.white }, positions)
        val blackRep = player(blackName, reports.filter { !it.white }, positions)
        val key = reports.filter { it.winBefore - it.winAfter >= 15 || it.classification in setOf(MoveClass.BRILLIANT, MoveClass.GREAT) }
            .sortedByDescending { if (it.classification == MoveClass.BRILLIANT) 100.0 else it.winBefore - it.winAfter }
            .take(4).sortedBy { it.ply }
        val bestOfGame = reports.firstOrNull { it.classification == MoveClass.BRILLIANT }
            ?: reports.firstOrNull { it.classification == MoveClass.GREAT }
        val result = game.result.pgn
        return GameReport(
            moves = reports, white = whiteRep, black = blackRep,
            opening = openingName, result = result,
            keyMoments = key, bestMoveOfGame = bestOfGame,
            summary = summarize(whiteRep, blackRep, reports, result, game.resultReason),
            whiteWinChanceByPly = whiteCp.map { winChance(it) },
        )
    }

    data class MoveVerdict(
        val classification: MoveClass,
        val accuracy: Double,
        val winBefore: Double,
        val winAfter: Double,
        val cpLoss: Int,
        val bestSan: String,
        val bestUci: String,
        val explanation: Coach.Explanation,
    )

    /**
     * Rates one move from engine lines of the position before it and the position after it.
     * Used by the full review and by the live coach during a family game.
     */
    fun rateMove(
        pos: Position, move: Move, linesBefore: List<EngineLine>, linesAfter: List<EngineLine>,
        stmBefore: Int = scoreFor(pos, linesBefore), stmAfter: Int = scoreFor(pos.play(move), linesAfter),
        inBook: Boolean = false, prevOpponent: MoveClass? = null,
    ): MoveVerdict {
        val before = stmBefore
        val after = -stmAfter                       // next position is scored for the opponent
        val winBefore = winChance(before)
        val winAfter = winChance(after)
        val drop = max(0.0, winBefore - winAfter)
        val best = linesBefore.firstOrNull()
        val bestMove = best?.let { pos.moveFromUci(it.move) }
        val isBest = bestMove == move
        val cpLoss = (before.coerceIn(-1000, 1000) - after.coerceIn(-1000, 1000)).coerceAtLeast(0)
        val cls = classify(pos, move, isBest, drop, winBefore, winAfter, linesBefore, inBook, prevOpponent)
        val ex = if (cls.ordinal >= MoveClass.INACCURACY.ordinal)
            Coach.explainMistake(pos, move, best, linesAfter.firstOrNull(), cls.label.lowercase())
        else Coach.explainMove(
            pos, move, linesBefore.firstOrNull { it.move == move.uci },
            bestMove = bestMove, inBook = cls == MoveClass.BOOK,
        )
        return MoveVerdict(cls, moveAccuracy(drop), winBefore, winAfter, cpLoss,
            bestMove?.let { pos.san(it) } ?: "", bestMove?.uci ?: "", ex)
    }

    // ------------------------------------------------------------------ scoring

    fun scoreFor(pos: Position, lines: List<EngineLine>): Int = when {
        pos.isCheckmate -> -10000
        pos.legalMoves().isEmpty() -> 0
        else -> lines.firstOrNull()?.scoreCp ?: 0
    }

    private fun classify(
        pos: Position, move: Move, isBest: Boolean, drop: Double, winBefore: Double, winAfter: Double,
        lines: List<EngineLine>, inBook: Boolean, prevOpponent: MoveClass?,
    ): MoveClass {
        if (inBook && drop < 5) return MoveClass.BOOK
        if (drop <= 2.5 && winAfter >= 45 && winBefore < 97 && isSacrifice(pos, move)) return MoveClass.BRILLIANT
        if (isBest && lines.size >= 2 && winBefore < 90) {
            val second = winChance(lines[1].scoreCp)
            val punished = prevOpponent in setOf(MoveClass.MISTAKE, MoveClass.BLUNDER, MoveClass.MISS)
            if (winChance(lines[0].scoreCp) - second >= 20 || (punished && winAfter - winBefore >= -1 && winAfter >= 60)) return MoveClass.GREAT
        }
        if (isBest) return MoveClass.BEST
        return when {
            drop >= 30 -> if (winBefore >= 70 && winAfter >= 15) MoveClass.MISS else MoveClass.BLUNDER
            drop >= 20 -> if (winBefore >= 75) MoveClass.MISS else MoveClass.MISTAKE
            drop >= 10 -> MoveClass.INACCURACY
            drop <= 2.5 -> MoveClass.EXCELLENT
            else -> MoveClass.GOOD
        }
    }

    /** A piece worth 3+ is left where the opponent can win it, and we did not just win material. */
    private fun isSacrifice(pos: Position, move: Move): Boolean {
        val piece = pos[move.from]
        if (piece.lowercaseChar() in "pk" || pieceValue(piece) < 3) return false
        val gained = if (pos.isCapture(move)) pieceValue(pos.capturedPiece(move)) else 0
        val after = pos.play(move)
        if (after.isCheckmate) return false
        val white = isWhitePiece(piece)
        // The moved piece, or another of ours, is now hanging for more than we took.
        for (sq in 0..63) {
            val p = after[sq]
            if (p == '.' || isWhitePiece(p) != white || pieceValue(p) < 3 || p.lowercaseChar() == 'k') continue
            if (Coach.isInDanger(after, sq) && pieceValue(p) > gained) {
                // and the opponent capturing it is legal
                if (after.legalMoves().any { it.to == sq }) return true
            }
        }
        return false
    }

    private fun player(name: String, moves: List<MoveReport>, positions: List<Position>): PlayerReport {
        fun phaseOf(r: MoveReport): Int {
            val pos = positions[r.ply]
            return when {
                r.ply < 20 && pos.pieceCount() > 26 -> 0
                pos.pieceCount() <= 14 -> 2
                else -> 1
            }
        }
        fun acc(list: List<MoveReport>) = if (list.isEmpty()) null else gameAccuracy(list.map { it.accuracy })
        val accuracy = gameAccuracy(moves.map { it.accuracy })
        val acpl = if (moves.isEmpty()) 0 else moves.map { it.cpLoss }.average().roundToInt()
        return PlayerReport(
            name = name, accuracy = accuracy, acpl = acpl,
            estimatedRating = estimateRating(accuracy, acpl, moves.size),
            counts = MoveClass.values().associateWith { c -> moves.count { it.classification == c } },
            openingAccuracy = acc(moves.filter { phaseOf(it) == 0 }),
            middlegameAccuracy = acc(moves.filter { phaseOf(it) == 1 }),
            endgameAccuracy = acc(moves.filter { phaseOf(it) == 2 }),
        )
    }

    private fun summarize(w: PlayerReport, b: PlayerReport, moves: List<MoveReport>, result: String, reason: String): String {
        val sb = StringBuilder()
        val outcome = when (result) {
            "1-0" -> "${w.name} won" + if (reason.isNotEmpty()) " by $reason." else "."
            "0-1" -> "${b.name} won" + if (reason.isNotEmpty()) " by $reason." else "."
            "1/2-1/2" -> "The game was drawn" + if (reason.isNotEmpty()) " by $reason." else "."
            else -> "The game was not finished."
        }
        sb.append(outcome).append(' ')
        val better = if (w.accuracy >= b.accuracy) w else b
        sb.append("${better.name} played more accurately (${"%.1f".format(better.accuracy)}%). ")
        val turning = moves.maxByOrNull { it.winBefore - it.winAfter }
        if (turning != null && turning.winBefore - turning.winAfter >= 20) {
            val who = if (turning.white) w.name else b.name
            val num = "${turning.moveNumber}${if (turning.white) "." else "..."}"
            sb.append("The turning point was $num${turning.san} by $who; ${turning.bestSan} was the move. ")
        }
        for (p in listOf(w, b)) sb.append(praise(p)).append(' ')
        return sb.toString().trim()
    }

    private fun praise(p: PlayerReport): String = when {
        p.accuracy >= 90 -> "${p.name}: outstanding, near-engine play!"
        p.accuracy >= 80 -> "${p.name}: a strong, impressive game."
        p.accuracy >= 70 -> "${p.name}: solid play with a few slips."
        p.accuracy >= 55 -> "${p.name}: good fight; check the mistakes to level up."
        else -> "${p.name}: tough game; the key moments below show what to practise."
    }

    companion object {
        /** Lichess win-chance model: centipawns (side POV) to 0..100. */
        fun winChance(cp: Int): Double {
            val c = cp.coerceIn(-1000, 1000)
            return 50 + 50 * (2 / (1 + exp(-0.00368208 * c)) - 1)
        }

        /** Lichess per-move accuracy from the drop in win chance. */
        fun moveAccuracy(winDrop: Double): Double =
            (103.1668 * exp(-0.04354 * winDrop) - 3.1669 + 1).coerceIn(0.0, 100.0)

        /** Blend of arithmetic and harmonic mean, so one blunder hurts like it should. */
        fun gameAccuracy(acc: List<Double>): Double {
            if (acc.isEmpty()) return 0.0
            val mean = acc.average()
            val harmonic = acc.size / acc.sumOf { 1.0 / it.coerceAtLeast(1.0) }
            return ((mean + harmonic) / 2).coerceIn(0.0, 100.0)
        }

        /**
         * Rough performance-rating estimate from accuracy and average centipawn loss.
         * Only a fun ballpark; short games are pulled toward 1200.
         */
        fun estimateRating(accuracy: Double, acpl: Int, moves: Int): Int {
            val table = listOf(0.0 to 300.0, 40.0 to 500.0, 55.0 to 800.0, 65.0 to 1050.0, 72.0 to 1300.0, 78.0 to 1550.0,
                83.0 to 1800.0, 87.0 to 2050.0, 91.0 to 2300.0, 94.0 to 2550.0, 97.0 to 2800.0, 100.0 to 3100.0)
            var r = table.last().second
            for (k in 1 until table.size) {
                val (a0, r0) = table[k - 1]; val (a1, r1) = table[k]
                if (accuracy <= a1) { r = r0 + (r1 - r0) * (accuracy - a0) / (a1 - a0); break }
            }
            if (acpl > 150) r = minOf(r, 900.0)
            val weight = (moves / 25.0).coerceAtMost(1.0)
            return ((r * weight + 1200 * (1 - weight)) / 50).roundToInt() * 50
        }
    }
}
