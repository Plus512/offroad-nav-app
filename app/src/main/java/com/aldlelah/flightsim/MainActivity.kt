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
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.util.Locale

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

    private var searchResults: List<SearchPlace> = emptyList()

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

        setupControls()
        ensureLocationPermission()
    }

    private fun onMapReady(map: MapLibreMap) {
        maplibreMap = map
        map.setStyle(Style.Builder().fromJson(MapStyleFactory.styleJson())) {
            map.moveCamera(CameraUpdateFactory.newCameraPosition(controller.toCameraPosition()))

            // We drive the camera ourselves every tick; only rotate/tilt gestures stay on,
            // so hovering (speed = 0) still lets the user free-look by dragging, like the
            // "stop and orbit" behaviour in Google Earth's 3D view.
            map.uiSettings.isScrollGesturesEnabled = false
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
            if (map != null) {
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
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControls() {
        val btnLeft = findViewById<Button>(R.id.btnTurnLeft)
        val btnRight = findViewById<Button>(R.id.btnTurnRight)
        val btnUp = findViewById<Button>(R.id.btnAltUp)
        val btnDown = findViewById<Button>(R.id.btnAltDown)
        val seekSpeed = findViewById<SeekBar>(R.id.seekSpeed)
        val btnSearch = findViewById<ImageButton>(R.id.btnSearch)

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
                controller.instantTravelTo(place.lat, place.lon)
            }
            .setNeutralButton(R.string.dialog_travel_autopilot) { _, _ ->
                controller.startAutopilot(place.lat, place.lon) {
                    // Arrived: nothing extra needed, controller already switched to hover.
                }
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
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
