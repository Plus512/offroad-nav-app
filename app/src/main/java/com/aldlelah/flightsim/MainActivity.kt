package com.aldlelah.flightsim

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Calendar
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : AppCompatActivity() {

    private lateinit var mapView: MapView
    private var maplibreMap: MapLibreMap? = null

    // بوابة الاشتراك (منسوخة 1:1 من MainActivity.kt في الدليلة +): حاوية الجذر التي
    // يُضاف/يُزال فوقها PaywallView بحسب Billing.gate().
    private lateinit var content: FrameLayout
    private var paywall: PaywallView? = null

    private lateinit var controller: FlightController
    private val tickHandler = Handler(Looper.getMainLooper())
    private var lastTickNanos = 0L
    private var running = false

    // بطلب سليم: «أنواع طائرات متعددة» — كل نوع يضبط السرعة القصوى ومعدل الدوران (في
    // FlightController) بالإضافة لنبرة صوت المحرك (currentAircraftEngineRateScale أدناه).
    // DEFAULT بقيمة 1.0 في كل شيء يحافظ تماماً على إحساس الطيران الحالي دون أي تغيير له.
    private enum class AircraftType(
        val prefValue: String,
        val maxSpeedScale: Double,
        val turnRateScale: Double,
        val engineRateScale: Float
    ) {
        DEFAULT("default", 1.0, 1.0, 1.0f),
        HELICOPTER("helicopter", 0.55, 1.6, 1.25f),
        JET("jet", 1.6, 0.75, 0.85f),
        BALLOON("balloon", 0.15, 0.5, 0.55f);

        companion object {
            fun fromPref(value: String?): AircraftType =
                entries.firstOrNull { it.prefValue == value } ?: DEFAULT
        }
    }
    private var currentAircraftEngineRateScale: Float = 1.0f

    private lateinit var txtAlt: TextView
    private lateinit var txtSpd: TextView
    private lateinit var txtHoverHint: TextView
    private lateinit var txtStatus: TextView
    private lateinit var autopilotBar: View
    private lateinit var txtAutopilot: TextView
    private lateinit var seekSpeedBar: SeekBar

    private var searchResults: List<SearchPlace> = emptyList()
    private var autopilotDestinationName: String? = null
    private var isAnimatingTravel = false

    // The last place actually traveled to, kept even after arrival (unlike
    // autopilotDestinationName, which clears on arrival) so a distance+bearing readout can
    // keep showing "where was I headed" while hovering afterwards.
    private var lastDestinationName: String? = null
    private var lastDestinationLat: Double? = null
    private var lastDestinationLon: Double? = null
    private lateinit var txtLastDestInfo: TextView

    private var userLocationSource: GeoJsonSource? = null
    private var localPointsSource: GeoJsonSource? = null
    // ===== خط تتبع المسار (بطلب سليم): يرسم المسار الفعلي الذي قُطع أثناء التحليق اليدوي أو
    // الآلي فقط (ليس أثناء التحويم/المدار الدائري، حيث lastEffectiveSpeedMps=0 دائماً فلا
    // تُضاف نقاط) — يُمسح عند كل انتقال فوري جديد حتى لا يرسم خطاً مستقيماً وهمياً بين نقطتين
    // غير متصلتين فعلياً. =====
    private var flightTrailSource: GeoJsonSource? = null
    private val flightTrailPoints = ArrayDeque<DoubleArray>()
    private var flightTrailFlushAccumulator = 0.0
    // لإنجاز "طيار سريع" — زمن انطلاق آخر رحلة طيران آلي من البحث، ومسافتها.
    private var autopilotStartTimeMs: Long = 0L
    private var autopilotStartDistanceKm: Double = 0.0
    private var localPointsQueryAccumulator = 0.0
    private var localPointsQueryInFlight = false
    // One-time on-screen diagnostic for the "names don't appear" report: shows exactly what the
    // very first in-view query actually returned, so the next real-device test pins down whether
    // the bundled database/query is the problem (shows "0 نتيجة") or the map layer/rendering is
    // the problem (shows a real count but still no visible text) — without needing device logs.
    private var localPointsDiagnosticShown = false
    private var pendingLocationListener: android.location.LocationListener? = null
    private var currentFavoritesDialog: AlertDialog? = null
    private var locationTimeoutRunnable: Runnable? = null

    // Time-lapse recording of an autopilot flight (map view only, per سليم's choice) — captures
    // a map snapshot every flightCaptureIntervalMs while autopilotActive, feeding each frame
    // straight into the encoder (see FlightRecorder) so memory use doesn't grow with flight
    // length. The recorder itself is created lazily from the very first captured snapshot's
    // own pixel size, so this doesn't need to guess the MapView's resolution up front.
    private var flightRecorder: FlightRecorder? = null
    private var flightRecordingActive = false
    private val flightCaptureIntervalMs = 400L

    // "مضيفة الطيران" voice — Arabic (فصحى) text-to-speech announcements during an autopilot
    // flight (departure / periodic "نحن فوق منطقة كذا" + remaining time / arrival). Toggleable
    // in الإعدادات ("voice_announcer_enabled" pref, default on). The announcer itself is created
    // lazily on first use since TextToSpeech initialization briefly touches disk/IPC.
    private var flightAnnouncer: FlightAnnouncer? = null
    private var voiceAnnouncerEnabled = true
    // بطلب سليم: الإعلانات الدورية أثناء الطيران الآلي ("نحن الآن فوق/بالقرب من كذا") كانت
    // تُطلق كل 45 ثانية زمنياً بغض النظر عن المسافة المقطوعة فعلاً — فتبدو غير مرتبطة بالتقدم
    // الحقيقي للرحلة (قد تمر مسافات طويلة جداً بسرعة عالية بين إعلان وآخر، أو العكس عند
    // السرعة المنخفضة). استُبدل بعدّاد مسافة فعلية مقطوعة بالأمتار، يُصفَّر ويُطلق إعلاناً
    // كل كيلومتر واحد (1000م) — حسب طلبه الصريح "كل كيلومتر تنطق المذيعة".
    private var voiceAnnounceDistanceAccumulator = 0.0
    private var lastAnnouncedAreaTitle: String? = null

    // Picking a file to import favorites from — registered as a property (required before
    // the activity reaches STARTED) rather than at the point of use.
    private val importFavoritesLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            try {
                val json = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                val added = if (json != null) FavoritesStore.importJson(this, json) else -1
                if (added >= 0) {
                    Toast.makeText(this, String.format(Locale.US, getString(R.string.import_done), added), Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, R.string.import_failed, Toast.LENGTH_LONG).show()
                }
            } catch (_: Exception) {
                Toast.makeText(this, R.string.import_failed, Toast.LENGTH_LONG).show()
            }
        }

    private lateinit var nightOverlay: View
    private lateinit var nightGlowOverlay: View
    private lateinit var nightSkyView: NightSkyView
    private lateinit var weatherOverlay: WeatherOverlayView
    private lateinit var centerAircraftIcon: TextView
    private lateinit var btnExternalView: ImageButton
    // بطلب سليم: تشغيل/إطفاء رسم خط تتبع المسار.
    private var trailEnabled: Boolean = true
    // بطلب سليم (مستوحى من فيديو محاكي طيران آخر): منظور خارجي اختياري تظهر فيه الطائرة قرب
    // أسفل الشاشة بدل المنتصف، فتمتد المسافة الأرضية أمامها للأعلى — بدل العرض الحالي من فوق
    // تماماً. تبديل بسيط من زر صغير، لا يغيّر شيئاً في منطق الكاميرا أو هدفها الجغرافي الفعلي
    // (target) إطلاقاً — فقط موضع الأيقونة بصرياً على الشاشة.
    private var externalViewEnabled: Boolean = false
    private var cityGlowQueryAccumulator = 0.0

    private var soundPool: SoundPool? = null
    private var engineSoundId = 0
    private var engineStreamId = 0

    private val requestLocationPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) locateUserAndMaybeRecenter() else {
            txtStatus.text = getString(R.string.location_denied)
            tickHandler.postDelayed({ txtStatus.visibility = View.GONE }, 2500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this)
        setContentView(R.layout.activity_main)
        content = findViewById(R.id.rootContent)

        // Start somewhere sensible (central Saudi/Jordan desert belt) until the real GPS
        // fix (or a search) moves us — this keeps the app usable even without location.
        controller = FlightController(startLat = 31.9454, startLon = 35.9284)

        mapView = findViewById(R.id.mapView)
        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync { map -> onMapReady(map) }

        txtAlt = findViewById(R.id.txtAlt)
        txtSpd = findViewById(R.id.txtSpd)
        txtHoverHint = findViewById(R.id.txtHoverHint)
        txtLastDestInfo = findViewById(R.id.txtLastDestInfo)
        txtStatus = findViewById(R.id.txtStatus)
        autopilotBar = findViewById(R.id.autopilotBar)
        txtAutopilot = findViewById(R.id.txtAutopilot)
        nightOverlay = findViewById(R.id.nightOverlay)
        nightGlowOverlay = findViewById(R.id.nightGlowOverlay)
        nightSkyView = findViewById(R.id.nightSkyView)
        weatherOverlay = findViewById(R.id.weatherOverlay)
        centerAircraftIcon = findViewById(R.id.centerAircraftIcon)
        // بطلب سليم: إخفاء رمز الطائرة نهائياً عن الشاشة. أُبقي على applyAircraftType() كما هو
        // (يُحدّث النص/الدوران/الموضع لهذا العنصر وأيضاً خصائص صوت المحرك) لأن تأثيره المرئي
        // صار بلا جدوى بعد إخفائه هنا دائماً — GONE لا تتأثر بأي من تلك الاستدعاءات لاحقاً.
        centerAircraftIcon.visibility = View.GONE
        trailEnabled = getSharedPreferences("app_prefs", MODE_PRIVATE).getBoolean("trail_enabled", true)
        externalViewEnabled = getSharedPreferences("app_prefs", MODE_PRIVATE)
            .getBoolean("external_view_enabled", false)

        setupControls()
        setupEngineSound()
        maybeShowOnboarding()
        updateNightOverlay()
        updateWeatherOverlay()
        applyAircraftType()
        applyExternalViewMode()
        voiceAnnouncerEnabled = getSharedPreferences("app_prefs", MODE_PRIVATE)
            .getBoolean("voice_announcer_enabled", true)
        ensureLocationPermission()

        // بوابة الاشتراك (منسوخة 1:1 من MainActivity.kt في الدليلة +)
        Billing.start(this)
        Promo.onChange = { runOnUiThread { checkGate() } }
        promoLoop()
        checkGate()
        Trial.sync(this) { checkGate() }
    }

    private val promoH = Handler(Looper.getMainLooper())
    /** كل 30 ثانية يتحقق من قبول طلب الكود الترويجي (فقط إن وُجد طلب). منسوخ 1:1 من الدليلة +. */
    private fun promoLoop() {
        promoH.postDelayed({
            if (Promo.status(this) == "pending" || Promo.status(this) == "approved") Promo.refresh(this)
            promoLoop()
        }, 30_000L)
    }

    /** البوابة: ترحيب/اشتراك/غير مرخّص فوق التطبيق حتى يُسمح للمستخدم بالدخول. منسوخ 1:1 من الدليلة +. */
    fun checkGate() {
        val g = Billing.gate(this)
        if (g == Billing.Gate.OPEN) {
            paywall?.let { content.removeView(it) }
            paywall = null
            return
        }
        if (paywall == null) {
            val pw = PaywallView(this, g != Billing.Gate.NOT_LICENSED) { runOnUiThread { checkGate() } }
            paywall = pw
            content.addView(pw, FrameLayout.LayoutParams(MATCH, MATCH))
        }
    }

    /** Lazily creates the TTS "مضيفة" voice on first real use (autopilot departure), rather
     *  than paying its brief init cost on every app launch even when autopilot is never used. */
    private fun getOrCreateFlightAnnouncer(): FlightAnnouncer {
        var announcer = flightAnnouncer
        if (announcer == null) {
            announcer = FlightAnnouncer(this)
            flightAnnouncer = announcer
        }
        return announcer
    }

    private fun announce(text: String) {
        if (!voiceAnnouncerEnabled) return
        getOrCreateFlightAnnouncer().speak(text)
    }

    /** Periodic "نحن الآن فوق/بالقرب من منطقة كذا … يتبقى للوصول كذا دقيقة" during an autopilot
     *  flight — triggered every كيلومتر واحد مقطوع فعلياً (انظر voiceAnnounceDistanceAccumulator)
     *  بدل كل 45 ثانية زمنية سابقاً. يبحث عن أقرب موقع مسمّى في قاعدة بيانات المواقع الصحراوية
     *  المرفقة (نفس المصدر المستخدم في تسميات الخريطة)، ويفرّق بين "فوق" (أقرب من 3كم تقريباً)
     *  و"بالقرب من" (أبعد من ذلك لكنه لا يزال أقرب موقع معروف) حسب المسافة الفعلية إليه، ثم
     *  يضيف الزمن المتبقي للوصول بالسرعة الحالية. لا يفعل شيئاً إن كان الصوت مطفأً، أو انتهت
     *  الرحلة قبل اكتمال البحث، أو لم يوجد موقع قريب بما يكفي (عندها يكتفي بذكر الزمن المتبقي
     *  فقط). */
    private fun announceFlightProgress() {
        if (!voiceAnnouncerEnabled) return
        if (!controller.autopilotActive) return
        val lat = controller.lat
        val lon = controller.lon
        LocationsDbHelper.nearestPlace(this, lat, lon) { place ->
            if (!controller.autopilotActive) return@nearestPlace
            val remainingM = controller.distanceToAutopilotTargetMeters() ?: return@nearestPlace
            val speed = controller.lastEffectiveSpeedMps
            val minutesLeft = if (speed > 1.0) (remainingM / speed / 60.0).toInt() else null
            val areaTitle = place?.title
            val isOverArea = place != null && haversineKm(lat, lon, place.lat, place.lon) <= 3.0
            val text = when {
                areaTitle != null && areaTitle != lastAnnouncedAreaTitle && minutesLeft != null ->
                    if (isOverArea) getString(R.string.announce_over_area_with_time, areaTitle, minutesLeft)
                    else getString(R.string.announce_near_area_with_time, areaTitle, minutesLeft)
                areaTitle != null && areaTitle != lastAnnouncedAreaTitle ->
                    if (isOverArea) getString(R.string.announce_over_area_only, areaTitle)
                    else getString(R.string.announce_near_area_only, areaTitle)
                minutesLeft != null -> getString(R.string.announce_time_only, minutesLeft)
                else -> null
            }
            if (areaTitle != null) lastAnnouncedAreaTitle = areaTitle
            if (text != null) announce(text)
        }
    }

    // ---- one-time onboarding ----
    private fun maybeShowOnboarding() {
        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("onboarding_shown", false)) return
        val overlay = findViewById<View>(R.id.onboardingOverlay)
        overlay.visibility = View.VISIBLE
        findViewById<Button>(R.id.btnOnboardingDismiss).setOnClickListener {
            overlay.visibility = View.GONE
            prefs.edit().putBoolean("onboarding_shown", true).apply()
        }
    }

    // ---- lighting: "تلقائي" follows the device clock, or the user can force a mode ----
    private fun updateNightOverlay() {
        // The lighting-mode picker was removed from the effects dialog — the day/dusk/night
        // tint follows the real current time of day, EXCEPT when the user explicitly chose
        // "مشمس" (sunny/clear) in the weather settings: that choice means "make it look like
        // full daylight regardless of the actual clock", so it forces day lighting and skips
        // the night/dusk tint entirely — otherwise picking "sunny" at night still looked dark,
        // which looked like a bug (weather and lighting are otherwise two independent systems).
        val weatherIsSunny = getSharedPreferences("app_prefs", MODE_PRIVATE)
            .getString("weather_mode", "CLEAR") == "CLEAR"
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val effectiveMode = when {
            weatherIsSunny -> "day"
            hour < 5 || hour >= 20 -> "night"
            (hour in 5..6) || (hour in 18..19) -> "dusk"
            else -> "day"
        }

        when (effectiveMode) {
            "night" -> {
                nightOverlay.setBackgroundColor(0x990E1A33.toInt())
                nightOverlay.visibility = View.VISIBLE
                nightGlowOverlay.visibility = View.VISIBLE
                // The star-field/sky overlay (NightSkyView) was tried and removed — it painted
                // over the upper half of the screen, hiding real terrain/imagery that was still
                // visible there and making night mode harder to read, not more atmospheric.
                nightSkyView.skyMode = NightSkyView.SkyMode.OFF
                AchievementsStore.recordFlag(this, "night_flight")
            }
            "dusk" -> {
                nightOverlay.setBackgroundColor(0x3A0E1A33.toInt())
                nightOverlay.visibility = View.VISIBLE
                nightGlowOverlay.visibility = View.GONE
                nightSkyView.skyMode = NightSkyView.SkyMode.OFF
            }
            else -> {
                nightOverlay.visibility = View.GONE
                nightGlowOverlay.visibility = View.GONE
                nightSkyView.skyMode = NightSkyView.SkyMode.OFF
            }
        }
    }

    /**
     * Decides how much "city glow" the night sky should show — not a fixed look, but based on
     * the actual buildings MapLibre is rendering under the camera right now (the same
     * "buildings-3d" layer from MapStyleFactory, fed by real OpenStreetMap data). A screenful of
     * buildings reads as a city (warmer horizon haze, most stars washed out by light
     * pollution, like a real city at night); an empty desert view stays fully dark with a full
     * star field. Throttled from the tick loop since queryRenderedFeatures isn't free to call
     * every 50ms.
     */
    private fun updateCityGlow() {
        val map = maplibreMap ?: return
        if (nightSkyView.skyMode != NightSkyView.SkyMode.NIGHT) return
        val buildingCount = try {
            map.queryRenderedFeatures(
                android.graphics.RectF(0f, 0f, mapView.width.toFloat(), mapView.height.toFloat()),
                "buildings-3d"
            ).size
        } catch (_: Exception) {
            0
        }
        // 25+ visible building footprints on screen already reads as a dense town/city.
        val target = (buildingCount / 25f).coerceIn(0f, 1f)
        // Smooth toward the target instead of snapping, so it doesn't flicker as buildings
        // scroll in and out while flying along a city's edge.
        nightSkyView.cityGlowStrength = nightSkyView.cityGlowStrength + (target - nightSkyView.cityGlowStrength) * 0.3f
    }

    /** Refreshes the "الدليلة بلس" desert place-name dots/labels for whatever's currently in
     *  view. Skipped below the layers' own min-zoom (nothing would be drawn anyway, so querying
     *  412k rows for it would just waste battery) and while a previous query is still running,
     *  so repeatedly panning fast can't pile up overlapping DB queries. */
    private fun updateLocalPointsOverlay() {
        val map = maplibreMap ?: return
        val source = localPointsSource ?: return
        if (map.cameraPosition.zoom < 11.0 || localPointsQueryInFlight) return
        val bounds = try {
            map.projection.visibleRegion.latLngBounds
        } catch (_: Exception) {
            return
        }
        localPointsQueryInFlight = true
        LocationsDbHelper.pointsInBounds(
            this,
            minLat = bounds.latitudeSouth, maxLat = bounds.latitudeNorth,
            minLon = bounds.longitudeWest, maxLon = bounds.longitudeEast
        ) { places ->
            localPointsQueryInFlight = false
            if (!localPointsDiagnosticShown) {
                localPointsDiagnosticShown = true
                Toast.makeText(
                    this,
                    "تشخيص الأسماء: zoom=${"%.1f".format(map.cameraPosition.zoom)} — عدد النتائج=${places.size}",
                    Toast.LENGTH_LONG
                ).show()
            }
            val features = places.joinToString(",") { p ->
                val safeTitle = p.title.replace("\"", "'")
                "{\"type\":\"Feature\",\"properties\":{\"title\":\"$safeTitle\"}," +
                    "\"geometry\":{\"type\":\"Point\",\"coordinates\":[${p.lon},${p.lat}]}}"
            }
            source.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[$features]}")
        }
    }

    // ---- weather: purely decorative, no real weather data — see WeatherOverlayView ----
    private fun updateWeatherOverlay() {
        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        val saved = prefs.getString("weather_mode", "CLEAR") ?: "CLEAR"
        val mode = try {
            WeatherOverlayView.Mode.valueOf(saved)
        } catch (_: IllegalArgumentException) {
            WeatherOverlayView.Mode.CLEAR
        }
        weatherOverlay.mode = mode
        weatherOverlay.rainIntensity = prefs.getFloat("rain_intensity", 1f)
        weatherOverlay.glassEnabled = prefs.getBoolean("window_glass_enabled", true)
        weatherOverlay.glassIntensity = prefs.getFloat("glass_intensity", 1f)
        weatherOverlay.visibility = if (mode == WeatherOverlayView.Mode.CLEAR) View.GONE else View.VISIBLE
        // بطلب سليم: "تأثير رياح فعلي" — انجراف جانبي خفيف أثناء الطيران اليدوي الفعلي فقط
        // (ليس أثناء التحويم/المدار/الطيران الآلي)، مفعّل فقط في وضع "غيوم داكنة".
        controller.windDriftActive = (mode == WeatherOverlayView.Mode.DARK_CLOUDS)
    }

    /**
     * Some areas of the Esri satellite imagery have real cloud cover baked permanently into the
     * photo itself (captured that way at the time the source image was taken) — this cannot be
     * animated or removed from app code since it's just pixels in the base map tile, not a
     * rendered effect. As a practical workaround, this lets the user switch to the flat
     * street/vector base (roads + buildings over a plain land color, no photo) for areas where
     * the satellite photo is cloud-covered or otherwise unclear.
     */
    private fun updateBaseLayer() {
        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        val useStreets = prefs.getString("base_layer", "satellite") == "streets"
        val style = maplibreMap?.style ?: return
        style.getLayer("esri-satellite-layer")?.setProperties(
            PropertyFactory.visibility(if (useStreets) Property.NONE else Property.VISIBLE)
        )
    }

    // ---- effects/settings dialog: sound on/off + lighting mode + weather ----
    private fun showEffectsDialog() {
        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        val view = layoutInflater.inflate(R.layout.dialog_effects, null)
        val switchSound = view.findViewById<android.widget.Switch>(R.id.switchSound)
        val switchVoiceAnnouncer = view.findViewById<android.widget.Switch>(R.id.switchVoiceAnnouncer)
        val switchTrail = view.findViewById<android.widget.Switch>(R.id.switchTrail)
        val radioWeather = view.findViewById<android.widget.RadioGroup>(R.id.radioWeather)
        val radioBaseLayer = view.findViewById<android.widget.RadioGroup>(R.id.radioBaseLayer)
        val radioAircraft = view.findViewById<android.widget.RadioGroup>(R.id.radioAircraft)

        switchSound.isChecked = prefs.getBoolean("sound_enabled", true)
        // Apply immediately on toggle (not just when "إغلاق" is tapped): if the dialog is
        // dismissed any other way (system back button, tapping outside) the positive button's
        // code never runs and the switch's new state would silently be lost — leaving the
        // engine sound stuck at whatever it was before, which read to the user as the switch
        // "not responding".
        switchSound.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("sound_enabled", isChecked).apply()
            updateEngineSound()
        }

        switchVoiceAnnouncer.isChecked = voiceAnnouncerEnabled
        switchVoiceAnnouncer.setOnCheckedChangeListener { _, isChecked ->
            voiceAnnouncerEnabled = isChecked
            prefs.edit().putBoolean("voice_announcer_enabled", isChecked).apply()
            if (!isChecked) flightAnnouncer?.stopSpeaking()
        }

        // بطلب سليم: تشغيل/إطفاء رسم خط تتبع المسار.
        switchTrail.isChecked = trailEnabled
        switchTrail.setOnCheckedChangeListener { _, isChecked ->
            trailEnabled = isChecked
            prefs.edit().putBoolean("trail_enabled", isChecked).apply()
        }

        val currentBaseLayer = prefs.getString("base_layer", "satellite") ?: "satellite"
        radioBaseLayer.check(
            if (currentBaseLayer == "streets") R.id.radioBaseLayerStreets else R.id.radioBaseLayerSatellite
        )

        val currentAircraft = AircraftType.fromPref(prefs.getString("aircraft_type", "default"))
        radioAircraft.check(
            when (currentAircraft) {
                AircraftType.HELICOPTER -> R.id.radioAircraftHelicopter
                AircraftType.JET -> R.id.radioAircraftJet
                AircraftType.BALLOON -> R.id.radioAircraftBalloon
                AircraftType.DEFAULT -> R.id.radioAircraftDefault
            }
        )

        // Weather list is now only مشمس/غيوم بيضاء/غيوم سوداء/ضباب — rain was removed per
        // سليم's request, so an old saved "RAIN"/"HEAVY_RAIN" pref (from before this change)
        // falls back to مشمس rather than matching no radio button at all.
        val currentWeather = prefs.getString("weather_mode", "CLEAR") ?: "CLEAR"
        val checkedWeatherId = when (currentWeather) {
            "WHITE_CLOUDS" -> R.id.radioWeatherWhiteClouds
            "DARK_CLOUDS" -> R.id.radioWeatherDarkClouds
            "FOG" -> R.id.radioWeatherFog
            else -> R.id.radioWeatherClear
        }
        radioWeather.check(checkedWeatherId)

        AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setTitle(R.string.effects_title)
            .setView(view)
            .setPositiveButton(R.string.btn_close) { _, _ ->
                val newWeather = when (radioWeather.checkedRadioButtonId) {
                    R.id.radioWeatherWhiteClouds -> "WHITE_CLOUDS"
                    R.id.radioWeatherDarkClouds -> "DARK_CLOUDS"
                    R.id.radioWeatherFog -> "FOG"
                    else -> "CLEAR"
                }
                prefs.edit().putString("weather_mode", newWeather).apply()
                val newBaseLayer = when (radioBaseLayer.checkedRadioButtonId) {
                    R.id.radioBaseLayerStreets -> "streets"
                    else -> "satellite"
                }
                prefs.edit().putString("base_layer", newBaseLayer).apply()
                val newAircraft = when (radioAircraft.checkedRadioButtonId) {
                    R.id.radioAircraftHelicopter -> AircraftType.HELICOPTER
                    R.id.radioAircraftJet -> AircraftType.JET
                    R.id.radioAircraftBalloon -> AircraftType.BALLOON
                    else -> AircraftType.DEFAULT
                }
                prefs.edit().putString("aircraft_type", newAircraft.prefValue).apply()
                applyAircraftType()
                updateWeatherOverlay()
                // Sunny mode forces daylight lighting regardless of the real clock (see
                // updateNightOverlay) — re-apply immediately so the change is visible without
                // needing to leave and reopen the app.
                updateNightOverlay()
                updateBaseLayer()
            }
            .show()
    }

    /** يقرأ نوع الطائرة المحفوظ ويطبّق خصائصه على FlightController وصوت المحرك. */
    private fun applyAircraftType() {
        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        val type = AircraftType.fromPref(prefs.getString("aircraft_type", "default"))
        controller.maxSpeedScale = type.maxSpeedScale
        controller.turnRateScale = type.turnRateScale
        currentAircraftEngineRateScale = type.engineRateScale
        updateEngineSound()
        // بطلب سليم: رمز المنتصف يتغيّر حسب نوع الطائرة المختار. أضفنا للرمز الافتراضي محدد
        // العرض اللوني (U+FE0F) حتى يُرسم كرمز إيموجي ملوّن كامل مثل بقية الأنواع تماماً، بدل
        // الرمز الأحادي اللون الرفيع الذي كان يظهر به سابقاً دون هذا المحدد.
        centerAircraftIcon.text = when (type) {
            AircraftType.HELICOPTER -> "🚁"
            AircraftType.JET -> "🛩"
            AircraftType.BALLOON -> "🎈"
            AircraftType.DEFAULT -> "✈️"
        }
        // بطلب سليم: كانت كل الأيقونات تظهر متّجهة يميناً أو يساراً بدل الأمام، لأن رسم
        // الإيموجي الأصلي لكل رمز له اتجاه ثابت مختلف عن "للأعلى" (مقدمة الطائرة/المروحية).
        // بما أن الخريطة نفسها هي التي تدور تحت الأيقونة الثابتة حسب اتجاه الطيران (وليس
        // العكس)، يكفي تصحيح اتجاه الرسم مرة واحدة هنا بدوران ثابت لكل نوع بحيث تشير مقدمة
        // الرمز دائماً للأعلى (الأمام) على الشاشة:
        // • ✈️ و🛩 (طائرة/نفاثة): مقدمتهما مرسومة باتجاه أسفل-يسار تقريباً (نحو 225° بدءاً من
        //   الأعلى باتجاه عقارب الساعة) فتحتاج دوراناً +135° لتعود للأعلى.
        // • 🚁 (مروحية): مقدمتها (قمرة القيادة) إلى اليسار تماماً (270°) فتحتاج دوراناً +90°.
        // • 🎈 (منطاد): كروي الشكل بلا "مقدمة" فعلية (مجرد كرة وسلة معلّقة تحتها بالجاذبية) —
        //   يبقى بلا أي دوران حتى تبقى السلة معلّقة للأسفل دائماً على الشاشة مهما كان الاتجاه.
        // هذه القيم تقديرية حسب رسم الإيموجي المعتاد — إن بقيت منحرفة قليلاً على جهازك أخبرني
        // بعدد الدرجات والاتجاه (يمين/يسار) لأضبطها بدقة.
        // تصحيح بعد تجربة سليم الفعلية: ظهرت ✈️ مقلوبة تماماً (مقدمتها للأسفل) بدوران +135°،
        // ما يعني أن اتجاهها الأصلي غير المصحَّح هو 45° (أعلى اليمين NE) وليس 225° كما
        // قُدِّر أول مرة — فالدوران الصحيح لإعادتها للأعلى هو -45° بدل +135°. نفس التصحيح
        // طُبِّق على 🛩 لتشابه رسمها مع ✈️. المروحية لم يُبلَّغ عنها فبقيت كما هي.
        centerAircraftIcon.rotation = when (type) {
            AircraftType.HELICOPTER -> 90f
            AircraftType.JET -> -45f
            AircraftType.BALLOON -> 0f
            AircraftType.DEFAULT -> -45f
        }
    }

    private fun dpToPx(dp: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics
    ).toInt()

    /** بطلب سليم: منظور خارجي اختياري (زر 📷 في العمود الجانبي) — عند التفعيل تُنقل أيقونة
     *  الطائرة بصرياً إلى قرب أسفل الشاشة بدل المنتصف، فيظهر أغلب الامتداد الأرضي أمامها
     *  للأعلى بدل توزّعه حولها بالتساوي، مما يعطي إحساساً أقرب لـ"الطائرة أمامك والأرض
     *  تحتها" كما في محاكيات الطيران الأخرى. هذا تغيير بصري بحت لموضع الأيقونة على الشاشة
     *  فقط — هدف الكاميرا الجغرافي الفعلي (target = lat/lon الطائرة) لا يتغيّر إطلاقاً، فكل
     *  منطق التحويم/الوصول الدقيق المرتبط بذلك الهدف يبقى سليماً تماماً كما هو. */
    private fun applyExternalViewMode() {
        val params = centerAircraftIcon.layoutParams as FrameLayout.LayoutParams
        if (externalViewEnabled) {
            params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            params.bottomMargin = dpToPx(300f)
        } else {
            params.gravity = Gravity.CENTER
            params.bottomMargin = 0
        }
        centerAircraftIcon.layoutParams = params
        btnExternalView.setColorFilter(
            ContextCompat.getColor(
                this,
                if (externalViewEnabled) R.color.hud_amber else R.color.hud_cyan
            )
        )
    }

    // ---- engine/wind ambience, loudness and pitch follow the current ground speed ----
    private fun setupEngineSound() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val pool = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(attrs).build()
        soundPool = pool
        pool.setOnLoadCompleteListener { sp, sampleId, status ->
            if (status == 0 && sampleId == engineSoundId) {
                engineStreamId = sp.play(sampleId, 0f, 0f, 1, -1, 1f)
            }
        }
        engineSoundId = pool.load(this, R.raw.engine_loop, 1)
    }

    private fun updateEngineSound() {
        val pool = soundPool ?: return
        if (engineStreamId == 0) return
        val soundEnabled = getSharedPreferences("app_prefs", MODE_PRIVATE)
            .getBoolean("sound_enabled", true)
        if (!soundEnabled) {
            pool.setVolume(engineStreamId, 0f, 0f)
            return
        }
        // Autopilot now actually follows the speed slider too (see FlightController.
        // updateAutopilot()), so the engine sound can just use it directly in every mode
        // instead of the old fixed 0.55 placeholder from when autopilot ignored the slider.
        val speedFrac = controller.speedFrac
        // بطلب سليم: تدرّج الصوت الآن يأخذ الارتفاع بالحسبان أيضاً وليس السرعة فقط — أعلى
        // وأوضح قرباً من الأرض (نطاق المدى المنخفض MIN_ALTITUDE_M~1200م)، وأهدأ وأرق كلما
        // ارتفعنا نحو السقف الأقصى (MAX_ALTITUDE_M)، كما يُسمع محرك طائرة حقيقية.
        val altitudeFrac = ((controller.altitudeM - 300.0) / (6000.0 - 300.0)).toFloat().coerceIn(0f, 1f)
        val altitudeVolumeScale = 1.15f - altitudeFrac * 0.4f // 1.15 قرب الأرض → 0.75 عالياً
        val volume = ((0.12f + speedFrac * 0.75f) * altitudeVolumeScale).coerceIn(0f, 1f)
        val rate = ((0.75f + speedFrac * 0.85f) * currentAircraftEngineRateScale).coerceIn(0.5f, 2.0f)
        pool.setVolume(engineStreamId, volume, volume)
        pool.setRate(engineStreamId, rate)
    }

    private fun onMapReady(map: MapLibreMap) {
        maplibreMap = map
        map.setStyle(Style.Builder().fromJson(MapStyleFactory.styleJson())) { style ->
            map.moveCamera(CameraUpdateFactory.newCameraPosition(controller.toCameraPosition()))
            updateBaseLayer()

            // A small "you are here" blue-dot marker, updated whenever we get a GPS fix.
            val source = GeoJsonSource("user-location-src", "{\"type\":\"FeatureCollection\",\"features\":[]}")
            style.addSource(source)
            userLocationSource = source
            style.addLayer(
                CircleLayer("user-location-halo", "user-location-src").withProperties(
                    PropertyFactory.circleRadius(14f),
                    PropertyFactory.circleColor("#2A8CFF"),
                    PropertyFactory.circleOpacity(0.25f)
                )
            )
            style.addLayer(
                CircleLayer("user-location-dot", "user-location-src").withProperties(
                    PropertyFactory.circleRadius(7f),
                    PropertyFactory.circleColor("#2A8CFF"),
                    PropertyFactory.circleStrokeColor("#FFFFFF"),
                    PropertyFactory.circleStrokeWidth(2f)
                )
            )

            // Named desert landmarks from the bundled "الدليلة بلس" database — name text only,
            // no marker dot (matching how الدليلة بلس itself shows them), only drawn once zoomed
            // in enough that showing ~hundreds of names at once stays readable rather than
            // turning into solid clutter across the whole screen at a wide, zoomed-out view.
            val localPointsSrc = GeoJsonSource("local-points-src", "{\"type\":\"FeatureCollection\",\"features\":[]}")
            style.addSource(localPointsSrc)
            localPointsSource = localPointsSrc
            // Text color/size/halo copied from "الدليلة بلس"'s own label style (black bold
            // text with a white outline, ~12.5sp) rather than inventing a new look.
            style.addLayer(
                SymbolLayer("local-points-label", "local-points-src").withProperties(
                    PropertyFactory.textField(org.maplibre.android.style.expressions.Expression.get("title")),
                    // Text needs a font that the "glyphs" server above actually has and that
                    // covers Arabic — "Noto Sans Bold" is the one standard open glyph sets
                    // (including OpenFreeMap's) reliably ship with Arabic coverage.
                    PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                    PropertyFactory.textSize(12.5f),
                    PropertyFactory.textColor("#1A1A1A"),
                    PropertyFactory.textHaloColor("#FFFFFF"),
                    PropertyFactory.textHaloWidth(1.4f),
                    PropertyFactory.textAllowOverlap(false)
                ).also { it.setMinZoom(11f) }
            )

            // خط تتبع المسار: مصدر وطبقة خط فارغان الآن، يُملآن أثناء التحليق (انظر
            // updateFlightTrail أدناه والاستدعاء داخل tickRunnable).
            val trailSrc = GeoJsonSource("flight-trail-src", "{\"type\":\"FeatureCollection\",\"features\":[]}")
            style.addSource(trailSrc)
            flightTrailSource = trailSrc
            style.addLayer(
                LineLayer("flight-trail-layer", "flight-trail-src").withProperties(
                    PropertyFactory.lineColor("#3AD6FF"),
                    PropertyFactory.lineWidth(2.5f),
                    PropertyFactory.lineOpacity(0.75f)
                )
            )

            // We drive the camera ourselves every tick; scroll/rotate/tilt gestures stay on so
            // hovering (speed = 0) still lets the user freely drag the map around and look
            // around, like panning/orbiting in Google Earth's 3D view (synced back into our
            // model each tick via FlightController.syncFrom so programmatic flight resumes
            // smoothly from wherever the user left the map).
            // Raise the allowed camera pitch above MapLibre's 60° default so our 66° cruise
            // tilt (needed to actually see the horizon extend, rather than looking almost
            // straight down) isn't silently clamped back down.
            map.setMaxPitchPreference(70.0)

            map.uiSettings.isScrollGesturesEnabled = true
            map.uiSettings.isZoomGesturesEnabled = false
            map.uiSettings.isRotateGesturesEnabled = true
            map.uiSettings.isTiltGesturesEnabled = true
            map.uiSettings.isDoubleTapGesturesEnabled = false
            map.uiSettings.isCompassEnabled = false
            map.uiSettings.isLogoEnabled = true
            map.uiSettings.isAttributionEnabled = true

            // Tapping near a known landmark shows a short info card (with a favorite toggle),
            // instead of the tap doing nothing.
            map.addOnMapClickListener { latLng ->
                handleMapTap(latLng.latitude, latLng.longitude)
                true
            }

            running = true
            lastTickNanos = System.nanoTime()
            tickHandler.post(tickRunnable)
        }
    }

    private fun handleMapTap(lat: Double, lon: Double) {
        // Scale the "near enough" radius with altitude: at a high cruise altitude a screen-tap
        // covers much more ground than at low altitude, so a fixed radius in km would either
        // never trigger (too tight up high) or trigger from anywhere (too loose down low).
        val radiusKm = (controller.altitudeM / 90.0).coerceIn(3.0, 60.0)
        val landmark = Landmarks.nearestWithin(lat, lon, radiusKm, ::haversineKm)

        // Every tap on the map now shows an options card — not just taps on a known landmark —
        // so touching the screen always does *something* visible instead of silently no-op'ing.
        val coordsText = String.format(Locale.US, "%.5f, %.5f", lat, lon)
        val title = landmark?.name ?: getString(R.string.map_point_title)
        val message = landmark?.description ?: coordsText
        var favoriteName = landmark?.name ?: String.format(Locale.US, "%.4f, %.4f", lat, lon)
        val favoriteLat = landmark?.lat ?: lat
        val favoriteLon = landmark?.lon ?: lon

        val alreadyFavorite = FavoritesStore.contains(this, favoriteLat, favoriteLon)

        // A small extra "cinematic orbit" action alongside the usual 3 dialog buttons — an
        // AlertDialog only has 3 button slots, so this rides along as part of the body view.
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(60, 8, 60, 0)
        }
        val msgView = TextView(this).apply {
            text = message
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.hud_text))
            textSize = 15f
        }
        container.addView(msgView)
        val btnOrbit = Button(this).apply {
            text = getString(R.string.btn_cinematic_orbit)
            setTextColor(ContextCompat.getColor(context, R.color.hud_cyan))
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        container.addView(btnOrbit)

        val builder = AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setTitle(title)
            .setView(container)
            .setNegativeButton(R.string.btn_close, null)
            .setNeutralButton(R.string.btn_go_here) { _, _ ->
                showTravelChoiceDialog(SearchPlace(favoriteName, favoriteLat, favoriteLon))
            }
        if (!alreadyFavorite) {
            builder.setPositiveButton(R.string.btn_add_favorite) { _, _ ->
                FavoritesStore.add(this, FavoritePlace(favoriteName, favoriteLat, favoriteLon))
                AchievementsStore.recordFlag(this, "first_favorite")
                Toast.makeText(this, R.string.saved_to_favorites, Toast.LENGTH_SHORT).show()
            }
        }
        val dialog = builder.show()
        btnOrbit.setOnClickListener {
            controller.startOrbit(favoriteLat, favoriteLon)
            Toast.makeText(this, R.string.orbit_started, Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        // Not a known landmark: at minimum, resolve which town/city/region this point is in
        // (reverse geocoding) instead of leaving the user with nothing but raw coordinates —
        // this fills in once the lookup returns, updating the already-open dialog in place.
        if (landmark == null) {
            NominatimClient.reverseGeocode(lat, lon, onResult = { areaName ->
                if (areaName != null) {
                    favoriteName = areaName
                    dialog.setTitle(areaName)
                    msgView.text = "$areaName\n\n$coordsText"
                }
            }, onError = { })
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.nanoTime()
            val dt = ((now - lastTickNanos) / 1_000_000_000.0).coerceIn(0.0, 0.2)
            lastTickNanos = now

            val map = maplibreMap
            if (map != null && !isAnimatingTravel) {
                val flying = controller.speedFrac > 0f || controller.turnInput != 0 ||
                    controller.altInput != 0 || controller.autopilotActive || controller.orbitActive
                if (flying) {
                    controller.update(dt)
                    map.moveCamera(CameraUpdateFactory.newCameraPosition(controller.toCameraPosition()))
                    updateFlightTrail(dt)
                } else {
                    controller.syncFrom(map.cameraPosition)
                }
                updateHud()
                updateEngineSound()
                weatherOverlay.tick(controller.lastEffectiveSpeedMps, dt)
                nightSkyView.tick(dt)
                val newlyUnlocked = AchievementsStore.recordDistanceMeters(
                    this@MainActivity, controller.lastEffectiveSpeedMps * dt
                )
                if (newlyUnlocked.isNotEmpty()) showAchievementToasts(newlyUnlocked)
                cityGlowQueryAccumulator += dt
                if (cityGlowQueryAccumulator >= 0.8) {
                    cityGlowQueryAccumulator = 0.0
                    updateCityGlow()
                }
                localPointsQueryAccumulator += dt
                if (localPointsQueryAccumulator >= 1.5) {
                    localPointsQueryAccumulator = 0.0
                    updateLocalPointsOverlay()
                }
                if (controller.autopilotActive) {
                    // مسافة هذا الإطار بالأمتار (نفس حساب إنجازات المسافة أعلاه) — تراكمية
                    // حتى بلوغ كيلومتر كامل فتُطلق الإعلان الدوري وتُصفَّر من جديد.
                    voiceAnnounceDistanceAccumulator += controller.lastEffectiveSpeedMps * dt
                    if (voiceAnnounceDistanceAccumulator >= 1000.0) {
                        voiceAnnounceDistanceAccumulator = 0.0
                        announceFlightProgress()
                    }
                } else {
                    voiceAnnounceDistanceAccumulator = 0.0
                }
            }
            tickHandler.postDelayed(this, 50L)
        }
    }

    /** يُضيف نقطة لمسار الرحلة فقط عند حدوث حركة فعلية (lastEffectiveSpeedMps > 0 — تلقائياً
     *  صفر دائماً أثناء التحويم/المدار الدائري في FlightController، فلا تُرسم نقاط دائرية
     *  هناك)، ويدفعها لطبقة الخريطة كل ~0.3 ثانية فقط توفيراً للأداء بدل كل إطار. */
    private fun updateFlightTrail(dtSeconds: Double) {
        if (!trailEnabled) {
            if (flightTrailPoints.isNotEmpty()) {
                flightTrailPoints.clear()
                flushFlightTrailToMap()
            }
            return
        }
        if (controller.lastEffectiveSpeedMps > 0.5) {
            // قفزة مفاجئة كبيرة (انتقال فوري/بدء جولة) تعني أن النقطة الجديدة غير متصلة فعلياً
            // بآخر نقطة مسجّلة — نمسح المسار القديم بدل رسم خط مستقيم وهمي بينهما.
            //
            // بطلب سليم: كان المسار يظهر متقطعاً (خط متقاطع كسطور متقطعة) عند السرعة القصوى
            // للطيار الآلي. السبب: عتبة "قفزة = تيليبورت" كانت 1.0 كم فقط، بينما حركة إطار
            // واحد فعلية عند السرعة القصوى يمكن أن تتجاوزها بسهولة:
            //   AUTOPILOT_MAX_SPEED_MPS (2500 م/ث) × altitudeSpeedScale (حتى ×8 عند الارتفاع
            //   الأقصى) × dt الأقصى للإطار (0.2 ثانية) ≈ 4 كم في إطار واحد فقط.
            // فكانت كل حركة طبيعية عند السرعة القصوى تُعامَل خطأً على أنها تيليبورت فيُمسح
            // المسار ويُعاد من نقطة واحدة، مراراً وتكراراً — فيظهر الخط متقطعاً. رُفعت العتبة
            // إلى 8 كم: أعلى بوضوح من أي حركة طبيعية ممكنة (~4 كم كحد أقصى نظري)، وأقل بكثير
            // من مسافة انتقال فوري/بدء جولة حقيقية (عادة عشرات أو مئات الكيلومترات).
            val last = flightTrailPoints.lastOrNull()
            if (last != null && haversineKm(last[1], last[0], controller.lat, controller.lon) > 8.0) {
                flightTrailPoints.clear()
            }
            flightTrailPoints.addLast(doubleArrayOf(controller.lon, controller.lat))
            if (flightTrailPoints.size > 1500) flightTrailPoints.removeFirst()
        }
        flightTrailFlushAccumulator += dtSeconds
        if (flightTrailFlushAccumulator < 0.3) return
        flightTrailFlushAccumulator = 0.0
        flushFlightTrailToMap()
    }

    private fun flushFlightTrailToMap() {
        val source = flightTrailSource ?: return
        if (flightTrailPoints.size < 2) {
            source.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}")
            return
        }
        val coordsJson = flightTrailPoints.joinToString(",") { "[${it[0]},${it[1]}]" }
        val geoJson = "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\"," +
            "\"properties\":{},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[$coordsJson]}}]}"
        source.setGeoJson(geoJson)
    }

    private fun updateHud() {
        txtAlt.text = String.format(Locale.US, "ALT %4.0fm", controller.altitudeM)
        val kmh = controller.lastEffectiveSpeedMps * 3.6
        txtSpd.text = String.format(Locale.US, "SPD %3.0f", kmh)
        val isHovering = controller.speedFrac <= 0.001f && !controller.autopilotActive &&
            !controller.orbitActive
        txtHoverHint.visibility = if (isHovering) View.VISIBLE else View.INVISIBLE

        val destLat = lastDestinationLat
        val destLon = lastDestinationLon
        if (isHovering && destLat != null && destLon != null) {
            val distKmToDest = haversineKm(controller.lat, controller.lon, destLat, destLon)
            val bearing = bearingToDeg(controller.lat, controller.lon, destLat, destLon)
            txtLastDestInfo.text = String.format(
                Locale.US, "↳ %s · %.1f كم · %s",
                lastDestinationName ?: "", distKmToDest, compassDirectionArabic(bearing)
            )
            txtLastDestInfo.visibility = View.VISIBLE
        } else {
            txtLastDestInfo.visibility = View.GONE
        }

        if (controller.autopilotActive) {
            autopilotBar.visibility = View.VISIBLE
            val distKm = (controller.distanceToAutopilotTargetMeters() ?: 0.0) / 1000.0
            val name = autopilotDestinationName
            txtAutopilot.text = if (name != null)
                String.format(Locale.US, "%s · %.1f كم", name, distKm)
            else
                String.format(Locale.US, "%.1f كم", distKm)
        } else if (controller.orbitActive) {
            autopilotBar.visibility = View.VISIBLE
            txtAutopilot.text = getString(R.string.orbit_in_progress)
        } else {
            autopilotBar.visibility = View.GONE
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControls() {
        val btnLeft = findViewById<Button>(R.id.btnTurnLeft)
        val btnRight = findViewById<Button>(R.id.btnTurnRight)
        val btnUp = findViewById<Button>(R.id.btnAltUp)
        val btnDown = findViewById<Button>(R.id.btnAltDown)
        seekSpeedBar = findViewById(R.id.seekSpeed)
        val btnSearch = findViewById<ImageButton>(R.id.btnSearch)
        val btnFavorites = findViewById<ImageButton>(R.id.btnFavorites)
        val btnMyLocation = findViewById<ImageButton>(R.id.btnMyLocation)
        val btnEffects = findViewById<ImageButton>(R.id.btnEffects)
        val btnAchievements = findViewById<ImageButton>(R.id.btnAchievements)
        val btnShareLocation = findViewById<ImageButton>(R.id.btnShareLocation)
        btnExternalView = findViewById(R.id.btnExternalView)
        val btnExit = findViewById<ImageButton>(R.id.btnExit)
        val btnCancelAutopilot = findViewById<Button>(R.id.btnCancelAutopilot)
        val btnHoverHere = findViewById<Button>(R.id.btnHoverHere)

        // Swapped per user feedback: the left button was visually turning the aircraft right
        // and the right button left — reversed from what the arrows show.
        attachHoldSigned(btnLeft, +1)
        attachHoldSigned(btnRight, -1)
        attachHoldSigned(btnDown, -1) { controller.altInput = it }
        attachHoldSigned(btnUp, +1) { controller.altInput = it }

        seekSpeedBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                controller.speedFrac = progress / 100f
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        btnSearch.setOnClickListener { showSearchDialog() }

        btnFavorites.setOnClickListener { showFavoritesDialog() }

        btnMyLocation.setOnClickListener { ensureLocationPermission() }

        btnEffects.setOnClickListener { showEffectsDialog() }

        btnAchievements.setOnClickListener { showAchievementsDialog() }

        btnShareLocation.setOnClickListener { shareCurrentView() }

        btnExternalView.setOnClickListener {
            externalViewEnabled = !externalViewEnabled
            getSharedPreferences("app_prefs", MODE_PRIVATE).edit()
                .putBoolean("external_view_enabled", externalViewEnabled).apply()
            applyExternalViewMode()
            Toast.makeText(
                this,
                if (externalViewEnabled) R.string.external_view_on else R.string.external_view_off,
                Toast.LENGTH_SHORT
            ).show()
        }

        btnExit.setOnClickListener { finishAffinity() }

        btnCancelAutopilot.setOnClickListener {
            controller.cancelAutopilot()
            controller.cancelOrbit()
            // بطلب سليم: كان إلغاء رحلة ضمن «جولة عالمية»/«جولاتي» لا يُصفّر worldTourRunning،
            // فتبقى المهمة المؤجلة التي جدولتها startWorldTour تعمل في الخلفية وتُحيي الجولة
            // القديمة من جديد، كما تمنع بدء أي موقع آخر يُختار فور الإلغاء (لأن startWorldTour
            // ترفض البدء طالما العلم لا يزال true). تصفيره هنا يُنهي الجولة فعلياً عند الإلغاء.
            worldTourRunning = false
            autopilotDestinationName = null
            autopilotBar.visibility = View.GONE
            // The user cancelled manually rather than actually arriving — per the "عند الوصول"
            // request, the save-as-video prompt is only for a real arrival, so a manual cancel
            // just quietly throws away whatever was captured so far instead of asking anything.
            discardFlightRecording()
            voiceAnnounceDistanceAccumulator = 0.0
            flightAnnouncer?.stopSpeaking()
            // بطلب سليم: الإلغاء يجب أن يعيدنا فعلياً لموقعنا الحقيقي بدل ترك الطائرة معلّقة
            // في مكان الإلغاء — نفس ما يفعله زر "موقعي".
            ensureLocationPermission()
        }

        // بطلب سليم: زر "التحويم" يبدأ الدوران فوراً حول النقطة التي تؤشر عليها علامة +
        // في منتصف الشاشة بالضبط — وهي، بحكم تعريف كاميرا الخريطة، نفس إحداثيات
        // controller.lat/lon الحالية دائماً، أياً كان الميل أو الاتجاه. يمكن إلغاؤه من
        // شريط الإلغاء الذي يظهر تلقائياً أثناء التحويم (btnCancelAutopilot).
        btnHoverHere.setOnClickListener {
            controller.cancelAutopilot()
            controller.startOrbit(
                controller.lat, controller.lon,
                altitudeOverrideM = controller.altitudeM,
                radiusOverrideM = 300.0
            )
        }
    }

    private fun attachHoldSigned(view: Button, sign: Int, applyTurn: ((Int) -> Unit)? = null) {
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (applyTurn != null) applyTurn(sign) else controller.turnInput = sign
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.performClick()
                    if (applyTurn != null) applyTurn(0) else controller.turnInput = 0
                }
            }
            true
        }
    }

    private fun showSearchDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_search, null)
        val editQuery = view.findViewById<EditText>(R.id.editQuery)
        val progress = view.findViewById<ProgressBar>(R.id.progressSearch)
        val txtMsg = view.findViewById<TextView>(R.id.txtSearchMsg)
        val listResults = view.findViewById<ListView>(R.id.listResults)

        val adapter = ArrayAdapter<String>(this, R.layout.item_search_result, ArrayList())
        listResults.adapter = adapter

        val dialog = AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setView(view)
            .setNegativeButton(R.string.dialog_cancel, null)
            .create()

        // Local (offline) results from the bundled desert place-names database and online
        // (Nominatim) results answer at different speeds — the local DB is usually near-instant
        // while the network call can take a second or more — so each is tracked separately and
        // the combined, deduplicated list is rebuilt and redrawn whenever either one updates,
        // instead of waiting for both before showing anything.
        var localMatches: List<SearchPlace> = emptyList()
        var onlineMatches: List<SearchPlace> = emptyList()
        var onlineDone = false

        fun isSameSpot(a: SearchPlace, b: SearchPlace) =
            Math.abs(a.lat - b.lat) < 0.01 && Math.abs(a.lon - b.lon) < 0.01

        fun redraw() {
            val combined = localMatches + onlineMatches.filterNot { online ->
                localMatches.any { isSameSpot(it, online) }
            }
            searchResults = combined
            adapter.clear()
            adapter.addAll(combined.map { it.displayName })
            adapter.notifyDataSetChanged()
            if (combined.isEmpty() && onlineDone) {
                txtMsg.text = getString(R.string.search_no_results)
                txtMsg.visibility = View.VISIBLE
            } else {
                txtMsg.visibility = View.GONE
            }
        }

        fun runSearch() {
            val q = editQuery.text.toString().trim()
            if (q.isEmpty()) return
            progress.visibility = View.VISIBLE
            txtMsg.visibility = View.GONE
            localMatches = emptyList()
            onlineMatches = emptyList()
            onlineDone = false

            LocationsDbHelper.search(this, q) { localPlaces ->
                localMatches = localPlaces.map { SearchPlace(it.title, it.lat, it.lon) }
                redraw()
            }

            NominatimClient.search(
                query = q,
                onResult = { places ->
                    progress.visibility = View.GONE
                    onlineMatches = places
                    onlineDone = true
                    redraw()
                },
                onError = {
                    progress.visibility = View.GONE
                    onlineDone = true
                    redraw()
                    if (searchResults.isEmpty()) {
                        txtMsg.text = getString(R.string.search_error)
                        txtMsg.visibility = View.VISIBLE
                    }
                }
            )
        }

        editQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { runSearch(); true } else false
        }

        listResults.setOnItemClickListener { _, _, position, _ ->
            val place = searchResults.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            showTravelChoiceDialog(place)
        }

        listResults.setOnItemLongClickListener { _, _, position, _ ->
            val place = searchResults.getOrNull(position) ?: return@setOnItemLongClickListener true
            if (FavoritesStore.contains(this, place.lat, place.lon)) {
                Toast.makeText(this, R.string.already_in_favorites, Toast.LENGTH_SHORT).show()
            } else {
                FavoritesStore.add(this, FavoritePlace(place.displayName, place.lat, place.lon))
                Toast.makeText(this, R.string.saved_to_favorites, Toast.LENGTH_SHORT).show()
            }
            true
        }

        dialog.show()
    }

    // ===== «🌍 جولة عالمية»: معالم شهيرة جاهزة مسبقاً — جولة افتراضية تلقائية لكل معلم:
    // تبدأ بمدار (orbit) كامل على ارتفاع يُظهر الموقع بأكمله، ثم تهبط وتطير عبر أبرز نقاطه
    // الداخلية واحدة تلو الأخرى على ارتفاع أقرب، مع إعلان صوتي باسم كل نقطة عند الوصول إليها.
    // كل إحداثي هنا مأخوذ حرفياً من صندوق معلومات (infobox) ويكيبيديا الخاص بذلك الموقع/المعلم
    // بالذات (وليس تقديراً)، بناءً على طلب سليم الصريح. أي نقطة داخلية (رواق) لم يُعثر لها على
    // إحداثي موثّق في مصدر رسمي حُذفت كلياً من القائمة بدلاً من تخمينها — راجع ملاحظة الرسالة
    // المرفقة لمعرفة ما حُذف ولماذا بالتفصيل لكل معلم.
    private data class WorldTourStop(val name: String, val lat: Double, val lon: Double)
    private data class WorldTourPlace(
        val name: String,
        val lat: Double,
        val lon: Double,
        val overviewAltitudeM: Double,
        val detailAltitudeM: Double,
        val stops: List<WorldTourStop>
    )

    private val worldTourPlaces: List<WorldTourPlace> by lazy {
        listOf(
            // البتراء: الموقع العام + الخزنة والدير (مؤكدان من ويكيبيديا). السيق والمدافن
            // الملكية لا تملك إحداثياً موثقاً في المصدر فحُذفا.
            WorldTourPlace("سجل البتراء", 30.32861, 35.44194, 420.0, 90.0, listOf(
                WorldTourStop("الخزنة", 30.32208, 35.45154),
                WorldTourStop("الدير", 30.33778, 35.43111)
            )),
            // جرش: لا توجد إحداثيات موثقة لقوس هادريان/الساحة البيضوية/المسرح الجنوبي/معبد
            // أرتميس في المصدر، فتُركت جولة الموقع العام فقط دون نقاط داخلية.
            WorldTourPlace("جرش", 32.28056, 35.89722, 380.0, 90.0, listOf()),
            // أهرامات الجيزة: الموقع العام + أبو الهول وكل هرم من الأهرامات الثلاثة، كلها
            // مؤكدة من صناديق معلومات ويكيبيديا الخاصة بكل منها.
            WorldTourPlace("أهرامات الجيزة", 29.97611, 31.13278, 450.0, 100.0, listOf(
                WorldTourStop("هرم خوفو", 29.97917, 31.13417),
                WorldTourStop("هرم خفرع", 29.97611, 31.13083),
                WorldTourStop("هرم منقرع", 29.97250, 31.12833),
                WorldTourStop("أبو الهول", 29.97526, 31.13758)
            )),
            // بابل: لا توجد إحداثيات موثقة لبوابة عشتار (الموقع نفسه)، طريق الموكب، أو
            // القصر الجنوبي في مقالة ويكيبيديا، فتُركت جولة الموقع العام فقط.
            WorldTourPlace("حدائق بابل (آثار بابل)", 32.54250, 44.42111, 400.0, 90.0, listOf()),
            // تاج محل: لا يوجد إحداثي موثق للبوابة الكبرى، فتُركت جولة الموقع العام فقط.
            WorldTourPlace("تاج محل (صرح ممتاز)", 27.17500, 78.04190, 350.0, 80.0, listOf()),
            // سور الصين (باداَلينغ): لا توجد إحداثيات موثقة للبرج الشمالي/الجنوبي، فتُركت
            // جولة الموقع العام فقط.
            WorldTourPlace("سور الصين العظيم", 40.35417, 116.00694, 400.0, 90.0, listOf()),
            // مدائن صالح (الحِجر): لا توجد إحداثيات موثقة لقصر الفريد أو جبل إثلب في المصدر،
            // فتُركت جولة الموقع العام فقط.
            WorldTourPlace("مدائن صالح (الحِجر)", 26.79167, 37.95278, 400.0, 90.0, listOf()),
            // أكبر الشلالات (أُضيفت بطلب سليم) — فقط النقاط الموثقة من ويكيبيديا:
            WorldTourPlace("شلالات نياجرا", 43.07990, -79.07470, 350.0, 85.0, listOf(
                WorldTourStop("الشلال الحدوي (الكندي)", 43.07731, -79.07562)
            )),
            WorldTourPlace("شلالات فيكتوريا", -17.92444, 25.85667, 350.0, 85.0, listOf(
                WorldTourStop("جسر فيكتوريا فولز", -17.92833, 25.85722)
            )),
            WorldTourPlace("شلالات إيغواسو", -25.68667, -54.44472, 350.0, 85.0, listOf(
                WorldTourStop("جزيرة سان مارتين", -25.68750, -54.44222)
            )),
            WorldTourPlace("شلال أنجل (الأطول عالمياً)", 5.96750, -62.53556, 400.0, 90.0, listOf()),
            // المدرج الروماني في عمان: إحداثي مؤكد من صندوق معلومات ويكيبيديا؛ لا توجد نقاط
            // داخلية فرعية موثقة للمدرج (الدرجات/المسرح كيان واحد)، فجولة الموقع العام فقط.
            WorldTourPlace("المدرج الروماني - عمان", 31.951694, 35.939306, 300.0, 70.0, listOf())
        )
    }

    private var worldTourRunning = false

    private fun showWorldTourDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_search, null)
        view.findViewById<View>(R.id.progressSearch).visibility = View.GONE
        view.findViewById<EditText>(R.id.editQuery).visibility = View.GONE
        val listResults = view.findViewById<ListView>(R.id.listResults)
        listResults.adapter = ArrayAdapter(this, R.layout.item_search_result, worldTourPlaces.map { it.name })
        val dialog = AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setTitle("🌍 جولة عالمية")
            .setView(view)
            .setNegativeButton(R.string.dialog_cancel, null)
            .create()
        listResults.setOnItemClickListener { _, _, position, _ ->
            dialog.dismiss()
            worldTourPlaces.getOrNull(position)?.let { startWorldTour(it) }
        }
        dialog.show()
    }

    /** يبدأ الجولة الافتراضية: مدار كامل على ارتفاع عام فوق المعلم، ثم طيران عبر نقاطه الداخلية
     *  واحدة تلو الأخرى على ارتفاع أقرب، مع إعلان صوتي باسم كل نقطة عند الوصول. */
    private fun startWorldTour(place: WorldTourPlace) {
        if (worldTourRunning) return
        worldTourRunning = true
        controller.cancelAutopilot()
        controller.cancelOrbit()
        // بطلب سليم: كانت رحلات الطيار الآلي (بما فيها محطات الجولة العالمية/المخصصة) تبدأ
        // أحياناً بسرعة "جنونية" إن كان شريط السرعة قد تُرك سابقاً عند الحد الأقصى من طيران
        // يدوي أو رحلة طيار آلي سابقة — لأن هذا المسار (خلافاً لمسار البحث واختيار "طيار آلي")
        // لم يكن يعيد الشريط لقيمة معتدلة أصلاً. إعادته هنا مرة واحدة عند بدء الجولة كاملة
        // تجعل كل محطاتها بوتيرة معتدلة ومتّسقة.
        seekSpeedBar.progress = 50
        controller.instantTravelTo(place.lat, place.lon)
        announce("جولة افتراضية في " + place.name)
        // دوران دائري واحد مستمر حول بؤرة الموقع: يبدأ واسعاً ومرتفعاً (يُظهر الموقع كاملاً من
        // فوق) ثم يضيق ويقترب تدريجياً (زوم) خلال نفس الدورة الدائرية بالضبط كما طلب سليم —
        // وليس قفزة مفاجئة من ارتفاع لآخر. القيمتان الواسعتان (الارتفاع ×2.2 ونصف قطر 600م)
        // عامّتان لكل المواقع؛ القيمتان الضيقتان (overviewAltitudeM المضبوط لكل معلم، ونصف
        // قطر 180م) هما نفس "ارتفاع العرض العام" الذي كان يُستخدم سابقاً كقيمة ثابتة واحدة.
        val wideAltitudeM = place.overviewAltitudeM * 2.2
        val wideRadiusM = 600.0
        controller.startOrbit(
            place.lat, place.lon,
            altitudeOverrideM = wideAltitudeM,
            radiusOverrideM = wideRadiusM,
            altitudeEndM = place.overviewAltitudeM,
            radiusEndM = 180.0,
            zoomDurationSeconds = controller.orbitFullRotationSeconds()
        )
        tickHandler.postDelayed({
            // حماية إضافية: إن كان المستخدم قد ألغى الجولة أثناء المدار التمهيدي، لا تُنفّذ
            // هذه المهمة المؤجلة القديمة إطلاقاً (راجع btnCancelAutopilot أعلاه).
            if (!worldTourRunning) return@postDelayed
            controller.cancelOrbit()
            runWorldTourStop(place, 0)
        }, (controller.orbitFullRotationSeconds() * 1000).toLong())
    }

    private fun runWorldTourStop(place: WorldTourPlace, index: Int) {
        if (!worldTourRunning) return
        if (index >= place.stops.size) {
            worldTourRunning = false
            announce("انتهت الجولة الافتراضية في " + place.name)
            return
        }
        val stop = place.stops[index]
        controller.startAutopilot(stop.lat, stop.lon, place.detailAltitudeM) {
            announce(stop.name)
            tickHandler.postDelayed({ runWorldTourStop(place, index + 1) }, 1500L)
        }
    }

    // ===== «📁 جولاتي»: جولات مخصصة يصنعها المستخدم بنفسه من مواقعه المفضلة المحفوظة —
    // بطلب سليم. تُشغَّل بإعادة استخدام نفس منطق «جولة عالمية» تماماً (المدار الدائري
    // التمهيدي حول أول محطة ثم التنقل الآلي بين المحطات بالترتيب مع الإعلان الصوتي)، بتحويل
    // الجولة المخصصة إلى WorldTourPlace بارتفاعات عامة معقولة بدل إحداثيات ويكيبيديا. =====
    private fun showCustomToursDialog() {
        val tours = CustomToursStore.list(this)
        val view = layoutInflater.inflate(R.layout.dialog_search, null)
        view.findViewById<View>(R.id.progressSearch).visibility = View.GONE
        view.findViewById<EditText>(R.id.editQuery).visibility = View.GONE
        val listResults = view.findViewById<ListView>(R.id.listResults)
        if (tours.isEmpty()) {
            view.findViewById<TextView>(R.id.txtSearchMsg).apply {
                text = getString(R.string.custom_tours_empty)
                visibility = View.VISIBLE
            }
        }
        listResults.adapter = ArrayAdapter(this, R.layout.item_search_result, tours.map { it.name })

        val actionsRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
        }
        val btnCreate = Button(this).apply {
            text = getString(R.string.btn_create_custom_tour)
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.hud_cyan))
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        actionsRow.addView(btnCreate)
        (view as android.widget.LinearLayout).addView(actionsRow, 0)

        val dialog = AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setTitle(getString(R.string.custom_tours_title))
            .setView(view)
            .setNegativeButton(R.string.dialog_cancel, null)
            .create()

        btnCreate.setOnClickListener { dialog.dismiss(); showCreateCustomTourDialog() }

        listResults.setOnItemClickListener { _, _, position, _ ->
            val tour = tours.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            startCustomTour(tour)
        }
        listResults.setOnItemLongClickListener { _, _, position, _ ->
            val tour = tours.getOrNull(position) ?: return@setOnItemLongClickListener true
            AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
                .setTitle(tour.name)
                .setMessage(R.string.confirm_delete_custom_tour)
                .setPositiveButton(R.string.btn_delete) { _, _ ->
                    CustomToursStore.remove(this, tour.name)
                    dialog.dismiss()
                    showCustomToursDialog()
                }
                .setNegativeButton(R.string.dialog_cancel, null)
                .show()
            true
        }
        dialog.show()
    }

    /** يبني جولة جديدة من المواقع المفضلة التي يختارها المستخدم (نفس أسلوب الاختيار المتعدد
     *  القياسي في أندرويد)، ثم يسمّيها ويحفظها في CustomToursStore. */
    private fun showCreateCustomTourDialog() {
        val favorites = FavoritesStore.list(this)
        if (favorites.isEmpty()) {
            Toast.makeText(this, R.string.custom_tour_needs_favorites, Toast.LENGTH_LONG).show()
            return
        }
        val labels = favorites.map { it.name }.toTypedArray()
        val checked = BooleanArray(favorites.size)

        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(40, 20, 40, 0)
        }
        val editName = EditText(this).apply {
            hint = getString(R.string.hint_custom_tour_name)
            setTextColor(ContextCompat.getColor(context, R.color.hud_text))
        }
        container.addView(editName)

        AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setTitle(R.string.btn_create_custom_tour)
            .setView(container)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(R.string.btn_save) { _, _ ->
                val chosenStops = favorites.filterIndexed { i, _ -> checked[i] }
                    .map { CustomTourStop(it.name, it.lat, it.lon) }
                val name = editName.text.toString().trim()
                if (name.isEmpty() || chosenStops.isEmpty()) {
                    Toast.makeText(this, R.string.custom_tour_incomplete, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                CustomToursStore.add(this, CustomTour(name, chosenStops))
                Toast.makeText(this, R.string.custom_tour_saved, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun startCustomTour(tour: CustomTour) {
        if (tour.stops.isEmpty()) return
        val first = tour.stops.first()
        val place = WorldTourPlace(
            tour.name, first.lat, first.lon,
            overviewAltitudeM = 450.0, detailAltitudeM = 120.0,
            stops = tour.stops.map { WorldTourStop(it.name, it.lat, it.lon) }
        )
        startWorldTour(place)
    }

    private fun showFavoritesDialog() {
        val favorites = FavoritesStore.list(this)

        val view = layoutInflater.inflate(R.layout.dialog_search, null)
        view.findViewById<View>(R.id.progressSearch).visibility = View.GONE
        val editQuery = view.findViewById<EditText>(R.id.editQuery)
        editQuery.visibility = View.GONE
        val listResults = view.findViewById<ListView>(R.id.listResults)
        if (favorites.isEmpty()) {
            view.findViewById<TextView>(R.id.txtSearchMsg).apply {
                text = getString(R.string.favorites_empty)
                visibility = View.VISIBLE
            }
        }

        // Extra actions that don't fit the dialog's 3 fixed buttons: browse the automatic
        // recent-places history, and back up/restore the favorites list as a plain text file.
        val actionsRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
        }
        fun actionButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
            text = label
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.hud_cyan))
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            setOnClickListener { onClick() }
        }
        actionsRow.addView(actionButton("🌍 جولة عالمية") { currentFavoritesDialog?.dismiss(); showWorldTourDialog() })
        actionsRow.addView(actionButton("📁 جولاتي") { currentFavoritesDialog?.dismiss(); showCustomToursDialog() })
        actionsRow.addView(actionButton(getString(R.string.btn_recent_places)) { showRecentPlacesDialog() })
        actionsRow.addView(actionButton(getString(R.string.btn_export_favorites)) { exportFavorites() })
        actionsRow.addView(actionButton(getString(R.string.btn_import_favorites)) { importFavoritesLauncher.launch(arrayOf("*/*")) })
        (view as android.widget.LinearLayout).addView(actionsRow, 0)

        // A custom row with its own explicit "✎" button, not just a plain text row relying on
        // long-press: a long-press is easy to misjudge (end it a little early and it silently
        // lands as a normal tap/travel instead of opening the rename dialog), so it's kept as a
        // shortcut for those who know it, but the button is the guaranteed, visible way in.
        val adapter = object : ArrayAdapter<FavoritePlace>(this, R.layout.item_favorite_result, favorites) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val row = convertView ?: layoutInflater.inflate(R.layout.item_favorite_result, parent, false)
                val fav = getItem(position) ?: return row
                row.findViewById<TextView>(R.id.txtFavoriteName).text = fav.name
                row.findViewById<Button>(R.id.btnEditFavorite).setOnClickListener {
                    showEditFavoriteDialog(fav) { refreshFavoritesDialog() }
                }
                return row
            }
        }
        listResults.adapter = adapter

        val dialog = AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setTitle(R.string.favorites_title)
            .setView(view)
            .setNegativeButton(R.string.dialog_cancel, null)
            .create()
        currentFavoritesDialog = dialog

        listResults.setOnItemClickListener { _, _, position, _ ->
            val fav = favorites.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            showTravelChoiceDialog(SearchPlace(fav.name, fav.lat, fav.lon))
        }

        listResults.setOnItemLongClickListener { _, _, position, _ ->
            val fav = favorites.getOrNull(position) ?: return@setOnItemLongClickListener true
            showEditFavoriteDialog(fav) { refreshFavoritesDialog() }
            true
        }

        dialog.setOnDismissListener { if (currentFavoritesDialog === dialog) currentFavoritesDialog = null }
        dialog.show()
    }

    /** After renaming/removing a favorite from inside its own dialog, close and reopen the
     *  favorites list so it reflects the change immediately instead of showing a stale name. */
    private fun refreshFavoritesDialog() {
        currentFavoritesDialog?.dismiss()
        currentFavoritesDialog = null
        showFavoritesDialog()
    }

    /** Long-press on a favorite: rename it (many favorites get saved with an ugly raw address
     *  or reverse-geocoded area name, not something the user actually chose) or remove it.
     *  [onChanged] is called after either action so the caller can refresh its own dialog. */
    private fun showEditFavoriteDialog(fav: FavoritePlace, onChanged: () -> Unit) {
        val input = EditText(this).apply {
            setText(fav.name)
            setSelection(text.length)
            setTextColor(ContextCompat.getColor(context, R.color.hud_text))
        }
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(60, 20, 60, 0)
            addView(input)
        }
        AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setTitle(R.string.edit_favorite_title)
            .setView(container)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                FavoritesStore.rename(this, fav, input.text.toString())
                Toast.makeText(this, R.string.favorite_renamed, Toast.LENGTH_SHORT).show()
                onChanged()
            }
            .setNeutralButton(R.string.btn_remove) { _, _ ->
                FavoritesStore.remove(this, fav)
                onChanged()
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    /** The automatic last-10-places history — same list UI as favorites, but auto-maintained:
     *  tap to travel there again, long-press to promote it into the permanent favorites list. */
    private fun showRecentPlacesDialog() {
        val recents = RecentPlacesStore.list(this)
        val view = layoutInflater.inflate(R.layout.dialog_search, null)
        view.findViewById<View>(R.id.progressSearch).visibility = View.GONE
        view.findViewById<EditText>(R.id.editQuery).visibility = View.GONE
        val listResults = view.findViewById<ListView>(R.id.listResults)
        if (recents.isEmpty()) {
            view.findViewById<TextView>(R.id.txtSearchMsg).apply {
                text = getString(R.string.recent_places_empty)
                visibility = View.VISIBLE
            }
        }
        listResults.adapter = ArrayAdapter(this, R.layout.item_search_result, recents.map { it.name })

        val dialog = AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setTitle(R.string.recent_places_title)
            .setView(view)
            .setNegativeButton(R.string.dialog_cancel, null)
            .create()

        listResults.setOnItemClickListener { _, _, position, _ ->
            val place = recents.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            showTravelChoiceDialog(SearchPlace(place.name, place.lat, place.lon))
        }
        listResults.setOnItemLongClickListener { _, _, position, _ ->
            val place = recents.getOrNull(position) ?: return@setOnItemLongClickListener true
            FavoritesStore.add(this, place)
            AchievementsStore.recordFlag(this, "first_favorite")
            Toast.makeText(this, R.string.saved_to_favorites, Toast.LENGTH_SHORT).show()
            true
        }
        dialog.show()
    }

    /** Writes the favorites list to a shareable text file (via the FileProvider also used for
     *  sharing a map snapshot) and opens the normal Android share sheet — the easiest way to
     *  back it up or move it to another device without needing a cloud account. */
    private fun exportFavorites() {
        try {
            val json = FavoritesStore.exportJson(this)
            val dir = java.io.File(cacheDir, "shared").apply { mkdirs() }
            val file = java.io.File(dir, "dalilah_favorites.json")
            file.writeText(json)
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Toast.makeText(this, R.string.export_done, Toast.LENGTH_SHORT).show()
            startActivity(Intent.createChooser(intent, getString(R.string.btn_export_favorites)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** Starts capturing a time-lapse of the upcoming autopilot flight — just periodic map-view
     *  snapshots, no HUD/buttons, per سليم's own choice. Safe to call even if a previous
     *  recording wasn't cleaned up; it's replaced. */
    private fun startFlightRecording() {
        flightRecorder?.discard()
        flightRecorder = null
        flightRecordingActive = true
        scheduleNextFlightCapture()
    }

    private fun scheduleNextFlightCapture() {
        if (!flightRecordingActive) return
        tickHandler.postDelayed({
            if (!flightRecordingActive) return@postDelayed
            val map = maplibreMap
            if (map != null) {
                try {
                    map.snapshot { bmp ->
                        if (bmp != null && flightRecordingActive) {
                            var recorder = flightRecorder
                            if (recorder == null) {
                                // Encode at half the captured resolution — plenty sharp for a
                                // time-lapse and much cheaper to encode; width/height must be
                                // even for the hardware encoder.
                                val outW = (bmp.width / 2).let { it - (it % 2) }.coerceAtLeast(2)
                                val outH = (bmp.height / 2).let { it - (it % 2) }.coerceAtLeast(2)
                                val fresh = FlightRecorder(outW, outH, 20)
                                recorder = if (fresh.start(cacheDir)) fresh else null
                                flightRecorder = recorder
                            }
                            // Stamp the same app-name + credit watermark used on shared images onto
                            // every captured frame, so the saved time-lapse video carries the same
                            // signature — سليم reported the saved video had none at all, because this
                            // call was missing (only shareCurrentView() used to call it).
                            recorder?.addFrame(addShareWatermark(bmp))
                        }
                    }
                } catch (_: Exception) {
                    // Skip this capture tick rather than stop the whole flight over it.
                }
            }
            scheduleNextFlightCapture()
        }, flightCaptureIntervalMs)
    }

    /** Called on a real arrival: stops capturing, then — only if at least one frame was
     *  actually recorded — asks whether to save the flight as a video or discard it. */
    private fun finishFlightRecordingAndOfferSave(destinationLabel: String) {
        flightRecordingActive = false
        val recorder = flightRecorder
        flightRecorder = null
        if (recorder == null) return
        AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setTitle(R.string.arrival_title)
            .setMessage(getString(R.string.arrival_message, destinationLabel))
            .setPositiveButton(R.string.btn_save_video) { _, _ ->
                Thread {
                    val hadFrames = recorder.finish()
                    val file = recorder.tempFile
                    val savedUri = if (hadFrames && file != null && file.exists()) {
                        saveFlightVideoToGallery(file)
                    } else null
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            if (savedUri != null) R.string.video_saved else R.string.video_save_failed,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }.start()
            }
            .setNegativeButton(R.string.dialog_cancel) { _, _ ->
                Thread { recorder.discard() }.start()
            }
            .setOnCancelListener {
                Thread { recorder.discard() }.start()
            }
            .show()
    }

    /** Stops capturing and throws away whatever was recorded so far, without asking — for a
     *  manual autopilot cancel, which isn't an arrival. */
    private fun discardFlightRecording() {
        flightRecordingActive = false
        val recorder = flightRecorder
        flightRecorder = null
        if (recorder != null) Thread { recorder.discard() }.start()
    }

    /** Moves a finished flight-recording temp file into the device's shared video gallery,
     *  under a "محاكي الطيران الدليلة" folder inside Movies, so the user can find/share it from
     *  their normal gallery/files app afterwards. Returns the new Uri, or null on failure. */
    private fun saveFlightVideoToGallery(sourceFile: java.io.File): android.net.Uri? {
        val displayName = "dalilah_flight_${System.currentTimeMillis()}.mp4"
        return try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val resolver = contentResolver
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(
                        android.provider.MediaStore.Video.Media.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_MOVIES + "/" + getString(R.string.video_folder_name)
                    )
                    put(android.provider.MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return null
                resolver.openOutputStream(uri)?.use { out ->
                    sourceFile.inputStream().use { input -> input.copyTo(out) }
                } ?: return null
                values.clear()
                values.put(android.provider.MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                sourceFile.delete()
                uri
            } else {
                @Suppress("DEPRECATION")
                val moviesDir = java.io.File(
                    android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES),
                    getString(R.string.video_folder_name)
                ).apply { mkdirs() }
                val destFile = java.io.File(moviesDir, displayName)
                sourceFile.copyTo(destFile, overwrite = true)
                sourceFile.delete()
                android.media.MediaScannerConnection.scanFile(
                    this, arrayOf(destFile.absolutePath), arrayOf("video/mp4"), null
                )
                android.net.Uri.fromFile(destFile)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun showTravelChoiceDialog(place: SearchPlace) {
        val distanceKm = haversineKm(controller.lat, controller.lon, place.lat, place.lon)
        val message = place.displayName + "\n\n" +
            getString(R.string.label_distance, distanceKm)
        AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setTitle(R.string.dialog_travel_title)
            .setMessage(message)
            .setPositiveButton(R.string.dialog_travel_instant) { _, _ ->
                animateInstantTravelTo(place)
                recordArrival(place)
            }
            .setNeutralButton(R.string.dialog_travel_autopilot) { _, _ ->
                autopilotDestinationName = place.displayName
                // لإنجاز "طيار سريع": نحفظ زمن الانطلاق والمسافة الآن لمقارنتها بزمن الوصول
                // الفعلي لاحقاً.
                autopilotStartTimeMs = System.currentTimeMillis()
                autopilotStartDistanceKm = distanceKm
                val arrivalLabel = place.displayName.split(",").firstOrNull()?.trim() ?: place.displayName
                // The previous destination (if any), captured before recordArrival() below
                // overwrites it — used as the "من" origin in the departure announcement.
                val originLabel = lastDestinationName
                // Per سليم: engaging autopilot should start the flight at a sensible medium
                // speed, with the slider itself moving to show that — not silently keep
                // whatever position (often 0, "hover") the slider was left at from normal
                // flight, which made autopilot look stuck/unresponsive at minimum speed. The
                // user can still drag the slider up or down from here exactly as before;
                // setting .progress fires the existing listener, which updates
                // controller.speedFrac to match, so there's nothing else to sync.
                seekSpeedBar.progress = 50
                startFlightRecording()
                lastAnnouncedAreaTitle = null
                voiceAnnounceDistanceAccumulator = 0.0
                // المسافة الفعلية الحقيقية حتى الوجهة (مقرّبة لأقرب كيلومتر) — بطلب سليم أن
                // يُذكر فيها "المسافة الفعلية" وليس رقماً تقريبياً عاماً.
                val departureDistanceKm = Math.round(distanceKm).toInt()
                announce(
                    if (originLabel != null)
                        getString(R.string.announce_departure_with_origin, originLabel, arrivalLabel, departureDistanceKm)
                    else
                        getString(R.string.announce_departure_no_origin, arrivalLabel, departureDistanceKm)
                )
                controller.startAutopilot(place.lat, place.lon) {
                    // Arrived: controller already switched to hover; stop capturing frames and
                    // offer to save the time-lapse of the trip just flown.
                    autopilotDestinationName = null
                    announce(getString(R.string.announce_arrival))
                    finishFlightRecordingAndOfferSave(arrivalLabel)
                    // إنجاز "طيار سريع": وجهة 20كم+ وصلتها خلال زمن لا يتجاوز ما يلزم لقطعها
                    // بمعدل 300كم/سا — عتبة واقعية باعتبار السرعة القصوى الحالية للطيران الآلي.
                    val elapsedSec = (System.currentTimeMillis() - autopilotStartTimeMs) / 1000.0
                    val thresholdSec = (autopilotStartDistanceKm / 300.0) * 3600.0
                    if (autopilotStartDistanceKm >= 20.0 && elapsedSec in 0.1..thresholdSec) {
                        AchievementsStore.recordFlag(this, "fast_arrival")?.let { showAchievementToasts(listOf(it)) }
                    }
                    // بطلب سليم: عند وصول الطيران الآلي، تقريب (زوم) تلقائي فوق الموقع المحدد
                    // بالضبط، ثم تحويم دائري قصير فوقه مباشرة لمدة 10 ثوانٍ إجمالاً — قبل
                    // تسليم التحكم اليدوي الحر كما كان سابقاً.
                    controller.startOrbit(
                        place.lat, place.lon,
                        altitudeOverrideM = controller.altitudeM,
                        radiusOverrideM = 500.0,
                        altitudeEndM = 120.0,
                        radiusEndM = 150.0,
                        zoomDurationSeconds = 4.0
                    )
                    tickHandler.postDelayed({
                        controller.cancelOrbit()
                        // بطلب سليم: كانت الطائرة بعد انتهاء التحويم التلقائي تواصل الطيران من
                        // تلقاء نفسها بدل البقاء ثابتة — السبب أن شريط السرعة كان قد أُعيد
                        // ضبطه إلى 50% عند بدء هذه الرحلة بالذات (إصلاح سابق لمشكلة أخرى)،
                        // وتلك القيمة تبقى كما هي طوال التحويم، فما إن ينتهي التحويم وتعود
                        // السيطرة لوضع الطيران اليدوي العادي حتى تتحرك الطائرة تلقائياً بتلك
                        // النسبة المتبقية. تصفير الشريط هنا يضمن توقفاً فعلياً (تحويماً ثابتاً)
                        // إلى أن يحرّك المستخدم الشريط بنفسه.
                        seekSpeedBar.progress = 0
                    }, 10000L)
                }
                recordArrival(place)
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    /** Counts towards the "places visited" achievements and the automatic recent-places list —
     *  called the moment travel to [place] is initiated (instant or autopilot), since either
     *  way the destination is where the user is headed. */
    private fun recordArrival(place: SearchPlace) {
        RecentPlacesStore.record(this, FavoritePlace(place.displayName, place.lat, place.lon))
        // A search result's displayName is Nominatim's full raw address (can be a very long,
        // multi-part, bilingual string) — keep only the first part for the on-screen HUD
        // readout so it stays a short, single line instead of a wall of text.
        lastDestinationName = place.displayName.split(",").firstOrNull()?.trim() ?: place.displayName
        lastDestinationLat = place.lat
        lastDestinationLon = place.lon
        val newlyUnlocked = AchievementsStore.recordVisit(this, place.displayName)
        if (newlyUnlocked.isNotEmpty()) showAchievementToasts(newlyUnlocked)
    }

    /** 8-point compass label for a bearing in degrees, for a quick human-readable direction
     *  rather than a raw number. */
    private fun compassDirectionArabic(bearing: Double): String {
        val dirs = arrayOf("شمال", "شمال شرق", "شرق", "جنوب شرق", "جنوب", "جنوب غرب", "غرب", "شمال غرب")
        val normalized = ((bearing % 360.0) + 360.0) % 360.0
        val index = ((normalized + 22.5) / 45.0).toInt() % 8
        return dirs[index]
    }

    private fun showAchievementToasts(unlocked: List<Achievement>) {
        for (a in unlocked) {
            Toast.makeText(
                this,
                "${getString(R.string.achievement_unlocked_prefix)} ${a.title}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showAchievementsDialog() {
        val lines = AchievementsStore.allWithStatus(this).joinToString("\n\n") { (ach, unlocked) ->
            val mark = if (unlocked) "✓" else "•"
            "$mark ${ach.title} — ${ach.description}"
        }
        val visited = AchievementsStore.visitedCount(this)
        val distanceKm = AchievementsStore.totalDistanceKm(this)
        val header = String.format(Locale.US, "%d مواقع · %.0f كم إجمالي\n\n", visited, distanceKm)
        AlertDialog.Builder(this, R.style.FlightSimDialogTheme)
            .setTitle(R.string.achievements_title)
            .setMessage(header + lines)
            .setNegativeButton(R.string.btn_close, null)
            .show()
    }

    /** Stamps the app name + credit line onto the bottom of a shared snapshot, so the source
     *  app is visible on the image itself — not just in the share-sheet caption text, which
     *  apps like WhatsApp often drop or let the sender edit away. Draws on a mutable copy so
     *  the original map snapshot bitmap is left untouched. */
    private fun addShareWatermark(source: android.graphics.Bitmap): android.graphics.Bitmap {
        val result = source.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
        val canvas = android.graphics.Canvas(result)
        val w = result.width.toFloat()
        val h = result.height.toFloat()

        val titleSize = (w * 0.042f).coerceIn(28f, 56f)
        val creditSize = titleSize * 0.62f
        val padding = titleSize * 0.55f
        val barHeight = titleSize + creditSize + padding * 2.2f

        val barPaint = android.graphics.Paint().apply {
            color = android.graphics.Color.argb(150, 0, 0, 0)
        }
        canvas.drawRect(0f, h - barHeight, w, h, barPaint)

        val titlePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = titleSize
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            textAlign = android.graphics.Paint.Align.CENTER
        }
        val creditPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(230, 255, 255, 255)
            textSize = creditSize
            textAlign = android.graphics.Paint.Align.CENTER
        }

        val titleBaseline = h - barHeight + padding + titleSize * 0.8f
        val creditBaseline = titleBaseline + creditSize * 1.25f
        canvas.drawText(getString(R.string.app_name), w / 2f, titleBaseline, titlePaint)
        canvas.drawText(getString(R.string.watermark_credit), w / 2f, creditBaseline, creditPaint)

        return result
    }

    /** Shares a snapshot of the current map view plus the current coordinates, via the normal
     *  Android share sheet — a quick way to show someone where you are in the simulator. */
    private fun shareCurrentView() {
        val map = maplibreMap
        if (map == null) {
            Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            map.snapshot { bitmap ->
                if (bitmap == null) {
                    Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show()
                    return@snapshot
                }
                try {
                    val watermarked = addShareWatermark(bitmap)
                    val dir = java.io.File(cacheDir, "shared").apply { mkdirs() }
                    val file = java.io.File(dir, "dalilah_${System.currentTimeMillis()}.jpg")
                    java.io.FileOutputStream(file).use { out ->
                        watermarked.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
                    }
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        this, "$packageName.fileprovider", file
                    )
                    val coordsText = String.format(Locale.US, "%.5f, %.5f", controller.lat, controller.lon)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "image/jpeg"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_TEXT, "$coordsText — ${getString(R.string.app_name)}")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, getString(R.string.share_chooser_title)))
                } catch (_: Exception) {
                    Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show()
                }
            }
        } catch (_: Exception) {
            Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Smooth Google-Earth-style "fly to" for instant travel: zoom out to a wide overview,
     * pan across to the destination while still zoomed out, then swoop down into the final
     * tilted cruise view — instead of an abrupt camera cut.
     */
    private fun animateInstantTravelTo(place: SearchPlace) {
        val map = maplibreMap
        if (map == null) {
            controller.instantTravelTo(place.lat, place.lon)
            return
        }

        val fromLat = controller.lat
        val fromLon = controller.lon
        val distanceKm = haversineKm(fromLat, fromLon, place.lat, place.lon)

        // Wide enough to comfortably show both the departure and arrival areas.
        val overviewZoom = when {
            distanceKm < 5 -> 12.5
            distanceKm < 50 -> 10.0
            distanceKm < 300 -> 7.5
            distanceKm < 1500 -> 5.3
            else -> 3.2
        }
        val midLat = (fromLat + place.lat) / 2.0
        val midLon = (fromLon + place.lon) / 2.0

        val zoomOutPos = CameraPosition.Builder()
            .target(LatLng(fromLat, fromLon))
            .zoom(overviewZoom)
            .bearing(controller.bearingDeg.toDouble())
            .tilt(0.0)
            .build()
        val overMidPos = CameraPosition.Builder()
            .target(LatLng(midLat, midLon))
            .zoom(overviewZoom)
            .bearing(0.0)
            .tilt(0.0)
            .build()
        val overTargetPos = CameraPosition.Builder()
            .target(LatLng(place.lat, place.lon))
            .zoom(overviewZoom)
            .bearing(0.0)
            .tilt(0.0)
            .build()

        isAnimatingTravel = true
        txtStatus.text = place.displayName
        txtStatus.visibility = View.VISIBLE

        val panDurationMs = (900 + distanceKm * 2.2).toInt().coerceIn(1000, 3200)

        map.animateCamera(CameraUpdateFactory.newCameraPosition(zoomOutPos), 900, object : MapLibreMap.CancelableCallback {
            override fun onFinish() {
                map.animateCamera(CameraUpdateFactory.newCameraPosition(overMidPos), panDurationMs / 2, object : MapLibreMap.CancelableCallback {
                    override fun onFinish() {
                        map.animateCamera(CameraUpdateFactory.newCameraPosition(overTargetPos), panDurationMs / 2, object : MapLibreMap.CancelableCallback {
                            override fun onFinish() = finishInstantTravel(map, place)
                            override fun onCancel() = finishInstantTravel(map, place)
                        })
                    }
                    override fun onCancel() = finishInstantTravel(map, place)
                })
            }
            override fun onCancel() = finishInstantTravel(map, place)
        })
    }

    private fun finishInstantTravel(map: MapLibreMap, place: SearchPlace) {
        controller.instantTravelTo(place.lat, place.lon)
        val finalPos = CameraPosition.Builder()
            .target(LatLng(place.lat, place.lon))
            .zoom(controller.zoomForAltitude())
            .bearing(controller.bearingDeg.toDouble())
            .tilt(50.0)
            .build()
        map.animateCamera(CameraUpdateFactory.newCameraPosition(finalPos), 1100, object : MapLibreMap.CancelableCallback {
            override fun onFinish() {
                controller.syncFrom(finalPos)
                isAnimatingTravel = false
                txtStatus.visibility = View.GONE
            }
            override fun onCancel() {
                controller.syncFrom(finalPos)
                isAnimatingTravel = false
                txtStatus.visibility = View.GONE
            }
        })
    }

    private fun updateUserLocationDot(lat: Double, lon: Double) {
        val json = String.format(
            Locale.US,
            "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[%f,%f]}}]}",
            lon, lat
        )
        userLocationSource?.setGeoJson(json)
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dPhi = Math.toRadians(lat2 - lat1)
        val dLambda = Math.toRadians(lon2 - lon1)
        val a = sin(dPhi / 2).let { it * it } +
            cos(phi1) * cos(phi2) * sin(dLambda / 2).let { it * it }
        val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt((1 - a).coerceAtLeast(0.0)))
        return r * c
    }

    private fun bearingToDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLambda = Math.toRadians(lon2 - lon1)
        val y = sin(dLambda) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
        return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0
    }

    private fun ensureLocationPermission() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        if (fine == PackageManager.PERMISSION_GRANTED) {
            locateUserAndMaybeRecenter()
        } else {
            requestLocationPermission.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    @SuppressLint("MissingPermission")
    private fun locateUserAndMaybeRecenter() {
        txtStatus.text = getString(R.string.locating_user)
        txtStatus.visibility = View.VISIBLE

        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val providers = listOfNotNull(
            LocationManager.GPS_PROVIDER.takeIf { lm.isProviderEnabled(it) },
            LocationManager.NETWORK_PROVIDER.takeIf { lm.isProviderEnabled(it) }
        )
        if (providers.isEmpty()) {
            txtStatus.text = getString(R.string.location_denied)
            tickHandler.postDelayed({ txtStatus.visibility = View.GONE }, 2500)
            return
        }

        // Cancel any still-pending request from a previous press before starting a new one.
        pendingLocationListener?.let { lm.removeUpdates(it) }
        locationTimeoutRunnable?.let { tickHandler.removeCallbacks(it) }

        fun jumpTo(lat: Double, lon: Double) {
            controller.instantTravelTo(lat, lon)
            maplibreMap?.let { it.moveCamera(CameraUpdateFactory.newCameraPosition(controller.toCameraPosition())) }
            updateUserLocationDot(lat, lon)
            // While hovering, the tick loop reads the camera's position back into the
            // controller every 50ms (so dragging the map "sticks"). moveCamera's effect isn't
            // always visible to an immediate read of map.cameraPosition on the very next tick,
            // so that read-back could silently snap us right back to the old spot. Briefly
            // pause that sync so the jump has time to actually land first.
            isAnimatingTravel = true
            tickHandler.postDelayed({ isAnimatingTravel = false }, 180L)
        }

        try {
            // Jump to whichever cached fix is freshest right away, so the map responds instantly...
            var best: android.location.Location? = null
            for (p in providers) {
                val loc = lm.getLastKnownLocation(p)
                if (loc != null && (best == null || loc.time > best!!.time)) best = loc
            }
            best?.let { jumpTo(it.latitude, it.longitude) }

            // ...then refine with live fixes, preferring accuracy over speed: the network
            // provider almost always answers first but can be off by hundreds of meters to a
            // few kilometers, while GPS takes a bit longer but is far more precise. Locking
            // onto whichever answers first (the old behavior) meant a fast, inaccurate network
            // fix would win and GPS's better fix — arriving a second or two later — was never
            // even looked at. Now every fix that arrives is shown immediately (so the dot keeps
            // refining instead of looking frozen), but we only stop listening early once a fix
            // is actually accurate (GPS-grade, <= 25m) rather than just "first to arrive".
            var bestAccuracyMeters = Float.MAX_VALUE
            val listener = object : android.location.LocationListener {
                override fun onLocationChanged(loc: android.location.Location) {
                    val accuracy = if (loc.hasAccuracy()) loc.accuracy else Float.MAX_VALUE
                    // Ignore a new fix that's actually worse than one we already have, so a
                    // late, stale network update can't un-refine an already-good GPS fix.
                    if (accuracy > bestAccuracyMeters) return
                    bestAccuracyMeters = accuracy
                    jumpTo(loc.latitude, loc.longitude)
                    if (accuracy <= 25f) {
                        lm.removeUpdates(this)
                        pendingLocationListener = null
                        locationTimeoutRunnable?.let { tickHandler.removeCallbacks(it) }
                        txtStatus.visibility = View.GONE
                    }
                }
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }
            pendingLocationListener = listener
            for (p in providers) {
                lm.requestLocationUpdates(p, 0L, 0f, listener, Looper.getMainLooper())
            }
        } catch (_: SecurityException) {
            txtStatus.text = getString(R.string.location_denied)
        }

        val timeout = Runnable {
            pendingLocationListener?.let { lm.removeUpdates(it) }
            pendingLocationListener = null
            txtStatus.visibility = View.GONE
        }
        locationTimeoutRunnable = timeout
        tickHandler.postDelayed(timeout, 8000L)
    }

    // ---- MapView lifecycle forwarding ----
    override fun onStart() { super.onStart(); mapView.onStart() }
    override fun onResume() {
        super.onResume()
        mapView.onResume()
        soundPool?.autoResume()
        updateNightOverlay()
        // بوابة الاشتراك (منسوخة 1:1 من MainActivity.kt في الدليلة +)
        if (paywall == null) Billing.refresh()
        Promo.refresh(this)
        Trial.sync(this) { checkGate() }
        Promo.heartbeat(this)
        Integrity.check(this) { runOnUiThread { checkGate() } }
        checkGate()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val pw = paywall
        if (pw != null) {
            if (!pw.back()) moveTaskToBack(true)
            return
        }
        super.onBackPressed()
    }
    override fun onPause() { super.onPause(); mapView.onPause(); soundPool?.autoPause() }
    override fun onStop() { super.onStop(); mapView.onStop() }
    override fun onLowMemory() { super.onLowMemory(); mapView.onLowMemory() }
    override fun onDestroy() {
        super.onDestroy()
        running = false
        tickHandler.removeCallbacksAndMessages(null)
        pendingLocationListener?.let {
            try { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(it) } catch (_: Exception) {}
        }
        soundPool?.release()
        soundPool = null
        flightAnnouncer?.release()
        flightAnnouncer = null
        mapView.onDestroy()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }
}
