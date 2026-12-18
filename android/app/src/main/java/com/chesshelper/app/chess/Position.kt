package com.chesshelper.app.chess

/**
 * Minimal, dependency-free chess rules: FEN, legal moves, SAN, check/mate/draw detection.
 *
 * Squares are 0..63 with a1 = 0, b1 = 1, ..., h8 = 63. Pieces are FEN letters
 * (uppercase = white), '.' is an empty square. Positions are immutable: [play] returns a copy.
 */
data class Move(
    val from: Int,
    val to: Int,
    val promotion: Char? = null,   // lowercase piece letter: q, r, b, n
) {
    val uci: String get() = sqName(from) + sqName(to) + (promotion?.toString() ?: "")
    override fun toString() = uci
}

fun sqName(sq: Int): String = "${'a' + (sq % 8)}${sq / 8 + 1}"
fun sqFromName(name: String): Int = (name[1] - '1') * 8 + (name[0] - 'a')
fun fileOf(sq: Int) = sq % 8
fun rankOf(sq: Int) = sq / 8

fun isWhitePiece(p: Char) = p != '.' && p.isUpperCase()

/** Classic piece values in pawns, used by the coach for material talk. */
fun pieceValue(p: Char): Int = when (p.lowercaseChar()) {
    'p' -> 1; 'n' -> 3; 'b' -> 3; 'r' -> 5; 'q' -> 9; 'k' -> 100; else -> 0
}

fun pieceName(p: Char): String = when (p.lowercaseChar()) {
    'p' -> "pawn"; 'n' -> "knight"; 'b' -> "bishop"; 'r' -> "rook"; 'q' -> "queen"; 'k' -> "king"; else -> "piece"
}

class Position private constructor(
    private val board: CharArray,
    val whiteToMove: Boolean,
    val castling: String,          // subset of "KQkq" or "" (rendered as "-")
    val epSquare: Int,             // -1 if none
    val halfmoveClock: Int,
    val fullmoveNumber: Int,
) {
    operator fun get(sq: Int): Char = board[sq]

    val sideToMove: String get() = if (whiteToMove) "w" else "b"

    companion object {
        const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

        fun start(): Position = fromFen(START_FEN)

        fun fromFen(fen: String): Position {
            val parts = fen.trim().split(Regex("\\s+"))
            require(parts.isNotEmpty()) { "empty FEN" }
            val b = CharArray(64) { '.' }
            val rows = parts[0].split("/")
            require(rows.size == 8) { "FEN must have 8 ranks" }
            for ((i, row) in rows.withIndex()) {
                val rank = 7 - i
                var file = 0
                for (c in row) {
                    if (c.isDigit()) file += c - '0'
                    else {
                        require(file < 8 && c.lowercaseChar() in "pnbrqk") { "bad FEN piece '$c'" }
                        b[rank * 8 + file] = c; file++
                    }
                }
                require(file == 8) { "FEN rank ${8 - i} has $file squares" }
            }
            val white = parts.getOrElse(1) { "w" } != "b"
            val castle = parts.getOrElse(2) { "-" }.let { if (it == "-") "" else it.filter { ch -> ch in "KQkq" } }
            val ep = parts.getOrElse(3) { "-" }.let { if (it == "-" || it.length != 2) -1 else sqFromName(it) }
            val half = parts.getOrElse(4) { "0" }.toIntOrNull() ?: 0
            val full = parts.getOrElse(5) { "1" }.toIntOrNull() ?: 1
            return Position(b, white, castle, ep, half, full)
        }

        private val KNIGHT = arrayOf(intArrayOf(1, 2), intArrayOf(2, 1), intArrayOf(2, -1), intArrayOf(1, -2),
            intArrayOf(-1, -2), intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, 2))
        private val KING = arrayOf(intArrayOf(1, 0), intArrayOf(1, 1), intArrayOf(0, 1), intArrayOf(-1, 1),
            intArrayOf(-1, 0), intArrayOf(-1, -1), intArrayOf(0, -1), intArrayOf(1, -1))
        private val ROOK_DIRS = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
        private val BISHOP_DIRS = arrayOf(intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1))

        private fun at(f: Int, r: Int) = if (f in 0..7 && r in 0..7) r * 8 + f else -1
    }

    fun toFen(): String {
        val sb = StringBuilder()
        for (rank in 7 downTo 0) {
            var empty = 0
            for (file in 0..7) {
                val p = board[rank * 8 + file]
                if (p == '.') empty++ else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    sb.append(p)
                }
            }
            if (empty > 0) sb.append(empty)
            if (rank > 0) sb.append('/')
        }
        sb.append(if (whiteToMove) " w " else " b ")
        sb.append(if (castling.isEmpty()) "-" else castling)
        sb.append(' ').append(if (epSquare >= 0) sqName(epSquare) else "-")
        sb.append(' ').append(halfmoveClock).append(' ').append(fullmoveNumber)
        return sb.toString()
    }

    fun kingSquare(white: Boolean): Int = board.indexOf(if (white) 'K' else 'k')

    // ---------------- attacks ----------------

    /** Squares of pieces of colour [byWhite] that attack [sq]. */
    fun attackers(sq: Int, byWhite: Boolean): List<Int> {
        val out = ArrayList<Int>(4)
        val f = fileOf(sq); val r = rankOf(sq)
        // pawns
        val pr = if (byWhite) r - 1 else r + 1
        for (df in intArrayOf(-1, 1)) {
            val s = at(f + df, pr)
            if (s >= 0 && board[s] == (if (byWhite) 'P' else 'p')) out.add(s)
        }
        for (d in KNIGHT) {
            val s = at(f + d[0], r + d[1])
            if (s >= 0 && board[s] == (if (byWhite) 'N' else 'n')) out.add(s)
        }
        for (d in KING) {
            val s = at(f + d[0], r + d[1])
            if (s >= 0 && board[s] == (if (byWhite) 'K' else 'k')) out.add(s)
        }
        fun slide(dirs: Array<IntArray>, a: Char, b: Char) {
            for (d in dirs) {
                var cf = f + d[0]; var cr = r + d[1]
                while (true) {
                    val s = at(cf, cr); if (s < 0) break
                    val p = board[s]
                    if (p != '.') {
                        val want = if (byWhite) p.isUpperCase() else p.isLowerCase()
                        if (want && (p.lowercaseChar() == a || p.lowercaseChar() == b)) out.add(s)
                        break
                    }
                    cf += d[0]; cr += d[1]
                }
            }
        }
        slide(ROOK_DIRS, 'r', 'q')
        slide(BISHOP_DIRS, 'b', 'q')
        return out
    }

    fun isAttacked(sq: Int, byWhite: Boolean) = attackers(sq, byWhite).isNotEmpty()

    /** Squares the piece on [from] attacks (pseudo-legal, ignores pins). */
    fun attacksFrom(from: Int): List<Int> {
        val p = board[from]; if (p == '.') return emptyList()
        val white = p.isUpperCase()
        val f = fileOf(from); val r = rankOf(from)
        val out = ArrayList<Int>()
        when (p.lowercaseChar()) {
            'p' -> { val dr = if (white) 1 else -1; for (df in intArrayOf(-1, 1)) at(f + df, r + dr).let { if (it >= 0) out.add(it) } }
            'n' -> for (d in KNIGHT) at(f + d[0], r + d[1]).let { if (it >= 0) out.add(it) }
            'k' -> for (d in KING) at(f + d[0], r + d[1]).let { if (it >= 0) out.add(it) }
            else -> {
                val dirs = when (p.lowercaseChar()) { 'r' -> ROOK_DIRS; 'b' -> BISHOP_DIRS; else -> ROOK_DIRS + BISHOP_DIRS }
                for (d in dirs) {
                    var cf = f + d[0]; var cr = r + d[1]
                    while (true) {
                        val s = at(cf, cr); if (s < 0) break
                        out.add(s)
                        if (board[s] != '.') break
                        cf += d[0]; cr += d[1]
                    }
                }
            }
        }
        return out
    }

    fun inCheck(white: Boolean = whiteToMove): Boolean {
        val k = kingSquare(white); return k >= 0 && isAttacked(k, !white)
    }

    // ---------------- move generation ----------------

    private fun pseudoMoves(): List<Move> {
        val out = ArrayList<Move>(48)
        val w = whiteToMove
        for (from in 0..63) {
            val p = board[from]
            if (p == '.' || isWhitePiece(p) != w) continue
            val f = fileOf(from); val r = rankOf(from)
            when (p.lowercaseChar()) {
                'p' -> {
                    val dr = if (w) 1 else -1
                    val startRank = if (w) 1 else 6
                    val promoRank = if (w) 7 else 0
                    fun addPawn(to: Int) {
                        if (rankOf(to) == promoRank) for (pr in "qrbn") out.add(Move(from, to, pr)) else out.add(Move(from, to))
                    }
                    val one = at(f, r + dr)
                    if (one >= 0 && board[one] == '.') {
                        addPawn(one)
                        val two = at(f, r + 2 * dr)
                        if (r == startRank && two >= 0 && board[two] == '.') out.add(Move(from, two))
                    }
                    for (df in intArrayOf(-1, 1)) {
                        val to = at(f + df, r + dr); if (to < 0) continue
                        val t = board[to]
                        if (t != '.' && isWhitePiece(t) != w) addPawn(to)
                        else if (to == epSquare) out.add(Move(from, to))
                    }
                }
                'k' -> {
                    for (to in attacksFrom(from)) { val t = board[to]; if (t == '.' || isWhitePiece(t) != w) out.add(Move(from, to)) }
                    // castling
                    val home = if (w) 4 else 60
                    if (from == home && !isAttacked(home, !w)) {
                        val ks = if (w) 'K' else 'k'; val qs = if (w) 'Q' else 'q'
                        val rook = if (w) 'R' else 'r'
                        if (ks in castling && board[home + 1] == '.' && board[home + 2] == '.' && board[home + 3] == rook &&
                            !isAttacked(home + 1, !w) && !isAttacked(home + 2, !w)) out.add(Move(home, home + 2))
                        if (qs in castling && board[home - 1] == '.' && board[home - 2] == '.' && board[home - 3] == '.' &&
                            board[home - 4] == rook && !isAttacked(home - 1, !w) && !isAttacked(home - 2, !w)) out.add(Move(home, home - 2))
                    }
                }
                else -> for (to in attacksFrom(from)) { val t = board[to]; if (t == '.' || isWhitePiece(t) != w) out.add(Move(from, to)) }
            }
        }
        return out
    }

    private var legalCache: List<Move>? = null

    fun legalMoves(): List<Move> {
        legalCache?.let { return it }
        val res = pseudoMoves().filter { !play(it).inCheck(whiteToMove) }
        legalCache = res
        return res
    }

    fun isLegal(m: Move) = legalMoves().any { it == m }

    fun isCastle(m: Move) = board[m.from].lowercaseChar() == 'k' && kotlin.math.abs(m.to - m.from) == 2
    fun isEnPassant(m: Move) = board[m.from].lowercaseChar() == 'p' && m.to == epSquare && board[m.to] == '.'
    fun isCapture(m: Move) = board[m.to] != '.' || isEnPassant(m)
    fun capturedPiece(m: Move): Char = if (isEnPassant(m)) (if (whiteToMove) 'p' else 'P') else board[m.to]

    /** Plays a move (assumed legal or at least pseudo-legal) and returns the new position. */
    fun play(m: Move): Position {
        val b = board.copyOf()
        val p = b[m.from]
        val w = whiteToMove
        var ep = -1
        if (isEnPassant(m)) b[m.to + if (w) -8 else 8] = '.'
        if (isCastle(m)) {
            if (m.to > m.from) { b[m.from + 1] = b[m.from + 3]; b[m.from + 3] = '.' }
            else { b[m.from - 1] = b[m.from - 4]; b[m.from - 4] = '.' }
        }
        if (p.lowercaseChar() == 'p' && kotlin.math.abs(m.to - m.from) == 16) ep = (m.from + m.to) / 2
        b[m.to] = if (m.promotion != null) (if (w) m.promotion.uppercaseChar() else m.promotion.lowercaseChar()) else p
        b[m.from] = '.'
        var c = castling
        fun drop(vararg x: Char) { c = c.filterNot { it in x } }
        if (p == 'K') drop('K', 'Q'); if (p == 'k') drop('k', 'q')
        for (sq in intArrayOf(m.from, m.to)) when (sq) {
            0 -> drop('Q'); 7 -> drop('K'); 56 -> drop('q'); 63 -> drop('k')
        }
        val half = if (p.lowercaseChar() == 'p' || board[m.to] != '.') 0 else halfmoveClock + 1
        val full = if (w) fullmoveNumber else fullmoveNumber + 1
        return Position(b, !w, c, ep, half, full)
    }

    fun moveFromUci(uci: String): Move? {
        if (uci.length < 4) return null
        val m = Move(sqFromName(uci.substring(0, 2)), sqFromName(uci.substring(2, 4)), uci.getOrNull(4)?.lowercaseChar())
        return legalMoves().firstOrNull { it == m }
    }

    // ---------------- game state ----------------

    val isCheckmate: Boolean get() = inCheck() && legalMoves().isEmpty()
    val isStalemate: Boolean get() = !inCheck() && legalMoves().isEmpty()

    fun insufficientMaterial(): Boolean {
        val pieces = board.filter { it != '.' && it.lowercaseChar() != 'k' }
        if (pieces.isEmpty()) return true
        if (pieces.size == 1 && pieces[0].lowercaseChar() in "nb") return true
        return false
    }

    /** Material balance in pawns, white minus black (kings excluded). */
    fun materialBalance(): Int = board.sumOf { if (it == '.' || it.lowercaseChar() == 'k') 0 else if (it.isUpperCase()) pieceValue(it) else -pieceValue(it) }

    fun pieceCount(): Int = board.count { it != '.' }

    /** Position key for repetition detection (board + side + castling + ep). */
    fun repetitionKey(): String = toFen().split(" ").take(4).joinToString(" ")

    // ---------------- SAN ----------------

    fun san(m: Move): String {
        val p = board[m.from]
        val sb = StringBuilder()
        if (isCastle(m)) sb.append(if (m.to > m.from) "O-O" else "O-O-O")
        else {
            val type = p.uppercaseChar()
            if (type == 'P') {
                if (isCapture(m)) sb.append('a' + fileOf(m.from)).append('x')
                sb.append(sqName(m.to))
                if (m.promotion != null) sb.append('=').append(m.promotion.uppercaseChar())
            } else {
                sb.append(type)
                val others = legalMoves().filter { it.to == m.to && it.from != m.from && board[it.from] == p }
                if (others.isNotEmpty()) {
                    val sameFile = others.any { fileOf(it.from) == fileOf(m.from) }
                    val sameRank = others.any { rankOf(it.from) == rankOf(m.from) }
                    if (!sameFile) sb.append('a' + fileOf(m.from))
                    else if (!sameRank) sb.append('1' + rankOf(m.from))
                    else sb.append(sqName(m.from))
                }
                if (isCapture(m)) sb.append('x')
                sb.append(sqName(m.to))
            }
        }
        val after = play(m)
        if (after.inCheck()) sb.append(if (after.legalMoves().isEmpty()) '#' else '+')
        return sb.toString()
    }

    fun moveFromSan(san: String): Move? {
        val clean = san.trim().replace(Regex("[+#!?]+$"), "").replace("0", "O")
        return legalMoves().firstOrNull { san(it).replace(Regex("[+#]$"), "") == clean }
    }

    /** Converts a UCI line (e.g. an engine PV) to SAN, stopping at the first illegal move. */
    fun pvToSan(uciMoves: List<String>, max: Int = 6): List<String> {
        val out = ArrayList<String>()
        var pos = this
        for (u in uciMoves.take(max)) {
            val m = pos.moveFromUci(u) ?: break
            out.add(pos.san(m)); pos = pos.play(m)
        }
        return out
    }
}
