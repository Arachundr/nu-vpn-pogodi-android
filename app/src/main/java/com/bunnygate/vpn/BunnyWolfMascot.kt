package com.bunnygate.vpn

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Маскот: белый заяц, как в ПК-версии. Рисуется кодом на сетке 64x64,
 * масштабируется по View с сохранением пропорций и центрированием.
 */
class BunnyWolfMascot @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    private val fur = Color.parseColor("#FFFDF7")
    private val inner = Color.parseColor("#FABEC8")
    private val dark = Color.parseColor("#22314B")
    private val outline = Color.parseColor("#E2D6C4")
    private val whisker = Color.parseColor("#96A0AF")

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val scale = minOf(w, h) / 64f
        val ox = (w - 64f * scale) / 2f
        val oy = (h - 64f * scale) / 2f
        fun x(v: Float) = ox + v * scale
        fun y(v: Float) = oy + v * scale

        line.strokeWidth = scale

        // уши
        drawOval(canvas, x(19f), y(15f), 6f * scale, 14f * scale, fur, 255, true)
        drawOval(canvas, x(19f), y(14.5f), 3f * scale, 9.5f * scale, inner, 255, false)
        drawOval(canvas, x(45f), y(15f), 6f * scale, 14f * scale, fur, 255, true)
        drawOval(canvas, x(45f), y(14.5f), 3f * scale, 9.5f * scale, inner, 255, false)

        // голова
        drawOval(canvas, x(32f), y(41f), 23f * scale, 20f * scale, fur, 255, true)

        // глаза
        fill.color = dark
        fill.alpha = 255
        canvas.drawCircle(x(25.5f), y(40.5f), 2.5f * scale, fill)
        canvas.drawCircle(x(38.5f), y(40.5f), 2.5f * scale, fill)

        // нос
        drawOval(canvas, x(32.5f), y(47.7f), 2.5f * scale, 1.75f * scale, inner, 255, false)

        // усы
        line.color = whisker
        line.strokeWidth = 0.8f * scale
        canvas.drawLine(x(12f), y(46f), x(22f), y(48f), line)
        canvas.drawLine(x(12f), y(50f), x(22f), y(50f), line)
        canvas.drawLine(x(53f), y(46f), x(43f), y(48f), line)
        canvas.drawLine(x(53f), y(50f), x(43f), y(50f), line)

        // румянец
        drawOval(canvas, x(21f), y(49.5f), 4f * scale, 2.5f * scale, inner, 115, false)
        drawOval(canvas, x(44f), y(49.5f), 4f * scale, 2.5f * scale, inner, 115, false)
    }

    private fun drawOval(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        color: Int,
        alpha: Int,
        outline: Boolean,
    ) {
        rect.set(cx - rx, cy - ry, cx + rx, cy + ry)
        fill.color = color
        fill.alpha = alpha
        canvas.drawOval(rect, fill)
        if (outline) {
            line.color = this.outline
            canvas.drawOval(rect, line)
        }
        fill.alpha = 255
    }
}
