package com.chesshelper.app.coach

import com.chesshelper.app.chess.Move
import com.chesshelper.app.chess.Position
import com.chesshelper.app.chess.fileOf
import com.chesshelper.app.chess.isWhitePiece
import com.chesshelper.app.chess.pieceName
import com.chesshelper.app.chess.pieceValue
import com.chesshelper.app.chess.rankOf
import com.chesshelper.app.chess.sqName
import com.chesshelper.app.engine.EngineLine
import kotlin.math.abs

/**
 * The AI coach: turns engine numbers into plain-language reasons a family can follow.
 *
 * Everything runs offline. The engine tells us *which* move is best and the line that follows;
 * the coach looks at the board before and after the move (captures, threats, forks, checks,
 * king safety, development, the centre, passed pawns, the engine's follow-up) and says *why*.
 */
object Coach {

    data class Explanation(
        val headline: String,          // one short sentence
        val reasons: List<String>,     // bullet points, most important first
        val continuation: String = "", // "Likely continuation: 12...Nf6 13.Bxf7+"
    ) {
        fun asText(): String = buildString {
            append(headline)
            for (r in reasons) append("\n• ").append(r)
            if (continuation.isNotEmpty()) append("\n").append(continuation)
        }
    }

    // ------------------------------------------------------------------ public API

    /**
     * Why is [move] a good move in [pos]? [line] is the engine line that starts with this move
     * (its score is from the mover's point of view), if known.
     */
    fun explainMove(
        pos: Position,
        move: Move,
        line: EngineLine? = null,
        bestMove: Move? = null,   // the engine's choice, when [move] is not it
        inBook: Boolean = false,
    ): Explanation {
        val san = pos.san(move)
        val reasons = tacticalReasons(pos, move).toMutableList()
        line?.let { evalReason(it)?.let(reasons::add) }
        if (reasons.isEmpty()) reasons.add(quietReason(pos, move))
        if (inBook) reasons.add(0, "It is a well-known opening move that strong players use all the time.")
        val notBest = bestMove != null && bestMove != move
        if (notBest) reasons.add("The engine slightly preferred ${pos.san(bestMove!!)}, but this is fine too.")
        val headline = when {
            inBook -> "$san is a book move."
            notBest -> "$san is a good move."
            else -> headlineFor(pos, move, san, line)
        }
        return Explanation(headline, reasons.distinct().take(5), if (notBest) "" else continuation(pos, line))
    }

    /**
     * Compares a played move with the engine's best move and explains the difference.
     * [bestLine] is the engine's best line in [pos]; [replyLine] is the engine's best line in the
     * position after the played move (the opponent's best answer), both from the side-to-move POV.
     */
    fun explainMistake(
        pos: Position,
        played: Move,
        bestLine: EngineLine?,
        replyLine: EngineLine?,
        label: String,
    ): Explanation {
        val playedSan = pos.san(played)
        val reasons = mutableListOf<String>()
        val after = pos.play(played)

        // What goes wrong after the played move?
        val reply = replyLine?.let { after.moveFromUci(it.move) }
        if (reply != null) {
            val replySan = after.san(reply)
            val punish = tacticalReasons(after, reply).firstOrNull()
            reasons.add(
                if (punish != null) "After $playedSan the opponent has $replySan: ${punish.replaceFirstChar { it.lowercase() }}"
                else "After $playedSan the opponent answers $replySan and takes over."
            )
        }
        hangingAfter(pos, played)?.let(reasons::add)

        // What was better?
        val best = bestLine?.let { pos.moveFromUci(it.move) }
        if (best != null && best != played) {
            val bestSan = pos.san(best)
            val why = tacticalReasons(pos, best).firstOrNull() ?: quietReason(pos, best)
            reasons.add("Better was $bestSan: ${why.replaceFirstChar { it.lowercase() }}")
        }
        if (bestLine != null && replyLine != null) {
            val lost = (bestLine.scoreCp + replyLine.scoreCp).coerceAtLeast(0)  // reply score is the opponent's POV
            if (lost in 50..2000) reasons.add("This cost about ${"%.1f".format(lost / 100.0)} pawns of advantage.")
            if (bestLine.mate != null && bestLine.mate > 0 && (replyLine.mate == null || replyLine.mate > 0))
                reasons.add("There was a forced checkmate in ${bestLine.mate} and it slipped away.")
        }
        if (reasons.isEmpty()) reasons.add("The engine prefers another plan here.")
        val headline = "$playedSan is ${articleFor(label)} $label."
        return Explanation(headline, reasons.distinct().take(4), continuation(pos, bestLine, prefix = "Best line"))
    }

    /** Short description of an evaluation for the side it belongs to. */
    fun describeEval(scoreCp: Int, mate: Int?): String = when {
        mate != null && mate > 0 -> "forced mate in $mate"
        mate != null && mate <= 0 -> "getting mated"
        scoreCp >= 500 -> "winning"
        scoreCp >= 200 -> "clearly better"
        scoreCp >= 70 -> "slightly better"
        scoreCp > -70 -> "about equal"
        scoreCp > -200 -> "slightly worse"
        scoreCp > -500 -> "clearly worse"
        else -> "losing"
    }

    // ------------------------------------------------------------------ building blocks

    private fun articleFor(word: String) = if ((word.firstOrNull()?.lowercaseChar() ?: 'x') in "aeiou") "an" else "a"

    private fun headlineFor(pos: Position, move: Move, san: String, line: EngineLine?): String {
        val after = pos.play(move)
        val piece = pos[move.from]
        return when {
            after.isCheckmate -> "$san is checkmate!"
            line?.mate != null && line.mate > 0 -> "$san starts a forced checkmate in ${line.mate}."
            pos.isCapture(move) && isFreeCapture(pos, move) -> "$san wins material."
            pos.isCastle(move) -> "$san gets the king to safety."
            move.promotion != null -> "$san makes a new ${pieceName(move.promotion)}."
            after.inCheck() -> "$san attacks the king with check."
            forkTargets(after, move.to).size >= 2 -> "$san is a fork!"
            else -> "$san is the strongest ${pieceName(piece)} move here."
        }
    }

    /** Concrete board reasons, most forcing first. */
    fun tacticalReasons(pos: Position, move: Move): List<String> {
        val out = mutableListOf<String>()
        val after = pos.play(move)
        val piece = pos[move.from]
        val name = pieceName(piece)
        val white = isWhitePiece(piece)
        val enemy = if (white) "Black" else "White"

        if (after.isCheckmate) { out.add("It is checkmate: the king is attacked and has no way out."); return out }
        if (after.isStalemate) out.add("Careful: this is stalemate, so the game is a draw.")

        // Sacrifice (said first: it is the surprising part)
        val gained = if (pos.isCapture(move)) pieceValue(pos.capturedPiece(move)) else 0
        val sacrifice = piece.lowercaseChar() != 'k' && pieceValue(piece) >= 3 && pieceValue(piece) > gained &&
            isInDanger(after, move.to) && !isFreeCapture(pos, move)
        if (sacrifice) {
            out.add(if (pos.isCapture(move)) "It gives up the $name for a ${pieceName(pos.capturedPiece(move))} on purpose: taking back walks into a strong follow-up."
                    else "It offers the $name as a sacrifice: taking it would walk into a strong follow-up.")
        }

        // Captures and trades
        if (pos.isCapture(move)) {
            val victim = pos.capturedPiece(move)
            val vName = pieceName(victim)
            val defended = after.isAttacked(move.to, !white)
            out.add(when {
                !defended -> "It takes the $vName on ${sqName(move.to)}, and nothing can take back."
                pieceValue(victim) > pieceValue(piece) -> "It wins material: the $name (${pieceValue(piece)}) takes a $vName (${pieceValue(victim)})."
                pieceValue(victim) == pieceValue(piece) -> "It trades ${name}s, which keeps things simple."
                else -> "It takes the $vName on ${sqName(move.to)}."
            })
        }
        if (move.promotion != null) out.add("The pawn reaches the last rank and becomes a ${pieceName(move.promotion)}.")

        // Checks
        if (after.inCheck() && !after.isCheckmate) {
            val replies = after.legalMoves().size
            out.add(if (replies <= 2) "It gives check and leaves the king almost no moves." else "It gives check, so $enemy must deal with the king first.")
        }
        if (pos.inCheck()) {
            out.add(when {
                piece.lowercaseChar() == 'k' -> "It walks the king out of check to a safe square."
                pos.isCapture(move) && pos.attackers(pos.kingSquare(white), !white).contains(move.to) -> "It gets out of check by capturing the attacker."
                else -> "It blocks the check."
            })
        }

        // Forks and new threats from the moved piece
        val targets = forkTargets(after, move.to)
        if (targets.size >= 2) {
            out.add("Fork: the $name attacks ${targets.joinToString(" and ") { "the ${pieceName(after[it])} on ${sqName(it)}" }} at the same time.")
        } else if (targets.size == 1 && !after.inCheck()) {
            val t = targets[0]
            out.add("It attacks the ${pieceName(after[t])} on ${sqName(t)}.")
        }

        // Discovered attacks: other pieces that now see a valuable target
        if (!pos.isCastle(move)) {
            val discovered = discoveredTargets(pos, after, move)
            if (discovered != null) out.add(discovered)
        }

        // What does the move threaten next turn?
        if (!after.inCheck() && !after.isStalemate) threatReason(after)?.let(out::add)

        // Saving a piece that was in danger
        if (!pos.isCapture(move) && piece.lowercaseChar() != 'k' && isInDanger(pos, move.from)) {
            out.add("It moves the $name out of danger: it was under attack on ${sqName(move.from)}.")
        }

        // Castling
        if (pos.isCastle(move)) out.add("Castling hides the king behind pawns and brings the rook toward the centre.")
        return out
    }

    private fun quietReason(pos: Position, move: Move): String {
        val piece = pos[move.from]
        val type = piece.lowercaseChar()
        val white = isWhitePiece(piece)
        val homeRank = if (white) 0 else 7
        val center = setOf(27, 28, 35, 36)              // d4 e4 d5 e5
        val bigCenter = setOf(18, 19, 20, 21, 26, 29, 34, 37, 42, 43, 44, 45) + center
        val early = pos.fullmoveNumber <= 12
        return when {
            type == 'p' && move.to in center -> "It puts a pawn in the centre and claims space."
            type == 'p' && isPassedPawn(pos.play(move), move.to) -> "It pushes a passed pawn closer to promotion."
            type in "nb" && rankOf(move.from) == homeRank && early -> "It develops the ${pieceName(piece)} toward the centre so it joins the game."
            type in "nbq" && move.to in bigCenter -> "It brings the ${pieceName(piece)} to a strong central square."
            type == 'r' && isOpenFile(pos, fileOf(move.to)) -> "It puts the rook on an open file where it is most active."
            type == 'k' && pos.pieceCount() <= 12 -> "In the endgame the king is a fighter: it walks toward the action."
            type == 'p' && early && fileOf(move.from) in 5..7 -> "It makes room or gains space on the kingside."
            else -> "It improves the position quietly and keeps every piece safe."
        }
    }

    private fun evalReason(line: EngineLine): String? = when {
        line.mate != null && line.mate > 0 -> null  // headline already says it
        line.scoreCp >= 300 -> "After this you are ${describeEval(line.scoreCp, line.mate)} (${fmt(line.scoreCp)})."
        line.scoreCp <= -300 -> "It is the best try in a hard position (${fmt(line.scoreCp)})."
        else -> null
    }

    private fun fmt(cp: Int) = (if (cp >= 0) "+" else "") + "%.1f".format(cp / 100.0)

    private fun continuation(pos: Position, line: EngineLine?, prefix: String = "Likely continuation"): String {
        if (line == null || line.pv.size < 2) return ""
        val sans = pos.pvToSan(line.pv, 5)
        if (sans.size < 2) return ""
        val sb = StringBuilder("$prefix: ")
        var num = pos.fullmoveNumber
        var white = pos.whiteToMove
        for ((i, s) in sans.withIndex()) {
            if (white) sb.append("$num.") else if (i == 0) sb.append("$num...")
            sb.append(s).append(' ')
            if (!white) num++
            white = !white
        }
        return sb.toString().trim()
    }

    // ------------------------------------------------------------------ board helpers

    /** True if the piece on [sq] can be taken with profit (undefended, or attacked by something cheaper). */
    fun isInDanger(pos: Position, sq: Int): Boolean {
        val p = pos[sq]; if (p == '.' || p.lowercaseChar() == 'k') return false
        val white = isWhitePiece(p)
        val attackers = pos.attackers(sq, !white)
        if (attackers.isEmpty()) return false
        val defenders = pos.attackers(sq, white)
        if (defenders.isEmpty()) return true
        return attackers.any { pieceValue(pos[it]) < pieceValue(p) }
    }

    private fun isFreeCapture(pos: Position, move: Move): Boolean {
        if (!pos.isCapture(move)) return false
        val after = pos.play(move)
        val white = pos.whiteToMove
        val victim = pieceValue(pos.capturedPiece(move))
        val mover = pieceValue(pos[move.from])
        return !after.isAttacked(move.to, !white) || victim > mover
    }

    /** Enemy pieces the piece on [sq] now attacks that are worth attacking (king, undefended, or more valuable). */
    private fun forkTargets(after: Position, sq: Int): List<Int> {
        val p = after[sq]; if (p == '.') return emptyList()
        val white = isWhitePiece(p)
        return after.attacksFrom(sq).filter { t ->
            val v = after[t]
            v != '.' && isWhitePiece(v) != white && v.lowercaseChar() != 'p' &&
                (v.lowercaseChar() == 'k' || pieceValue(v) > pieceValue(p) || after.attackers(t, !white).isEmpty())
        }
    }

    private fun discoveredTargets(before: Position, after: Position, move: Move): String? {
        val white = before.whiteToMove
        for (sq in 0..63) {
            if (sq == move.to) continue
            val p = after[sq]
            if (p == '.' || isWhitePiece(p) != white || p.lowercaseChar() !in "brq") continue
            val now = after.attacksFrom(sq).filter { t ->
                val v = after[t]
                v != '.' && isWhitePiece(v) != white && (v.lowercaseChar() == 'k' || pieceValue(v) > pieceValue(p))
            }
            val was = before.attacksFrom(sq).toSet()
            val fresh = now.filter { it !in was }
            if (fresh.isNotEmpty()) {
                val t = fresh.first()
                return if (after[t].lowercaseChar() == 'k') "Discovered check: moving away opens the ${pieceName(p)}'s line to the king."
                else "Discovered attack: moving away lets the ${pieceName(p)} hit the ${pieceName(after[t])} on ${sqName(t)}."
            }
        }
        return null
    }

    /** Looks at the position as if the mover could move again: mate threats, then winning captures. */
    private fun threatReason(after: Position): String? {
        val f = after.toFen().split(" ").toMutableList()
        f[1] = if (after.whiteToMove) "b" else "w"; f[3] = "-"
        val again = try { Position.fromFen(f.joinToString(" ")) } catch (e: Exception) { return null }
        if (again.inCheck(!again.whiteToMove)) return null
        val moves = again.legalMoves()
        moves.firstOrNull { again.play(it).isCheckmate }?.let { return "It threatens checkmate with ${again.san(it)} next move." }
        val win = moves.filter { again.isCapture(it) && isFreeCapture(again, it) && pieceValue(again.capturedPiece(it)) >= 1 }
            .maxByOrNull { pieceValue(again.capturedPiece(it)) } ?: return null
        val v = again.capturedPiece(win)
        if (pieceValue(v) < 3 && after.fullmoveNumber > 30) return null
        return "It threatens to win the ${pieceName(v)} on ${sqName(win.to)}."
    }

    private fun hangingAfter(pos: Position, played: Move): String? {
        val after = pos.play(played)
        val white = pos.whiteToMove
        for (sq in 0..63) {
            val p = after[sq]
            if (p == '.' || isWhitePiece(p) != white || pieceValue(p) < 3 || p.lowercaseChar() == 'k') continue
            if (isInDanger(after, sq) && !isInDanger(pos, if (sq == played.to) played.from else sq))
                return "It leaves the ${pieceName(p)} on ${sqName(sq)} unprotected."
        }
        return null
    }

    private fun isPassedPawn(pos: Position, sq: Int): Boolean {
        val p = pos[sq]; if (p.lowercaseChar() != 'p') return false
        val white = isWhitePiece(p)
        val enemyPawn = if (white) 'p' else 'P'
        val f = fileOf(sq); val r = rankOf(sq)
        for (df in -1..1) {
            val cf = f + df; if (cf !in 0..7) continue
            val ranks = if (white) (r + 1)..7 else 0 until r
            for (cr in ranks) if (pos[cr * 8 + cf] == enemyPawn) return false
        }
        return true
    }

    private fun isOpenFile(pos: Position, file: Int): Boolean = (0..7).none { pos[it * 8 + file].lowercaseChar() == 'p' }

    /** Rough "is the coach's best move noticeably better than move #2" check, in centipawns. */
    fun onlyMoveGap(lines: List<EngineLine>): Int =
        if (lines.size < 2) 0 else abs(lines[0].scoreCp - lines[1].scoreCp)
}
