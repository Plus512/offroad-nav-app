package com.aldlelah.flightsim

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.location.LocationManager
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

        setupControls()
        ensureLocationPermission()
    }

    private fun onMapReady(map: MapLibreMap) {
        maplibreMap = map
        map.setStyle(Style.Builder().fromJson(MapStyleFactory.styleJson())) {
            map.moveCamera(CameraUpdateFactory.newCameraPosition(controller.toCameraPosition()))

            // We drive the camera ourselves every tick; scroll/rotate/tilt gestures stay on so
            // hovering (speed = 0) still lets the user freely drag the map around and look
            // around, like panning/orbiting in Google Earth's 3D view (synced back into our
            // model each tick via FlightController.syncFrom so programmatic flight resumes
            // smoothly from wherever the user left the map).
            map.uiSettings.isScrollGesturesEnabled = true
            map.uiSettings.isZoomGesturesEnabled = false
            map.uiSettings.isRotateGesturesEnabled = true
            map.uiSettings.isTiltGesturesEnabled = true
            map.uiSettings.isDoubleTapGesturesEnabled = false
            map.uiSettings.isCompassEnabled = false
            map.uiSettings.isLogoEnabled = true
            map.uiSettings.isAttributionEnabled = true

            running = true
            lastTickNanos = System.nanoTime()
            tickHandler.post(tickRunnable)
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
                    controller.altInput != 0 || controller.autopilotActive
                if (flying) {
                    controller.update(dt)
                    map.moveCamera(CameraUpdateFactory.newCameraPosition(controller.toCameraPosition()))
                } else {
                    controller.syncFrom(map.cameraPosition)
                }
                updateHud()
            }
            tickHandler.postDelayed(this, 50L)
        }
    }

    private fun updateHud() {
        txtAlt.text = String.format(Locale.US, "ALT %4.0fm", controller.altitudeM)
        val kmh = controller.speedFrac * 234.0
        txtSpd.text = String.format(Locale.US, "SPD %3.0f km/h", kmh)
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
        val btnMyLocation = findViewById<ImageButton>(R.id.btnMyLocation)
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

        btnMyLocation.setOnClickListener { ensureLocationPermission() }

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
        val provider = when {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
        if (provider == null) {
            txtStatus.text = getString(R.string.location_denied)
            tickHandler.postDelayed({ txtStatus.visibility = View.GONE }, 2500)
            return
        }

        try {
            lm.getLastKnownLocation(provider)?.let { last ->
                controller.instantTravelTo(last.latitude, last.longitude)
                maplibreMap?.let { it.moveCamera(CameraUpdateFactory.newCameraPosition(controller.toCameraPosition())) }
            }
            lm.requestSingleUpdate(provider, object : android.location.LocationListener {
                override fun onLocationChanged(loc: android.location.Location) {
                    controller.instantTravelTo(loc.latitude, loc.longitude)
                    maplibreMap?.let {
                        it.moveCamera(CameraUpdateFactory.newCameraPosition(controller.toCameraPosition()))
                    }
                    txtStatus.visibility = View.GONE
                }
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }, Looper.getMainLooper())
        } catch (_: SecurityException) {
            txtStatus.text = getString(R.string.location_denied)
        }

        tickHandler.postDelayed({ txtStatus.visibility = View.GONE }, 4000)
    }

    // ---- MapView lifecycle forwarding ----
    override fun onStart() { super.onStart(); mapView.onStart() }
    override fun onResume() { super.onResume(); mapView.onResume() }
    override fun onPause() { super.onPause(); mapView.onPause() }
    override fun onStop() { super.onStop(); mapView.onStop() }
    override fun onLowMemory() { super.onLowMemory(); mapView.onLowMemory() }
    override fun onDestroy() {
        super.onDestroy()
        running = false
        tickHandler.removeCallbacksAndMessages(null)
        mapView.onDestroy()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }
}
