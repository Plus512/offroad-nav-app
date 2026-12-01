package com.aldlelah.flightsim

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

    enum class Mode { CLEAR, WHITE_CLOUDS, DARK_CLOUDS, RAIN, HEAVY_RAIN, FOG }

    var mode: Mode = Mode.CLEAR
        set(value) {
            field = value
            invalidate()
        }

    private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }
    private val fogPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val overcastPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chromaPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Fixed per-drop randomness (seeded, so the pattern is stable frame to frame — only the
    // fall position animates) so rain reads as natural droplets rather than a mechanical grid.
    private data class Drop(val xFrac: Float, val rowOffset: Float, val lenScale: Float, val alpha: Int, val speed: Float)
    private val drops: List<Drop> by lazy {
        val rnd = java.util.Random(42)
        List(90) {
            Drop(
                xFrac = rnd.nextFloat(),
                rowOffset = rnd.nextFloat(),
                lenScale = 0.6f + rnd.nextFloat() * 0.9f,
                alpha = 70 + rnd.nextInt(90),
                speed = 0.8f + rnd.nextFloat() * 0.6f
            )
        }
    }

    // "ممطر" (heavy/full rain): noticeably denser, longer, faster-falling drops than the
    // light-rain mode above, with its own seed so the pattern still reads as natural.
    private val heavyDrops: List<Drop> by lazy {
        val rnd = java.util.Random(99)
        List(220) {
            Drop(
                xFrac = rnd.nextFloat(),
                rowOffset = rnd.nextFloat(),
                lenScale = 0.9f + rnd.nextFloat() * 1.3f,
                alpha = 110 + rnd.nextInt(110),
                speed = 1.3f + rnd.nextFloat() * 0.9f
            )
        }
    }

    init {
        // BlurMaskFilter (soft cloud puffs) only renders with a software layer.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    private var phase = 0f

    /**
     * Advances the drift purely from the aircraft's actual ground speed (called once per
     * simulation tick from MainActivity) rather than a fixed wall-clock animation — so the
     * clouds/rain only drift when you're actually moving, and drift faster the faster you
     * fly, giving a sense of passing over/through them instead of a frozen watermark.
     */
    fun tick(speedMps: Double, dtSeconds: Double) {
        if (mode != Mode.WHITE_CLOUDS && mode != Mode.DARK_CLOUDS && mode != Mode.RAIN && mode != Mode.HEAVY_RAIN) return
        val ambientDrift = 0.006 // a little motion even while hovering, like real wind
        val speedDrift = (speedMps * 0.0030).coerceAtMost(0.5)
        phase += ((ambientDrift + speedDrift) * dtSeconds).toFloat()
        if (phase > 1000f) phase %= 1f // keep the float from ever growing unbounded
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        when (mode) {
            Mode.CLEAR -> {}
            Mode.WHITE_CLOUDS -> drawClouds(canvas, dark = false)
            Mode.DARK_CLOUDS -> drawClouds(canvas, dark = true)
            Mode.RAIN -> {
                drawOvercastCeiling(canvas, dark = false)
                drawRain(canvas, drops, strengthAlpha = 70)
                drawRainChroma(canvas, strength = 0.35f)
            }
            Mode.HEAVY_RAIN -> {
                drawOvercastCeiling(canvas, dark = true)
                drawRain(canvas, heavyDrops, strengthAlpha = 60)
                drawRainChroma(canvas, strength = 0.65f)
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

    /** A soft darkening wash across the upper part of the screen — an overcast sky ceiling,
     *  instead of a few isolated cloud puffs that read as blurry blobs rather than cover.
     *  [dark] gives "ممطر" (heavy rain) a noticeably gloomier ceiling than light rain. */
    private fun drawOvercastCeiling(canvas: Canvas, dark: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        val topColor = if (dark) Color.argb(195, 40, 44, 52) else Color.argb(150, 60, 66, 76)
        val bottomColor = if (dark) Color.argb(30, 40, 44, 52) else Color.argb(0, 60, 66, 76)
        overcastPaint.shader = LinearGradient(
            0f, 0f, 0f, h * (if (dark) 0.8f else 0.65f),
            topColor, bottomColor,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, overcastPaint)
    }

    private fun drawRain(canvas: Canvas, dropList: List<Drop>, strengthAlpha: Int) {
        val w = width.toFloat()
        val h = height.toFloat()
        val baseLen = h * 0.05f
        // Rain falls at a slight slant, like it's being blown rather than perfectly vertical.
        val slantX = w * 0.02f
        for (d in dropList) {
            val len = baseLen * d.lenScale
            val yPhase = (phase * 5f * d.speed + d.rowOffset) % 1f
            val y = yPhase * (h + len) - len
            val x = d.xFrac * w
            rainPaint.color = Color.argb((d.alpha * (strengthAlpha / 70f)).toInt().coerceIn(0, 255), 215, 232, 255)
            rainPaint.strokeWidth = 2.2f + d.lenScale * 1.3f
            canvas.drawLine(x - slantX, y, x, y + len, rainPaint)
        }
    }

    /** "كروما المطر" — a cool blue-grey color wash over the whole frame, the way real overcast
     *  rainy daylight desaturates and cools everything it falls on. [strength] (0..1) scales how
     *  strong the tint reads, so heavy rain feels noticeably gloomier than light rain. */
    private fun drawRainChroma(canvas: Canvas, strength: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val alpha = (55 * strength).toInt().coerceIn(0, 255)
        chromaPaint.shader = null
        chromaPaint.color = Color.argb(alpha, 70, 90, 110)
        canvas.drawRect(0f, 0f, w, h, chromaPaint)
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
