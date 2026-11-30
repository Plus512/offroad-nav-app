package com.aldlelah.flightsim

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/**
 * A lightweight decorative weather layer drawn with Canvas — no network/weather data, just a
 * simple visual mood effect: sunny (no overlay), white clouds, dark storm clouds, light rain
 * streaks, or a flat fog haze. Deliberately simple, matching the night-tint overlay's approach.
 */
class WeatherOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Mode { CLEAR, WHITE_CLOUDS, DARK_CLOUDS, RAIN, FOG }

    var mode: Mode = Mode.CLEAR
        set(value) {
            field = value
            invalidate()
        }

    private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 210, 230, 255)
        strokeWidth = 3f
    }
    private val fogPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        // BlurMaskFilter (soft cloud puffs) only renders with a software layer.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    private var animator: ValueAnimator? = null
    private var phase = 0f

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 60_000L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                phase = it.animatedValue as Float
                if (mode == Mode.WHITE_CLOUDS || mode == Mode.DARK_CLOUDS || mode == Mode.RAIN) {
                    invalidate()
                }
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        when (mode) {
            Mode.CLEAR -> {}
            Mode.WHITE_CLOUDS -> drawClouds(canvas, dark = false)
            Mode.DARK_CLOUDS -> drawClouds(canvas, dark = true)
            Mode.RAIN -> {
                drawClouds(canvas, dark = true)
                drawRain(canvas)
            }
            Mode.FOG -> drawFog(canvas)
        }
    }

    private fun drawClouds(canvas: Canvas, dark: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        val puffColor = if (dark) Color.argb(150, 70, 76, 86) else Color.argb(170, 255, 255, 255)
        val blur = (w * 0.09f).coerceAtLeast(40f)
        cloudPaint.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        cloudPaint.color = puffColor

        // A handful of soft puffs drifting slowly left-to-right at different heights/speeds.
        val puffs = listOf(
            Triple(0.15f, 0.12f, 1.0f),
            Triple(0.55f, 0.08f, 0.7f),
            Triple(0.80f, 0.20f, 1.3f),
            Triple(0.30f, 0.24f, 0.5f),
            Triple(0.05f, 0.30f, 0.85f)
        )
        for ((baseX, baseY, speed) in puffs) {
            val x = ((baseX + phase * speed) % 1.2f) * w - 0.1f * w
            val y = baseY * h
            val r = w * 0.16f
            canvas.drawOval(x - r, y - r * 0.55f, x + r, y + r * 0.55f, cloudPaint)
        }
    }

    private fun drawRain(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val dropLen = h * 0.035f
        val cols = 14
        val rowsVisible = 10
        for (c in 0 until cols) {
            val x0 = (c + 0.5f) / cols * w
            for (rIdx in 0 until rowsVisible) {
                val yPhase = (phase * 6f + rIdx.toFloat() / rowsVisible + c * 0.07f) % 1f
                val y = yPhase * (h + dropLen) - dropLen
                canvas.drawLine(x0 - dropLen * 0.3f, y, x0, y + dropLen, rainPaint)
            }
        }
    }

    private fun drawFog(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        fogPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            Color.argb(190, 225, 230, 235), Color.argb(60, 225, 230, 235),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, fogPaint)
    }
}
