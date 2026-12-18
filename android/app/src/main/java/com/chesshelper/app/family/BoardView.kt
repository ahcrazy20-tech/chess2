package com.chesshelper.app.family

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.chesshelper.app.chess.Position
import com.chesshelper.app.chess.fileOf
import com.chesshelper.app.chess.isWhitePiece
import com.chesshelper.app.chess.rankOf
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Square chess board with tap-to-move, legal-move dots, last-move highlight and arrows. */
class BoardView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    data class Arrow(val from: Int, val to: Int, val color: Int)

    var position: Position = Position.start()
        set(value) { field = value; selected = -1; invalidate() }
    var flipped = false
        set(value) { field = value; invalidate() }
    var interactive = true
    var lastMove: Pair<Int, Int>? = null
        set(value) { field = value; invalidate() }
    var arrows: List<Arrow> = emptyList()
        set(value) { field = value; invalidate() }
    /** Badge drawn on a square, e.g. the "??" of a blunder in the review. */
    var badge: Triple<Int, String, Int>? = null
        set(value) { field = value; invalidate() }

    /** Called with (from, to) when the user taps a piece and then a legal target square. */
    var onMoveAttempt: ((Int, Int) -> Unit)? = null

    private var selected = -1
    private val light = Color.parseColor("#EBECD0")
    private val dark = Color.parseColor("#779556")
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; style = Paint.Style.STROKE; color = Color.parseColor("#222222")
    }
    private val coord = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f; typeface = Typeface.DEFAULT_BOLD }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val arrowHead = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    // Solid glyphs for both colours (+ U+FE0E so the pawn is never drawn as an emoji).
    private fun glyphFor(p: Char): String = when (p.lowercaseChar()) {
        'k' -> "\u265A"; 'q' -> "\u265B"; 'r' -> "\u265C"; 'b' -> "\u265D"; 'n' -> "\u265E"; else -> "\u265F"
    } + "\uFE0E"

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val size = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED || h == 0) w else min(w, h)
        setMeasuredDimension(size, size)
    }

    private fun cell() = width / 8f
    private fun col(sq: Int) = if (flipped) 7 - fileOf(sq) else fileOf(sq)
    private fun row(sq: Int) = if (flipped) rankOf(sq) else 7 - rankOf(sq)
    private fun centerX(sq: Int) = (col(sq) + 0.5f) * cell()
    private fun centerY(sq: Int) = (row(sq) + 0.5f) * cell()

    override fun onDraw(canvas: Canvas) {
        val c = cell()
        val pos = position
        val checkSq = if (pos.inCheck()) pos.kingSquare(pos.whiteToMove) else -1
        val targets = if (selected >= 0) pos.legalMoves().filter { it.from == selected }.map { it.to }.toSet() else emptySet()
        for (sq in 0..63) {
            val x = col(sq) * c; val y = row(sq) * c
            fill.color = if ((fileOf(sq) + rankOf(sq)) % 2 == 0) dark else light
            canvas.drawRect(x, y, x + c, y + c, fill)
            val lm = lastMove
            if (lm != null && (sq == lm.first || sq == lm.second)) { fill.color = 0x66F6F669; canvas.drawRect(x, y, x + c, y + c, fill) }
            if (sq == selected) { fill.color = 0x8814551F.toInt(); canvas.drawRect(x, y, x + c, y + c, fill) }
            if (sq == checkSq) { fill.color = 0xAAE53935.toInt(); canvas.drawCircle(x + c / 2, y + c / 2, c / 2, fill) }
        }
        // coordinates
        coord.textSize = c * 0.2f
        for (i in 0..7) {
            val fileSq = if (flipped) 7 - i else i
            coord.color = if (i % 2 == 0) light else dark
            canvas.drawText("${'a' + fileSq}", i * c + c - coord.textSize * 0.8f, 8 * c - coord.textSize * 0.3f, coord)
            val rankLabel = if (flipped) i + 1 else 8 - i
            coord.color = if (i % 2 == 0) dark else light
            canvas.drawText("$rankLabel", c * 0.06f, i * c + coord.textSize * 1.1f, coord)
        }
        // pieces
        glyph.textSize = c * 0.82f
        outline.textSize = glyph.textSize
        outline.strokeWidth = c * 0.035f
        val baseline = c * 0.5f - (glyph.descent() + glyph.ascent()) / 2
        for (sq in 0..63) {
            val p = pos[sq]; if (p == '.') continue
            val x = col(sq) * c + c / 2; val y = row(sq) * c + baseline
            val g = glyphFor(p)
            glyph.color = if (isWhitePiece(p)) Color.WHITE else Color.parseColor("#1E1E1E")
            canvas.drawText(g, x, y, glyph)
            outline.color = if (isWhitePiece(p)) Color.parseColor("#2B2B2B") else Color.parseColor("#9E9E9E")
            outline.strokeWidth = if (isWhitePiece(p)) c * 0.035f else c * 0.015f
            canvas.drawText(g, x, y, outline)
        }
        // legal move dots
        fill.color = 0x55000000
        for (t in targets) canvas.drawCircle(centerX(t), centerY(t), if (pos[t] == '.') c * 0.15f else c * 0.45f, fill)
        // arrows
        for (a in arrows) drawArrow(canvas, a, c)
        // badge
        badge?.let { (sq, text, color) ->
            val r = c * 0.2f
            val bx = col(sq) * c + c - r * 0.9f; val by = row(sq) * c + r * 0.9f
            fill.color = color; canvas.drawCircle(bx, by, r, fill)
            coord.color = Color.WHITE; coord.textSize = r * 1.1f
            val tw = coord.measureText(text)
            canvas.drawText(text, bx - tw / 2, by + coord.textSize * 0.38f, coord)
        }
    }

    private fun drawArrow(canvas: Canvas, a: Arrow, c: Float) {
        val x1 = centerX(a.from); val y1 = centerY(a.from)
        val x2 = centerX(a.to); val y2 = centerY(a.to)
        val ang = atan2(y2 - y1, x2 - x1)
        val head = c * 0.38f
        val ex = x2 - cos(ang) * head * 0.8f; val ey = y2 - sin(ang) * head * 0.8f
        arrowPaint.color = a.color; arrowPaint.strokeWidth = c * 0.16f
        canvas.drawLine(x1, y1, ex, ey, arrowPaint)
        arrowHead.color = a.color
        val path = Path().apply {
            moveTo(x2, y2)
            lineTo(x2 - cos(ang - 0.5f) * head, y2 - sin(ang - 0.5f) * head)
            lineTo(x2 - cos(ang + 0.5f) * head, y2 - sin(ang + 0.5f) * head)
            close()
        }
        canvas.drawPath(path, arrowHead)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactive) return false
        if (event.action != MotionEvent.ACTION_UP) return true
        val c = cell()
        val cx = (event.x / c).toInt().coerceIn(0, 7); val cy = (event.y / c).toInt().coerceIn(0, 7)
        val file = if (flipped) 7 - cx else cx
        val rank = if (flipped) cy else 7 - cy
        val sq = rank * 8 + file
        val p = position[sq]
        val mine = p != '.' && isWhitePiece(p) == position.whiteToMove
        when {
            selected < 0 -> if (mine) selected = sq
            sq == selected -> selected = -1
            mine -> selected = sq
            position.legalMoves().any { it.from == selected && it.to == sq } -> {
                val from = selected; selected = -1
                onMoveAttempt?.invoke(from, sq)
            }
            else -> selected = -1
        }
        invalidate()
        performClick()
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}
