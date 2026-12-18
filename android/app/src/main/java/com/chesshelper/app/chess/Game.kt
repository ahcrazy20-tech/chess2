package com.chesshelper.app.chess

enum class GameResult(val pgn: String) { ONGOING("*"), WHITE_WINS("1-0"), BLACK_WINS("0-1"), DRAW("1/2-1/2") }

/** A game record: the list of positions and the moves between them. */
class Game(startFen: String = Position.START_FEN) {
    private val _positions = mutableListOf(Position.fromFen(startFen))
    private val _moves = mutableListOf<Move>()
    private val _sans = mutableListOf<String>()

    val positions: List<Position> get() = _positions
    val moves: List<Move> get() = _moves
    val sans: List<String> get() = _sans
    val current: Position get() = _positions.last()
    val startFen: String get() = _positions.first().toFen()

    /** Set when a player resigns or the family agrees a draw. */
    var manualResult: GameResult? = null
    var manualReason: String = ""

    fun play(m: Move): Boolean {
        if (isOver || !current.isLegal(m)) return false
        _sans.add(current.san(m))
        _moves.add(m)
        _positions.add(current.play(m))
        return true
    }

    fun playUci(uci: String): Boolean = current.moveFromUci(uci)?.let { play(it) } ?: false

    fun undo(): Boolean {
        if (_moves.isEmpty()) return false
        _moves.removeAt(_moves.size - 1)
        _sans.removeAt(_sans.size - 1)
        _positions.removeAt(_positions.size - 1)
        manualResult = null; manualReason = ""
        return true
    }

    private fun isThreefold(): Boolean {
        val key = current.repetitionKey()
        return _positions.count { it.repetitionKey() == key } >= 3
    }

    val result: GameResult get() {
        manualResult?.let { return it }
        val p = current
        return when {
            p.isCheckmate -> if (p.whiteToMove) GameResult.BLACK_WINS else GameResult.WHITE_WINS
            p.isStalemate || p.insufficientMaterial() || p.halfmoveClock >= 100 || isThreefold() -> GameResult.DRAW
            else -> GameResult.ONGOING
        }
    }

    val resultReason: String get() {
        if (manualResult != null) return manualReason
        val p = current
        return when {
            p.isCheckmate -> "checkmate"
            p.isStalemate -> "stalemate"
            p.insufficientMaterial() -> "insufficient material"
            p.halfmoveClock >= 100 -> "50-move rule"
            isThreefold() -> "threefold repetition"
            else -> ""
        }
    }

    val isOver: Boolean get() = result != GameResult.ONGOING

    fun toPgn(white: String = "White", black: String = "Black"): String {
        val sb = StringBuilder()
        sb.append("[White \"$white\"]\n[Black \"$black\"]\n[Result \"${result.pgn}\"]\n")
        if (startFen != Position.START_FEN) sb.append("[FEN \"$startFen\"]\n")
        sb.append('\n')
        for ((i, san) in _sans.withIndex()) {
            val pos = _positions[i]
            if (pos.whiteToMove) sb.append(pos.fullmoveNumber).append(". ")
            else if (i == 0) sb.append(pos.fullmoveNumber).append("... ")
            sb.append(san).append(' ')
        }
        sb.append(result.pgn)
        return sb.toString()
    }
}
