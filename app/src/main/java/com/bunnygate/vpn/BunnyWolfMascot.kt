package com.bunnygate.vpn

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * Маскот: заяц на солнце из ic_launcher_fg.xml, нарисованный кодом на сетке 108x108
 * (как viewport иконки). Масштабируется по minOf(w,h) и центрируется.
 * Состояния: 0 выкл, 1 подключено, 2 подключаюсь, 3 ошибка.
 */
class BunnyWolfMascot @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    private val sunFill = Color.parseColor("#E9A93C")
    private val sunRay = Color.parseColor("#D18F2C")
    private val rayError = Color.parseColor("#9C8E7C")
    private val lineColor = Color.parseColor("#3A2718")
    private val pink = Color.parseColor("#F2B3B3")
    private val whiskerColor = Color.parseColor("#6B5640")
    private val fur = Color.parseColor("#FFFFFF")

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val rect = RectF()

    private var state = 0
    private var animator: ValueAnimator? = null
    private var attached = false
    private val blinkOffset = (0..3000).random() / 1000f

    fun setState(code: Int) {
        if (code == state) return
        state = code
        ensureAnimating()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        ensureAnimating()
    }

    override fun onDetachedFromWindow() {
        attached = false
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private fun ensureAnimating() {
        val need = attached && (state == 1 || state == 2)
        if (need) {
            if (animator == null) {
                animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1000L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { invalidate() }
                    start()
                }
            }
        } else {
            animator?.cancel()
            animator = null
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val scale = minOf(w, h) / 108f
        val ox = (w - 108f * scale) / 2f
        val oy = (h - 108f * scale) / 2f
        val t = SystemClock.uptimeMillis() / 1000f

        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(scale, scale)
        drawMascot(canvas, t)
        canvas.restore()
    }

    private fun drawMascot(canvas: Canvas, t: Float) {
        val sunCx = 54f
        val sunCy = 60f
        val sunR = 42f

        val rayRot = if (state == 2) t * 40f else 0f
        val rayScale = if (state == 1) 1f + 0.03f * sin(t * 2.2f) else 1f
        val diskColor = when (state) {
            3 -> rayError
            0 -> desaturate(sunFill, 0.6f)
            else -> sunFill
        }
        val rayColor = when (state) {
            3 -> rayError
            0 -> desaturate(sunRay, 0.6f)
            else -> sunRay
        }

        drawRays(canvas, sunCx, sunCy, sunR, rayRot, rayScale, rayColor)
        fill.color = diskColor
        canvas.drawCircle(sunCx, sunCy, sunR, fill)

        val headCx = 54f
        val headCy = 68f
        val headTilt = if (state == 2) sin(t * 1.5f) * 2f else 0f

        canvas.save()
        canvas.rotate(headTilt, headCx, sunCy)

        drawEars(canvas, t)
        drawHead(canvas, headCx, headCy)
        drawFace(canvas, t)

        canvas.restore()
    }

    private fun drawRays(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        rot: Float,
        scale: Float,
        color: Int,
    ) {
        fill.color = color
        val inner = r - 2f
        val outer = (r + 12f) * scale
        val halfW = 4.5f
        for (i in 0 until 8) {
            val a = Math.toRadians((rot + i * 45f).toDouble())
            val ca = cos(a).toFloat()
            val sa = sin(a).toFloat()
            val tipX = cx + ca * outer
            val tipY = cy + sa * outer
            val baseX = cx + ca * inner
            val baseY = cy + sa * inner
            val perpX = -sa * halfW
            val perpY = ca * halfW
            path.reset()
            path.moveTo(baseX + perpX, baseY + perpY)
            path.lineTo(baseX - perpX, baseY - perpY)
            path.lineTo(tipX, tipY)
            path.close()
            canvas.drawPath(path, fill)
        }
    }

    private fun drawEars(canvas: Canvas, t: Float) {
        val twitch = if (state == 1) {
            sin(t * 0.9f) * 1.2f + if ((t % 5f) < 0.12f) 4f else 0f
        } else {
            0f
        }
        val spread = when (state) {
            0 -> 6f
            3 -> 20f
            else -> 0f
        }
        drawEar(canvas, 42f, 40f, 9f, 22f, -(10f + spread) - twitch)
        drawEar(canvas, 66f, 40f, 9f, 22f, (10f + spread) + twitch)
    }

    private fun drawEar(canvas: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, angle: Float) {
        canvas.save()
        canvas.rotate(angle, cx, cy + ry * 0.8f)
        fill.color = fur
        rect.set(cx - rx, cy - ry, cx + rx, cy + ry)
        canvas.drawOval(rect, fill)
        stroke.color = lineColor
        stroke.strokeWidth = 2.4f
        canvas.drawOval(rect, stroke)
        fill.color = pink
        val irx = rx * 0.5f
        val iry = ry * 0.62f
        rect.set(cx - irx, cy - iry, cx + irx, cy + iry)
        canvas.drawOval(rect, fill)
        canvas.restore()
    }

    private fun drawHead(canvas: Canvas, cx: Float, cy: Float) {
        val rx = 31f
        val ry = 32f
        fill.color = fur
        rect.set(cx - rx, cy - ry, cx + rx, cy + ry)
        canvas.drawOval(rect, fill)
        stroke.color = lineColor
        stroke.strokeWidth = 2.6f
        canvas.drawOval(rect, stroke)
    }

    private fun drawFace(canvas: Canvas, t: Float) {
        val leftX = 43f
        val rightX = 65f
        val eyeY = 62f

        val blinking = state == 1 && ((t + blinkOffset) % 4f) < 0.2f

        when (state) {
            0 -> {
                drawSlitEyes(canvas, leftX, rightX, eyeY)
            }
            2 -> {
                drawSquintEyes(canvas, leftX, rightX, eyeY)
            }
            else -> {
                if (blinking) {
                    drawClosedEyes(canvas, leftX, rightX, eyeY)
                } else {
                    drawOpenEye(canvas, leftX, eyeY)
                    drawOpenEye(canvas, rightX, eyeY)
                }
            }
        }

        if (state == 3) drawWorriedBrows(canvas, leftX, rightX, eyeY)

        drawNose(canvas)
        drawMouth(canvas)
        drawWhiskers(canvas)
    }

    private fun drawOpenEye(canvas: Canvas, x: Float, y: Float) {
        fill.color = lineColor
        canvas.drawCircle(x, y, 5f, fill)
        fill.color = Color.WHITE
        canvas.drawCircle(x - 1.6f, y - 1.8f, 1.6f, fill)
    }

    private fun drawClosedEyes(canvas: Canvas, leftX: Float, rightX: Float, y: Float) {
        stroke.color = lineColor
        stroke.strokeWidth = 3f
        for (x in floatArrayOf(leftX, rightX)) {
            path.reset()
            path.moveTo(x - 5.5f, y - 1f)
            path.quadTo(x, y + 3f, x + 5.5f, y - 1f)
            canvas.drawPath(path, stroke)
        }
    }

    private fun drawSlitEyes(canvas: Canvas, leftX: Float, rightX: Float, y: Float) {
        stroke.color = lineColor
        stroke.strokeWidth = 3f
        for (x in floatArrayOf(leftX, rightX)) {
            path.reset()
            path.moveTo(x - 6f, y)
            path.quadTo(x, y + 3.5f, x + 6f, y)
            canvas.drawPath(path, stroke)
        }
    }

    private fun drawSquintEyes(canvas: Canvas, leftX: Float, rightX: Float, y: Float) {
        stroke.color = lineColor
        stroke.strokeWidth = 3.6f
        for (x in floatArrayOf(leftX, rightX)) {
            canvas.drawLine(x - 6f, y, x + 6f, y, stroke)
        }
    }

    private fun drawWorriedBrows(canvas: Canvas, leftX: Float, rightX: Float, eyeY: Float) {
        stroke.color = lineColor
        stroke.strokeWidth = 2.6f
        val by = eyeY - 10f
        canvas.drawLine(leftX - 5f, by + 3f, leftX + 5f, by - 1f, stroke)
        canvas.drawLine(rightX + 5f, by + 3f, rightX - 5f, by - 1f, stroke)
    }

    private fun drawNose(canvas: Canvas) {
        fill.color = pink
        rect.set(54f - 3.4f, 70f - 2.6f, 54f + 3.4f, 70f + 2.6f)
        canvas.drawOval(rect, fill)
        stroke.color = lineColor
        stroke.strokeWidth = 1.2f
        canvas.drawOval(rect, stroke)
    }

    private fun drawMouth(canvas: Canvas) {
        stroke.color = lineColor
        stroke.strokeWidth = 2.2f
        path.reset()
        when (state) {
            0 -> {
                path.moveTo(48f, 76f)
                path.lineTo(60f, 76f)
            }
            3 -> {
                path.moveTo(47f, 78f)
                path.quadTo(54f, 72f, 61f, 78f)
            }
            else -> {
                path.moveTo(47f, 75f)
                path.quadTo(54f, 81f, 61f, 75f)
            }
        }
        canvas.drawPath(path, stroke)
    }

    private fun drawWhiskers(canvas: Canvas) {
        stroke.color = whiskerColor
        stroke.strokeWidth = 1.6f
        canvas.drawLine(44f, 71f, 33f, 69f, stroke)
        canvas.drawLine(44f, 74f, 33f, 76f, stroke)
        canvas.drawLine(64f, 71f, 75f, 69f, stroke)
        canvas.drawLine(64f, 74f, 75f, 76f, stroke)
    }

    private fun desaturate(color: Int, factor: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] *= factor
        return Color.HSVToColor(hsv)
    }
}