package com.example.subwayminipopup.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.location.Location
import android.location.LocationListener
import android.location.Geocoder
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.subwayminipopup.data.BusLeg
import com.example.subwayminipopup.data.MultimodalTrip
import com.example.subwayminipopup.data.PopupSettings
import com.example.subwayminipopup.data.SubwayLeg
import com.example.subwayminipopup.data.TripStorage
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

class SubwayOverlayService : Service(), LifecycleOwner, SavedStateRegistryOwner {

    companion object {
        const val CHANNEL_ID = "subway_mini_popup_pro"
        val activeTripFlow = MutableStateFlow<MultimodalTrip?>(null)
        val settingsFlow = MutableStateFlow(PopupSettings())
        val currentLocationFlow = MutableStateFlow<Location?>(null)
        val lastGpsFixMsFlow = MutableStateFlow(0L)
        val liveSpeedMpsFlow = MutableStateFlow<Float?>(null)
    }

    private data class StationGeo(val lat: Double, val lng: Double, val mps: Double)
    private data class MatchResult(val legIdx: Int, val stopIdx: Int, val progress: Float, val distanceMeters: Float)

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var fusedClient: FusedLocationProviderClient? = null
    private var locationManager: LocationManager? = null
    private var stationGeoMap: Map<String, StationGeo> = emptyMap()
    private val dynamicGeoMap = java.util.concurrent.ConcurrentHashMap<String, StationGeo>()

    private val builtInBusStopGeo: Map<String, StationGeo> = mapOf(
        "제일시장" to StationGeo(37.459265, 126.673197, 8.5),
        "도화IC" to StationGeo(37.461350, 126.668900, 8.5),
        "도화1동행정복지센터" to StationGeo(37.461200, 126.669400, 8.5),
        "도화초·수봉도서관" to StationGeo(37.463100, 126.664800, 8.5),
        "도화초등학교·수봉도서관" to StationGeo(37.463100, 126.664800, 8.5),
        "수봉공원·수봉문화회관입구" to StationGeo(37.464850, 126.660900, 8.5),
        "수봉공원·인천수봉문화회관입구" to StationGeo(37.464850, 126.660900, 8.5),
        "옛시민회관쉼터" to StationGeo(37.458150, 126.676800, 8.5),
        "시민공원역" to StationGeo(37.457350, 126.680650, 8.5),
        "미추홀구청" to StationGeo(37.465173, 126.650636, 8.5),
        "미추홀구청입구" to StationGeo(37.465173, 126.650636, 8.5),
        "인하대후문" to StationGeo(37.451266, 126.655847, 8.5),
        "제물포역" to StationGeo(37.466769, 126.656666, 8.5),
        "주안역북부정류장" to StationGeo(37.465850, 126.679742, 8.5),
        "부평역(북광장)" to StationGeo(37.489950, 126.724506, 8.5),
        "명학역" to StationGeo(37.384653, 126.935433, 8.5),
        "안양역" to StationGeo(37.401592, 126.922874, 8.5),
        "신도림역(중)" to StationGeo(37.508787, 126.891144, 8.5),
        "홍대입구역(중)" to StationGeo(37.556790, 126.923708, 8.5),
        "서울역버스환승센터" to StationGeo(37.555800, 126.972135, 8.5),
        "강남역·강남역사거리" to StationGeo(37.497990, 127.027912, 8.5),
        "역삼세무서(가상정류장)" to StationGeo(37.500622, 127.036456, 8.5),
        "사당역(중)" to StationGeo(37.476538, 126.981544, 8.5),
        "판교역·낙생육교" to StationGeo(37.394761, 127.112217, 8.5)
    )
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private val fusedCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            onFreshLocation(loc)
        }
    }

    private val legacyListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onFreshLocation(location)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private fun onFreshLocation(loc: Location) {
        val prev = currentLocationFlow.value
        // Ignore stale or wildly inaccurate fixes (>1200m) if we already have a recent accurate fix
        if (prev != null && loc.accuracy > 1200f && (System.currentTimeMillis() - lastGpsFixMsFlow.value) < 30_000L) {
            return
        }
        currentLocationFlow.value = loc
        lastGpsFixMsFlow.value = System.currentTimeMillis()
        if (loc.hasSpeed() && loc.speed in 2.5f..36.0f && loc.accuracy <= 65f) {
            val prevSpd = liveSpeedMpsFlow.value
            liveSpeedMpsFlow.value = if (prevSpd == null) loc.speed else (prevSpd * 0.7f + loc.speed * 0.3f)
        }
    }

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        settingsFlow.value = TripStorage.loadSettings(this)
        stationGeoMap = loadStationGeoMap()
        initTts()
        createNotificationChannel()
        startForegroundSafely()
        startLocationUpdates()
        showOverlayIfPermitted()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafely()
        if (overlayView == null) {
            showOverlayIfPermitted()
        }
        startLocationUpdates()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopLocationUpdates()
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null
        overlayView?.let { runCatching { windowManager?.removeView(it) } }
        overlayView = null
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundSafely() {
        val notif = buildNotification("버스·지하철 실시간 위치 안내 실행 중")
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val fgsType = if (hasLocationPermission()) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                }
                startForeground(101, notif, fgsType)
            } else {
                startForeground(101, notif)
            }
        }
    }

    private fun initTts() {
        runCatching {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.KOREAN
                    ttsReady = true
                }
            }
        }
    }

    private fun triggerArrivalAlert(message: String, useTts: Boolean) {
        runCatching {
            val pattern = longArrayOf(0, 180, 120, 220)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator?.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(VIBRATOR_SERVICE) as? Vibrator
                v?.vibrate(VibrationEffect.createWaveform(pattern, -1))
            }
        }
        if (useTts && ttsReady) {
            runCatching {
                tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "smp_arrival_alert")
            }
        }
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun loadStationGeoMap(): Map<String, StationGeo> {
        return runCatching {
            val text = assets.open("stations.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(text)
            val map = HashMap<String, StationGeo>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name", "").trim()
                val lat = o.optDouble("lat", Double.NaN)
                val lng = o.optDouble("lng", Double.NaN)
                val mps = o.optDouble("mps", 12.5).coerceIn(6.0, 25.0)
                if (name.isNotBlank() && !lat.isNaN() && !lng.isNaN()) {
                    map.putIfAbsent(name, StationGeo(lat, lng, mps))
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        if (!hasLocationPermission()) return

        // 1. Primary: Google Play Services FusedLocationProviderClient (GPS + Wi-Fi + Cell)
        runCatching {
            val client = (fusedClient ?: LocationServices.getFusedLocationProviderClient(this)).also {
                fusedClient = it
            }
            client.lastLocation.addOnSuccessListener { loc ->
                if (loc != null) onFreshLocation(loc)
            }
            client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null).addOnSuccessListener { loc ->
                if (loc != null) onFreshLocation(loc)
            }
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1500L)
                .setMinUpdateIntervalMillis(1000L)
                .setMinUpdateDistanceMeters(5f)
                .setWaitForAccurateLocation(false)
                .build()
            client.removeLocationUpdates(fusedCallback)
            client.requestLocationUpdates(request, fusedCallback, Looper.getMainLooper())
        }

        // 2. Backup: Android LocationManager (GPS + Network)
        runCatching {
            val lm = (locationManager ?: (getSystemService(LOCATION_SERVICE) as LocationManager)).also {
                locationManager = it
            }
            val bestLast = listOfNotNull(
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER),
                lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER),
                lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
            ).maxByOrNull { it.time }
            if (bestLast != null && currentLocationFlow.value == null) {
                onFreshLocation(bestLast)
            }
            lm.removeUpdates(legacyListener)
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 10f, legacyListener, Looper.getMainLooper())
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2500L, 15f, legacyListener, Looper.getMainLooper())
            }
        }
    }

    private fun stopLocationUpdates() {
        runCatching { fusedClient?.removeLocationUpdates(fusedCallback) }
        runCatching { locationManager?.removeUpdates(legacyListener) }
    }

    private fun findGeo(stationName: String): StationGeo? {
        val clean = stationName.trim()
        if (clean.isEmpty()) return null
        builtInBusStopGeo[clean]?.let { return it }
        dynamicGeoMap[clean]?.let { return it }
        stationGeoMap[clean]?.let { return it }

        val noParen = clean.substringBefore("(").trim()
        val firstPart = noParen.substringBefore("·").trim()
        val stripped = firstPart
            .removeSuffix("버스환승센터")
            .removeSuffix("북부정류장")
            .removeSuffix("남부정류장")
            .removeSuffix("정류장")
            .removeSuffix("입구")
            .removeSuffix("역")
            .trim()

        builtInBusStopGeo[noParen]?.let { return it }
        builtInBusStopGeo[firstPart]?.let { return it }
        builtInBusStopGeo[stripped]?.let { return it }
        stationGeoMap[noParen]?.let { return it }
        stationGeoMap[firstPart]?.let { return it }
        stationGeoMap[stripped]?.let { return it }
        dynamicGeoMap[stripped]?.let { return it }
        return null
    }

    private fun expandKnownBusStops(trip: MultimodalTrip): MultimodalTrip {
        var changed = false
        val newLegs = trip.legs.map { leg ->
            if (leg is BusLeg && leg.stops.size <= 2) {
                val from = leg.stops.firstOrNull()?.trim().orEmpty()
                val to = leg.stops.lastOrNull()?.trim().orEmpty()
                val routeClean = leg.routeNo.trim().removeSuffix("번")
                val expanded: List<String>? = when {
                    routeClean == "33" && from.contains("제물포") && to.contains("제일시장") ->
                        listOf("제물포역", "수봉공원·수봉문화회관입구", "도화초·수봉도서관", "도화IC", "제일시장")
                    routeClean == "33" && from.contains("제일시장") && to.contains("제물포") ->
                        listOf("제일시장", "도화1동행정복지센터", "도화초·수봉도서관", "수봉공원·수봉문화회관입구", "제물포역")
                    (routeClean == "511" || routeClean == "21" || routeClean == "13" || routeClean == "4") &&
                        from.contains("제물포") && to.contains("제일시장") ->
                        listOf("제물포역", "수봉공원·수봉문화회관입구", "도화초·수봉도서관", "도화IC", "제일시장")
                    (routeClean == "511" || routeClean == "21" || routeClean == "13" || routeClean == "4") &&
                        from.contains("제일시장") && to.contains("제물포") ->
                        listOf("제일시장", "도화1동행정복지센터", "도화초·수봉도서관", "수봉공원·수봉문화회관입구", "제물포역")
                    else -> null
                }
                if (expanded != null) {
                    changed = true
                    leg.copy(stops = expanded)
                } else leg
            } else leg
        }
        return if (changed) trip.copy(legs = newLegs) else trip
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveMissingStopsWithGeocoder(trip: MultimodalTrip): Boolean = withContext(Dispatchers.IO) {
        var resolvedAny = false
        val geocoder = runCatching { Geocoder(this@SubwayOverlayService, Locale.KOREA) }.getOrNull() ?: return@withContext false
        for (leg in trip.legs) {
            for (stop in leg.stopNames) {
                if (findGeo(stop) != null) continue
                val query = if (leg is BusLeg) "${leg.region} $stop 정류장" else "$stop 역"
                runCatching {
                    val list = geocoder.getFromLocationName(query, 1, 36.8, 126.2, 38.2, 127.7)
                    val addr = list?.firstOrNull()
                    if (addr != null) {
                        dynamicGeoMap[stop.trim()] = StationGeo(addr.latitude, addr.longitude, 8.5)
                        resolvedAny = true
                    }
                }
            }
        }
        resolvedAny
    }

    private fun estimateSegmentSeconds(
        curStop: String,
        nextStop: String,
        leg: com.example.subwayminipopup.data.TripLeg?,
        liveSpeedMps: Float? = null
    ): Int {
        val isBus = leg is BusLeg
        val isExpress = leg is SubwayLeg && leg.isExpress
        val g1 = findGeo(curStop)
        val g2 = findGeo(nextStop)
        if (g1 == null || g2 == null) {
            return when {
                isBus -> 150
                isExpress -> 165
                else -> 120
            }
        }
        val out = FloatArray(1)
        Location.distanceBetween(g1.lat, g1.lng, g2.lat, g2.lng, out)
        val distM = out[0].toDouble()
        val baseSpeed = when {
            isBus -> 6.5
            isExpress -> 17.8
            else -> 14.0
        }
        val effectiveSpeed = if (liveSpeedMps != null) {
            val clampedLive = when {
                isBus -> liveSpeedMps.toDouble().coerceIn(3.5, 14.0)
                isExpress -> liveSpeedMps.toDouble().coerceIn(11.0, 25.0)
                else -> liveSpeedMps.toDouble().coerceIn(9.0, 21.0)
            }
            baseSpeed * 0.7 + clampedLive * 0.3
        } else baseSpeed
        val dwellSec = when {
            isBus -> 25.0
            isExpress -> 28.0
            else -> 24.0
        }
        val travelSec = (distM / effectiveSpeed) + dwellSec
        return when {
            isBus -> travelSec.roundToInt().coerceIn(45, 480)
            isExpress -> travelSec.roundToInt().coerceIn(60, 360)
            else -> travelSec.roundToInt().coerceIn(55, 260)
        }
    }

    private fun transferBufferSeconds(fromLeg: com.example.subwayminipopup.data.TripLeg, toLeg: com.example.subwayminipopup.data.TripLeg): Int {
        if (fromLeg is SubwayLeg && toLeg is SubwayLeg) {
            val l1 = fromLeg.line.substringBefore("(").trim()
            val l2 = toLeg.line.substringBefore("(").trim()
            return if (l1 == l2) 120 else 240
        }
        return 240
    }

    private fun computeTotalRemainingSeconds(
        trip: MultimodalTrip,
        curIdx: Int,
        segmentProgress: Float,
        liveSpeedMps: Float?
    ): Int {
        var totalSec = 0
        val curLeg = trip.currentLeg ?: return 60
        val curStops = curLeg.stopNames
        if (curStops.size >= 2) {
            for (i in curIdx until curStops.lastIndex) {
                val segSec = estimateSegmentSeconds(
                    curStops[i],
                    curStops[i + 1],
                    curLeg,
                    if (i == curIdx) liveSpeedMps else null
                )
                totalSec += if (i == curIdx) {
                    ((1f - segmentProgress.coerceIn(0f, 1f)) * segSec).roundToInt()
                } else {
                    segSec
                }
            }
        }
        var prevLeg = curLeg
        for (legIdx in (trip.activeLegIndex + 1) until trip.legs.size) {
            val nextLeg = trip.legs[legIdx]
            totalSec += transferBufferSeconds(prevLeg, nextLeg)
            val stops = nextLeg.stopNames
            if (stops.size >= 2) {
                for (i in 0 until stops.lastIndex) {
                    totalSec += estimateSegmentSeconds(stops[i], stops[i + 1], nextLeg, null)
                }
            } else {
                totalSec += nextLeg.estimatedMinutes * 60
            }
            prevLeg = nextLeg
        }
        return totalSec.coerceAtLeast(30)
    }

    /**
     * Projects the user's real GPS position onto every consecutive segment (S[i] -> S[i+1])
     * in metric coordinates (accounting for cos(lat) longitude scaling) to find the exact
     * active station pair and progress [0f..1f].
     */
    private fun matchLocationToTrip(trip: MultimodalTrip, loc: Location): MatchResult? {
        if (stationGeoMap.isEmpty()) return null
        val latMeters = 111_320.0
        val lngMeters = 111_320.0 * cos(Math.toRadians(loc.latitude))

        var bestMatch: MatchResult? = null
        val distOut = FloatArray(1)

        trip.legs.forEachIndexed { legIdx, leg ->
            val stops = leg.stopNames
            if (stops.size < 2) {
                stops.firstOrNull()?.let { sName ->
                    val g = findGeo(sName) ?: return@let
                    Location.distanceBetween(loc.latitude, loc.longitude, g.lat, g.lng, distOut)
                    val curBest = bestMatch
                    if (curBest == null || distOut[0] < curBest.distanceMeters) {
                        bestMatch = MatchResult(legIdx, 0, 0f, distOut[0])
                    }
                }
                return@forEachIndexed
            }

            for (i in 0 until stops.lastIndex) {
                val gA = findGeo(stops[i])
                val gB = findGeo(stops[i + 1])

                if (gA != null && gB != null) {
                    val ax = 0.0
                    val ay = 0.0
                    val bx = (gB.lng - gA.lng) * lngMeters
                    val by = (gB.lat - gA.lat) * latMeters
                    val px = (loc.longitude - gA.lng) * lngMeters
                    val py = (loc.latitude - gA.lat) * latMeters

                    val abLenSq = bx * bx + by * by
                    val t = if (abLenSq > 1.0) {
                        (((px - ax) * bx + (py - ay) * by) / abLenSq).coerceIn(0.0, 1.0)
                    } else 0.0

                    val projX = ax + t * bx
                    val projY = ay + t * by
                    val perpDist = hypot(px - projX, py - projY).toFloat()

                    // Small tie-breaker bonus for segments closer to the current active leg/stop
                    val continuityPenalty = if (legIdx == trip.activeLegIndex && abs(i - trip.activeStopIndex) <= 1) 0f else 35f
                    val scoreDist = perpDist + continuityPenalty

                    val curBest = bestMatch
                    if (curBest == null || scoreDist < curBest.distanceMeters) {
                        bestMatch = MatchResult(legIdx, i, t.toFloat().coerceIn(0.02f, 0.98f), scoreDist)
                    }
                } else if (gA != null) {
                    Location.distanceBetween(loc.latitude, loc.longitude, gA.lat, gA.lng, distOut)
                    val curBest = bestMatch
                    if (curBest == null || distOut[0] < curBest.distanceMeters) {
                        bestMatch = MatchResult(legIdx, i, 0.05f, distOut[0])
                    }
                }
            }
        }

        val finalMatch = bestMatch ?: return null
        return if (finalMatch.distanceMeters <= 4500f) finalMatch else null
    }

    private fun advanceStop(delta: Int): Boolean {
        val trip = activeTripFlow.value ?: return false
        val leg = trip.currentLeg ?: return false
        val maxStop = (leg.stopNames.size - 1).coerceAtLeast(0)
        val nextStop = trip.activeStopIndex + delta
        return when {
            nextStop in 0..maxStop -> {
                activeTripFlow.value = trip.copy(activeStopIndex = nextStop)
                true
            }
            nextStop > maxStop && trip.activeLegIndex < trip.legs.lastIndex -> {
                activeTripFlow.value = trip.copy(activeLegIndex = trip.activeLegIndex + 1, activeStopIndex = 0)
                true
            }
            nextStop < 0 && trip.activeLegIndex > 0 -> {
                val prevLegIdx = trip.activeLegIndex - 1
                val prevMax = (trip.legs[prevLegIdx].stopNames.size - 1).coerceAtLeast(0)
                activeTripFlow.value = trip.copy(activeLegIndex = prevLegIdx, activeStopIndex = prevMax)
                true
            }
            else -> false
        }
    }

    private fun shortLineBadge(label: String, leg: Any?): String {
        return when (leg) {
            is BusLeg -> leg.routeNo
            is SubwayLeg -> {
                val digits = Regex("""\d+""").find(label)?.value
                digits ?: label.take(2)
            }
            else -> "1"
        }
    }

    private fun showOverlayIfPermitted() {
        if (!android.provider.Settings.canDrawOverlays(this)) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val savedPos = TripStorage.loadPopupPos(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedPos?.first ?: 28
            y = savedPos?.second ?: 140
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val container = object : FrameLayout(this) {
            private var downRawX = 0f
            private var downRawY = 0f
            private var startX = 0
            private var startY = 0
            private var moved = false

            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = ev.rawX
                        downRawY = ev.rawY
                        startX = params.x
                        startY = params.y
                        moved = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = abs(ev.rawX - downRawX)
                        val dy = abs(ev.rawY - downRawY)
                        if (dx > touchSlop || dy > touchSlop) {
                            moved = true
                            return true
                        }
                    }
                }
                return false
            }

            override fun onTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        val dm = resources.displayMetrics
                        val maxX = (dm.widthPixels - width).coerceAtLeast(0)
                        val maxY = (dm.heightPixels - height).coerceAtLeast(0)
                        params.x = (startX + (ev.rawX - downRawX).roundToInt()).coerceIn(0, maxX)
                        params.y = (startY + (ev.rawY - downRawY).roundToInt()).coerceIn(0, maxY)
                        runCatching { windowManager?.updateViewLayout(this, params) }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (moved) {
                            TripStorage.savePopupPos(this@SubwayOverlayService, params.x, params.y)
                        }
                        moved = false
                        return true
                    }
                }
                return super.onTouchEvent(ev)
            }
        }

        container.setViewTreeLifecycleOwner(this@SubwayOverlayService)
        container.setViewTreeSavedStateRegistryOwner(this@SubwayOverlayService)
        val view = ComposeView(this)
        overlayView = container
        container.addView(view)
        view.apply {
            setViewTreeLifecycleOwner(this@SubwayOverlayService)
            setViewTreeSavedStateRegistryOwner(this@SubwayOverlayService)
            setContent {
                val trip by activeTripFlow.collectAsState()
                val settings by settingsFlow.collectAsState()
                val currentLocation by currentLocationFlow.collectAsState()
                val lastGpsFixMs by lastGpsFixMsFlow.collectAsState()
                val liveSpeedMps by liveSpeedMpsFlow.collectAsState()

                var expanded by remember { mutableStateOf(false) }
                var isAutoRunning by remember { mutableStateOf(true) }
                var fastPreview by remember { mutableStateOf(false) }
                var segmentProgress by remember { mutableStateOf(0.05f) }
                var manualOverrideUntilMs by remember { mutableStateOf(0L) }
                var nowTickMs by remember { mutableStateOf(System.currentTimeMillis()) }
                var clockTick by remember { mutableStateOf(0L) }
                var gpsMatched by remember { mutableStateOf(false) }
                var lastAlertedKey by remember { mutableStateOf("") }

                // Live 15-second wall-clock ticker so ETA ("18:13 도착") never goes stale
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(5_000L)
                        clockTick = System.currentTimeMillis()
                    }
                }

                fun syncToGpsLocation(): Boolean {
                    val t = activeTripFlow.value ?: return false
                    val loc = currentLocationFlow.value ?: return false
                    val matched = matchLocationToTrip(t, loc) ?: return false
                    if (t.activeLegIndex != matched.legIdx || t.activeStopIndex != matched.stopIdx) {
                        activeTripFlow.value = t.copy(
                            activeLegIndex = matched.legIdx,
                            activeStopIndex = matched.stopIdx
                        )
                    }
                    segmentProgress = matched.progress
                    gpsMatched = true
                    return true
                }

                // Expand known intermediate bus stops (e.g. 33번 제물포역↔제일시장) & resolve custom stop GPS coords
                LaunchedEffect(trip?.id) {
                    val rawTrip = trip ?: return@LaunchedEffect
                    val expandedTrip = expandKnownBusStops(rawTrip)
                    val expandedChanged = expandedTrip !== rawTrip
                    if (expandedChanged) {
                        activeTripFlow.value = expandedTrip
                    }
                    val added = resolveMissingStopsWithGeocoder(expandedTrip)
                    if ((expandedChanged || added) && !fastPreview && System.currentTimeMillis() >= manualOverrideUntilMs) {
                        syncToGpsLocation()
                    }
                }

                // Auto-sync on every real GPS update (when not in 5-second manual override or fast preview)
                LaunchedEffect(currentLocation, trip?.id, fastPreview) {
                    if (fastPreview) {
                        gpsMatched = false
                        return@LaunchedEffect
                    }
                    if (System.currentTimeMillis() >= manualOverrideUntilMs) {
                        val ok = syncToGpsLocation()
                        if (!ok) gpsMatched = false
                    }
                }

                // 5-second countdown after manual ◀ / ▶ tap -> auto-return to current GPS location
                LaunchedEffect(manualOverrideUntilMs, fastPreview) {
                    if (manualOverrideUntilMs <= 0L) return@LaunchedEffect
                    while (true) {
                        val now = System.currentTimeMillis()
                        nowTickMs = now
                        if (now >= manualOverrideUntilMs) {
                            manualOverrideUntilMs = 0L
                            if (!fastPreview) {
                                syncToGpsLocation()
                            }
                            break
                        }
                        delay(200L)
                    }
                }

                val manualRemainSec = if (manualOverrideUntilMs > nowTickMs) {
                    ceil((manualOverrideUntilMs - nowTickMs) / 1000.0).toInt().coerceIn(1, 5)
                } else 0

                val leg = trip?.currentLeg
                val stops = leg?.stopNames.orEmpty()
                val curIdx = (trip?.activeStopIndex ?: 0).coerceIn(0, (stops.size - 1).coerceAtLeast(0))
                val curName = stops.getOrNull(curIdx) ?: "대기 중"
                val hasNextInLeg = curIdx < stops.lastIndex
                val nextName = if (hasNextInLeg) stops[curIdx + 1] else "하차·환승"
                val afterNextName = if (curIdx + 2 < stops.size) stops[curIdx + 2] else null
                val remainInLeg = (stops.size - 1 - curIdx).coerceAtLeast(0)

                val segmentTotalSec = remember(curName, nextName, fastPreview, leg, liveSpeedMps) {
                    if (fastPreview) 6
                    else estimateSegmentSeconds(curName, nextName, leg, liveSpeedMps)
                }

                // Arrival / transfer alert (vibration + optional Korean TTS)
                LaunchedEffect(trip?.id, trip?.activeLegIndex, curIdx, settings.alertBeforeStops, settings.ttsEnabled) {
                    val t = trip ?: return@LaunchedEffect
                    if (stops.size >= 2 && remainInLeg in 1..settings.alertBeforeStops) {
                        val alertKey = "${t.id}_${t.activeLegIndex}_${stops.last()}"
                        if (lastAlertedKey != alertKey) {
                            lastAlertedKey = alertKey
                            val targetStop = stops.last().removeSuffix("역")
                            val actionWord = if (t.nextLeg != null) "환승" else "하차"
                            triggerArrivalAlert(
                                "잠시 후 ${targetStop}역에서 ${actionWord}합니다.",
                                settings.ttsEnabled
                            )
                        }
                    }
                }

                // Smooth 1-stop progress interpolation & tunnel dead-reckoning
                LaunchedEffect(trip?.id, trip?.activeLegIndex, trip?.activeStopIndex, isAutoRunning, fastPreview, segmentTotalSec) {
                    if (!isAutoRunning || !hasNextInLeg) return@LaunchedEffect
                    val stepMs = 250L
                    val stepDelta = stepMs.toFloat() / (segmentTotalSec * 1000f)
                    while (isAutoRunning && segmentProgress < 1f) {
                        delay(stepMs)
                        val gpsFresh = !fastPreview && gpsMatched && (System.currentTimeMillis() - lastGpsFixMs) < 3500L && manualOverrideUntilMs <= 0L
                        // When GPS is freshly updating every 1.5s, advance gently between fixes; in tunnels or fast preview, advance at full pace
                        val factor = if (gpsFresh) 0.45f else 1.0f
                        segmentProgress = (segmentProgress + stepDelta * factor).coerceAtMost(1f)
                    }
                    if (isAutoRunning && segmentProgress >= 1f) {
                        delay(450L)
                        val moved = advanceStop(1)
                        segmentProgress = if (moved) 0f else 1f
                        if (!moved) isAutoRunning = false
                    }
                }

                val totalRemainStops = remember(trip, curIdx) {
                    val t = trip ?: return@remember 0
                    val curRem = (t.currentLeg?.stopNames?.size?.minus(1)?.minus(curIdx) ?: 0).coerceAtLeast(0)
                    val futureRem = t.legs.drop(t.activeLegIndex + 1).sumOf { (it.stopNames.size - 1).coerceAtLeast(0) }
                    curRem + futureRem
                }

                val totalRemainSeconds = remember(trip, curIdx, segmentProgress, liveSpeedMps) {
                    val t = trip ?: return@remember 60
                    computeTotalRemainingSeconds(t, curIdx, segmentProgress, liveSpeedMps)
                }
                val totalRemainMinutes = ceil(totalRemainSeconds / 60.0).toInt().coerceAtLeast(1)

                val etaClockText = remember(totalRemainSeconds, clockTick) {
                    val etaMillis = System.currentTimeMillis() + totalRemainSeconds * 1000L
                    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(etaMillis))
                }

                val remainSec = ((1f - segmentProgress) * segmentTotalSec).roundToInt().coerceAtLeast(0)
                val remainTimeLabel = when {
                    !hasNextInLeg -> "도착 완료"
                    segmentProgress >= 0.99f -> "${nextName} 도착!"
                    remainSec >= 60 -> "약 ${remainSec / 60}분 ${remainSec % 60}초"
                    else -> "약 ${remainSec}초"
                }

                val legColor = parseHexColor(leg?.colorHex ?: "#2563EB")
                val badgeText = shortLineBadge(leg?.label ?: "1", leg)
                val destClean = (trip?.destLabel ?: "목적지").substringBefore(" (").removeSuffix("역")

                Column(
                    modifier = Modifier
                        .width(if (expanded) 316.dp else 258.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF0F172A).copy(alpha = settings.opacity.coerceIn(0.70f, 0.96f)))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Row 1: Line circle badge + "구로 › 구일" + (+) + (✕)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(legColor),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = badgeText,
                                    color = Color.White,
                                    fontSize = if (badgeText.length > 2) 8.sp else 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1
                                )
                            }
                            Text(
                                text = "$curName › $nextName",
                                color = Color.White,
                                fontSize = (15 * settings.fontScale).sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .clickable { expanded = !expanded },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (expanded) "−" else "+",
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .clickable { stopSelf() },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "✕",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // Row 2: 1-stop progress track (resets cleanly on each station arrival)
                    Canvas(modifier = Modifier.fillMaxWidth().height(12.dp)) {
                        val y = size.height / 2f
                        val startX = 6f
                        val endX = size.width - 6f
                        val span = (endX - startX).coerceAtLeast(1f)
                        val curX = startX + span * (if (hasNextInLeg) segmentProgress else 1f)

                        drawLine(
                            color = Color.White.copy(alpha = 0.22f),
                            start = Offset(startX, y),
                            end = Offset(endX, y),
                            strokeWidth = 7f,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = legColor,
                            start = Offset(startX, y),
                            end = Offset(curX, y),
                            strokeWidth = 7f,
                            cap = StrokeCap.Round
                        )
                        drawCircle(color = Color.White.copy(alpha = 0.35f), radius = 9f, center = Offset(curX, y))
                        drawCircle(color = Color.White, radius = 5.5f, center = Offset(curX, y))
                    }

                    // Row 3: 🎯 제물포 17역 · 18:13 도착
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "🎯 $destClean ${totalRemainStops}역 · $etaClockText 도착",
                            color = Color.White,
                            fontSize = (12.5f * settings.fontScale).sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (manualRemainSec > 0) {
                            Text(
                                text = "${manualRemainSec}s",
                                color = Color(0xFFFBBF24),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            fastPreview -> Color(0xFFA855F7)
                                            gpsMatched -> Color(0xFF34D399)
                                            else -> Color(0xFF64748B)
                                        }
                                    )
                            )
                        }
                    }

                    // Expanded panel when '+' is tapped
                    if (expanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.07f))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "◀",
                                    color = Color(0xFF93C5FD),
                                    fontSize = 14.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.10f))
                                        .clickable {
                                            manualOverrideUntilMs = System.currentTimeMillis() + 5_000L
                                            nowTickMs = System.currentTimeMillis()
                                            segmentProgress = 0f
                                            advanceStop(-1)
                                        }
                                        .padding(horizontal = 10.dp, vertical = 3.dp)
                                )
                                Text(
                                    text = when {
                                        manualRemainSec > 0 -> "수동 · ${manualRemainSec}초 후 현재위치 복귀"
                                        else -> "$remainTimeLabel (${(segmentProgress * 100).roundToInt()}%)"
                                    },
                                    color = if (manualRemainSec > 0) Color(0xFFFBBF24) else Color(0xFF34D399),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "▶",
                                    color = Color(0xFF93C5FD),
                                    fontSize = 14.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.10f))
                                        .clickable {
                                            manualOverrideUntilMs = System.currentTimeMillis() + 5_000L
                                            nowTickMs = System.currentTimeMillis()
                                            segmentProgress = 0f
                                            advanceStop(1)
                                        }
                                        .padding(horizontal = 10.dp, vertical = 3.dp)
                                )
                            }

                            afterNextName?.let { next2 ->
                                Text(
                                    text = "다음 구간: $nextName › $next2",
                                    color = Color(0xFF93C5FD),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            if (leg is SubwayLeg) {
                                Text(
                                    text = "빠른환승 ${leg.transferDoor ?: "3-4"} · 빠른하차 ${leg.quickExitDoor ?: "5-1"}",
                                    color = Color(0xFF34D399),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            trip?.nextLeg?.let { next ->
                                val nextDesc = when (next) {
                                    is BusLeg -> "다음 환승: ${next.routeNo}번 버스 (${next.nextArrivalMinutes}분 후)"
                                    is SubwayLeg -> "다음 환승: ${next.label} (${next.fromStation}역)"
                                }
                                Text(text = nextDesc, color = Color(0xFF60A5FA), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "📍 내 위치",
                                    color = Color(0xFF93C5FD),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.12f))
                                        .clickable {
                                            fastPreview = false
                                            manualOverrideUntilMs = 0L
                                            startLocationUpdates()
                                            syncToGpsLocation()
                                        }
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = if (isAutoRunning) "⏸" else "▶",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color.White.copy(alpha = 0.14f))
                                            .clickable { isAutoRunning = !isAutoRunning }
                                            .padding(horizontal = 7.dp, vertical = 3.dp)
                                    )
                                    Text(
                                        text = if (fastPreview) "모의(빠름)" else "실시간 GPS",
                                        color = if (fastPreview) Color(0xFFFBBF24) else Color(0xFF34D399),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color.White.copy(alpha = 0.14f))
                                            .clickable {
                                                fastPreview = !fastPreview
                                                if (!fastPreview) {
                                                    manualOverrideUntilMs = 0L
                                                    syncToGpsLocation()
                                                }
                                            }
                                            .padding(horizontal = 7.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        runCatching { windowManager?.addView(container, params) }
    }

    private fun parseHexColor(hex: String): Color = runCatching {
        Color(android.graphics.Color.parseColor(hex))
    }.getOrDefault(Color(0xFF2563EB))

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "통합 환승 미니팝업", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SubwayMiniPopup Pro")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setOngoing(true)
            .build()
    }
}
