package com.aldlelah.flightsim

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
 * simple visual mood effect: sunny (no overlay), white clouds, dark storm clouds, rain (a
 * "chroma" color/haze wash over the whole scene, per the user's own choice of "a comprehensive
 * color/haze layer" for the ambient rain look) with an optional "زجاج على النافذة" layer of
 * realistic glass droplets on top (per a real rain-on-glass reference photo), or a flat fog haze.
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

    /** "شفافية المطر" slider (0 = faded out completely, 1 = full/real rain) — scales the whole
     *  chroma wash (ceiling + streak texture + color tint) together, so turning it down fades
     *  the whole rain look out smoothly instead of just one layer of it. */
    var rainIntensity: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    /** "زجاج على النافذة" on/off — an additional soft frosted-glass haze over the whole frame,
     *  breathing its own opacity up and down slowly, independent of the rain wash below it. */
    var glassEnabled: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    /** "شفافية قطرات الزجاج" slider (0 = faded out completely, 1 = full strength) — its own
     *  independent fade control, separate from [rainIntensity]. */
    var glassIntensity: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val fogPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val overcastPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chromaPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }

    // A pre-rendered photo-realistic rain-on-glass texture (soft-lit droplets of many sizes,
    // highlights, trickle tails) bundled as an asset — matching a real reference photo the user
    // sent far more closely than individually drawn Paint/Canvas shapes could, while still
    // costing only one bitmap draw per frame. Loaded once, lazily, and stretched to fill the
    // view; its own alpha breathes up and down instead of sitting at one fixed strength.
    private val glassBitmap: Bitmap? by lazy {
        try {
            BitmapFactory.decodeResource(resources, R.drawable.rain_glass_overlay)
        } catch (_: Exception) {
            null
        }
    }

    // The glass texture is rescaled to the view's exact size ONCE (cached here) instead of on
    // every frame — rescaling a large bitmap every draw call was a major source of per-frame
    // CPU cost and visible stutter. Re-cached only if the view's size actually changes.
    private var scaledGlassBitmap: Bitmap? = null
    private var scaledGlassW = -1
    private var scaledGlassH = -1

    // Cached gradient/blur objects — building a new LinearGradient or BlurMaskFilter is
    // relatively expensive, so each is rebuilt only when the inputs that actually change its
    // shape (view size, dark/light) change, not on every single frame.
    private var cloudBlurW = -1
    private var streakBlurW = -1
    private var overcastGradW = -1
    private var overcastGradH = -1
    private var overcastGradDark: Boolean? = null

    init {
        // BlurMaskFilter (soft cloud puffs + the rain streak texture) only renders with a
        // software layer.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    private var phase = 0f

    /**
     * Advances the drift purely from the aircraft's actual ground speed (called once per
     * simulation tick from MainActivity) rather than a fixed wall-clock animation — so the
     * clouds/rain texture only drift when you're actually moving, and drift faster the faster
     * you fly, giving a sense of passing over/through them instead of a frozen watermark.
     */
    fun tick(speedMps: Double, dtSeconds: Double) {
        if (mode == Mode.CLEAR || mode == Mode.FOG) return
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
            Mode.RAIN -> drawRainScene(canvas, dark = false, streakStrength = 0.6f, chromaStrength = 0.42f)
            Mode.HEAVY_RAIN -> drawRainScene(canvas, dark = true, streakStrength = 1.0f, chromaStrength = 0.78f)
            Mode.FOG -> drawFog(canvas)
        }
    }

    /** The whole rain look as one cohesive "chroma" wash — a darkened overcast ceiling, a
     *  faint drifting streak texture hinting at wet/rain-streaked glass, and a cool color tint
     *  over everything — instead of individually drawn droplet shapes. Matches real rainy-night
     *  reference footage the user shared: a mood/color effect, not discrete icons. */
    private fun drawRainScene(canvas: Canvas, dark: Boolean, streakStrength: Float, chromaStrength: Float) {
        // rainIntensity == 0 means "faded out completely" — skip drawing anything at all
        // rather than paying for a frame of fully-transparent work.
        if (rainIntensity <= 0.01f) return
        drawOvercastCeiling(canvas, dark)
        drawStreakTexture(canvas, dark, streakStrength)
        drawRainChroma(canvas, chromaStrength)
        if (glassEnabled) drawGlassBitmap(canvas)
    }

    private fun drawClouds(canvas: Canvas, dark: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        val puffColor = if (dark) Color.argb(150, 70, 76, 86) else Color.argb(170, 255, 255, 255)
        val wInt = width
        if (cloudBlurW != wInt) {
            val blur = (w * 0.09f).coerceAtLeast(40f)
            cloudPaint.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
            cloudBlurW = wInt
        }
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

    /** A soft darkening wash across the upper part of the screen — an overcast sky ceiling.
     *  [dark] gives "ممطر" (heavy rain) a noticeably gloomier ceiling than light rain. */
    private fun drawOvercastCeiling(canvas: Canvas, dark: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        val wInt = width
        val hInt = height
        // The gradient's own colors are built at full strength once per size/dark change; the
        // rainIntensity fade is applied separately via Paint.alpha every frame (cheap — no new
        // shader object), instead of rebuilding a new LinearGradient on every single draw.
        if (overcastGradW != wInt || overcastGradH != hInt || overcastGradDark != dark) {
            val topColor = if (dark) Color.argb(209, 28, 32, 40) else Color.argb(153, 55, 62, 74)
            val bottomColor = if (dark) Color.argb(26, 28, 32, 40) else Color.argb(0, 55, 62, 74)
            overcastPaint.shader = LinearGradient(
                0f, 0f, 0f, h * (if (dark) 0.85f else 0.68f),
                topColor, bottomColor,
                Shader.TileMode.CLAMP
            )
            overcastGradW = wInt
            overcastGradH = hInt
            overcastGradDark = dark
        }
        overcastPaint.alpha = (rainIntensity * 255f).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, w, h, overcastPaint)
    }

    /** A handful of very soft, wide, blurred diagonal bands drifting slowly down-screen — a
     *  texture hint of rain-streaked glass, built entirely from blurred translucent strokes,
     *  not individual droplet shapes. */
    private fun drawStreakTexture(canvas: Canvas, dark: Boolean, strength: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val wInt = width
        if (streakBlurW != wInt) {
            val blur = w * 0.14f
            streakPaint.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
            streakBlurW = wInt
        }
        streakPaint.strokeWidth = w * 0.09f
        val bandR = if (dark) 200 else 215
        val bandG = if (dark) 212 else 225
        val bandB = if (dark) 226 else 235
        val count = 6
        for (i in 0 until count) {
            val t = ((i.toFloat() / count) + phase * 0.08f) % 1f
            val cx = (t * 1.6f - 0.3f) * w
            val bandAlpha = ((0.05f + 0.04f * Math.sin((i * 1.7 + phase * 3.0)).toFloat()) * strength * rainIntensity)
                .coerceIn(0f, 1f)
            streakPaint.color = Color.argb((bandAlpha * 255).toInt(), bandR, bandG, bandB)
            canvas.drawLine(cx - h * 0.12f, -20f, cx + h * 0.12f, h + 20f, streakPaint)
        }
    }

    /** "كروما المطر" — a cool blue-grey color wash over the whole frame, the way real overcast
     *  rainy daylight desaturates and cools everything it falls on. [strength] (0..1) scales how
     *  strong the tint reads, so heavy rain feels noticeably gloomier than light rain. */
    private fun drawRainChroma(canvas: Canvas, strength: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val alpha = (0.34f * strength * rainIntensity * 255f).toInt().coerceIn(0, 255)
        chromaPaint.shader = null
        chromaPaint.color = Color.argb(alpha, 62, 82, 102)
        canvas.drawRect(0f, 0f, w, h, chromaPaint)
    }

    /** The realistic rain-on-glass texture, stretched to fill the view, with its overall
     *  opacity breathing slowly up and down on its own cycle instead of sitting at one fixed
     *  strength. No blur is applied to anything behind it — only the droplet texture's own
     *  pre-rendered shading draws on top, so the map stays legible underneath. */
    private fun drawGlassBitmap(canvas: Canvas) {
        val bmp = glassBitmap ?: return
        val pulse = 0.5f + 0.5f * Math.sin((phase * 2.2 * 2.0 * Math.PI)).toFloat()
        val a = (glassIntensity * (0.15f + 0.85f * pulse)).coerceIn(0f, 1f)
        if (a < 0.02f) return
        // Rescaling a ~720x1560 bitmap to the screen size on every single frame was the
        // heaviest part of this draw — cache a pre-scaled copy sized to the view and only
        // rebuild it if the view's size actually changes, so each frame is just a cheap 1:1
        // alpha-blended blit instead of a resize.
        if (scaledGlassBitmap == null || scaledGlassW != width || scaledGlassH != height) {
            scaledGlassBitmap = Bitmap.createScaledBitmap(bmp, width, height, true)
            scaledGlassW = width
            scaledGlassH = height
        }
        val toDraw = scaledGlassBitmap ?: bmp
        glassPaint.alpha = (a * 255).toInt().coerceIn(0, 255)
        canvas.drawBitmap(toDraw, 0f, 0f, glassPaint)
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
