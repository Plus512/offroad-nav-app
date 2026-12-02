package com.aldlelah.flightsim

import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Drives the "flight camera": a crash-free arcade model with no collision detection —
 * only soft altitude limits. Speed/turn/altitude are driven by held buttons or a slider;
 * position integrates forward along the current bearing every tick.
 */
class FlightController(
    startLat: Double,
    startLon: Double,
    startAltitudeM: Double = 1200.0,
    startBearingDeg: Float = 0f
) {
    var lat: Double = startLat
        private set
    var lon: Double = startLon
        private set
    var bearingDeg: Float = startBearingDeg
        private set
    var altitudeM: Double = startAltitudeM
        private set

    /** 0f..1f, set directly from the speed slider. */
    var speedFrac: Float = 0f

    // بطلب سليم: «أنواع طائرات متعددة» — يضبطهما MainActivity حسب النوع المختار (مروحية/نفاثة/
    // منطاد/افتراضي). 1.0 يعني السلوك الافتراضي الحالي تماماً دون أي تغيير.
    var maxSpeedScale: Double = 1.0
    var turnRateScale: Double = 1.0

    // بطلب سليم: «تأثير رياح فعلي أثناء الطيران اليدوي» — تُفعَّل من MainActivity فقط عند
    // اختيار وضع "غيوم داكنة" الجوي. انجراف جانبي خفيف يُضاف فقط أثناء التحليق الفعلي للأمام
    // (speedFrac > 0)، وليس أثناء التحويم الساكن أو الطيران الآلي أو المدار — حتى يبقى
    // التحويم ثابتاً 100% كما هو دائماً بغض النظر عن حالة الطقس.
    var windDriftActive: Boolean = false

    /** -1, 0 or +1 while a turn button is held. */
    var turnInput: Int = 0

    /** -1, 0 or +1 while an altitude button is held. */
    var altInput: Int = 0

    var autopilotActive: Boolean = false
        private set
    private var autopilotTargetLat = 0.0
    private var autopilotTargetLon = 0.0
    private var onAutopilotArrived: (() -> Unit)? = null
    // ارتفاع مخصّص لهذه الرحلة الآلية فقط (يستخدمه «جولة عالمية» للتحليق على ارتفاع أقرب/أبعد
    // حسب المحطة) — إن تُرك null يسلك كما كان دائماً: يقترب تدريجياً من CRUISE_ALTITUDE_M.
    private var autopilotCruiseAltitudeOverrideM: Double? = null

    fun startAutopilot(targetLat: Double, targetLon: Double, cruiseAltitudeOverrideM: Double? = null, onArrived: () -> Unit) {
        // بطلب سليم: كان بدء طيار آلي جديد أثناء استمرار تحويم سابق (مثلاً خلال ثواني التحويم
        // التلقائي بعد وصول رحلة سابقة مباشرة) يُتجاهَل فعلياً، لأن update() يُعطي الأولوية
        // لحالة التحويم (orbitActive) قبل فحص الطيار الآلي — فتبقى الطائرة عالقة في التحويم
        // القديم حتى ينتهي توقيته الخاص، ثم تنطلق الرحلة الجديدة دفعة واحدة بصورة مفاجئة.
        // إلغاء أي تحويم نشِط هنا مباشرة يضمن أن الرحلة الجديدة تبدأ فوراً كما يُتوقع.
        orbitActive = false
        autopilotTargetLat = targetLat
        autopilotTargetLon = targetLon
        autopilotCruiseAltitudeOverrideM = cruiseAltitudeOverrideM
        onAutopilotArrived = onArrived
        autopilotActive = true
    }

    fun cancelAutopilot() {
        autopilotActive = false
    }

    /** Remaining straight-line distance to the current autopilot destination, or null if idle. */
    fun distanceToAutopilotTargetMeters(): Double? {
        if (!autopilotActive) return null
        return distanceMeters(lat, lon, autopilotTargetLat, autopilotTargetLon)
    }

    fun instantTravelTo(targetLat: Double, targetLon: Double) {
        autopilotActive = false
        orbitActive = false
        lat = targetLat
        lon = targetLon
        altitudeM = CRUISE_ALTITUDE_M
        manualZoomOverride = null
    }

    // ---- "cinematic" mode: the camera orbits a fixed point instead of being flown manually,
    // for filming/screenshotting a landmark from every angle without having to steer. ----
    var orbitActive: Boolean = false
        private set
    private var orbitCenterLat = 0.0
    private var orbitCenterLon = 0.0
    private var orbitAngleDeg = 0.0
    // ارتفاع مدار مخصّص (يستخدمه «جولة عالمية» لعرض الموقع كاملاً من فوق قبل الاقتراب) — إن
    // تُرك null يسلك كالسابق تماماً: الثابت الافتراضي ORBIT_ALTITUDE_M.
    private var orbitAltitudeOverrideM: Double? = null
    // نصف قطر مدار مخصّص (بالأمتار) — يستخدمه «جولة عالمية» لتضييق الدائرة حول معلم صغير
    // (مبنى/نصب) بدل الثابت الافتراضي الواسع ORBIT_RADIUS_M المناسب لمواقع كبيرة. إن تُرك
    // null يسلك كالسابق تماماً.
    private var orbitRadiusOverrideM: Double? = null
    // "تقريب أثناء الدوران": إن حُدّدت قيم نهاية (End) + مدة الانتقال، يضيّق المدار تدريجياً
    // (ارتفاعاً ونصف قطر) من القيمة الابتدائية إلى القيمة النهائية خلال تلك المدة، بينما
    // الكاميرا لا تتوقف عن الدوران الدائري حول البؤرة طوال الوقت — تُستخدم في «جولة عالمية»
    // لإظهار الموقع كاملاً من فوق أولاً ثم الاقتراب التدريجي منه بنفس الحركة الدائرية.
    private var orbitAltitudeEndM: Double? = null
    private var orbitRadiusEndM: Double? = null
    private var orbitZoomDurationSec: Double? = null
    private var orbitElapsedSec: Double = 0.0

    fun startOrbit(
        centerLat: Double,
        centerLon: Double,
        altitudeOverrideM: Double? = null,
        radiusOverrideM: Double? = null,
        altitudeEndM: Double? = null,
        radiusEndM: Double? = null,
        zoomDurationSeconds: Double? = null
    ) {
        autopilotActive = false
        orbitCenterLat = centerLat
        orbitCenterLon = centerLon
        orbitAltitudeOverrideM = altitudeOverrideM
        orbitRadiusOverrideM = radiusOverrideM
        orbitAltitudeEndM = altitudeEndM
        orbitRadiusEndM = radiusEndM
        orbitZoomDurationSec = zoomDurationSeconds
        orbitElapsedSec = 0.0
        // Start from whichever angle we're already roughly at, so the camera doesn't jump.
        orbitAngleDeg = bearingTo(centerLat, centerLon, lat, lon)
        orbitActive = true
    }

    /** مدة الدورة الكاملة الواحدة (360°) حول المركز بالثواني، عند سرعة الدوران الحالية —
     *  يستخدمها «جولة عالمية» لمعرفة متى تنتهي جولة واحدة وتنتقل للمرحلة التالية. */
    fun orbitFullRotationSeconds(): Double = 360.0 / ORBIT_ANGULAR_SPEED_DEG_PER_SEC

    fun cancelOrbit() {
        orbitActive = false
    }

    private fun updateOrbit(dtSeconds: Double) {
        orbitAngleDeg = (orbitAngleDeg + ORBIT_ANGULAR_SPEED_DEG_PER_SEC * dtSeconds) % 360.0
        orbitElapsedSec += dtSeconds
        val zoomDur = orbitZoomDurationSec
        val zoomFrac = if (zoomDur != null && zoomDur > 0.0) (orbitElapsedSec / zoomDur).coerceIn(0.0, 1.0) else null
        val rad = Math.toRadians(orbitAngleDeg)
        val radiusStart = orbitRadiusOverrideM ?: ORBIT_RADIUS_M
        val radiusM = if (zoomFrac != null && orbitRadiusEndM != null) {
            radiusStart + (orbitRadiusEndM!! - radiusStart) * zoomFrac
        } else radiusStart
        val dLat = (radiusM * cos(rad)) / EARTH_RADIUS_M
        val cosLat = cos(Math.toRadians(orbitCenterLat)).coerceAtLeast(0.01)
        val dLon = (radiusM * sin(rad)) / (EARTH_RADIUS_M * cosLat)
        lat = orbitCenterLat + Math.toDegrees(dLat)
        lon = orbitCenterLon + Math.toDegrees(dLon)
        val altitudeStart = orbitAltitudeOverrideM ?: ORBIT_ALTITUDE_M
        altitudeM = if (zoomFrac != null && orbitAltitudeEndM != null) {
            altitudeStart + (orbitAltitudeEndM!! - altitudeStart) * zoomFrac
        } else altitudeStart
        // Always face the center point being orbited, like a camera crane shot.
        bearingDeg = bearingTo(lat, lon, orbitCenterLat, orbitCenterLon).toFloat()
        lastEffectiveSpeedMps = 0.0
    }

    /** The actual ground speed (m/s) applied on the most recent [update] tick, manual or autopilot. */
    var lastEffectiveSpeedMps: Double = 0.0
        private set

    /** Advances the simulation by [dtSeconds]. Call at a steady tick (e.g. every 50ms). */
    fun update(dtSeconds: Double) {
        // Resume altitude-driven zoom the moment any real flight control is used again —
        // see manualZoomOverride below for why this is cleared here specifically.
        manualZoomOverride = null
        if (orbitActive) {
            // بطلب سليم: أزرار الارتفاع/الانخفاض كانت تتوقف تماماً أثناء التحويم (⊙ التحويم)،
            // لأن updateOrbit() كانت تفرض الارتفاع من orbitAltitudeOverrideM في كل إطار (دون
            // أي علاقة بـ altInput) ثم يعود update() فوراً دون الوصول لكتلة altInput أصلاً.
            // الحل: عند الضغط على زر الارتفاع/الانخفاض أثناء تحويم حرّ (بدون تقريب سينمائي
            // نشِط حالياً عبر orbitAltitudeEndM)، نُعدِّل orbitAltitudeOverrideM نفسه تدريجياً
            // بنفس معدل الصعود/الهبوط المستخدم في الطيران اليدوي العادي، فتُطبَّق القيمة
            // الجديدة فوراً في updateOrbit() أدناه.
            if (altInput != 0 && orbitAltitudeEndM == null) {
                val currentOrbitAlt = orbitAltitudeOverrideM ?: ORBIT_ALTITUDE_M
                orbitAltitudeOverrideM = (currentOrbitAlt +
                    CLIMB_RATE_M_PER_SEC * altitudeSpeedScale() * altInput * dtSeconds)
                    .coerceIn(MIN_ALTITUDE_M, MAX_ALTITUDE_M)
            }
            updateOrbit(dtSeconds)
            return
        }
        if (autopilotActive) {
            updateAutopilot(dtSeconds)
            return
        }

        if (turnInput != 0) {
            bearingDeg = normalizeDeg(
                (bearingDeg + TURN_RATE_DEG_PER_SEC * turnRateScale * turnInput * dtSeconds).toFloat()
            )
        }
        if (altInput != 0) {
            // Same altitude-proportional scaling as ground speed: a fixed climb rate in m/s
            // feels slower and slower the higher you go (more altitude range, same visual
            // zoom change per meter), so scale it up with altitude to keep response snappy
            // at any height.
            altitudeM = (altitudeM + CLIMB_RATE_M_PER_SEC * altitudeSpeedScale() * altInput * dtSeconds)
                .coerceIn(MIN_ALTITUDE_M, MAX_ALTITUDE_M)
        }
        if (speedFrac > 0f) {
            val speedMps = speedFrac * MAX_SPEED_MPS * maxSpeedScale * altitudeSpeedScale()
            lastEffectiveSpeedMps = speedMps
            moveForward(speedMps * dtSeconds)
            if (windDriftActive) applyWindDrift(dtSeconds)
        } else {
            lastEffectiveSpeedMps = 0.0
        }
    }

    /**
     * At a higher altitude the map is more zoomed out (more ground is visible per screen), so
     * the same real speed in m/s would visually look much slower. Scale speed with altitude
     * (relative to the altitude the base speed was tuned for) so flying feels equally brisk at
     * any altitude instead of crawling once you climb.
     */
    private fun altitudeSpeedScale(): Double =
        (altitudeM / SPEED_REFERENCE_ALTITUDE_M).coerceIn(0.35, 8.0)

    private fun updateAutopilot(dtSeconds: Double) {
        val distRemaining = distanceMeters(lat, lon, autopilotTargetLat, autopilotTargetLon)
        if (distRemaining < ARRIVAL_RADIUS_M) {
            lat = autopilotTargetLat
            lon = autopilotTargetLon
            autopilotActive = false
            onAutopilotArrived?.invoke()
            onAutopilotArrived = null
            return
        }

        val desiredBearing = bearingTo(lat, lon, autopilotTargetLat, autopilotTargetLon)
        bearingDeg = turnToward(bearingDeg, desiredBearing, TURN_RATE_DEG_PER_SEC * turnRateScale * 1.5 * dtSeconds)

        // Ease altitude toward cruise height (أو الارتفاع المخصَّص لهذه الرحلة، إن وُجد).
        val targetAlt = autopilotCruiseAltitudeOverrideM ?: CRUISE_ALTITUDE_M
        altitudeM += (targetAlt - altitudeM) * min(1.0, dtSeconds * 0.5)

        // The user controls autopilot speed with the SAME speed slider as manual flight (not a
        // fixed automatic speed) — per سليم's feedback, a fixed very-high autopilot speed felt
        // "جنونية" (insane) with no way to slow down to actually look at an area, while a fixed
        // low speed made a long trip take forever. speedFrac=0 still floors at
        // AUTOPILOT_MIN_SPEED_MPS rather than fully stopping, so autopilot always makes some
        // progress even if the user never touches the slider; dragging it up lets them blow
        // through a stretch they don't care about, exactly like normal (non-autopilot) flight.
        val autopilotTargetSpeed = AUTOPILOT_MIN_SPEED_MPS +
            (AUTOPILOT_MAX_SPEED_MPS - AUTOPILOT_MIN_SPEED_MPS) * speedFrac
        val speedMps = autopilotTargetSpeed * maxSpeedScale * altitudeSpeedScale() *
            min(1.0, distRemaining / 300.0 + 0.25)
        lastEffectiveSpeedMps = speedMps
        moveForward(speedMps * dtSeconds)
    }

    /** انجراف جانبي ثابت (عمودي على اتجاه الطيران الحالي) بسرعة WIND_DRIFT_MPS — محاكاة بسيطة
     *  لتأثير رياح جانبية خفيفة أثناء التحليق اليدوي الفعلي فقط. */
    private fun applyWindDrift(dtSeconds: Double) {
        val crossBearingRad = Math.toRadians((bearingDeg + 90f).toDouble())
        val windDistanceM = WIND_DRIFT_MPS * dtSeconds
        val dLat = (windDistanceM * cos(crossBearingRad)) / EARTH_RADIUS_M
        val cosLat = cos(Math.toRadians(lat)).coerceAtLeast(0.01)
        val dLon = (windDistanceM * sin(crossBearingRad)) / (EARTH_RADIUS_M * cosLat)
        lat += Math.toDegrees(dLat)
        lon += Math.toDegrees(dLon)
    }

    private fun moveForward(distanceM: Double) {
        if (distanceM <= 0.0) return
        val bearingRad = Math.toRadians(bearingDeg.toDouble())
        val dLat = (distanceM * cos(bearingRad)) / EARTH_RADIUS_M
        val cosLat = cos(Math.toRadians(lat)).coerceAtLeast(0.01)
        val dLon = (distanceM * sin(bearingRad)) / (EARTH_RADIUS_M * cosLat)
        lat += Math.toDegrees(dLat)
        lon += Math.toDegrees(dLon)
    }

    /**
     * Rough "feels right" mapping from altitude to a MapLibre zoom level. Capped at
     * [MAX_ZOOM] rather than the raw ~20.5 the formula would allow: beyond that, the Esri
     * satellite imagery frequently has no real resolution left for the area (especially
     * remote/desert regions) and the view just goes blank instead of showing a closer photo.
     */
    fun zoomForAltitude(): Double {
        val z = 21.0 - (ln(altitudeM / 8.0) / ln(2.0))
        return z.coerceIn(2.0, MAX_ZOOM)
    }

    /** The zoom level that would correspond to an arbitrary altitude (used for camera animations). */
    fun zoomForAltitudeValue(altitude: Double): Double {
        val z = 21.0 - (ln(altitude / 8.0) / ln(2.0))
        return z.coerceIn(2.0, MAX_ZOOM)
    }

    fun tiltDeg(): Double = if (speedFrac > 0.02f || autopilotActive || orbitActive) 66.0 else tiltBeforeHover

    /**
     * Camera tilt remembered from the last gesture-driven hover look, synced via [syncFrom].
     * Starts angled (not a flat top-down view) so the app opens in a 3D perspective by default,
     * matching the requested "Google Earth style" look; the user can still flatten it by dragging.
     */
    var tiltBeforeHover: Double = 62.0
        private set

    /**
     * A zoom level the user set manually by pinching while hovering, overriding the normal
     * altitude-driven zoom until real flight controls (speed/turn/altitude) are used again —
     * see [syncFrom] and the reset in [update]. Lets pinch-to-zoom actually "stick" instead of
     * being silently overwritten by zoomForAltitude() on the very next tick.
     */
    var manualZoomOverride: Double? = null
        private set

    fun toCameraPosition(): CameraPosition = CameraPosition.Builder()
        .target(LatLng(lat, lon))
        .zoom(manualZoomOverride ?: zoomForAltitude())
        .bearing(bearingDeg.toDouble())
        .tilt(tiltDeg())
        .build()

    /**
     * Keeps our model in sync while the user free-looks or pans by dragging (hover mode) —
     * also pulls lat/lon from the camera target so a dragged/panned map position "sticks"
     * instead of snapping back on the next tick, and remembers any manual pinch-zoom the same
     * way (see [manualZoomOverride]).
     */
    fun syncFrom(position: CameraPosition) {
        position.target?.let {
            // بطلب سليم: كان تصفّح الخريطة بتصغير/تكبير بعيد (مثلاً للوصول لموقع يبعد 1000كم
            // بقصد اختياره كوجهة فقط) "ينقل" موقع الطائرة الحقيقي إلى هناك بصمت في كل إطار —
            // فإذا اختار "طيار آلي" بعدها كانت المسافة المحسوبة شبه صفر (لأن الطائرة صارت
            // "هناك" فعلياً حسب هذا المنطق)، بدل أن تُحسب من موقعه الحقيقي كما يريد. القفزات
            // الصغيرة أثناء التحويم (نظرة قريبة حول نفس المكان بالسحب) تبقى تُحدِّث الموقع
            // كالمعتاد؛ أي قفزة أبعد من هذه العتبة تُعامَل كتصفح خريطة بحت لا كتحريك فعلي
            // للطائرة، فلا تُسجَّل — الكاميرا المرئية على الشاشة تبقى حرة التنقل كما هي
            // دائماً، فقط موقع الطائرة الداخلي هو ما لا يتبعها في هذه الحالة.
            val movedKm = distanceMeters(lat, lon, it.latitude, it.longitude) / 1000.0
            if (movedKm <= CAMERA_BROWSE_DETACH_KM) {
                lat = it.latitude
                lon = it.longitude
            }
        }
        bearingDeg = normalizeDeg(position.bearing.toFloat())
        tiltBeforeHover = position.tilt
        manualZoomOverride = position.zoom
    }

    companion object {
        private const val EARTH_RADIUS_M = 6_371_000.0
        // Doubled again after repeated "still too slow" feedback — remember this is further
        // scaled by altitudeSpeedScale() (×0.35 up to ×8 depending on current altitude), so
        // the actual top speed felt in-flight varies a lot with altitude.
        private const val MAX_SPEED_MPS = 130.0
        // Autopilot speed is now user-controlled by the same speed slider as manual flight (see
        // updateAutopilot()), between these two bounds, rather than one fixed automatic value —
        // a fixed 2500 m/s felt "insane" with no way to slow down, per سليم's feedback. MAX
        // keeps the "blow through a boring stretch fast" ability a fixed high autopilot speed
        // was originally meant to give (2000km ÷ 300s ÷ altitudeSpeedScale(2.667) ≈ 2500); MIN
        // is a modest floor so autopilot still makes steady progress even at slider position 0.
        private const val AUTOPILOT_MIN_SPEED_MPS = 60.0
        private const val AUTOPILOT_MAX_SPEED_MPS = 2500.0
        private const val TURN_RATE_DEG_PER_SEC = 45.0
        private const val CLIMB_RATE_M_PER_SEC = 70.0
        // Keeps altitude from dropping into "blank imagery" territory — see MAX_ZOOM below.
        private const val MIN_ALTITUDE_M = 180.0
        // The closest zoom we ever ask the camera for. Esri's satellite imagery commonly
        // has no real resolution beyond this in remote/desert areas, so going closer just
        // shows a blank/grey tile instead of a closer photo — this is the practical ceiling.
        private const val MAX_ZOOM = 16.5
        const val MAX_ALTITUDE_M = 8000.0
        const val CRUISE_ALTITUDE_M = 1200.0
        private const val ARRIVAL_RADIUS_M = 120.0
        // "Cinematic" orbit mode: circles a fixed point once roughly every 70 seconds, at a
        // closer/lower vantage than normal cruise so the orbited landmark reads clearly.
        private const val ORBIT_ANGULAR_SPEED_DEG_PER_SEC = 360.0 / 70.0
        private const val ORBIT_RADIUS_M = 900.0
        private const val ORBIT_ALTITUDE_M = 550.0
        // The altitude the base speed constants were originally tuned to feel right at (the old
        // 450m cruise altitude), used to scale speed so climbing doesn't make flight feel slower.
        private const val SPEED_REFERENCE_ALTITUDE_M = 450.0
        // "تأثير رياح فعلي" — انجراف جانبي خفيف أثناء الطيران اليدوي في وضع "غيوم داكنة" فقط.
        private const val WIND_DRIFT_MPS = 4.0
        // أقصى مسافة (كم) تُعتبر فيها قفزة الكاميرا أثناء التحويم "تحريكاً فعلياً للطائرة" —
        // انظر syncFrom() أعلاه. 100كم أكبر بكثير من أي نظرة قريبة معقولة حول موقعك، وأصغر
        // بكثير من أي تصفّح لموقع بعيد يُراد اختياره كوجهة فقط.
        private const val CAMERA_BROWSE_DETACH_KM = 100.0

        private fun normalizeDeg(deg: Float): Float {
            var d = deg % 360f
            if (d < 0f) d += 360f
            return d
        }

        private fun turnToward(current: Float, target: Double, maxStep: Double): Float {
            var diff = (target - current + 540.0) % 360.0 - 180.0
            if (diff > maxStep) diff = maxStep
            if (diff < -maxStep) diff = -maxStep
            return normalizeDeg((current + diff).toFloat())
        }

        private fun bearingTo(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val phi1 = Math.toRadians(lat1)
            val phi2 = Math.toRadians(lat2)
            val dLambda = Math.toRadians(lon2 - lon1)
            val y = sin(dLambda) * cos(phi2)
            val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
            val deg = Math.toDegrees(Math.atan2(y, x))
            return (deg + 360.0) % 360.0
        }

        private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val phi1 = Math.toRadians(lat1)
            val phi2 = Math.toRadians(lat2)
            val dPhi = Math.toRadians(lat2 - lat1)
            val dLambda = Math.toRadians(lon2 - lon1)
            val a = sin(dPhi / 2).let { it * it } +
                cos(phi1) * cos(phi2) * sin(dLambda / 2).let { it * it }
            val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(max(0.0, 1 - a)))
            return EARTH_RADIUS_M * c
        }
    }
}
