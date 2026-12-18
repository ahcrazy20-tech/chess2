package com.chesshelper.app.family

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.chesshelper.app.analysis.GameAnalyzer
import com.chesshelper.app.analysis.GameReport
import com.chesshelper.app.analysis.MoveClass
import com.chesshelper.app.analysis.PlayerReport
import com.chesshelper.app.chess.Game
import com.chesshelper.app.chess.GameResult
import com.chesshelper.app.chess.Position
import java.util.concurrent.Executors

/**
 * Match analysis after a family game: accuracy for each player, an estimated rating, how many
 * Brilliant ... Blunder moves each player made, accuracy by game phase, a win-chance graph,
 * the key moments, and a move-by-move replay where the coach explains every move.
 */
class GameReviewActivity : Activity() {
    companion object {
        const val EXTRA_START_FEN = "startFen"
        const val EXTRA_MOVES = "moves"
        const val EXTRA_WHITE = "white"
        const val EXTRA_BLACK = "black"
        const val EXTRA_RESULT = "result"
        const val EXTRA_REASON = "reason"
    }

    private val ui = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()
    private lateinit var game: Game
    private var report: GameReport? = null
    private var index = 0                     // number of moves shown on the board

    private lateinit var content: LinearLayout
    private lateinit var board: BoardView
    private lateinit var graph: EvalGraphView
    private lateinit var moveTitle: TextView
    private lateinit var moveBody: TextView
    private val moveCells = ArrayList<TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        game = Game(intent.getStringExtra(EXTRA_START_FEN) ?: Position.START_FEN)
        for (u in (intent.getStringExtra(EXTRA_MOVES) ?: "").split(" ").filter { it.isNotEmpty() }) if (!game.playUci(u)) break
        intent.getStringExtra(EXTRA_RESULT)?.takeIf { it.isNotEmpty() }?.let {
            game.manualResult = GameResult.valueOf(it); game.manualReason = intent.getStringExtra(EXTRA_REASON) ?: ""
        }
        val white = intent.getStringExtra(EXTRA_WHITE) ?: "White"
        val black = intent.getStringExtra(EXTRA_BLACK) ?: "Black"

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(24))
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.parseColor("#1A1A1A")); addView(content) })

        val progressText = text("Analysing ${game.moves.size} moves with Stockfish…", 16f, Color.WHITE)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = game.positions.size }
        content.addView(progressText); content.addView(bar)

        bg.execute {
            try {
                val engine = EngineProvider.get(this)
                val rep = GameAnalyzer(engine, depth = 14).analyze(game, white, black) { done, total ->
                    ui.post { bar.progress = done; progressText.text = "Analysing… $done / $total positions" }
                }
                ui.post { report = rep; content.removeAllViews(); show(rep) }
            } catch (e: Exception) {
                ui.post { progressText.text = "Could not analyse the game: ${e.message}"; bar.visibility = android.view.View.GONE }
            }
        }
    }

    override fun onDestroy() { bg.shutdownNow(); super.onDestroy() }

    // ------------------------------------------------------------------ helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = GradientDrawable().apply { setColor(Color.parseColor("#262626")); cornerRadius = dp(12).toFloat() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
    }

    private fun accuracyColor(a: Double) = when {
        a >= 90 -> Color.parseColor("#1BACA6"); a >= 80 -> Color.parseColor("#81B64C")
        a >= 70 -> Color.parseColor("#F7C631"); a >= 55 -> Color.parseColor("#E69F00")
        else -> Color.parseColor("#CA3431")
    }

    private fun fmt(d: Double?) = if (d == null) "—" else "%.1f".format(d)

    // ------------------------------------------------------------------ report

    private fun show(r: GameReport) {
        content.addView(text("Match analysis", 24f, Color.WHITE, bold = true))
        val resultLine = when (r.result) { "1-0" -> "${r.white.name} won"; "0-1" -> "${r.black.name} won"; "1/2-1/2" -> "Draw"; else -> "Unfinished game" }
        content.addView(text(resultLine + if (r.opening.isNotEmpty()) "  ·  ${r.opening}" else "", 15f, Color.parseColor("#B0B0B0")))

        // Accuracy cards side by side
        val players = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        players.addView(playerCard(r.white, "♔ White"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
        players.addView(playerCard(r.black, "♚ Black"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
        content.addView(players)

        // Coach summary
        content.addView(card().apply {
            addView(text("🧠 Coach's summary", 16f, Color.parseColor("#00C853"), bold = true))
            addView(text(r.summary, 14f, Color.WHITE))
        })

        // Move counts table
        content.addView(card().apply {
            addView(text("Move ratings", 16f, Color.WHITE, bold = true))
            addView(countRow(r.white.name, "", r.black.name, Color.parseColor("#B0B0B0"), true))
            for (c in MoveClass.values()) {
                addView(countRow("${r.white.counts[c] ?: 0}", "${c.symbol}  ${c.label}", "${r.black.counts[c] ?: 0}", c.color, false))
            }
        })

        // Phase accuracy
        content.addView(card().apply {
            addView(text("Accuracy by phase", 16f, Color.WHITE, bold = true))
            addView(countRow(r.white.name, "", r.black.name, Color.parseColor("#B0B0B0"), true))
            addView(countRow(fmt(r.white.openingAccuracy), "Opening", fmt(r.black.openingAccuracy), Color.WHITE, false))
            addView(countRow(fmt(r.white.middlegameAccuracy), "Middlegame", fmt(r.black.middlegameAccuracy), Color.WHITE, false))
            addView(countRow(fmt(r.white.endgameAccuracy), "Endgame", fmt(r.black.endgameAccuracy), Color.WHITE, false))
        })

        // Graph + board replay
        content.addView(text("Winning chances (tap to jump)", 16f, Color.WHITE, bold = true).apply { setPadding(0, dp(14), 0, dp(4)) })
        graph = EvalGraphView(this).apply {
            values = r.whiteWinChanceByPly
            marks = r.moves.filter { it.classification in setOf(MoveClass.BRILLIANT, MoveClass.GREAT, MoveClass.MISTAKE, MoveClass.MISS, MoveClass.BLUNDER) }
                .associate { it.ply + 1 to it.classification.color }
            onSelect = { go(it) }
        }
        content.addView(graph)

        board = BoardView(this).apply { interactive = false }
        content.addView(board, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun navBtn(label: String, f: () -> Unit) = Button(this).apply {
            text = label; isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { f() }
        }
        nav.addView(navBtn("⏮") { go(0) })
        nav.addView(navBtn("◀") { go(index - 1) })
        nav.addView(navBtn("▶") { go(index + 1) })
        nav.addView(navBtn("⏭") { go(game.moves.size) })
        nav.addView(navBtn("⇅") { board.flipped = !board.flipped })
        content.addView(nav)
        val moveCard = card()
        moveTitle = text("", 16f, Color.WHITE, bold = true)
        moveBody = text("", 14f, Color.WHITE)
        moveCard.addView(moveTitle); moveCard.addView(moveBody)
        content.addView(moveCard)

        // Key moments
        if (r.keyMoments.isNotEmpty() || r.bestMoveOfGame != null) {
            content.addView(card().apply {
                addView(text("⭐ Key moments", 16f, Color.WHITE, bold = true))
                r.bestMoveOfGame?.let { m ->
                    addView(clickable("🏆 Move of the game: ${label(m.ply)} ${m.classification.symbol} by ${if (m.white) r.white.name else r.black.name}", m.classification.color) { go(m.ply + 1) })
                }
                for (m in r.keyMoments) {
                    addView(clickable("${label(m.ply)} ${m.classification.symbol} ${m.classification.label} — ${m.explanation.reasons.firstOrNull() ?: m.explanation.headline}", m.classification.color) { go(m.ply + 1) })
                }
            })
        }

        // Move list
        content.addView(card().apply {
            addView(text("All moves (tap one)", 16f, Color.WHITE, bold = true))
            moveCells.clear()
            var row: LinearLayout? = null
            for (m in r.moves) {
                if (m.white || row == null) {
                    row = LinearLayout(this@GameReviewActivity).apply { orientation = LinearLayout.HORIZONTAL }
                    row.addView(TextView(this@GameReviewActivity).apply {
                        text = "${m.moveNumber}."; setTextColor(Color.parseColor("#888888")); width = dp(40)
                    })
                    if (!m.white) row.addView(TextView(this@GameReviewActivity).apply { text = "…"; setTextColor(Color.GRAY); layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
                    addView(row)
                }
                val cell = TextView(this@GameReviewActivity).apply {
                    text = "${m.san} ${m.classification.symbol}"
                    setTextColor(m.classification.color); textSize = 15f
                    setPadding(dp(4), dp(6), dp(4), dp(6))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener { go(m.ply + 1) }
                }
                moveCells.add(cell)
                row.addView(cell)
            }
        })
        go(r.keyMoments.firstOrNull()?.ply?.plus(1) ?: 0)
    }

    private fun label(ply: Int): String {
        val pos = game.positions[ply]
        return "${pos.fullmoveNumber}${if (pos.whiteToMove) "." else "..."}${game.sans[ply]}"
    }

    private fun clickable(s: String, color: Int, f: () -> Unit) = text(s, 14f, color).apply {
        setPadding(0, dp(6), 0, dp(6)); setOnClickListener { f() }
    }

    private fun playerCard(p: PlayerReport, side: String) = card().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        addView(text(side, 13f, Color.parseColor("#B0B0B0")).apply { gravity = Gravity.CENTER })
        addView(text(p.name, 17f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER })
        addView(text("%.1f".format(p.accuracy), 34f, accuracyColor(p.accuracy), bold = true).apply { gravity = Gravity.CENTER })
        addView(text("accuracy", 12f, Color.parseColor("#B0B0B0")).apply { gravity = Gravity.CENTER })
        addView(text("Game rating ≈ ${p.estimatedRating}", 14f, Color.WHITE).apply { gravity = Gravity.CENTER })
        addView(text("Avg. loss ${p.acpl} cp", 12f, Color.parseColor("#B0B0B0")).apply { gravity = Gravity.CENTER })
    }

    private fun countRow(left: String, mid: String, right: String, color: Int, header: Boolean) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        val size = if (header) 12f else 15f
        addView(text(left, size, if (header) color else Color.WHITE).apply { gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        addView(text(mid, size, color, bold = !header).apply { gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f) })
        addView(text(right, size, if (header) color else Color.WHITE).apply { gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
    }

    /** Shows the position after [k] moves, with the played move, the best move and the coach's words. */
    private fun go(k: Int) {
        val r = report ?: return
        index = k.coerceIn(0, game.moves.size)
        board.position = game.positions[index]
        graph.selected = index
        moveCells.forEachIndexed { i, c -> c.setBackgroundColor(if (i == index - 1) Color.parseColor("#3A3A3A") else Color.TRANSPARENT) }
        if (index == 0) {
            board.lastMove = null; board.arrows = emptyList(); board.badge = null
            moveTitle.text = "Start position"
            moveBody.text = "Tap ▶ to step through the game. The coach explains every move."
            return
        }
        val m = r.moves[index - 1]
        val played = game.moves[index - 1]
        board.lastMove = played.from to played.to
        board.badge = Triple(played.to, m.classification.symbol, m.classification.color)
        val before = game.positions[index - 1]
        val best = before.moveFromUci(m.bestUci)
        board.arrows = if (best != null && best != played) listOf(BoardView.Arrow(best.from, best.to, 0xAA81B64C.toInt())) else emptyList()
        moveTitle.text = "${label(index - 1)}  ${m.classification.symbol} ${m.classification.label}"
        moveTitle.setTextColor(m.classification.color)
        moveBody.text = buildString {
            append(m.explanation.asText())
            if (best != null && best != played) append("\n\nGreen arrow = best move (${m.bestSan}).")
            append("\nMove accuracy: ${"%.0f".format(m.accuracy)}%")
        }
    }
}
