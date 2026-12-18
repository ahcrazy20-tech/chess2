package com.chesshelper.app.family

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View

/** White's winning chances over the game (white area = White better). Tap to jump to a move. */
class EvalGraphView(context: Context) : View(context) {
    var values: List<Double> = emptyList()          // 0..100, index 0 = start position
        set(v) { field = v; invalidate() }
    var marks: Map<Int, Int> = emptyMap()           // ply index (after move) -> colour dot
        set(v) { field = v; invalidate() }
    var selected: Int = -1
        set(v) { field = v; invalidate() }
    var onSelect: ((Int) -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        setMeasuredDimension(width, (width * 0.32f).toInt())
    }

    private fun x(i: Int) = if (values.size <= 1) 0f else i * width.toFloat() / (values.size - 1)
    private fun y(v: Double) = (height * (1 - v / 100.0)).toFloat()

    override fun onDraw(canvas: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#403D39"); canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        if (values.size < 2) return
        val path = Path().apply {
            moveTo(0f, height.toFloat())
            for (i in values.indices) lineTo(x(i), y(values[i]))
            lineTo(width.toFloat(), height.toFloat()); close()
        }
        paint.color = Color.parseColor("#F0F0F0"); canvas.drawPath(path, paint)
        paint.color = Color.parseColor("#888888"); paint.strokeWidth = 2f
        canvas.drawLine(0f, height / 2f, width.toFloat(), height / 2f, paint)
        for ((i, c) in marks) if (i in values.indices) {
            paint.color = c; canvas.drawCircle(x(i), y(values[i]), 7f, paint)
        }
        if (selected in values.indices) {
            paint.color = Color.parseColor("#1BACA6"); paint.strokeWidth = 4f
            canvas.drawLine(x(selected), 0f, x(selected), height.toFloat(), paint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (values.size < 2) return false
        if (e.action == MotionEvent.ACTION_DOWN || e.action == MotionEvent.ACTION_MOVE || e.action == MotionEvent.ACTION_UP) {
            val i = Math.round(e.x / width * (values.size - 1)).coerceIn(0, values.size - 1)
            if (e.action == MotionEvent.ACTION_UP) performClick()
            onSelect?.invoke(i)
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}
