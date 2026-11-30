package com.aldlelah.flightsim

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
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
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : AppCompatActivity() {

    private lateinit var mapView: MapView
    private var maplibreMap: MapLibreMap? = null

    private lateinit var controller: FlightController
    private val tickHandler = Handler(Looper.getMainLooper())
    private var lastTickNanos = 0L
    private var running = false

    private lateinit var txtAlt: TextView
    private lateinit var txtSpd: TextView
    private lateinit var txtHoverHint: TextView
    private lateinit var txtStatus: TextView
    private lateinit var autopilotBar: View
    private lateinit var txtAutopilot: TextView

    private var searchResults: List<SearchPlace> = emptyList()
    private var autopilotDestinationName: String? = null
    private var isAnimatingTravel = false

    private var userLocationSource: GeoJsonSource? = null
    private var pendingLocationListener: android.location.LocationListener? = null
    private var locationTimeoutRunnable: Runnable? = null

    private lateinit var nightOverlay: View
    private lateinit var nightGlowOverlay: View
    private lateinit var weatherOverlay: WeatherOverlayView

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

        // Start somewhere sensible (central Saudi/Jordan desert belt) until the real GPS
        // fix (or a search) moves us — this keeps the app usable even without location.
        controller = FlightController(startLat = 31.9454, startLon = 35.9284)

        mapView = findViewById(R.id.mapView)
        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync { map -> onMapReady(map) }

        txtAlt = findViewById(R.id.txtAlt)
        txtSpd = findViewById(R.id.txtSpd)
        txtHoverHint = findViewById(R.id.txtHoverHint)
        txtStatus = findViewById(R.id.txtStatus)
        autopilotBar = findViewById(R.id.autopilotBar)
        txtAutopilot = findViewById(R.id.txtAutopilot)
        nightOverlay = findViewById(R.id.nightOverlay)
        nightGlowOverlay = findViewById(R.id.nightGlowOverlay)
        weatherOverlay = findViewById(R.id.weatherOverlay)

        setupControls()
        setupEngineSound()
        maybeShowOnboarding()
        updateNightOverlay()
        updateWeatherOverlay()
        ensureLocationPermission()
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
        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        val mode = prefs.getString("lighting_mode", "auto") ?: "auto"

        val effectiveMode = if (mode == "auto") {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            when {
                hour < 5 || hour >= 20 -> "night"
                (hour in 5..6) || (hour in 18..19) -> "dusk"
                else -> "day"
            }
        } else mode

        when (effectiveMode) {
            "night" -> {
                nightOverlay.setBackgroundColor(0x990E1A33.toInt())
                nightOverlay.visibility = View.VISIBLE
                nightGlowOverlay.visibility = View.VISIBLE
            }
            "dusk" -> {
                nightOverlay.setBackgroundColor(0x3A0E1A33.toInt())
                nightOverlay.visibility = View.VISIBLE
                nightGlowOverlay.visibility = View.GONE
            }
            else -> {
                nightOverlay.visibility = View.GONE
                nightGlowOverlay.visibility = View.GONE
            }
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
        weatherOverlay.visibility = if (mode == WeatherOverlayView.Mode.CLEAR) View.GONE else View.VISIBLE
    }

    // ---- effects/settings dialog: sound on/off + lighting mode + weather ----
    private fun showEffectsDialog() {
        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        val view = layoutInflater.inflate(R.layout.dialog_effects, null)
        val switchSound = view.findViewById<android.widget.Switch>(R.id.switchSound)
        val radioGroup = view.findViewById<android.widget.RadioGroup>(R.id.radioLighting)
        val radioWeather = view.findViewById<android.widget.RadioGroup>(R.id.radioWeather)

        switchSound.isChecked = prefs.getBoolean("sound_enabled", true)

        val currentMode = prefs.getString("lighting_mode", "auto") ?: "auto"
        val checkedId = when (currentMode) {
            "day" -> R.id.radioLightingDay
            "dusk" -> R.id.radioLightingDusk
            "night" -> R.id.radioLightingNight
            else -> R.id.radioLightingAuto
        }
        radioGroup.check(checkedId)

        val currentWeather = prefs.getString("weather_mode", "CLEAR") ?: "CLEAR"
        val checkedWeatherId = when (currentWeather) {
            "WHITE_CLOUDS" -> R.id.radioWeatherWhiteClouds
            "DARK_CLOUDS" -> R.id.radioWeatherDarkClouds
            "RAIN" -> R.id.radioWeatherRain
            "FOG" -> R.id.radioWeatherFog
            else -> R.id.radioWeatherClear
        }
        radioWeather.check(checkedWeatherId)

        AlertDialog.Builder(this)
            .setTitle(R.string.effects_title)
            .setView(view)
            .setPositiveButton(R.string.btn_close) { _, _ ->
                prefs.edit().putBoolean("sound_enabled", switchSound.isChecked).apply()
                val newMode = when (radioGroup.checkedRadioButtonId) {
                    R.id.radioLightingDay -> "day"
                    R.id.radioLightingDusk -> "dusk"
                    R.id.radioLightingNight -> "night"
                    else -> "auto"
                }
                prefs.edit().putString("lighting_mode", newMode).apply()
                val newWeather = when (radioWeather.checkedRadioButtonId) {
                    R.id.radioWeatherWhiteClouds -> "WHITE_CLOUDS"
                    R.id.radioWeatherDarkClouds -> "DARK_CLOUDS"
                    R.id.radioWeatherRain -> "RAIN"
                    R.id.radioWeatherFog -> "FOG"
                    else -> "CLEAR"
                }
                prefs.edit().putString("weather_mode", newWeather).apply()
                updateNightOverlay()
                updateWeatherOverlay()
                updateEngineSound()
            }
            .show()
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
        val speedFrac = if (controller.autopilotActive) 0.55f else controller.speedFrac
        val volume = (0.12f + speedFrac * 0.75f).coerceIn(0f, 1f)
        val rate = (0.75f + speedFrac * 0.85f).coerceIn(0.5f, 2.0f)
        pool.setVolume(engineStreamId, volume, volume)
        pool.setRate(engineStreamId, rate)
    }

    private fun onMapReady(map: MapLibreMap) {
        maplibreMap = map
        map.setStyle(Style.Builder().fromJson(MapStyleFactory.styleJson())) { style ->
            map.moveCamera(CameraUpdateFactory.newCameraPosition(controller.toCameraPosition()))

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
        val landmark = Landmarks.nearestWithin(lat, lon, radiusKm, ::haversineKm) ?: return

        val alreadyFavorite = FavoritesStore.contains(this, landmark.lat, landmark.lon)
        val builder = AlertDialog.Builder(this)
            .setTitle(landmark.name)
            .setMessage(landmark.description)
            .setNegativeButton(R.string.btn_close, null)
        if (!alreadyFavorite) {
            builder.setPositiveButton(R.string.btn_add_favorite) { _, _ ->
                FavoritesStore.add(this, FavoritePlace(landmark.name, landmark.lat, landmark.lon))
                Toast.makeText(this, R.string.saved_to_favorites, Toast.LENGTH_SHORT).show()
            }
        }
        builder.show()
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
                    controller.altInput != 0 || controller.autopilotActive
                if (flying) {
                    controller.update(dt)
                    map.moveCamera(CameraUpdateFactory.newCameraPosition(controller.toCameraPosition()))
                } else {
                    controller.syncFrom(map.cameraPosition)
                }
                updateHud()
                updateEngineSound()
            }
            tickHandler.postDelayed(this, 50L)
        }
    }

    private fun updateHud() {
        txtAlt.text = String.format(Locale.US, "ALT %4.0fm", controller.altitudeM)
        val kmh = controller.lastEffectiveSpeedMps * 3.6
        txtSpd.text = String.format(Locale.US, "SPD %3.0f", kmh)
        txtHoverHint.visibility = if (controller.speedFrac <= 0.001f && !controller.autopilotActive)
            View.VISIBLE else View.INVISIBLE

        if (controller.autopilotActive) {
            autopilotBar.visibility = View.VISIBLE
            val distKm = (controller.distanceToAutopilotTargetMeters() ?: 0.0) / 1000.0
            val name = autopilotDestinationName
            txtAutopilot.text = if (name != null)
                String.format(Locale.US, "%s · %.1f كم", name, distKm)
            else
                String.format(Locale.US, "%.1f كم", distKm)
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
        val seekSpeed = findViewById<SeekBar>(R.id.seekSpeed)
        val btnSearch = findViewById<ImageButton>(R.id.btnSearch)
        val btnFavorites = findViewById<ImageButton>(R.id.btnFavorites)
        val btnMyLocation = findViewById<ImageButton>(R.id.btnMyLocation)
        val btnEffects = findViewById<ImageButton>(R.id.btnEffects)
        val btnExit = findViewById<ImageButton>(R.id.btnExit)
        val btnCancelAutopilot = findViewById<Button>(R.id.btnCancelAutopilot)

        attachHoldSigned(btnLeft, -1)
        attachHoldSigned(btnRight, +1)
        attachHoldSigned(btnDown, -1) { controller.altInput = it }
        attachHoldSigned(btnUp, +1) { controller.altInput = it }

        seekSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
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

        btnExit.setOnClickListener { finishAffinity() }

        btnCancelAutopilot.setOnClickListener {
            controller.cancelAutopilot()
            autopilotDestinationName = null
            autopilotBar.visibility = View.GONE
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

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setNegativeButton(R.string.dialog_cancel, null)
            .create()

        fun runSearch() {
            val q = editQuery.text.toString().trim()
            if (q.isEmpty()) return
            progress.visibility = View.VISIBLE
            txtMsg.visibility = View.GONE
            NominatimClient.search(
                query = q,
                onResult = { places ->
                    progress.visibility = View.GONE
                    searchResults = places
                    adapter.clear()
                    adapter.addAll(places.map { it.displayName })
                    adapter.notifyDataSetChanged()
                    if (places.isEmpty()) {
                        txtMsg.text = getString(R.string.search_no_results)
                        txtMsg.visibility = View.VISIBLE
                    }
                },
                onError = {
                    progress.visibility = View.GONE
                    txtMsg.text = getString(R.string.search_error)
                    txtMsg.visibility = View.VISIBLE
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

    private fun showFavoritesDialog() {
        val favorites = FavoritesStore.list(this)
        if (favorites.isEmpty()) {
            Toast.makeText(this, R.string.favorites_empty, Toast.LENGTH_LONG).show()
            return
        }

        val view = layoutInflater.inflate(R.layout.dialog_search, null)
        view.findViewById<View>(R.id.progressSearch).visibility = View.GONE
        val editQuery = view.findViewById<EditText>(R.id.editQuery)
        editQuery.visibility = View.GONE
        val listResults = view.findViewById<ListView>(R.id.listResults)

        val adapter = ArrayAdapter(this, R.layout.item_search_result, favorites.map { it.name })
        listResults.adapter = adapter

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.favorites_title)
            .setView(view)
            .setNegativeButton(R.string.dialog_cancel, null)
            .create()

        listResults.setOnItemClickListener { _, _, position, _ ->
            val fav = favorites.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            showTravelChoiceDialog(SearchPlace(fav.name, fav.lat, fav.lon))
        }

        listResults.setOnItemLongClickListener { _, _, position, _ ->
            val fav = favorites.getOrNull(position) ?: return@setOnItemLongClickListener true
            AlertDialog.Builder(this)
                .setTitle(R.string.remove_favorite_title)
                .setMessage(fav.name)
                .setPositiveButton(R.string.btn_remove) { _, _ ->
                    FavoritesStore.remove(this, fav)
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.dialog_cancel, null)
                .show()
            true
        }

        dialog.show()
    }

    private fun showTravelChoiceDialog(place: SearchPlace) {
        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_travel_title)
            .setMessage(place.displayName)
            .setPositiveButton(R.string.dialog_travel_instant) { _, _ ->
                animateInstantTravelTo(place)
            }
            .setNeutralButton(R.string.dialog_travel_autopilot) { _, _ ->
                autopilotDestinationName = place.displayName
                controller.startAutopilot(place.lat, place.lon) {
                    // Arrived: nothing extra needed, controller already switched to hover.
                    autopilotDestinationName = null
                }
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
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
        }

        try {
            // Jump to whichever cached fix is freshest right away, so the map responds instantly...
            var best: android.location.Location? = null
            for (p in providers) {
                val loc = lm.getLastKnownLocation(p)
                if (loc != null && (best == null || loc.time > best!!.time)) best = loc
            }
            best?.let { jumpTo(it.latitude, it.longitude) }

            // ...then refine with a live fix from whichever provider (GPS or network) answers first.
            val listener = object : android.location.LocationListener {
                override fun onLocationChanged(loc: android.location.Location) {
                    lm.removeUpdates(this)
                    pendingLocationListener = null
                    locationTimeoutRunnable?.let { tickHandler.removeCallbacks(it) }
                    jumpTo(loc.latitude, loc.longitude)
                    txtStatus.visibility = View.GONE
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
    override fun onResume() { super.onResume(); mapView.onResume(); soundPool?.autoResume(); updateNightOverlay() }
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
        mapView.onDestroy()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }
}
