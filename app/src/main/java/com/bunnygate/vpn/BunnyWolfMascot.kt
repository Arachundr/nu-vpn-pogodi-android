package com.bunnygate.vpn

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * Маскот: заяц из «Ну, погоди!» на фоне солнца с вращающимися лучами.
 * Рисуется кодом, без картинок.
 */
class BunnyWolfMascot @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    private val ink = Color.parseColor("#3A2718")
    private val fur = Color.parseColor("#FFFFFF")
    private val furLight = Color.parseColor("#FFFBF2")
    private val pink = Color.parseColor("#F2B3B3")
    private val sun = Color.parseColor("#E9A93C")
    private val green = Color.parseColor("#3E7A4F")
    private val iris = Color.parseColor("#7FA8C9")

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

        val cx = w / 2f
        val cy = h * 0.60f
        val r = minOf(w, h) * 0.225f
        line.strokeWidth = w * 0.013f

        drawSun(canvas, cx, cy - r * 0.55f, r)
        drawEars(canvas, cx, cy, r)
        drawHead(canvas, cx, cy, r)
        drawCollar(canvas, cx, cy, r)
        drawFace(canvas, cx, cy, r)

        postInvalidateDelayed(40)
    }

    private fun drawSun(canvas: Canvas, x: Float, y: Float, r: Float) {
        fill.color = sun
        fill.alpha = 70
        canvas.drawCircle(x, y, r * 1.85f, fill)

        line.color = sun
        line.alpha = 150
        line.strokeWidth = r * 0.075f
        val phase = (System.currentTimeMillis() % 32000L) / 32000f * (Math.PI * 2).toFloat()
        val steps = 16
        for (i in 0 until steps) {
            val a = phase + i * (Math.PI * 2 / steps).toFloat()
            val c = cos(a)
            val s = sin(a)
            canvas.drawLine(
                x + c * r * 1.95f, y + s * r * 1.95f,
                x + c * r * 2.20f, y + s * r * 2.20f,
                line,
            )
        }
        line.alpha = 255
    }

    private fun drawEars(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        for (side in intArrayOf(-1, 1)) {
            canvas.save()
            canvas.rotate(side * 9f, cx + side * r * 0.34f, cy - r * 0.62f)
            val ex = cx + side * r * 0.45f
            val ey = cy - r * 1.32f
            drawOval(canvas, ex, ey, r * 0.23f, r * 0.62f, fur, 255, true)
            drawOval(canvas, ex, ey + r * 0.03f, r * 0.12f, r * 0.46f, pink, 255, false)
            canvas.restore()
        }
    }

    private fun drawHead(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        fill.color = fur
        fill.alpha = 255
        canvas.drawCircle(cx, cy, r, fill)
        line.color = ink
        canvas.drawCircle(cx, cy, r, line)
    }

    private fun drawCollar(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        rect.set(cx - r * 0.62f, cy + r * 0.80f, cx + r * 0.62f, cy + r * 1.30f)
        fill.color = green
        canvas.drawRoundRect(rect, r * 0.22f, r * 0.22f, fill)
        line.color = ink
        line.strokeWidth = r * 0.055f
        canvas.drawRoundRect(rect, r * 0.22f, r * 0.22f, line)
        line.strokeWidth = r * 0.06f
    }

    private fun drawFace(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        // глаза-точки с бликом
        for (side in intArrayOf(-1, 1)) {
            val ex = cx + side * r * 0.34f
            val ey = cy - r * 0.12f
            fill.color = ink
            canvas.drawCircle(ex, ey, r * 0.11f, fill)
            fill.color = Color.WHITE
            canvas.drawCircle(ex + side * r * 0.02f, ey - r * 0.035f, r * 0.040f, fill)
        }

        // нос
        fill.color = ink
        canvas.drawCircle(cx, cy + r * 0.19f, r * 0.070f, fill)

        // лёгкая улыбка
        line.color = ink
        line.strokeWidth = r * 0.055f
        val smile = Path()
        smile.moveTo(cx - r * 0.19f, cy + r * 0.41f)
        smile.quadTo(cx, cy + r * 0.52f, cx + r * 0.19f, cy + r * 0.41f)
        canvas.drawPath(smile, line)

        // усы
        line.color = Color.parseColor("#6B5640")
        line.strokeWidth = r * 0.028f
        canvas.drawLine(cx - r * 0.53f, cy + r * 0.25f, cx - r * 0.90f, cy + r * 0.22f, line)
        canvas.drawLine(cx - r * 0.53f, cy + r * 0.41f, cx - r * 0.90f, cy + r * 0.44f, line)
        canvas.drawLine(cx + r * 0.53f, cy + r * 0.25f, cx + r * 0.90f, cy + r * 0.22f, line)
        canvas.drawLine(cx + r * 0.53f, cy + r * 0.41f, cx + r * 0.90f, cy + r * 0.44f, line)
        line.strokeWidth = r * 0.06f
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
            line.color = ink
            canvas.drawOval(rect, line)
        }
        fill.alpha = 255
    }
}