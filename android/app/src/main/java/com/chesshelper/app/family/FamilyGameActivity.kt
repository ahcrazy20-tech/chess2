package com.chesshelper.app.family

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.chesshelper.app.analysis.GameAnalyzer
import com.chesshelper.app.analysis.MoveClass
import com.chesshelper.app.chess.Game
import com.chesshelper.app.chess.GameResult
import com.chesshelper.app.chess.Move
import com.chesshelper.app.chess.Position
import com.chesshelper.app.coach.Coach
import com.chesshelper.app.engine.ChessEngine
import com.chesshelper.app.engine.EngineLine
import java.util.concurrent.Executors

/**
 * Family mode: play on one phone (pass and play) or against the computer, with an AI coach
 * that explains every move and a Hint button that shows the best move and *why* it is best.
 * When the game ends, the full match review (accuracy, move ratings, key moments) opens.
 */
class FamilyGameActivity : Activity() {

    data class Setup(
        val vsComputer: Boolean = false,
        val humanWhite: Boolean = true,
        val level: Int = 4,                // 1..10
        val whiteName: String = "White",
        val blackName: String = "Black",
        val coach: Boolean = true,
    )

    private val ui = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("family_chess", MODE_PRIVATE) }

    private var setup = Setup()
    private var game = Game()
    private var generation = 0
    private var engine: ChessEngine? = null
    private var engineError: String? = null
    private var analyzerInst: GameAnalyzer? = null
    private fun analyzer(): GameAnalyzer? = analyzerInst ?: engine?.let { GameAnalyzer(it).also { a -> analyzerInst = a } }
    private val cache = HashMap<String, List<EngineLine>>()
    private val classes = HashMap<Int, MoveClass>()   // ply -> rating from the live coach

    private lateinit var board: BoardView
    private lateinit var status: TextView
    private lateinit var feed: LinearLayout
    private lateinit var thinking: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        bg.execute {
            try { engine = EngineProvider.get(this) } catch (e: Exception) { engineError = e.message }
            ui.post { if (engineError != null) addFeed("Coach offline", engineError ?: "", Color.GRAY) }
        }
        if (!restore()) showSetup()
    }

    override fun onDestroy() {
        bg.shutdownNow()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1A1A1A"))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        status = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 18f; setTypeface(null, Typeface.BOLD)
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        root.addView(status)
        board = BoardView(this).apply { onMoveAttempt = { from, to -> onUserMove(from, to) } }
        root.addView(board, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        row1.addView(button("💡 Hint") { hint() })
        row1.addView(button("↶ Undo") { undo() })
        row1.addView(button("⇅ Flip") { board.flipped = !board.flipped })
        root.addView(row1)
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(button("⚑ End") { endMenu() })
        row2.addView(button("📊 Review") { openReview() })
        row2.addView(button("✚ New") { showSetup() })
        root.addView(row2)

        thinking = TextView(this).apply { setTextColor(Color.parseColor("#B0B0B0")); textSize = 13f }
        root.addView(thinking)
        feed = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(feed) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; textSize = 14f
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }
    }

    /** Adds a coach card at the top of the feed. */
    private fun addFeed(title: String, body: String, color: Int) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply { setColor(Color.parseColor("#262626")); cornerRadius = dp(10).toFloat(); setStroke(dp(2), color) }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
        }
        card.addView(TextView(this).apply { text = title; setTextColor(color); textSize = 15f; setTypeface(null, Typeface.BOLD) })
        card.addView(TextView(this).apply { text = body; setTextColor(Color.WHITE); textSize = 14f; setPadding(0, dp(4), 0, 0) })
        feed.addView(card, 0)
        while (feed.childCount > 8) feed.removeViewAt(feed.childCount - 1)
    }

    private fun nameOf(white: Boolean) = if (white) setup.whiteName else setup.blackName

    private fun render() {
        val pos = game.current
        board.position = pos
        board.arrows = emptyList()
        board.lastMove = game.moves.lastOrNull()?.let { it.from to it.to }
        board.interactive = !game.isOver && !isComputerTurn()
        status.text = when {
            game.isOver -> resultText()
            isComputerTurn() -> "Computer is thinking…"
            else -> "${nameOf(pos.whiteToMove)} (${if (pos.whiteToMove) "White" else "Black"}) to move" + if (pos.inCheck()) " — check!" else ""
        }
        save()
    }

    private fun resultText(): String {
        val r = game.result
        val reason = game.resultReason
        return when (r) {
            GameResult.WHITE_WINS -> "${setup.whiteName} wins by $reason!"
            GameResult.BLACK_WINS -> "${setup.blackName} wins by $reason!"
            GameResult.DRAW -> "Draw by $reason"
            else -> ""
        }
    }

    // ------------------------------------------------------------------ setup

    private fun showSetup() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        val mode = RadioGroup(this)
        val pass = RadioButton(this).apply { text = "Two players on this phone"; id = View.generateViewId() }
        val cpu = RadioButton(this).apply { text = "Play against the computer"; id = View.generateViewId() }
        mode.addView(pass); mode.addView(cpu)
        mode.check(if (setup.vsComputer) cpu.id else pass.id)
        box.addView(mode)
        val white = EditText(this).apply { hint = "White player's name"; setText(setup.whiteName.takeIf { it != "White" && it != "Computer" } ?: ""); inputType = InputType.TYPE_TEXT_FLAG_CAP_WORDS }
        val black = EditText(this).apply { hint = "Black player's name"; setText(setup.blackName.takeIf { it != "Black" && it != "Computer" } ?: ""); inputType = InputType.TYPE_TEXT_FLAG_CAP_WORDS }
        box.addView(white); box.addView(black)
        val colour = CheckBox(this).apply { text = "I play White (vs computer)"; isChecked = setup.humanWhite }
        box.addView(colour)
        val levelLabel = TextView(this).apply { text = "Computer level: ${setup.level}" }
        val level = SeekBar(this).apply {
            max = 9; progress = setup.level - 1
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { levelLabel.text = "Computer level: ${p + 1}" }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(levelLabel); box.addView(level)
        val coach = CheckBox(this).apply { text = "Coach explains every move"; isChecked = setup.coach }
        box.addView(coach)

        AlertDialog.Builder(this)
            .setTitle("New family game")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Start") { _, _ ->
                val vs = mode.checkedRadioButtonId == cpu.id
                val humanWhite = colour.isChecked
                var w = white.text.toString().trim().ifEmpty { "White" }
                var b = black.text.toString().trim().ifEmpty { "Black" }
                if (vs) { if (humanWhite) b = "Computer" else w = "Computer" }
                setup = Setup(vs, humanWhite, level.progress + 1, w, b, coach.isChecked)
                newGame()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun newGame() {
        generation++
        game = Game()
        classes.clear()
        feed.removeAllViews()
        board.flipped = setup.vsComputer && !setup.humanWhite
        render()
        addFeed("Coach", "Good luck, ${setup.whiteName} and ${setup.blackName}! Tap 💡 Hint any time to see the best move and why it works.", Color.parseColor("#00C853"))
        maybeComputerMove()
    }

    // ------------------------------------------------------------------ moves

    private fun isComputerTurn() = setup.vsComputer && !game.isOver && game.current.whiteToMove != setup.humanWhite

    private fun onUserMove(from: Int, to: Int) {
        val options = game.current.legalMoves().filter { it.from == from && it.to == to }
        if (options.isEmpty()) return
        if (options.size == 1) { playMove(options[0]); return }
        val names = arrayOf("Queen", "Rook", "Bishop", "Knight")
        val letters = charArrayOf('q', 'r', 'b', 'n')
        AlertDialog.Builder(this).setTitle("Promote to")
            .setItems(names) { _, i -> options.firstOrNull { it.promotion == letters[i] }?.let { playMove(it) } }
            .show()
    }

    private fun playMove(m: Move) {
        val before = game.current
        if (!game.play(m)) return
        val ply = game.moves.size - 1
        val gen = ++generation
        render()
        if (setup.coach) coachMove(before, m, ply, gen)
        if (game.isOver) ui.postDelayed({ if (gen == generation) gameOverDialog() }, 600)
        else maybeComputerMove()
    }

    private fun maybeComputerMove() {
        if (!isComputerTurn()) return
        val gen = generation
        val fen = game.current.toFen()
        val skill = if (setup.level >= 10) 20 else (setup.level - 1) * 2
        val movetime = 150 + setup.level * 90
        bg.execute {
            val e = engine
            val uci = try { e?.playMove(fen, skill, movetime) } catch (ex: Exception) { null }
            ui.post {
                if (gen != generation) return@post
                val mv = uci?.let { game.current.moveFromUci(it) } ?: game.current.legalMoves().randomOrNull()
                if (mv != null) playMove(mv)
            }
        }
    }

    private fun lines(pos: Position): List<EngineLine> {
        if (pos.legalMoves().isEmpty()) return emptyList()
        val fen = pos.toFen()
        synchronized(cache) { cache[fen]?.let { return it } }
        val e = engine ?: return emptyList()
        val res = e.analyse(fen, 12, 2)
        synchronized(cache) { cache[fen] = res }
        return res
    }

    /** Live coach: rates the move just played and explains it. */
    private fun coachMove(before: Position, move: Move, ply: Int, gen: Int) {
        val moverName = nameOf(before.whiteToMove)
        ui.post { thinking.text = "Coach is looking at the move…" }
        bg.execute {
            val a = analyzer()
            if (a == null) { ui.post { thinking.text = "" }; return@execute }
            val v = try {
                a.rateMove(before, move, lines(before), lines(before.play(move)), prevOpponent = classes[ply - 1])
            } catch (e: Exception) { null }
            ui.post {
                thinking.text = ""
                if (v == null || ply >= game.moves.size || game.moves[ply] != move) return@post
                classes[ply] = v.classification
                val num = "${before.fullmoveNumber}${if (before.whiteToMove) "." else "..."}"
                addFeed("$moverName: $num${game.sans[ply]}  ${v.classification.symbol} ${v.classification.label}",
                    v.explanation.asText(), v.classification.color)
                if (gen == generation && v.classification.ordinal >= MoveClass.INACCURACY.ordinal && v.bestUci.length >= 4) {
                    // show what would have been better in the position before the move
                    val b = before.moveFromUci(v.bestUci)
                    if (b != null) board.arrows = listOf(BoardView.Arrow(b.from, b.to, 0xAA81B64C.toInt()))
                }
            }
        }
    }

    private fun hint() {
        if (game.isOver || isComputerTurn()) return
        val pos = game.current
        val gen = generation
        if (engine == null) { addFeed("Coach offline", engineError ?: "The engine is still starting…", Color.GRAY); return }
        thinking.text = "Coach is thinking…"
        bg.execute {
            val ls = try { lines(pos) } catch (e: Exception) { emptyList() }
            val best = ls.firstOrNull()
            val mv = best?.let { pos.moveFromUci(it.move) }
            val ex = mv?.let { Coach.explainMove(pos, it, best) }
            ui.post {
                thinking.text = ""
                if (gen != generation || best == null || mv == null || ex == null) return@post
                board.arrows = listOf(BoardView.Arrow(mv.from, mv.to, 0xCC1BACA6.toInt()))
                val eval = Coach.describeEval(best.scoreCp, best.mate)
                addFeed("💡 Hint for ${nameOf(pos.whiteToMove)}: ${pos.san(mv)}  (you are $eval)", ex.asText(), Color.parseColor("#1BACA6"))
            }
        }
    }

    private fun undo() {
        if (game.moves.isEmpty()) return
        generation++
        game.manualResult = null
        game.undo()
        if (setup.vsComputer && game.current.whiteToMove != setup.humanWhite && game.moves.isNotEmpty()) game.undo()
        classes.keys.removeAll { it >= game.moves.size }
        render()
        maybeComputerMove()
    }

    // ------------------------------------------------------------------ end of game

    private fun endMenu() {
        if (game.isOver) { gameOverDialog(); return }
        val items = arrayOf("${setup.whiteName} resigns", "${setup.blackName} resigns", "Agree a draw", "Review the game so far")
        AlertDialog.Builder(this).setTitle("End the game").setItems(items) { _, i ->
            when (i) {
                0 -> { game.manualResult = GameResult.BLACK_WINS; game.manualReason = "resignation" }
                1 -> { game.manualResult = GameResult.WHITE_WINS; game.manualReason = "resignation" }
                2 -> { game.manualResult = GameResult.DRAW; game.manualReason = "agreement" }
            }
            generation++
            render()
            if (i == 3) openReview() else gameOverDialog()
        }.show()
    }

    private fun gameOverDialog() {
        AlertDialog.Builder(this)
            .setTitle(resultText())
            .setMessage("Want to see the match analysis? You'll get each player's accuracy, every move rated from Brilliant to Blunder, and the key moments explained.")
            .setPositiveButton("📊 See analysis") { _, _ -> openReview() }
            .setNeutralButton("New game") { _, _ -> showSetup() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun openReview() {
        if (game.moves.isEmpty()) { addFeed("Coach", "Play a few moves first, then I can review the game.", Color.GRAY); return }
        startActivity(Intent(this, GameReviewActivity::class.java).apply {
            putExtra(GameReviewActivity.EXTRA_START_FEN, game.startFen)
            putExtra(GameReviewActivity.EXTRA_MOVES, game.moves.joinToString(" ") { it.uci })
            putExtra(GameReviewActivity.EXTRA_WHITE, setup.whiteName)
            putExtra(GameReviewActivity.EXTRA_BLACK, setup.blackName)
            putExtra(GameReviewActivity.EXTRA_RESULT, game.manualResult?.name ?: "")
            putExtra(GameReviewActivity.EXTRA_REASON, game.manualReason)
        })
    }

    // ------------------------------------------------------------------ persistence

    private fun save() {
        prefs.edit()
            .putString("moves", game.moves.joinToString(" ") { it.uci })
            .putString("result", game.manualResult?.name ?: "")
            .putString("reason", game.manualReason)
            .putBoolean("vs", setup.vsComputer).putBoolean("humanWhite", setup.humanWhite)
            .putInt("level", setup.level).putBoolean("coach", setup.coach)
            .putString("white", setup.whiteName).putString("black", setup.blackName)
            .apply()
    }

    private fun restore(): Boolean {
        val moves = prefs.getString("moves", null) ?: return false
        setup = Setup(
            prefs.getBoolean("vs", false), prefs.getBoolean("humanWhite", true), prefs.getInt("level", 4),
            prefs.getString("white", "White") ?: "White", prefs.getString("black", "Black") ?: "Black",
            prefs.getBoolean("coach", true),
        )
        game = Game()
        for (u in moves.split(" ").filter { it.isNotEmpty() }) if (!game.playUci(u)) break
        prefs.getString("result", "")?.takeIf { it.isNotEmpty() }?.let {
            game.manualResult = GameResult.valueOf(it); game.manualReason = prefs.getString("reason", "") ?: ""
        }
        board.flipped = setup.vsComputer && !setup.humanWhite
        render()
        addFeed("Coach", if (game.moves.isEmpty()) "Ready when you are!" else "Welcome back! Your game is where you left it.", Color.parseColor("#00C853"))
        if (game.moves.isEmpty() && !setup.vsComputer) showSetup()
        maybeComputerMove()
        return true
    }
}
