package com.cardash.dashboard

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Round 270-degree analog gauge drawn with Canvas.
 * Configure the public properties, then call [setValue].
 */
class GaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var maxValue = 8000f
    var majorStep = 1000f
    var labelDivisor = 1000f
    var redlineFrom = 6500f
    var title = "RPM"
    var centerText = "--"

    private var value = 0f
    private var animator: ValueAnimator? = null

    private val startAngle = 135f
    private val sweepTotal = 270f
    private val oval = RectF()

    private val colorTrack = 0xFF1E2A38.toInt()
    private val colorAccent = 0xFF00E5FF.toInt()
    private val colorRed = 0xFFFF3D00.toInt()
    private val colorText = 0xFFE6EDF3.toInt()
    private val colorMuted = 0xFF7D8A99.toInt()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = colorTrack
    }
    private val redZonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x55FF3D00
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = colorAccent
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorMuted
        strokeCap = Paint.Cap.ROUND
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorText
        textAlign = Paint.Align.CENTER
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorText
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorAccent
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorRed
        strokeCap = Paint.Cap.ROUND
    }
    private val hubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorText
    }

    /** Sets the needle position (animated) and the digital text in the centre. */
    fun setValue(v: Float, text: String) {
        centerText = text
        val target = v.coerceIn(0f, maxValue)
        animator?.cancel()
        animator = ValueAnimator.ofFloat(value, target).apply {
            duration = 250
            addUpdateListener {
                value = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val size = min(w, h)
        if (size <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val stroke = size * 0.05f
        val r = size / 2f - size * 0.06f

        trackPaint.strokeWidth = stroke
        redZonePaint.strokeWidth = stroke
        progressPaint.strokeWidth = stroke
        oval.set(cx - r, cy - r, cx + r, cy + r)

        // Background track and red zone
        canvas.drawArc(oval, startAngle, sweepTotal, false, trackPaint)
        if (redlineFrom < maxValue) {
            val a = startAngle + sweepTotal * redlineFrom / maxValue
            canvas.drawArc(oval, a, startAngle + sweepTotal - a, false, redZonePaint)
        }

        // Value arc
        val frac = (value / maxValue).coerceIn(0f, 1f)
        progressPaint.color = if (value >= redlineFrom) colorRed else colorAccent
        if (frac > 0.003f) {
            canvas.drawArc(oval, startAngle, sweepTotal * frac, false, progressPaint)
        }

        // Ticks and labels
        val minors = 4
        val majorCount = (maxValue / majorStep).roundToInt()
        val outerR = r - stroke / 2f - size * 0.012f
        for (i in 0..majorCount * minors) {
            val v = i * majorStep / minors
            val ang = Math.toRadians((startAngle + sweepTotal * v / maxValue).toDouble())
            val isMajor = i % minors == 0
            val len = if (isMajor) size * 0.055f else size * 0.025f
            tickPaint.strokeWidth = if (isMajor) size * 0.008f else size * 0.004f
            val x1 = cx + cos(ang).toFloat() * outerR
            val y1 = cy + sin(ang).toFloat() * outerR
            val x2 = cx + cos(ang).toFloat() * (outerR - len)
            val y2 = cy + sin(ang).toFloat() * (outerR - len)
            canvas.drawLine(x1, y1, x2, y2, tickPaint)
        }
        labelPaint.textSize = size * 0.05f
        val labelR = outerR - size * 0.105f
        for (i in 0..majorCount) {
            val v = i * majorStep
            val ang = Math.toRadians((startAngle + sweepTotal * v / maxValue).toDouble())
            val x = cx + cos(ang).toFloat() * labelR
            val y = cy + sin(ang).toFloat() * labelR + labelPaint.textSize / 3f
            val txt = (v / labelDivisor).roundToInt().toString()
            canvas.drawText(txt, x, y, labelPaint)
        }

        // Needle
        val needleAng = Math.toRadians((startAngle + sweepTotal * frac).toDouble())
        needlePaint.strokeWidth = size * 0.014f
        val nr = r * 0.62f
        canvas.drawLine(
            cx + cos(needleAng).toFloat() * (size * 0.03f),
            cy + sin(needleAng).toFloat() * (size * 0.03f),
            cx + cos(needleAng).toFloat() * nr,
            cy + sin(needleAng).toFloat() * nr,
            needlePaint
        )
        canvas.drawCircle(cx, cy, size * 0.03f, hubPaint)

        // Digital readout in the open bottom part of the gauge
        valuePaint.textSize = size * 0.12f
        canvas.drawText(centerText, cx, cy + size * 0.33f, valuePaint)
        titlePaint.textSize = size * 0.05f
        canvas.drawText(title, cx, cy + size * 0.41f, titlePaint)
    }
}
