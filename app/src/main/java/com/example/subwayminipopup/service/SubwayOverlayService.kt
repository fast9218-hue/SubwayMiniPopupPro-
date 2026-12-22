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
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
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
import com.example.subwayminipopup.bus.BusApiFixed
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
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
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
        const val ALERT_CHANNEL_ID = "subway_mini_popup_alert_high"
        private const val DEFAULT_BUS_API_KEY = "44f23dddebf40a941542b97fcc3a4ebecc9a8f413dc7bc74c019e1fe732399b3"
        private const val DEFAULT_SUBWAY_API_KEY = "4c417753516661733433764f416444"
        val activeTripFlow = MutableStateFlow<MultimodalTrip?>(null)
        val settingsFlow = MutableStateFlow(PopupSettings())
        val currentLocationFlow = MutableStateFlow<Location?>(null)
        val lastGpsFixMsFlow = MutableStateFlow(0L)
        val lastMovedMsFlow = MutableStateFlow(0L)
        val liveSpeedMpsFlow = MutableStateFlow<Float?>(null)
        val livePaceFactorFlow = MutableStateFlow(1.0f)
        val liveDelaySecondsFlow = MutableStateFlow(0)
        val liveNextTransferSecFlow = MutableStateFlow<Int?>(null)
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
    private val busStopNodeMap = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    private val lastGoodSubwayBanner = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()

    private val builtInBusStopGeo: Map<String, StationGeo> = mapOf(
        "제일시장" to StationGeo(37.459265, 126.673197, 8.5),
        "도화IC" to StationGeo(37.461350, 126.668900, 8.5),
        "도화1동행정복지센터" to StationGeo(37.460800, 126.670900, 8.5),
        "도화초·수봉도서관" to StationGeo(37.464241, 126.665600, 8.5),
        "도화초등학교·수봉도서관" to StationGeo(37.464241, 126.665600, 8.5),
        "수봉공원·수봉문화회관입구" to StationGeo(37.466114, 126.662405, 8.5),
        "수봉공원·인천수봉문화회관입구" to StationGeo(37.466114, 126.662405, 8.5),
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
    private var pendingTtsMessage: String? = null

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

    private var movementAnchorLoc: Location? = null
    private var paceTripId: String = ""
    private var reachedTransferKey: String = ""
    private var paceLegIdx: Int = -1
    private var paceStopIdx: Int = -1
    private var paceStopEnterMs: Long = 0L
    private var paceStopEnterProgress: Float = 0f

    private fun updateGpsPaceCalibration(trip: MultimodalTrip, matched: MatchResult) {
        val now = System.currentTimeMillis()
        val leg = trip.legs.getOrNull(matched.legIdx) ?: return
        val stops = leg.stopNames
        if (trip.id != paceTripId || matched.legIdx != paceLegIdx || paceStopIdx < 0) {
            paceTripId = trip.id
            paceLegIdx = matched.legIdx
            paceStopIdx = matched.stopIdx
            paceStopEnterMs = now
            paceStopEnterProgress = matched.progress
            livePaceFactorFlow.value = 1.0f
            liveDelaySecondsFlow.value = 0
            return
        }

        if (matched.stopIdx > paceStopIdx && stops.size >= 2) {
            val actualSec = ((now - paceStopEnterMs) / 1000.0).toFloat()
            var expectedSec = 0f
            for (i in paceStopIdx until matched.stopIdx.coerceAtMost(stops.lastIndex)) {
                val base = estimateSegmentSeconds(stops[i], stops[i + 1], leg, null).toFloat()
                expectedSec += if (i == paceStopIdx) base * (1f - paceStopEnterProgress.coerceIn(0f, 0.9f)) else base
            }
            if (matched.stopIdx < stops.lastIndex) {
                val curBase = estimateSegmentSeconds(stops[matched.stopIdx], stops[matched.stopIdx + 1], leg, null).toFloat()
                expectedSec += curBase * matched.progress.coerceIn(0f, 0.95f)
            }
            if (actualSec in 20f..1800f && expectedSec >= 20f) {
                val observedRatio = (actualSec / expectedSec).coerceIn(0.65f, 1.85f)
                livePaceFactorFlow.value = (livePaceFactorFlow.value * 0.55f + observedRatio * 0.45f).coerceIn(0.75f, 1.65f)
            }
            paceStopIdx = matched.stopIdx
            paceStopEnterMs = now
            paceStopEnterProgress = matched.progress
            liveDelaySecondsFlow.value = 0
        } else if (matched.stopIdx == paceStopIdx && matched.stopIdx < stops.lastIndex) {
            val elapsedSec = ((now - paceStopEnterMs) / 1000.0).toFloat()
            val deltaProg = (matched.progress - paceStopEnterProgress).coerceAtLeast(0f)
            if (elapsedSec >= 25f) {
                val segExpected = estimateSegmentSeconds(stops[matched.stopIdx], stops[matched.stopIdx + 1], leg, null).toFloat() * livePaceFactorFlow.value
                val expectedForProg = segExpected * deltaProg
                if (deltaProg >= 0.22f && expectedForProg >= 15f) {
                    val midRatio = (elapsedSec / expectedForProg).coerceIn(0.75f, 1.65f)
                    livePaceFactorFlow.value = (livePaceFactorFlow.value * 0.92f + midRatio * 0.08f).coerceIn(0.75f, 1.65f)
                }
                val extraDelay = (elapsedSec - expectedForProg - 15f).roundToInt().coerceIn(0, 600)
                liveDelaySecondsFlow.value = extraDelay
            }
        }
    }

    private fun onFreshLocation(loc: Location) {
        val now = System.currentTimeMillis()
        val prev = currentLocationFlow.value
        // Ignore stale or wildly inaccurate fixes (>1200m) if we already have a recent accurate fix
        if (prev != null && loc.accuracy > 1200f && (now - lastGpsFixMsFlow.value) < 30_000L) {
            return
        }
        val anchor = movementAnchorLoc
        if (anchor == null) {
            movementAnchorLoc = loc
        } else {
            val movedDist = anchor.distanceTo(loc)
            val threshold = maxOf(15f, loc.accuracy * 0.6f)
            if (movedDist >= threshold) {
                movementAnchorLoc = loc
                lastMovedMsFlow.value = now
            }
        }
        currentLocationFlow.value = loc
        lastGpsFixMsFlow.value = now
        if (loc.hasSpeed() && loc.accuracy <= 65f) {
            when {
                loc.speed in 2.0f..36.0f -> {
                    val prevSpd = liveSpeedMpsFlow.value
                    liveSpeedMpsFlow.value = if (prevSpd == null || prevSpd < 1.5f) loc.speed else (prevSpd * 0.7f + loc.speed * 0.3f)
                    lastMovedMsFlow.value = now
                }
                loc.speed < 1.2f -> {
                    liveSpeedMpsFlow.value = 0f
                }
            }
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
            tts = TextToSpeech(applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    runCatching {
                        val engine = tts ?: return@runCatching
                        val res = engine.setLanguage(Locale.KOREAN)
                        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                            engine.setLanguage(Locale.getDefault())
                        }
                        engine.setSpeechRate(1.0f)
                        engine.setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        ttsReady = true
                        pendingTtsMessage?.let { queued ->
                            pendingTtsMessage = null
                            speakKorean(queued)
                        }
                    }
                }
            }
        }
    }

    private fun speakKorean(message: String) {
        if (message.isBlank()) return
        if (!ttsReady || tts == null) {
            pendingTtsMessage = message
            if (tts == null) initTts()
            return
        }
        runCatching {
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            tts?.speak(message, TextToSpeech.QUEUE_FLUSH, params, "smp_${System.currentTimeMillis()}")
        }
    }

    private fun triggerArrivalAlert(message: String, useTts: Boolean, title: String = "하차·환승 알람") {
        // 1. Strong 3-pulse vibration with ALARM usage (not suppressed during games/apps on Samsung One UI)
        runCatching {
            val pattern = longArrayOf(0, 320, 150, 320, 150, 420)
            val effect = VibrationEffect.createWaveform(pattern, -1)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val vm = getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                val attrs = android.os.VibrationAttributes.Builder()
                    .setUsage(android.os.VibrationAttributes.USAGE_ALARM)
                    .build()
                vm?.defaultVibrator?.vibrate(effect, attrs)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                @Suppress("DEPRECATION")
                val audioAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                @Suppress("DEPRECATION")
                vm?.defaultVibrator?.vibrate(effect, audioAttrs)
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(VIBRATOR_SERVICE) as? Vibrator
                v?.vibrate(effect)
            }
        }
        // 2. Short audible chime even when TTS is muted or game BGM is playing
        runCatching {
            val uri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
            val ringtone = android.media.RingtoneManager.getRingtone(applicationContext, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ringtone?.audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            }
            ringtone?.play()
        }
        // 3. High-importance heads-up notification
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            val alertNotif = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setVibrate(longArrayOf(0, 320, 150, 320, 150, 420))
                .build()
            nm?.notify(202, alertNotif)
        }
        if (useTts) {
            speakKorean(message)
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

    private fun formatElapsedKorean(elapsedMs: Long): String {
        val totalSec = (elapsedMs / 1000L).coerceAtLeast(1L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return when {
            hours > 0L && mins > 0L -> "${hours}시간 ${mins}분"
            hours > 0L -> "${hours}시간"
            mins > 0L && secs > 0L -> "${mins}분 ${secs}초"
            mins > 0L -> "${mins}분"
            else -> "${secs}초"
        }
    }

    private fun exitAppCompletely() {
        stopLocationUpdates()
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null
        overlayView?.let { runCatching { windowManager?.removeView(it) } }
        overlayView = null
        activeTripFlow.value = null
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        stopSelf()
        android.os.Handler(Looper.getMainLooper()).postDelayed({
            runCatching {
                val am = getSystemService(ACTIVITY_SERVICE) as? android.app.ActivityManager
                am?.appTasks?.forEach { task -> runCatching { task.finishAndRemoveTask() } }
            }
            android.os.Process.killProcess(android.os.Process.myPid())
        }, 120L)
    }

    private fun normalizeStopKey(name: String): String {
        return name.trim()
            .replace(".", "·")
            .replace(" ", "")
            .substringBefore("(")
            .trim()
    }

    private fun findGeo(stationName: String): StationGeo? {
        val clean = stationName.trim()
        if (clean.isEmpty()) return null
        val normKey = normalizeStopKey(clean)
        dynamicGeoMap[clean]?.let { return it }
        dynamicGeoMap[normKey]?.let { return it }
        builtInBusStopGeo[clean]?.let { return it }
        builtInBusStopGeo[normKey]?.let { return it }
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

    private fun defaultCityCodeForRegion(region: String): String = when {
        region.contains("인천") -> "23"
        region.contains("서울") -> "11"
        region.contains("경기") -> "31040"
        region.contains("부산") -> "21"
        region.contains("대구") -> "22"
        region.contains("광주") -> "24"
        region.contains("대전") -> "25"
        region.contains("울산") -> "26"
        else -> "23"
    }

    private fun stopNamesRoughlyMatch(tagoName: String, targetName: String): Boolean {
        val a = normalizeStopKey(tagoName).removeSuffix("정류장").removeSuffix("입구").removeSuffix("역")
        val b = normalizeStopKey(targetName).removeSuffix("정류장").removeSuffix("입구").removeSuffix("역")
        if (a.isEmpty() || b.isEmpty()) return false
        return a == b || a.contains(b) || b.contains(a)
    }

    private suspend fun resolveBusLegsWithTago(
        trip: MultimodalTrip,
        loc: Location?
    ): MultimodalTrip = withContext(Dispatchers.IO) {
        val busKey = getSharedPreferences("smp_pro_trips", MODE_PRIVATE)
            .getString("bus_api_key", "")?.trim().orEmpty().ifBlank { DEFAULT_BUS_API_KEY }
        if (busKey.isEmpty()) return@withContext trip

        var detectedCityCode = ""
        if (loc != null) {
            val tagoNearby = BusApiFixed.fetchNearbyBusStops(busKey, loc.latitude, loc.longitude)
            val nearby = tagoNearby.ifEmpty { BusApiFixed.fetchSeoulNearbyStops(busKey, loc.latitude, loc.longitude) }
            for (st in nearby) {
                if (detectedCityCode.isEmpty() && st.cityCode.isNotBlank()) {
                    detectedCityCode = st.cityCode
                }
                val geo = StationGeo(st.lat, st.lng, 8.5)
                dynamicGeoMap[st.name] = geo
                dynamicGeoMap[normalizeStopKey(st.name)] = geo
                if (st.cityCode.isNotBlank() && st.nodeId.isNotBlank()) {
                    busStopNodeMap[st.name] = st.cityCode to st.nodeId
                    busStopNodeMap[normalizeStopKey(st.name)] = st.cityCode to st.nodeId
                }
            }
        }

        var changed = false
        val updatedLegs = trip.legs.map { leg ->
            if (leg !is BusLeg) return@map leg
            val cityCode = detectedCityCode.ifBlank { defaultCityCodeForRegion(leg.region) }
            val isSeoulRoute = cityCode == "11" || leg.region.contains("서울")
            val routeStops = if (isSeoulRoute) {
                BusApiFixed.fetchSeoulBusRouteStops(busKey, leg.routeNo)
                    .ifEmpty { BusApiFixed.fetchBusRouteStops(busKey, cityCode, leg.routeNo) }
            } else {
                BusApiFixed.fetchBusRouteStops(busKey, cityCode, leg.routeNo)
                    .ifEmpty { BusApiFixed.fetchSeoulBusRouteStops(busKey, leg.routeNo) }
            }
            if (routeStops.isEmpty()) return@map leg

            for (rs in routeStops) {
                val geo = StationGeo(rs.lat, rs.lng, 8.5)
                dynamicGeoMap[rs.name] = geo
                dynamicGeoMap[normalizeStopKey(rs.name)] = geo
                if (rs.nodeId.isNotBlank()) {
                    busStopNodeMap[rs.name] = cityCode to rs.nodeId
                    busStopNodeMap[normalizeStopKey(rs.name)] = cityCode to rs.nodeId
                }
            }

            val startIndices = routeStops.indices.filter { stopNamesRoughlyMatch(routeStops[it].name, leg.boardStopName) }
            val endIndices = routeStops.indices.filter { stopNamesRoughlyMatch(routeStops[it].name, leg.alightStopName) }
            var bestPair: Pair<Int, Int>? = null
            for (sIdx in startIndices) {
                for (eIdx in endIndices) {
                    if (eIdx > sIdx) {
                        val span = eIdx - sIdx
                        if (bestPair == null || span < (bestPair.second - bestPair.first)) {
                            bestPair = sIdx to eIdx
                        }
                    }
                }
            }

            if (bestPair != null && (bestPair.second - bestPair.first) in 1..40) {
                val sliced = routeStops.subList(bestPair.first, bestPair.second + 1)
                val newNames = sliced.map { it.name }
                val newBoardNodeId = sliced.first().nodeId.ifBlank { leg.boardStopId }
                changed = true
                leg.copy(
                    stops = newNames,
                    boardStopId = newBoardNodeId
                )
            } else {
                val firstBoard = startIndices.firstOrNull()?.let { routeStops[it] }
                if (firstBoard != null && firstBoard.nodeId.isNotBlank() && firstBoard.nodeId != leg.boardStopId) {
                    changed = true
                    leg.copy(boardStopId = firstBoard.nodeId)
                } else {
                    leg
                }
            }
        }
        if (changed) trip.copy(legs = updatedLegs) else trip
    }

    private suspend fun fetchLiveBusBanner(leg: BusLeg, isNextTransfer: Boolean = false): String = withContext(Dispatchers.IO) {
        val busKey = getSharedPreferences("smp_pro_trips", MODE_PRIVATE)
            .getString("bus_api_key", "")?.trim().orEmpty().ifBlank { DEFAULT_BUS_API_KEY }
        if (busKey.isEmpty()) {
            return@withContext "🚌 ${leg.routeNo}번 약 ${leg.nextArrivalMinutes}분 후"
        }

        val normName = normalizeStopKey(leg.boardStopName)
        var pair = busStopNodeMap[leg.boardStopName] ?: busStopNodeMap[normName]
        if (pair == null && leg.boardStopId.isNotBlank() && !leg.boardStopId.startsWith("BS_")) {
            pair = defaultCityCodeForRegion(leg.region) to leg.boardStopId
        }
        if (pair == null) {
            val g = findGeo(leg.boardStopName)
            if (g != null) {
                val nearby = if (leg.region.contains("서울")) {
                    BusApiFixed.fetchSeoulNearbyStops(busKey, g.lat, g.lng)
                        .ifEmpty { BusApiFixed.fetchNearbyBusStops(busKey, g.lat, g.lng) }
                } else {
                    BusApiFixed.fetchNearbyBusStops(busKey, g.lat, g.lng)
                        .ifEmpty { BusApiFixed.fetchSeoulNearbyStops(busKey, g.lat, g.lng) }
                }
                val matched = nearby.firstOrNull { stopNamesRoughlyMatch(it.name, leg.boardStopName) }
                    ?: nearby.firstOrNull()
                if (matched != null && matched.cityCode.isNotBlank() && matched.nodeId.isNotBlank()) {
                    pair = matched.cityCode to matched.nodeId
                    busStopNodeMap[leg.boardStopName] = pair
                    busStopNodeMap[normName] = pair
                }
            }
        }

        if (pair == null) {
            return@withContext "🚌 ${leg.routeNo}번 약 ${leg.nextArrivalMinutes}분 후"
        }

        val arrivals = if (pair.first == "11" || pair.second.startsWith("SEOUL:")) {
            BusApiFixed.fetchSeoulBusArrivals(busKey, pair.second, leg.routeNo)
        } else {
            BusApiFixed.fetchTagoArrivals(busKey, pair.first, pair.second, leg.routeNo)
        }
        if (arrivals.isEmpty()) {
            return@withContext "🚌 ${leg.routeNo}번 도착정보 대기 · 약 ${leg.nextArrivalMinutes}분"
        }

        if (isNextTransfer) {
            arrivals.firstOrNull()?.predictSeconds?.let { sec ->
                if (sec in 0..2400) liveNextTransferSecFlow.value = sec
            }
        }
        val formatted = arrivals.take(2).mapIndexed { idx, arr ->
            when {
                arr.predictSeconds <= 70 -> "곧 도착"
                idx == 0 -> "${arr.predictMinutes}분 후 도착"
                else -> "${arr.predictMinutes}분 후"
            }
        }.joinToString(" · ")
        "🚌 ${leg.routeNo}번 $formatted"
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
                isBus -> 185
                isExpress -> 225
                else -> 165
            }
        }
        val out = FloatArray(1)
        Location.distanceBetween(g1.lat, g1.lng, g2.lat, g2.lng, out)
        // Actual road/rail distance is longer than straight-line distance (curves, signals, intersections)
        val detourFactor = if (isBus) 1.25 else 1.12
        val distM = out[0].toDouble() * detourFactor
        val baseSpeed = when {
            isBus -> 5.2
            isExpress -> 16.0
            else -> 14.2
        }
        val effectiveSpeed = if (liveSpeedMps != null && liveSpeedMps >= 2.5f) {
            val clampedLive = when {
                isBus -> liveSpeedMps.toDouble().coerceIn(3.0, 9.5)
                isExpress -> liveSpeedMps.toDouble().coerceIn(11.0, 21.0)
                else -> liveSpeedMps.toDouble().coerceIn(9.5, 18.0)
            }
            baseSpeed * 0.85 + clampedLive * 0.15
        } else baseSpeed
        // Per-stop dwell + acceleration/deceleration + bus traffic signal overhead
        val dwellSec = when {
            isBus -> 38.0
            isExpress -> 38.0
            else -> 34.0
        }
        val travelSec = (distM / effectiveSpeed) + dwellSec
        return when {
            isBus -> travelSec.roundToInt().coerceIn(60, 540)
            isExpress -> travelSec.roundToInt().coerceIn(75, 420)
            else -> travelSec.roundToInt().coerceIn(70, 320)
        }
    }

    private fun transferBufferSeconds(fromLeg: com.example.subwayminipopup.data.TripLeg, toLeg: com.example.subwayminipopup.data.TripLeg): Int {
        // Includes realistic platform/stop walk + average next train/bus waiting time
        if (fromLeg is SubwayLeg && toLeg is SubwayLeg) {
            val l1 = fromLeg.line.substringBefore("(").trim()
            val l2 = toLeg.line.substringBefore("(").trim()
            return if (l1 == l2) 330 else 390
        }
        return 330
    }

    private fun computeTotalRemainingSeconds(
        trip: MultimodalTrip,
        curIdx: Int,
        segmentProgress: Float,
        liveSpeedMps: Float?,
        paceFactor: Float = 1.0f,
        extraDelaySec: Int = 0,
        liveNextTransferSec: Int? = null
    ): Int {
        var totalSec = 0
        val curLeg = trip.currentLeg ?: return 60
        val curStops = curLeg.stopNames
        val clampedPace = paceFactor.coerceIn(0.75f, 1.65f)
        val remainStopsInCurLeg = (curStops.lastIndex - curIdx).coerceAtLeast(0)
        if (curStops.size >= 2) {
            for (i in curIdx until curStops.lastIndex) {
                val baseSec = estimateSegmentSeconds(
                    curStops[i],
                    curStops[i + 1],
                    curLeg,
                    if (i == curIdx) liveSpeedMps else null
                )
                val segSec = (baseSec * clampedPace).roundToInt()
                totalSec += if (i == curIdx) {
                    ((1f - segmentProgress.coerceIn(0f, 1f)) * segSec).roundToInt() + extraDelaySec.coerceIn(0, 600)
                } else {
                    segSec
                }
            }
        }
        var prevLeg = curLeg
        for (legIdx in (trip.activeLegIndex + 1) until trip.legs.size) {
            val nextLeg = trip.legs[legIdx]
            val isImmediateTransfer = legIdx == trip.activeLegIndex + 1
            if (isImmediateTransfer && remainStopsInCurLeg <= 2 && liveNextTransferSec != null) {
                val walkSec = if (prevLeg is SubwayLeg && nextLeg is SubwayLeg) 150 else 180
                totalSec += (walkSec + liveNextTransferSec).coerceIn(120, 1200)
            } else {
                totalSec += transferBufferSeconds(prevLeg, nextLeg)
            }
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
    private fun subwayIdMatchesLine(subwayId: String, legLine: String): Boolean {
        val clean = legLine.substringBefore("(").trim()
        val mapped = when (subwayId) {
            "1001" -> "1호선"
            "1002" -> "2호선"
            "1003" -> "3호선"
            "1004" -> "4호선"
            "1005" -> "5호선"
            "1006" -> "6호선"
            "1007" -> "7호선"
            "1008" -> "8호선"
            "1009" -> "9호선"
            "1063" -> "경의중앙"
            "1065" -> "공항철도"
            "1067" -> "경춘선"
            "1075" -> "수인분당"
            "1077" -> "신분당"
            "1092" -> "우이신설"
            "1093" -> "서해선"
            "1081" -> "경강선"
            "1032" -> "GTX-A"
            else -> ""
        }
        return mapped.isEmpty() || clean.contains(mapped) || mapped.contains(clean)
    }

    private fun isTrainHeadingMyDirection(
        trainLineNm: String,
        bstatnNm: String,
        fromStation: String,
        targetLeg: SubwayLeg
    ): Boolean {
        val upcoming = targetLeg.stations.dropWhile { it.removeSuffix("역") != fromStation.removeSuffix("역") }.drop(1)
        val checkList = if (upcoming.isNotEmpty()) upcoming else listOf(targetLeg.toStation)
        // Tier 1: Direct match against upcoming stations in trainLineNm (e.g. "용산급행 - 주안방면")
        if (checkList.any { st ->
                val s = st.removeSuffix("역")
                s.isNotEmpty() && (trainLineNm.contains(s) || bstatnNm.contains(s))
            }) {
            return true
        }
        // Tier 2: Compass dot-product using stations.json coordinates
        val gFrom = findGeo(fromStation) ?: return true
        val gTo = findGeo(checkList.firstOrNull() ?: targetLeg.toStation) ?: findGeo(targetLeg.toStation) ?: return true
        val myDx = gTo.lng - gFrom.lng
        val myDy = gTo.lat - gFrom.lat

        val dirPart = trainLineNm.substringAfter("-", "").replace("방면", "").trim()
        val gTrainDir = (if (dirPart.isNotEmpty()) findGeo(dirPart) else null) ?: findGeo(bstatnNm)
        if (gTrainDir != null) {
            val trDx = gTrainDir.lng - gFrom.lng
            val trDy = gTrainDir.lat - gFrom.lat
            val dot = myDx * trDx + myDy * trDy
            return dot > 0.0
        }
        return true
    }

    private suspend fun fetchDirectedSubwayBanner(
        stationName: String,
        targetLeg: SubwayLeg,
        isNextTransfer: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val cleanSt = stationName.trim().removeSuffix("역")
        val encodedSt = runCatching { URLEncoder.encode(cleanSt, "UTF-8") }.getOrDefault(cleanSt)
        val customKey = getSharedPreferences("smp_pro_trips", MODE_PRIVATE)
            .getString("subway_api_key", "")?.trim().orEmpty().ifBlank { DEFAULT_SUBWAY_API_KEY }

        fun queryOnce(apiKey: String, limit: Int): Pair<JSONObject?, String?> = runCatching {
            val url = "http://swopenapi.seoul.go.kr/api/subway/$apiKey/json/realtimeStationArrival/0/$limit/$encodedSt"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                requestMethod = "GET"
            }
            val httpCode = conn.responseCode
            val body = (if (httpCode in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            if (httpCode !in 200..299) return@runCatching Pair(null, "서버 HTTP $httpCode")
            val json = JSONObject(body)
            if (json.has("realtimeArrivalList")) {
                Pair(json, null)
            } else {
                val apiCode = json.optString("code", json.optJSONObject("errorMessage")?.optString("code", "") ?: "")
                val reason = when {
                    apiCode.contains("337") -> "일일 API 한도 초과(1000회)"
                    apiCode.contains("200") -> "접근 중인 열차 없음"
                    apiCode.contains("290") -> "지하철 인증키 확인 필요"
                    else -> "응답 대기 · ↻ 재시도"
                }
                Pair(null, reason)
            }
        }.getOrElse { Pair(null, "네트워크 지연 · ↻ 재시도") }

        var lastReason: String? = null
        var root: JSONObject? = null
        if (customKey.isNotEmpty()) {
            val encKey = runCatching { URLEncoder.encode(customKey, "UTF-8") }.getOrDefault(customKey)
            val (r1, e1) = queryOnce(encKey, 15)
            root = r1
            lastReason = e1
            if (root == null && (e1?.contains("지연") == true || e1?.contains("HTTP") == true)) {
                val (r2, e2) = queryOnce(encKey, 15)
                root = r2
                lastReason = e2
            }
        }
        if (root == null && lastReason?.contains("열차 없음") != true) {
            val (rs, es) = queryOnce("sample", 5)
            if (rs != null) root = rs else if (lastReason == null) lastReason = es
        }

        val cacheKey = "${cleanSt}_${targetLeg.line}_${targetLeg.toStation}"
        val arr = root?.optJSONArray("realtimeArrivalList")
        if (arr == null) {
            val cached = lastGoodSubwayBanner[cacheKey]
            val nowMs = System.currentTimeMillis()
            if (cached != null && (nowMs - cached.first) < 90_000L && lastReason?.contains("한도") != true) {
                return@withContext cached.second
            }
            return@withContext lastReason ?: "도착 정보 조회 대기 중"
        }

        data class Hit(val label: String, val sec: Int, val isExp: Boolean)
        val directedHits = ArrayList<Hit>()
        val fallbackHits = ArrayList<Hit>()

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val subwayId = o.optString("subwayId", "")
            if (!subwayIdMatchesLine(subwayId, targetLeg.line)) continue
            val trainLineNm = o.optString("trainLineNm", "")
            val bstatnNm = o.optString("bstatnNm", "")
            val arvlMsg2 = o.optString("arvlMsg2", "").trim()
            val arvlMsg3 = o.optString("arvlMsg3", "").trim()
            val secs = o.optString("barvlDt", "0").toIntOrNull() ?: 0
            val status = o.optString("btrainSttus", "")
            val isExp = status.contains("급행") || status.contains("특급") || trainLineNm.contains("급행")
            val heading = trainLineNm.substringBefore(" -").trim().ifBlank { bstatnNm.ifBlank { "열차" } }

            val stopsAwayMatch = Regex("""\[?(\d+)\]?\s*번째\s*전역""").find(arvlMsg2)
            val minsMatch = Regex("""(\d+)\s*분""").find(arvlMsg2)
            val isHereNow = (arvlMsg2.contains("진입") || arvlMsg2.contains("도착")) && !arvlMsg2.contains("전역")
            val estSec: Int? = when {
                isHereNow -> 0
                secs > 0 -> secs
                arvlMsg2.contains("전역 출발") -> 90
                arvlMsg2.contains("전역 도착") || arvlMsg2.contains("전역 진입") -> 130
                minsMatch != null -> (minsMatch.groupValues[1].toIntOrNull() ?: 1) * 60
                stopsAwayMatch != null -> {
                    val stopsAway = (stopsAwayMatch.groupValues[1].toIntOrNull() ?: 1).coerceIn(1, 25)
                    val gCur = findGeo(arvlMsg3)
                    val gTarget = findGeo(cleanSt)
                    if (gCur != null && gTarget != null) {
                        val dOut = FloatArray(1)
                        Location.distanceBetween(gCur.lat, gCur.lng, gTarget.lat, gTarget.lng, dOut)
                        val spd = if (isExp) 16.0 else 14.2
                        val dwell = if (isExp) 38.0 else 34.0
                        ((dOut[0].toDouble() * 1.12 / spd) + stopsAway * dwell).roundToInt().coerceIn(60, 3600)
                    } else {
                        stopsAway * (if (isExp) 145 else 135)
                    }
                }
                else -> {
                    val gCur = findGeo(arvlMsg3)
                    val gTarget = findGeo(cleanSt)
                    if (gCur != null && gTarget != null) {
                        val dOut = FloatArray(1)
                        Location.distanceBetween(gCur.lat, gCur.lng, gTarget.lat, gTarget.lng, dOut)
                        if (dOut[0] < 150f) 0
                        else ((dOut[0].toDouble() * 1.12 / (if (isExp) 16.0 else 14.2)) + 60.0).roundToInt().coerceIn(60, 3600)
                    } else null
                }
            }

            val shortEta = when {
                estSec == null -> "운행중"
                estSec <= 60 -> "곧 도착"
                else -> "${ceil(estSec / 60.0).toInt()}분 후 도착"
            }
            val sortSec = estSec ?: 99999
            val expPrefix = if (isExp) "⚡" else ""
            val hit = Hit("$expPrefix$heading $shortEta", sortSec, isExp)
            if (isTrainHeadingMyDirection(trainLineNm, bstatnNm, cleanSt, targetLeg)) {
                directedHits.add(hit)
            } else {
                fallbackHits.add(hit)
            }
        }

        val chosen = (if (directedHits.isNotEmpty()) directedHits else fallbackHits)
            .sortedWith(compareBy<Hit> { if (targetLeg.isExpress && !it.isExp) 1 else 0 }.thenBy { it.sec })
            .take(2)

        if (isNextTransfer) {
            chosen.firstOrNull()?.sec?.let { sec ->
                if (sec in 0..2400) liveNextTransferSecFlow.value = sec
            }
        }
        if (chosen.isEmpty()) "접근 중인 열차 없음"
        else {
            val resultStr = chosen.joinToString(" · ") { it.label }
            lastGoodSubwayBanner[cacheKey] = System.currentTimeMillis() to resultStr
            resultStr
        }
    }

    private fun matchLocationToTrip(trip: MultimodalTrip, loc: Location): MatchResult? {
        if (stationGeoMap.isEmpty()) return null
        val latMeters = 111_320.0
        val lngMeters = 111_320.0 * cos(Math.toRadians(loc.latitude))

        val distOut = FloatArray(1)
        val activeLeg = trip.legs.getOrNull(trip.activeLegIndex)
        val activeStops = activeLeg?.stopNames.orEmpty()

        // Distance from user to the transfer/final stop of the active leg
        var distToTransferStop = Float.MAX_VALUE
        val transferStopName = activeStops.lastOrNull()
        if (transferStopName != null) {
            findGeo(transferStopName)?.let { tg ->
                Location.distanceBetween(loc.latitude, loc.longitude, tg.lat, tg.lng, distOut)
                distToTransferStop = distOut[0]
            }
        }
        val atFinalTransferStop = activeStops.isNotEmpty() && trip.activeStopIndex >= activeStops.lastIndex
        val transferLatchKey = "${trip.id}_${trip.activeLegIndex}"
        val arrivalRadius = if (activeLeg is BusLeg) 110f else 150f
        // ONLY latch transfer arrival when ACTUALLY within arrivalRadius of the transfer stop (or already at final stop).
        if (atFinalTransferStop || (activeStops.size >= 2 && trip.activeStopIndex >= activeStops.lastIndex - 1 && distToTransferStop <= arrivalRadius)) {
            reachedTransferKey = transferLatchKey
        }
        val hasPassedTransferStop = reachedTransferKey == transferLatchKey

        // While within arrivalRadius of the transfer/final stop, lock onto (activeLegIndex, activeStops.lastIndex)
        // so "하차·환승" + vibration/TTS ALWAYS fires before switching legs.
        if (activeStops.size >= 2 && trip.activeStopIndex >= activeStops.lastIndex - 1 && distToTransferStop <= arrivalRadius) {
            return MatchResult(trip.activeLegIndex, activeStops.lastIndex, 1f, distToTransferStop)
        }

        // Only snap to a downstream stop of the next leg AFTER actually passing the transfer stop
        // (prevents jumping early on overlapping tracks like 주안->제물포 vs 제물포->수봉공원).
        val nextLegObj = trip.legs.getOrNull(trip.activeLegIndex + 1)
        var nearNextLegDownstreamStop = false
        var minDistToNextLegNonShared = Float.MAX_VALUE
        if (hasPassedTransferStop && nextLegObj != null) {
            val nextStops = nextLegObj.stopNames
            for (sIdx in 1 until nextStops.size) {
                val g = findGeo(nextStops[sIdx]) ?: continue
                Location.distanceBetween(loc.latitude, loc.longitude, g.lat, g.lng, distOut)
                if (distOut[0] < minDistToNextLegNonShared) minDistToNextLegNonShared = distOut[0]
            }
            if (minDistToNextLegNonShared <= 240f && distToTransferStop >= 140f) {
                nearNextLegDownstreamStop = true
            }
        }

        // Minimum distance to any stop on the active leg (prevents jumping from Bus Leg 0 to parallel Subway Leg 1)
        var minDistToActiveLeg = Float.MAX_VALUE
        for (sName in activeStops) {
            val g = findGeo(sName) ?: continue
            Location.distanceBetween(loc.latitude, loc.longitude, g.lat, g.lng, distOut)
            if (distOut[0] < minDistToActiveLeg) minDistToActiveLeg = distOut[0]
        }

        var bestMatch: MatchResult? = null
        var bestScore = Float.MAX_VALUE

        trip.legs.forEachIndexed { legIdx, leg ->
            val isSameLeg = legIdx == trip.activeLegIndex
            val isImmediateNextLeg = legIdx == trip.activeLegIndex + 1

            // Require actually passing the transfer stop (unless starting mid-trip far from active leg)
            // and departing past departDistReq before switching to the next leg.
            if (!isSameLeg) {
                val departDistReq = if (leg is BusLeg) 130f else 190f
                if (isImmediateNextLeg) {
                    if (!hasPassedTransferStop && minDistToActiveLeg <= 900f) {
                        return@forEachIndexed
                    }
                    if (distToTransferStop <= departDistReq && !nearNextLegDownstreamStop) {
                        return@forEachIndexed
                    }
                } else if (minDistToActiveLeg <= 900f) {
                    return@forEachIndexed
                }
            }

            val departDistReq = if (leg is BusLeg) 130f else 190f
            val legSwitchPenalty = when {
                isSameLeg -> 0f
                isImmediateNextLeg && nearNextLegDownstreamStop -> -260f
                isImmediateNextLeg && hasPassedTransferStop && distToTransferStop >= departDistReq -> -220f
                isImmediateNextLeg && atFinalTransferStop -> -80f
                isImmediateNextLeg -> 120f
                activeLeg is BusLeg && legIdx > trip.activeLegIndex && minDistToActiveLeg <= 900f -> 900f
                else -> 550f
            }

            val stops = leg.stopNames
            if (stops.size < 2) {
                stops.firstOrNull()?.let { sName ->
                    val g = findGeo(sName) ?: return@let
                    Location.distanceBetween(loc.latitude, loc.longitude, g.lat, g.lng, distOut)
                    val score = distOut[0] + legSwitchPenalty
                    if (score < bestScore) {
                        bestScore = score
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

                    val stopContinuityPenalty = if (isSameLeg && abs(i - trip.activeStopIndex) <= 1) 0f else 35f
                    val scoreDist = perpDist + stopContinuityPenalty + legSwitchPenalty

                    if (scoreDist < bestScore) {
                        bestScore = scoreDist
                        bestMatch = MatchResult(legIdx, i, t.toFloat().coerceIn(0.02f, 0.98f), perpDist)
                    }
                } else if (gA != null) {
                    Location.distanceBetween(loc.latitude, loc.longitude, gA.lat, gA.lng, distOut)
                    val score = distOut[0] + legSwitchPenalty
                    if (score < bestScore) {
                        bestScore = score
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
                val lastMovedMs by lastMovedMsFlow.collectAsState()
                val liveSpeedMps by liveSpeedMpsFlow.collectAsState()
                val livePaceFactor by livePaceFactorFlow.collectAsState()
                val liveDelaySeconds by liveDelaySecondsFlow.collectAsState()
                val liveNextTransferSec by liveNextTransferSecFlow.collectAsState()

                var expanded by remember { mutableStateOf(false) }
                var isAutoRunning by remember { mutableStateOf(true) }
                var fastPreview by remember { mutableStateOf(false) }
                var segmentProgress by remember { mutableStateOf(0.05f) }
                var manualOverrideUntilMs by remember { mutableStateOf(0L) }
                var nowTickMs by remember { mutableStateOf(System.currentTimeMillis()) }
                var clockTick by remember { mutableStateOf(0L) }
                var gpsMatched by remember { mutableStateOf(false) }
                var lastAlertedKey by remember { mutableStateOf("") }
                var lastApproachingKey by remember { mutableStateOf("") }
                var tripStartMs by remember { mutableStateOf(System.currentTimeMillis()) }
                var arrivedElapsedMs by remember { mutableStateOf<Long?>(null) }
                var dismissedArrivalPopup by remember { mutableStateOf(false) }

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
                    updateGpsPaceCalibration(t, matched)
                    segmentProgress = matched.progress
                    gpsMatched = true
                    return true
                }

                var tagoReadyTick by remember { mutableStateOf(0) }

                // Expand known bus stops, fetch live TAGO route stops + GPS coords, & fallback to Geocoder
                LaunchedEffect(trip?.id) {
                    fastPreview = false
                    isAutoRunning = true
                    tripStartMs = System.currentTimeMillis()
                    arrivedElapsedMs = null
                    reachedTransferKey = ""
                    dismissedArrivalPopup = false
                    val rawTrip = trip ?: return@LaunchedEffect
                    val expandedTrip = expandKnownBusStops(rawTrip)
                    val expandedChanged = expandedTrip !== rawTrip
                    if (expandedChanged) {
                        activeTripFlow.value = expandedTrip
                    }
                    val tagoTrip = resolveBusLegsWithTago(expandedTrip, currentLocationFlow.value)
                    val tagoChanged = tagoTrip !== expandedTrip
                    if (tagoChanged) {
                        val latest = activeTripFlow.value
                        if (latest != null && latest.id == tagoTrip.id) {
                            activeTripFlow.value = tagoTrip.copy(
                                activeLegIndex = latest.activeLegIndex.coerceIn(0, tagoTrip.legs.lastIndex),
                                activeStopIndex = latest.activeStopIndex.coerceIn(
                                    0,
                                    (tagoTrip.legs.getOrNull(latest.activeLegIndex)?.stopNames?.lastIndex ?: 0).coerceAtLeast(0)
                                )
                            )
                        }
                    }
                    val added = resolveMissingStopsWithGeocoder(tagoTrip)
                    tagoReadyTick++
                    if ((expandedChanged || tagoChanged || added) && !fastPreview && System.currentTimeMillis() >= manualOverrideUntilMs) {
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
                val finalStopName = trip?.legs?.lastOrNull()?.stopNames?.lastOrNull().orEmpty()
                val distToFinalDestMeters = remember(currentLocation, finalStopName) {
                    val loc = currentLocation ?: return@remember null
                    val fg = findGeo(finalStopName) ?: return@remember null
                    val out = FloatArray(1)
                    Location.distanceBetween(loc.latitude, loc.longitude, fg.lat, fg.lng, out)
                    out[0]
                }
                val isPhysicallyNearFinalDest = fastPreview || (distToFinalDestMeters != null && distToFinalDestMeters <= 450f)
                val isFinalDestinationArrived = !dismissedArrivalPopup &&
                    trip != null &&
                    trip?.nextLeg == null &&
                    stops.size >= 2 &&
                    remainInLeg == 0 &&
                    isPhysicallyNearFinalDest
                LaunchedEffect(isFinalDestinationArrived) {
                    if (isFinalDestinationArrived && arrivedElapsedMs == null) {
                        arrivedElapsedMs = (System.currentTimeMillis() - tripStartMs).coerceAtLeast(1000L)
                        isAutoRunning = false
                    }
                }
                LaunchedEffect(trip?.id, isPhysicallyNearFinalDest) {
                    if (!isPhysicallyNearFinalDest && dismissedArrivalPopup) {
                        dismissedArrivalPopup = false
                    }
                }

                val segmentTotalSec = remember(curName, nextName, fastPreview, leg, liveSpeedMps) {
                    if (fastPreview) 6
                    else estimateSegmentSeconds(curName, nextName, leg, liveSpeedMps)
                }

                // Arrival / transfer alert + stop-by-stop Korean TTS
                var lastSpokenStopKey by remember { mutableStateOf("") }
                LaunchedEffect(trip?.id, trip?.activeLegIndex, curIdx, settings.alertBeforeStops, settings.ttsEnabled, settings.ttsActionStopsOnly) {
                    val t = trip ?: return@LaunchedEffect
                    val isBusLeg = leg is BusLeg
                    val unit = if (isBusLeg) "정류장" else "역"
                    val targetRaw = stops.lastOrNull().orEmpty()
                    val targetClean = if (isBusLeg) targetRaw else targetRaw.removeSuffix("역")
                    val actionWord = if (t.nextLeg != null) "환승" else "하차"

                    val alertThreshold = settings.alertBeforeStops.coerceAtLeast(1)
                    if (stops.size >= 2 && remainInLeg in 1..alertThreshold) {
                        val alertKey = "${t.id}_${t.activeLegIndex}_${targetRaw}"
                        if (lastAlertedKey != alertKey) {
                            lastAlertedKey = alertKey
                            lastSpokenStopKey = "${t.id}_${t.activeLegIndex}_$curIdx"
                            triggerArrivalAlert(
                                "잠시 후 ${targetClean}${unit}에서 ${actionWord}합니다. 내릴 준비를 하세요.",
                                settings.ttsEnabled,
                                title = "🔔 ${actionWord} 1정거장 전 (${targetClean})"
                            )
                            return@LaunchedEffect
                        }
                    }

                    if (stops.size >= 2) {
                        val stopKey = "${t.id}_${t.activeLegIndex}_$curIdx"
                        if (lastSpokenStopKey != stopKey) {
                            if (remainInLeg == 0) {
                                lastSpokenStopKey = stopKey
                                val msg = if (t.nextLeg == null) {
                                    val elapsedText = formatElapsedKorean(arrivedElapsedMs ?: (System.currentTimeMillis() - tripStartMs))
                                    "${targetClean}${unit}에 도착했습니다. 총 이동 시간은 ${elapsedText}입니다."
                                } else {
                                    "${targetClean}${unit}에 도착했습니다. ${actionWord}하세요."
                                }
                                triggerArrivalAlert(msg, settings.ttsEnabled)
                            } else if (settings.ttsEnabled && !settings.ttsActionStopsOnly && hasNextInLeg) {
                                lastSpokenStopKey = stopKey
                                val nextClean = if (isBusLeg) nextName else nextName.removeSuffix("역")
                                speakKorean("다음 ${unit}은 ${nextClean}${unit}입니다.")
                            }
                        }
                    }
                }

                // Second reminder when getting close (70%) on the 1-stop-before segment
                LaunchedEffect(trip?.id, trip?.activeLegIndex, curIdx, segmentProgress >= 0.70f) {
                    val t = trip ?: return@LaunchedEffect
                    if (stops.size < 2 || remainInLeg != 1 || segmentProgress < 0.70f) return@LaunchedEffect
                    val isBusLeg = leg is BusLeg
                    val unit = if (isBusLeg) "정류장" else "역"
                    val targetRaw = stops.lastOrNull().orEmpty()
                    val targetClean = if (isBusLeg) targetRaw else targetRaw.removeSuffix("역")
                    val actionWord = if (t.nextLeg != null) "환승" else "하차"
                    val appKey = "${t.id}_${t.activeLegIndex}_${targetRaw}_near"
                    if (lastApproachingKey != appKey) {
                        lastApproachingKey = appKey
                        triggerArrivalAlert(
                            "곧 ${targetClean}${unit}에 도착합니다. ${actionWord} 준비하세요.",
                            settings.ttsEnabled,
                            title = "🔔 곧 ${actionWord} (${targetClean})"
                        )
                    }
                }

                // Smooth 1-stop progress interpolation ONLY when actually moving (or in fastPreview / subway tunnel)
                LaunchedEffect(trip?.id, trip?.activeLegIndex, trip?.activeStopIndex, isAutoRunning, fastPreview, segmentTotalSec) {
                    if (!isAutoRunning) return@LaunchedEffect
                    if (!hasNextInLeg) {
                        if (trip?.nextLeg != null && fastPreview) {
                            delay(1200L)
                            val moved = advanceStop(1)
                            segmentProgress = if (moved) 0f else 1f
                        }
                        return@LaunchedEffect
                    }
                    val stepMs = 250L
                    val stepDelta = stepMs.toFloat() / (segmentTotalSec * 1000f)
                    while (isAutoRunning && segmentProgress < 1f) {
                        delay(stepMs)
                        if (fastPreview) {
                            segmentProgress = (segmentProgress + stepDelta).coerceAtMost(1f)
                            continue
                        }
                        // Real GPS mode: do NOT move the bar while stationary (e.g. at home or stopped at a red light)
                        if (manualOverrideUntilMs > 0L) continue
                        val now = System.currentTimeMillis()
                        val spd = liveSpeedMpsFlow.value ?: 0f
                        val recentlyMoved = (now - lastMovedMsFlow.value) < 12_000L
                        val isMoving = spd >= 1.8f || recentlyMoved
                        if (!isMoving) continue

                        val gpsAgeMs = now - lastGpsFixMsFlow.value
                        val isSubwayTunnel = leg is SubwayLeg && gpsAgeMs > 8_000L && (now - lastMovedMsFlow.value) < 150_000L
                        val factor = when {
                            isSubwayTunnel -> 0.85f
                            gpsAgeMs < 5_000L -> 0.35f
                            else -> 0f
                        }
                        if (factor > 0f) {
                            val maxCap = if (fastPreview) 1f else 0.96f
                            segmentProgress = (segmentProgress + stepDelta * factor).coerceAtMost(maxCap)
                        }
                    }
                    // Only auto-advance stops from the timer in fastPreview mode.
                    // In real GPS mode, stops advance via live GPS matching (or manual ▶ tap).
                    if (isAutoRunning && segmentProgress >= 1f && fastPreview) {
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

                val totalRemainSeconds = remember(trip, curIdx, segmentProgress, liveSpeedMps, livePaceFactor, liveDelaySeconds, liveNextTransferSec) {
                    val t = trip ?: return@remember 60
                    computeTotalRemainingSeconds(
                        t,
                        curIdx,
                        segmentProgress,
                        liveSpeedMps,
                        if (fastPreview) 1.0f else livePaceFactor,
                        if (fastPreview) 0 else liveDelaySeconds,
                        if (fastPreview) null else liveNextTransferSec
                    )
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

                // Live directional arrival banner at boarding / transfer station (refreshes every 25s)
                var liveBannerText by remember { mutableStateOf<String?>(null) }
                var liveBannerRefresh by remember { mutableStateOf(0) }
                LaunchedEffect(trip?.id, trip?.activeLegIndex, curIdx, liveBannerRefresh, tagoReadyTick) {
                    val t = trip ?: return@LaunchedEffect
                    val curL = t.currentLeg ?: return@LaunchedEffect
                    val nxtL = t.nextLeg
                    while (isActive) {
                        val text = when {
                            curL is BusLeg && nxtL is SubwayLeg -> {
                                val subEta = fetchDirectedSubwayBanner(nxtL.fromStation, nxtL, isNextTransfer = true)
                                if (curIdx == 0) {
                                    val busEta = fetchLiveBusBanner(curL)
                                    "$busEta · 🚇 ${nxtL.fromStation}(${nxtL.toStation}방면) $subEta"
                                } else {
                                    "🔄 환승 ${nxtL.fromStation}(${nxtL.toStation}방면) · $subEta"
                                }
                            }
                            curL is BusLeg -> {
                                val busEta = fetchLiveBusBanner(curL)
                                "$busEta · ${curL.boardStopName}"
                            }
                            curL is SubwayLeg && curIdx == 0 -> {
                                val subEta = fetchDirectedSubwayBanner(curL.fromStation, curL)
                                "🚇 ${curL.fromStation}(${curL.toStation}방면) · $subEta"
                            }
                            curL is SubwayLeg && nxtL is SubwayLeg -> {
                                val subEta = fetchDirectedSubwayBanner(nxtL.fromStation, nxtL, isNextTransfer = true)
                                "🔄 환승 ${nxtL.fromStation}(${nxtL.toStation}방면) · $subEta"
                            }
                            curL is SubwayLeg && nxtL is BusLeg -> {
                                val busEta = fetchLiveBusBanner(nxtL, isNextTransfer = true)
                                "🔄 환승 ${nxtL.boardStopName} · $busEta"
                            }
                            curL is SubwayLeg -> {
                                val subEta = fetchDirectedSubwayBanner(curName, curL)
                                "🚇 ${curName}(${curL.toStation}방면) · $subEta"
                            }
                            else -> null
                        }
                        liveBannerText = text
                        delay(40_000L)
                    }
                }

                val legColor = parseHexColor(leg?.colorHex ?: "#2563EB")
                val badgeText = shortLineBadge(leg?.label ?: "1", leg)
                val destClean = (trip?.destLabel ?: "목적지").substringBefore(" (").removeSuffix("역")

                if (isFinalDestinationArrived) {
                    val elapsedMs = arrivedElapsedMs ?: (System.currentTimeMillis() - tripStartMs).coerceAtLeast(1000L)
                    val elapsedLabel = formatElapsedKorean(elapsedMs)
                    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                    val startClock = remember(tripStartMs) { timeFmt.format(Date(tripStartMs)) }
                    val endClock = remember(tripStartMs, elapsedMs) { timeFmt.format(Date(tripStartMs + elapsedMs)) }

                    Column(
                        modifier = Modifier
                            .width(268.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xFF0F172A).copy(alpha = 0.96f))
                            .border(1.5.dp, Color(0xFF34D399), RoundedCornerShape(18.dp))
                            .clickable { exitAppCompletely() }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "🎉 ${destClean} 도착 완료",
                            color = Color(0xFF34D399),
                            fontSize = (16 * settings.fontScale).sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "총 이동 시간 $elapsedLabel",
                            color = Color.White,
                            fontSize = (19 * settings.fontScale).sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1
                        )
                        Text(
                            text = "출발 $startClock → 도착 $endClock",
                            color = Color(0xFFCBD5E1),
                            fontSize = (12 * settings.fontScale).sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF2563EB))
                                .clickable { exitAppCompletely() }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "확인 · 앱 완전 종료",
                                color = Color.White,
                                fontSize = (13 * settings.fontScale).sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Text(
                            text = "아직 도착 전 · 계속 안내",
                            color = Color(0xFF93C5FD),
                            fontSize = (11.5f * settings.fontScale).sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    dismissedArrivalPopup = true
                                    arrivedElapsedMs = null
                                    isAutoRunning = true
                                    fastPreview = false
                                    manualOverrideUntilMs = 0L
                                    startLocationUpdates()
                                    syncToGpsLocation()
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                } else Column(
                    modifier = Modifier
                        .width(if (expanded) 316.dp else 258.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF0F172A).copy(alpha = settings.opacity.coerceIn(0.70f, 0.96f)))
                        .border(
                            if (stops.size >= 2 && remainInLeg == 1) 2.dp else 1.dp,
                            if (stops.size >= 2 && remainInLeg == 1) Color(0xFFF59E0B) else Color.White.copy(alpha = 0.14f),
                            RoundedCornerShape(18.dp)
                        )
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
                                modifier = Modifier
                                    .weight(1f)
                                    .basicMarquee(iterations = Int.MAX_VALUE, velocity = 36.dp)
                            )
                        }
                        Spacer(Modifier.width(6.dp))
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
                            text = if (stops.size >= 2 && remainInLeg == 1) "🔔 1정거장 전! $destClean ${totalRemainStops}역 · $etaClockText" else "🎯 $destClean ${totalRemainStops}역 · $etaClockText 도착",
                            color = Color.White,
                            fontSize = (12.5f * settings.fontScale).sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier
                                .weight(1f)
                                .basicMarquee(iterations = Int.MAX_VALUE, velocity = 36.dp)
                        )
                        Spacer(Modifier.width(6.dp))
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

                    // Row 4: Live directional arrival ETA at boarding / transfer stop
                    val banner = liveBannerText
                    if (!banner.isNullOrBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.08f))
                                .clickable {
                                    if (!hasNextInLeg && trip?.nextLeg != null) {
                                        if (advanceStop(1)) {
                                            segmentProgress = 0.05f
                                        }
                                    } else {
                                        liveBannerRefresh++
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = banner,
                                color = Color(0xFF93C5FD),
                                fontSize = (10.5f * settings.fontScale).sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                modifier = Modifier
                                    .weight(1f)
                                    .basicMarquee(iterations = Int.MAX_VALUE, velocity = 36.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "↻",
                                color = Color(0xFFCBD5E1),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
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
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .basicMarquee(iterations = Int.MAX_VALUE, velocity = 36.dp)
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
                                        text = if (fastPreview) "모의(빠름)" else if (abs(livePaceFactor - 1f) >= 0.03f) "GPS 보정 ${String.format(Locale.US, "%.2f", livePaceFactor)}x" else "실시간 GPS",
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
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(CHANNEL_ID, "통합 환승 미니팝업", NotificationManager.IMPORTANCE_LOW)
            nm?.createNotificationChannel(ch)
            val alertCh = NotificationChannel(ALERT_CHANNEL_ID, "하차·환승 도착 알람", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "도착·환승 1정거장 전 및 도착 시 소리·진동 알람"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 320, 150, 320, 150, 420)
                setSound(
                    android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
            }
            nm?.createNotificationChannel(alertCh)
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
