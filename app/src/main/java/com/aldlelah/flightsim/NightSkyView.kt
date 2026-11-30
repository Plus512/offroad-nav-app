package com.aldlelah.flightsim

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin

/**
 * A real sky/horizon backdrop for dusk and night, instead of just a flat dark tint over the
 * whole screen: a gradient across the upper part of the screen (dusk colors, or deep night-blue
 * with a star field), plus a warm horizon glow band. At night, [cityGlowStrength] — set from
 * outside based on actual building density under the camera (see MainActivity's periodic
 * queryRenderedFeatures check) rather than a fixed value — blends the horizon from pure desert
 * darkness toward the warm amber haze of real light pollution, and dims the stars accordingly,
 * so the sky actually looks different over a city than over empty desert.
 */
class NightSkyView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class SkyMode { OFF, DUSK, NIGHT }

    var skyMode: SkyMode = SkyMode.OFF
        set(value) {
            field = value
            invalidate()
        }

    /** 0f = remote/no buildings below (full dark sky, full stars). 1f = dense built-up area
     *  below (warm horizon haze, most stars washed out by light pollution). */
    var cityGlowStrength: Float = 0f
        set(value) {
            val coerced = value.coerceIn(0f, 1f)
            if (kotlin.math.abs(coerced - field) > 0.01f) {
                field = coerced
                invalidate()
            }
        }

    private val skyPaint = Paint()
    private val horizonPaint = Paint()
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private data class Star(
        val xFrac: Float,
        val yFrac: Float,
        val size: Float,
        val baseAlpha: Int,
        val twinkleSpeed: Float,
        val twinklePhase: Float
    )

    // Seeded so the star field itself is stable; only twinkle brightness animates.
    private val stars: List<Star> by lazy {
        val rnd = java.util.Random(7)
        List(140) {
            Star(
                xFrac = rnd.nextFloat(),
                yFrac = rnd.nextFloat() * 0.6f, // keep stars confined to the upper sky band
                size = 1.1f + rnd.nextFloat() * 1.7f,
                baseAlpha = 110 + rnd.nextInt(140),
                twinkleSpeed = 0.5f + rnd.nextFloat() * 1.4f,
                twinklePhase = rnd.nextFloat() * 6.28f
            )
        }
    }

    private var twinkleClock = 0f

    /** Advances star twinkle; called once per simulation tick from MainActivity. */
    fun tick(dtSeconds: Double) {
        if (skyMode != SkyMode.NIGHT) return
        twinkleClock += dtSeconds.toFloat()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0 || skyMode == SkyMode.OFF) return
        val w = width.toFloat()
        val h = height.toFloat()
        val skyBandHeight = h * 0.5f

        when (skyMode) {
            SkyMode.DUSK -> {
                skyPaint.shader = LinearGradient(
                    0f, 0f, 0f, skyBandHeight,
                    Color.argb(110, 28, 22, 46), Color.argb(0, 255, 150, 80),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, skyBandHeight, skyPaint)
                drawHorizonBand(canvas, w, skyBandHeight, Color.argb(120, 255, 150, 70))
            }
            SkyMode.NIGHT -> {
                val topColor = Color.argb(185, 6, 10, 26)
                val horizonColor = lerpColor(
                    Color.argb(150, 10, 14, 30),
                    Color.argb(170, 95, 62, 34),
                    cityGlowStrength
                )
                skyPaint.shader = LinearGradient(
                    0f, 0f, 0f, skyBandHeight, topColor, horizonColor, Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, skyBandHeight, skyPaint)
                drawStars(canvas, w, skyBandHeight)
                drawHorizonBand(
                    canvas, w, skyBandHeight,
                    Color.argb((95 * cityGlowStrength).toInt(), 255, 190, 110)
                )
            }
            SkyMode.OFF -> {}
        }
    }

    private fun drawStars(canvas: Canvas, w: Float, skyBandHeight: Float) {
        // Real light pollution over a built-up area drowns out all but the brightest stars.
        val visibility = 1f - cityGlowStrength * 0.85f
        if (visibility <= 0.02f) return
        for (s in stars) {
            val twinkle = 0.65f + 0.35f * sin(twinkleClock * s.twinkleSpeed + s.twinklePhase)
            val alpha = (s.baseAlpha * twinkle * visibility).toInt().coerceIn(0, 255)
            if (alpha <= 6) continue
            starPaint.color = Color.argb(alpha, 255, 255, 255)
            canvas.drawCircle(s.xFrac * w, s.yFrac * skyBandHeight, s.size, starPaint)
        }
    }

    private fun drawHorizonBand(canvas: Canvas, w: Float, skyBandHeight: Float, color: Int) {
        if (Color.alpha(color) <= 2) return
        horizonPaint.shader = LinearGradient(
            0f, skyBandHeight * 0.6f, 0f, skyBandHeight,
            Color.argb(0, Color.red(color), Color.green(color), Color.blue(color)), color,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, skyBandHeight * 0.6f, w, skyBandHeight, horizonPaint)
    }

    private fun lerpColor(a: Int, b: Int, t: Float): Int {
        val tt = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * tt).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * tt).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * tt).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * tt).toInt()
        )
    }
}
