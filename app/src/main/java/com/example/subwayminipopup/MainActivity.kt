package com.example.subwayminipopup

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.media.AudioAttributes
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.subwayminipopup.bus.BusApiFixed
import com.example.subwayminipopup.data.*
import com.example.subwayminipopup.service.SubwayOverlayService
import com.example.subwayminipopup.ui.LineMapScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class AppTab(val label: String) {
    HOME("홈·내경로"),
    MAP("노선도"),
    PLANNER("경로·만들기"),
    BUS("버스"),
    SETTINGS("설정")
}

data class AppPermissionStatus(
    val hasLocation: Boolean,
    val hasNotification: Boolean,
    val hasOverlay: Boolean
) {
    val allGranted: Boolean get() = hasLocation && hasNotification && hasOverlay
}

data class RealtimeTrainArrival(
    val lineName: String,
    val lineColorHex: String,
    val updnLine: String,
    val destHeading: String,
    val arrivalMsg: String,
    val currentPos: String,
    val arrivalSeconds: Int,
    val isExpress: Boolean
)

data class StationRealtimeState(
    val isLoading: Boolean = true,
    val trains: List<RealtimeTrainArrival> = emptyList(),
    val errorMsg: String? = null
)

private const val PREF_TRIPS = "smp_pro_trips"
private const val KEY_REALTIME_HUBS = "last_train_hubs_v1"
private const val KEY_SUBWAY_API_KEY = "subway_api_key"
private const val KEY_ONBOARDING_DONE = "has_completed_onboarding"
private const val DEFAULT_BUS_API_KEY = "44f23dddebf40a941542b97fcc3a4ebecc9a8f413dc7bc74c019e1fe732399b3"
private const val DEFAULT_SUBWAY_API_KEY = "4c417753516661733433764f416444"
private val DEFAULT_HUB_STATIONS = listOf("제물포", "구로", "명학", "강남")
private val POPULAR_HUB_SUGGESTIONS = listOf(
    "제물포", "구로", "명학", "강남", "주안", "부평", "신도림", "서울역", "홍대입구", "사당", "영등포", "안양"
)

private fun loadHubStations(context: Context): List<String> = runCatching {
    val raw = context.getSharedPreferences(PREF_TRIPS, Context.MODE_PRIVATE)
        .getString(KEY_REALTIME_HUBS, null)
    if (raw.isNullOrBlank()) DEFAULT_HUB_STATIONS
    else raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }.distinct().ifEmpty { DEFAULT_HUB_STATIONS }
}.getOrDefault(DEFAULT_HUB_STATIONS)

private fun saveHubStations(context: Context, hubs: List<String>) {
    runCatching {
        context.getSharedPreferences(PREF_TRIPS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_REALTIME_HUBS, hubs.distinct().joinToString("|"))
            .apply()
    }
}

private fun subwayIdToMeta(subwayId: String): Pair<String, String> = when (subwayId) {
    "1001" -> Pair("1호선", "#0052A4")
    "1002" -> Pair("2호선", "#00A84D")
    "1003" -> Pair("3호선", "#EF7C1C")
    "1004" -> Pair("4호선", "#00A5DE")
    "1005" -> Pair("5호선", "#996CAC")
    "1006" -> Pair("6호선", "#CD7C2F")
    "1007" -> Pair("7호선", "#747F00")
    "1008" -> Pair("8호선", "#E6186C")
    "1009" -> Pair("9호선", "#BDB092")
    "1063" -> Pair("경의중앙", "#77C4A3")
    "1065" -> Pair("공항철도", "#0090D2")
    "1067" -> Pair("경춘선", "#0C8E72")
    "1075" -> Pair("수인분당", "#F5A200")
    "1077" -> Pair("신분당선", "#D4003B")
    "1092" -> Pair("우이신설", "#B0CE18")
    "1093" -> Pair("서해선", "#81A914")
    "1081" -> Pair("경강선", "#003DA5")
    "1032" -> Pair("GTX-A", "#9A6292")
    else -> Pair("지하철", "#3B82F6")
}

private fun parseArrivalJson(body: String): List<RealtimeTrainArrival>? = runCatching {
    val root = JSONObject(body)
    val arr = root.optJSONArray("realtimeArrivalList") ?: return@runCatching null
    val out = ArrayList<RealtimeTrainArrival>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val subwayId = o.optString("subwayId", "")
        val (lineName, colorHex) = subwayIdToMeta(subwayId)
        val updn = o.optString("updnLine", "")
        val trainLineNm = o.optString("trainLineNm", "")
        val heading = trainLineNm.substringBefore(" -").trim().ifBlank { updn.ifBlank { "열차" } }
        val arvlMsg2 = o.optString("arvlMsg2", "").trim()
        val arvlMsg3 = o.optString("arvlMsg3", "").trim()
        val secs = o.optString("barvlDt", "0").toIntOrNull() ?: 0
        val status = o.optString("btrainSttus", "")
        val isExp = status.contains("급행") || status.contains("특급") || trainLineNm.contains("급행")
        val stopsAwayMatch = Regex("""\[?(\d+)\]?\s*번째\s*전역""").find(arvlMsg2)
        val minsMatch = Regex("""(\d+)\s*분""").find(arvlMsg2)
        val isHereNow = (arvlMsg2.contains("진입") || arvlMsg2.contains("도착")) && !arvlMsg2.contains("전역")
        val estSec: Int = when {
            isHereNow -> 0
            secs > 0 -> secs
            arvlMsg2.contains("전역 출발") -> 90
            arvlMsg2.contains("전역 도착") || arvlMsg2.contains("전역 진입") -> 130
            minsMatch != null -> (minsMatch.groupValues[1].toIntOrNull() ?: 1) * 60
            stopsAwayMatch != null -> (stopsAwayMatch.groupValues[1].toIntOrNull() ?: 1).coerceIn(1, 25) * (if (isExp) 145 else 135)
            else -> -1
        }
        val shortMsg = when {
            estSec < 0 -> "운행 중"
            estSec <= 60 -> "곧 도착"
            else -> "${kotlin.math.ceil(estSec / 60.0).toInt()}분 후 도착"
        }
        out.add(
            RealtimeTrainArrival(
                lineName = lineName,
                lineColorHex = colorHex,
                updnLine = updn,
                destHeading = heading,
                arrivalMsg = shortMsg,
                currentPos = arvlMsg3,
                arrivalSeconds = if (estSec >= 0) estSec else 99999,
                isExpress = isExp
            )
        )
    }
    out.sortedBy { it.arrivalSeconds }
}.getOrNull()

private suspend fun fetchRealtimeSubwayArrivals(
    stationName: String,
    customKey: String
): StationRealtimeState = withContext(Dispatchers.IO) {
    val cleanName = stationName.trim().removeSuffix("역")
    if (cleanName.isEmpty()) {
        return@withContext StationRealtimeState(isLoading = false, errorMsg = "역 이름 없음")
    }
    val encodedStation = runCatching { URLEncoder.encode(cleanName, "UTF-8") }.getOrDefault(cleanName)

    fun requestOnce(apiKey: String, limit: Int): Pair<List<RealtimeTrainArrival>?, String?> {
        val urlStr = "http://swopenapi.seoul.go.kr/api/subway/$apiKey/json/realtimeStationArrival/0/$limit/$encodedStation"
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                requestMethod = "GET"
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            if (code !in 200..299) return@runCatching Pair(null, "HTTP $code")
            val parsed = parseArrivalJson(body)
            if (parsed != null) Pair(parsed, null)
            else {
                val msg = runCatching {
                    val j = JSONObject(body)
                    j.optString("message", j.optJSONObject("errorMessage")?.optString("message", "") ?: "")
                }.getOrDefault("")
                Pair(emptyList(), msg.ifBlank { "운행 정보 없음" })
            }
        }.getOrElse { e ->
            Pair(null, e.message ?: "네트워크 오류")
        }
    }

    val trimmedKey = customKey.trim()
    if (trimmedKey.isNotEmpty()) {
        val encodedKey = runCatching { URLEncoder.encode(trimmedKey, "UTF-8") }.getOrDefault(trimmedKey)
        val (list, err) = requestOnce(encodedKey, 15)
        if (!list.isNullOrEmpty()) {
            return@withContext StationRealtimeState(isLoading = false, trains = list, errorMsg = null)
        }
        // Fallback to sample key if personal key is a bus key or invalid
        if (err != null) {
            val (sList, sErr) = requestOnce("sample", 5)
            if (!sList.isNullOrEmpty()) {
                return@withContext StationRealtimeState(isLoading = false, trains = sList, errorMsg = null)
            }
            return@withContext StationRealtimeState(isLoading = false, trains = emptyList(), errorMsg = sErr ?: err)
        }
    }

    val (sampleList, sampleErr) = requestOnce("sample", 5)
    StationRealtimeState(
        isLoading = false,
        trains = sampleList.orEmpty(),
        errorMsg = if (sampleList.isNullOrEmpty()) (sampleErr ?: "도착 예정 열차 없음") else null
    )
}

private fun planSmartRoute(
    repo: SubwayDataRepository?,
    pathFinder: SubwayPathFinder?,
    originQuery: String,
    destQuery: String
): MultimodalTrip? {
    val pf = pathFinder ?: return null
    val oTrim = originQuery.trim()
    val dTrim = destQuery.trim()
    if (oTrim.isEmpty() || dTrim.isEmpty()) return null

    if (repo != null) {
        val cleanO = oTrim.removeSuffix("역")
        val cleanD = dTrim.removeSuffix("역")
        val hasSubwayO = repo.stationsByName.containsKey(cleanO)
        val hasSubwayD = repo.stationsByName.containsKey(cleanD)
        if (hasSubwayO && hasSubwayD && cleanO != cleanD) {
            val subLegs = pf.findSubwayLegs(cleanO, cleanD)
            if (subLegs.isNotEmpty()) {
                return MultimodalTrip(
                    id = "plan_sub_${cleanO}_${cleanD}",
                    title = "지하철 최적 경로",
                    originLabel = "${cleanO}역",
                    destLabel = "${cleanD}역",
                    legs = subLegs
                )
            }
        }
    }
    return pf.planMultimodal(oTrim, dTrim)
}

private fun checkPermissions(context: Context): AppPermissionStatus {
    val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else true
    val hasOverlay = Settings.canDrawOverlays(context)
    return AppPermissionStatus(hasFine || hasCoarse, hasNotif, hasOverlay)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            TripStorage.saveLastCrash(applicationContext, "${e.javaClass.simpleName}: ${e.message} | ${e.stackTrace.take(5).joinToString(" / ")}")
            prevHandler?.uncaughtException(t, e)
        }
        setContent {
            var isDark by remember { mutableStateOf(true) }
            val scheme = if (isDark) {
                darkColorScheme(
                    primary = Color(0xFF3B82F6),
                    background = Color(0xFF0B0F17),
                    surface = Color(0xFF131926),
                    surfaceVariant = Color(0xFF1C2436)
                )
            } else {
                lightColorScheme(
                    primary = Color(0xFF2563EB),
                    background = Color(0xFFF8FAFC),
                    surface = Color(0xFFFFFFFF),
                    surfaceVariant = Color(0xFFF1F5F9)
                )
            }

            MaterialTheme(colorScheme = scheme) {
                SubwayMiniPopupProApp(
                    isDark = isDark,
                    onToggleTheme = { isDark = !isDark },
                    onOpenOverlaySettings = {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                        )
                    },
                    onOpenAppSettings = {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                        )
                    },
                    onLaunchOverlay = { trip ->
                        runCatching {
                            SubwayOverlayService.activeTripFlow.value = trip.copy(activeLegIndex = 0, activeStopIndex = 0)
                            if (!Settings.canDrawOverlays(this)) {
                                startActivity(
                                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                                )
                            } else {
                                ContextCompat.startForegroundService(this, Intent(this, SubwayOverlayService::class.java))
                            }
                        }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubwayMiniPopupProApp(
    isDark: Boolean,
    onToggleTheme: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onLaunchOverlay: (MultimodalTrip) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var repo by remember { mutableStateOf<SubwayDataRepository?>(null) }
    val pathFinder = remember(repo) { repo?.let { SubwayPathFinder(it) } }
    var currentTab by remember { mutableStateOf(AppTab.HOME) }
    var openCustomBuilder by remember { mutableStateOf(false) }
    var mapPickedOrigin by remember { mutableStateOf<String?>(null) }
    var mapPickedDest by remember { mutableStateOf<String?>(null) }
    var settings by remember { mutableStateOf(TripStorage.loadSettings(context)) }
    var savedTrips by remember { mutableStateOf(TripStorage.load(context)) }
    var selectedTripId by remember { mutableStateOf(savedTrips.firstOrNull()?.id) }
    var hubStations by remember { mutableStateOf(loadHubStations(context)) }
    var permStatus by remember { mutableStateOf(checkPermissions(context)) }
    val appPrefs = remember { context.getSharedPreferences(PREF_TRIPS, Context.MODE_PRIVATE) }
    var showOnboarding by remember { mutableStateOf(!appPrefs.getBoolean(KEY_ONBOARDING_DONE, false)) }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permStatus = checkPermissions(context)
    }

    fun requestLocationAndNotif() {
        val req = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            req.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permLauncher.launch(req.toTypedArray())
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permStatus = checkPermissions(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(Unit) {
        runCatching { SubwayOverlayService.settingsFlow.value = settings }
        repo = runCatching { SubwayDataRepository.load(context) }.getOrNull()
    }

    fun persistTrips(updated: List<MultimodalTrip>) {
        savedTrips = updated
        TripStorage.save(context, updated)
        if (updated.none { it.id == selectedTripId }) {
            selectedTripId = updated.firstOrNull()?.id
        }
    }

    fun updateHubs(updated: List<String>) {
        val clean = updated.map { it.trim().removeSuffix("역") }.filter { it.isNotEmpty() }.distinct()
        val finalList = clean.ifEmpty { DEFAULT_HUB_STATIONS }
        hubStations = finalList
        saveHubStations(context, finalList)
    }

    fun launchWithTrack(trip: MultimodalTrip) {
        if (savedTrips.any { it.id == trip.id }) {
            selectedTripId = trip.id
        }
        onLaunchOverlay(trip)
    }

    val activeSelectedTrip = savedTrips.firstOrNull { it.id == selectedTripId } ?: savedTrips.firstOrNull()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("SubwayMiniPopup", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF3B82F6).copy(alpha = 0.16f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text("PRO", color = Color(0xFF3B82F6), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Text("버스·지하철 나만의 맞춤 환승 안내", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    FilledTonalButton(
                        onClick = { activeSelectedTrip?.let { launchWithTrack(it) } },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("팝업", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = onToggleTheme) {
                        Icon(if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode, contentDescription = "테마 전환")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEach { tab ->
                    val icon = when (tab) {
                        AppTab.HOME -> Icons.Rounded.Home
                        AppTab.MAP -> Icons.Rounded.Map
                        AppTab.PLANNER -> Icons.Rounded.AltRoute
                        AppTab.BUS -> Icons.Rounded.DirectionsBus
                        AppTab.SETTINGS -> Icons.Rounded.Tune
                    }
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(icon, contentDescription = tab.label) },
                        label = { Text(tab.label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            when (currentTab) {
                AppTab.MAP -> LineMapScreen(
                    repo = repo,
                    isDark = isDark,
                    onPickOrigin = { stName ->
                        mapPickedOrigin = stName
                        openCustomBuilder = false
                        currentTab = AppTab.PLANNER
                    },
                    onPickDest = { stName ->
                        mapPickedDest = stName
                        openCustomBuilder = false
                        currentTab = AppTab.PLANNER
                    }
                )
                AppTab.HOME -> HomeTabContent(
                    repo = repo,
                    pathFinder = pathFinder,
                    savedTrips = savedTrips,
                    selectedTripId = selectedTripId,
                    hubStations = hubStations,
                    permStatus = permStatus,
                    onSelectTrip = { selectedTripId = it.id },
                    onRequestLocation = { requestLocationAndNotif() },
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onLaunchOverlay = { launchWithTrack(it) },
                    onSaveTrip = { newTrip ->
                        persistTrips(listOf(newTrip) + savedTrips.filterNot { it.id == newTrip.id })
                        selectedTripId = newTrip.id
                    },
                    onDeleteTrip = { id ->
                        val next = savedTrips.filterNot { it.id == id }
                        if (next.isNotEmpty()) persistTrips(next)
                    },
                    onUpdateHubs = { updateHubs(it) },
                    onOpenAutoSearch = { origin, dest ->
                        if (!origin.isNullOrBlank()) mapPickedOrigin = origin
                        if (!dest.isNullOrBlank()) mapPickedDest = dest
                        openCustomBuilder = false
                        currentTab = AppTab.PLANNER
                    },
                    onOpenMap = { currentTab = AppTab.MAP },
                    onOpenCustomBuilder = {
                        openCustomBuilder = true
                        currentTab = AppTab.PLANNER
                    }
                )
                AppTab.PLANNER -> PlannerTabContent(
                    repo = repo,
                    pathFinder = pathFinder,
                    initialCustomMode = openCustomBuilder,
                    externalOrigin = mapPickedOrigin,
                    externalDest = mapPickedDest,
                    onModeConsumed = { openCustomBuilder = false },
                    onLaunchOverlay = { launchWithTrack(it) },
                    onSaveTrip = { newTrip ->
                        persistTrips(listOf(newTrip) + savedTrips.filterNot { it.id == newTrip.id })
                        selectedTripId = newTrip.id
                    },
                    onSaveCommutePair = { workTrip ->
                        val work = workTrip.copy(
                            id = "commute_work",
                            title = "출근 (${workTrip.originLabel}→${workTrip.destLabel})"
                        )
                        val home = workTrip.reversed().copy(
                            id = "commute_home",
                            title = "퇴근 (${workTrip.destLabel}→${workTrip.originLabel})"
                        )
                        val others = savedTrips.filterNot {
                            it.id == "commute_work" || it.id == "commute_home" ||
                                it.id == "custom_jeil_myeonghak" || it.id == "custom_myeonghak_jeil"
                        }
                        persistTrips(listOf(work, home) + others)
                        selectedTripId = work.id
                    },
                    onGoHome = { currentTab = AppTab.HOME }
                )
                AppTab.BUS -> BusTabContent(onLaunchOverlay = { launchWithTrack(it) })
                AppTab.SETTINGS -> SettingsTabContent(
                    settings = settings,
                    permStatus = permStatus,
                    onRequestLocation = { requestLocationAndNotif() },
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onOpenAppSettings = onOpenAppSettings,
                    onOpenOnboarding = { showOnboarding = true },
                    onUpdate = {
                        settings = it
                        TripStorage.saveSettings(context, it)
                        SubwayOverlayService.settingsFlow.value = it
                    }
                )
            }
        }
    }

    if (showOnboarding) {
        var obOrigin by remember { mutableStateOf("") }
        var obDest by remember { mutableStateOf("") }
        var obStatus by remember { mutableStateOf<String?>(null) }
        val obOriginHints = remember(obOrigin, pathFinder) {
            if (obOrigin.isBlank()) emptyList() else pathFinder?.searchCandidates(obOrigin)?.take(3).orEmpty()
        }
        val obDestHints = remember(obDest, pathFinder) {
            if (obDest.isBlank()) emptyList() else pathFinder?.searchCandidates(obDest)?.take(3).orEmpty()
        }
        AlertDialog(
            onDismissRequest = {
                appPrefs.edit().putBoolean(KEY_ONBOARDING_DONE, true).apply()
                showOnboarding = false
            },
            title = { Text("🚀 내 출퇴근 경로 10초 설정", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "집(출발)과 회사·학교(도착) 역이나 버스 정류장을 입력하면 출근·퇴근 경로를 자동으로 만들어 드립니다.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = obOrigin,
                        onValueChange = { obOrigin = it; obStatus = null },
                        label = { Text("출발지 (예: 홍대입구, 제일시장)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (obOriginHints.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            obOriginHints.forEach { hint ->
                                Text(
                                    text = hint.name,
                                    fontSize = 11.sp,
                                    color = Color(0xFF93C5FD),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF1E293B))
                                        .clickable { obOrigin = hint.name }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = obDest,
                        onValueChange = { obDest = it; obStatus = null },
                        label = { Text("도착지 (예: 강남, 판교, 명학)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (obDestHints.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            obDestHints.forEach { hint ->
                                Text(
                                    text = hint.name,
                                    fontSize = 11.sp,
                                    color = Color(0xFF93C5FD),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF1E293B))
                                        .clickable { obDest = hint.name }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                    if (!obStatus.isNullOrBlank()) {
                        Text(obStatus ?: "", fontSize = 11.sp, color = Color(0xFFFBBF24))
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val o = obOrigin.trim()
                    val d = obDest.trim()
                    if (o.isEmpty() || d.isEmpty()) {
                        obStatus = "출발지와 도착지를 모두 입력해 주세요."
                        return@Button
                    }
                    val go = planSmartRoute(repo, pathFinder, o, d)
                    val back = planSmartRoute(repo, pathFinder, d, o)
                    if (go == null) {
                        obStatus = "해당 경로를 찾지 못했습니다. 역 이름(예: 강남, 홍대입구)으로 다시 입력해 주세요."
                        return@Button
                    }
                    val goLabeled = go.copy(id = "commute_go_${System.currentTimeMillis()}", title = "내 출근 (${o}→${d})")
                    val backLabeled = (back ?: go.reversed()).copy(id = "commute_back_${System.currentTimeMillis() + 1}", title = "내 퇴근 (${d}→${o})")
                    val merged = listOf(goLabeled, backLabeled) + savedTrips.filterNot { it.id == goLabeled.id || it.id == backLabeled.id }
                    persistTrips(merged)
                    selectedTripId = goLabeled.id
                    appPrefs.edit().putBoolean(KEY_ONBOARDING_DONE, true).apply()
                    showOnboarding = false
                }) {
                    Text("출퇴근 자동 생성", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    appPrefs.edit().putBoolean(KEY_ONBOARDING_DONE, true).apply()
                    showOnboarding = false
                }) {
                    Text("기본 경로로 시작")
                }
            }
        )
    }
}

@Composable
fun HomeTabContent(
    repo: SubwayDataRepository?,
    pathFinder: SubwayPathFinder?,
    savedTrips: List<MultimodalTrip>,
    selectedTripId: String?,
    hubStations: List<String>,
    permStatus: AppPermissionStatus,
    onSelectTrip: (MultimodalTrip) -> Unit,
    onRequestLocation: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onLaunchOverlay: (MultimodalTrip) -> Unit,
    onSaveTrip: (MultimodalTrip) -> Unit,
    onDeleteTrip: (String) -> Unit,
    onUpdateHubs: (List<String>) -> Unit,
    onOpenAutoSearch: (String?, String?) -> Unit,
    onOpenMap: () -> Unit,
    onOpenCustomBuilder: () -> Unit
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val activeTrip = savedTrips.firstOrNull { it.id == selectedTripId } ?: savedTrips.firstOrNull()

    // Quick route search state on Home
    var quickOrigin by remember { mutableStateOf("") }
    var quickDest by remember { mutableStateOf("") }
    var quickResult by remember { mutableStateOf<MultimodalTrip?>(null) }
    var quickStatus by remember { mutableStateOf<String?>(null) }

    val quickOriginHints = remember(quickOrigin, pathFinder) {
        if (quickOrigin.isBlank()) emptyList() else pathFinder?.searchCandidates(quickOrigin)?.take(4).orEmpty()
    }
    val quickDestHints = remember(quickDest, pathFinder) {
        if (quickDest.isBlank()) emptyList() else pathFinder?.searchCandidates(quickDest)?.take(4).orEmpty()
    }

    fun runQuickSearch() {
        keyboard?.hide()
        val found = planSmartRoute(repo, pathFinder, quickOrigin, quickDest)
        quickResult = found
        quickStatus = if (found == null) "입력한 출발/도착 경로를 찾지 못했습니다. 아래 추천 역을 눌러보세요." else null
    }

    // Real-time arrival state for selected hub stations (auto-refreshes every 30s)
    var refreshNonce by remember { mutableStateOf(0) }
    var lastUpdatedLabel by remember { mutableStateOf("불러오는 중...") }
    var realtimeMap by remember { mutableStateOf<Map<String, StationRealtimeState>>(emptyMap()) }
    var detailHubName by remember { mutableStateOf<String?>(null) }
    var showHubPicker by remember { mutableStateOf(false) }
    var replaceTargetHub by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(hubStations, refreshNonce) {
        val customKey = (context.getSharedPreferences(PREF_TRIPS, Context.MODE_PRIVATE)
            .getString(KEY_SUBWAY_API_KEY, "") ?: "").ifBlank { DEFAULT_SUBWAY_API_KEY }
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.KOREA)
        while (isActive) {
            realtimeMap = hubStations.associateWith { st ->
                realtimeMap[st]?.copy(isLoading = true) ?: StationRealtimeState(isLoading = true)
            }
            val fetched = coroutineScope {
                hubStations.map { st ->
                    async { st to fetchRealtimeSubwayArrivals(st, customKey) }
                }.awaitAll().toMap()
            }
            realtimeMap = fetched
            lastUpdatedLabel = "${timeFmt.format(Date())} 기준 · 2분마다 자동 갱신 (↻ 즉시)"
            delay(120_000L)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(vertical = 12.dp)
    ) {
        if (!permStatus.allGranted) {
            item {
                ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(14.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("📍 GPS·팝업 권한을 켜주세요", fontWeight = FontWeight.ExtraBold, fontSize = 13.sp, color = Color(0xFFF59E0B))
                            Text(
                                text = listOfNotNull(
                                    if (!permStatus.hasLocation) "GPS 위치" else null,
                                    if (!permStatus.hasNotification) "알림" else null,
                                    if (!permStatus.hasOverlay) "다른 앱 위 팝업" else null
                                ).joinToString(" · ") + " 허용 필요",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Button(
                            onClick = {
                                if (!permStatus.hasLocation || !permStatus.hasNotification) onRequestLocation()
                                else onOpenOverlaySettings()
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text("바로 허용", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF2563EB), Color(0xFF4338CA))))
                    .padding(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("✨ 나만의 환승 · 급행 맞춤 경로", color = Color(0xFFDBEAFE), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text("내가 타는 버스·급행 그대로 안내", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)
                    Text("출퇴근 외에도 원하는 모든 역·버스 경로를 바로 검색하거나 내 경로에 추가해 실행하세요.", color = Color(0xFFE0E7FF), fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { activeTrip?.let { onLaunchOverlay(it) } },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF1D4ED8)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = if (activeTrip != null) "선택 경로 안내 켜기" else "첫 경로 안내 켜기",
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 12.sp
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenCustomBuilder,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) {
                            Text("+ 나만의 경로", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Quick other-route search right on Home
        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("🔎 출퇴근 외 다른 경로 바로 선택", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = onOpenMap,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("노선도", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            TextButton(
                                onClick = { onOpenAutoSearch(quickOrigin.ifBlank { null }, quickDest.ifBlank { null }) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("상세 검색 ›", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = quickOrigin,
                            onValueChange = { quickOrigin = it; quickStatus = null },
                            label = { Text("출발 (예: 제물포)", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
                        )
                        OutlinedTextField(
                            value = quickDest,
                            onValueChange = { quickDest = it; quickStatus = null },
                            label = { Text("도착 (예: 강남)", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { runQuickSearch() })
                        )
                    }
                    if (quickOriginHints.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(quickOriginHints) { cand ->
                                SuggestionChip(
                                    onClick = {
                                        quickOrigin = cand.name
                                        if (quickDest.isNotBlank()) runQuickSearch()
                                    },
                                    label = { Text("출발: ${if (cand.kind == "bus") "🚌 " else "🚇 "}${cand.name}", fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                    if (quickDestHints.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(quickDestHints) { cand ->
                                SuggestionChip(
                                    onClick = {
                                        quickDest = cand.name
                                        if (quickOrigin.isNotBlank()) runQuickSearch()
                                    },
                                    label = { Text("도착: ${if (cand.kind == "bus") "🚌 " else "🚇 "}${cand.name}", fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                    Button(
                        onClick = { runQuickSearch() },
                        enabled = quickOrigin.isNotBlank() && quickDest.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("다른 경로 찾기", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }

                    if (quickStatus != null) {
                        Text(quickStatus ?: "", fontSize = 12.sp, color = Color(0xFFF59E0B))
                    }

                    val found = quickResult
                    if (found != null) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "${found.originLabel} → ${found.destLabel} (약 ${found.totalMinutes}분 · 환승 ${(found.legs.size - 1).coerceAtLeast(0)}회)",
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 13.sp
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    items(found.legs.indices.toList()) { idx ->
                                        val leg = found.legs[idx]
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(parseColorSafe(leg.colorHex))
                                                .padding(horizontal = 7.dp, vertical = 3.dp)
                                        ) {
                                            Text(leg.label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                        }
                                        if (idx < found.legs.lastIndex) {
                                            Text(" → ", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { onLaunchOverlay(found) },
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("바로 안내 시작", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            val saved = found.copy(
                                                id = "saved_${System.currentTimeMillis()}",
                                                title = "${found.originLabel} → ${found.destLabel}"
                                            )
                                            onSaveTrip(saved)
                                            quickStatus = "✓ 내 경로 목록에 추가되었습니다!"
                                        },
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("+ 내 경로에 추가", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        items(savedTrips, key = { it.id }) { trip ->
            val isSelected = trip.id == activeTrip?.id
            ElevatedCard(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectTrip(trip) }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isSelected) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
                            else Modifier
                        )
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = trip.title,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "선택됨",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                            Text("약 ${trip.totalMinutes}분 · 환승 ${(trip.legs.size - 1).coerceAtLeast(0)}회", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { onLaunchOverlay(trip.reversed()) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text("⇄ 반대", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            Button(
                                onClick = { onLaunchOverlay(trip) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Text("안내 시작", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Text("${trip.originLabel} → ${trip.destLabel}", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        items(trip.legs.indices.toList()) { idx ->
                            val leg = trip.legs[idx]
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(parseColorSafe(leg.colorHex))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(leg.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            if (idx < trip.legs.lastIndex) {
                                Text(" → ", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            }
                        }
                    }
                    if (savedTrips.size > 1) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            Text(
                                text = "경로 삭제",
                                fontSize = 11.sp,
                                color = Color(0xFFF43F5E),
                                modifier = Modifier.clickable { onDeleteTrip(trip.id) }
                            )
                        }
                    }
                }
            }
        }

        // Live Real-Time Subway Arrival Card (Customizable & Clickable)
        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "🚇 실시간 지하철 도착시간 (${hubStations.size}개 역)",
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 14.sp
                            )
                            Text(
                                lastUpdatedLabel,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(
                                onClick = { refreshNonce++ },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "새로고침", modifier = Modifier.size(18.dp))
                            }
                            FilledTonalButton(
                                onClick = {
                                    replaceTargetHub = null
                                    showHubPicker = true
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(2.dp))
                                Text("역 추가", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    hubStations.chunked(2).forEach { pair ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { name ->
                                val stState = realtimeMap[name] ?: StationRealtimeState(isLoading = true)
                                RealtimeArrivalTile(
                                    name = name,
                                    state = stState,
                                    onClick = { detailHubName = name },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }

    // Detail dialog when clicking a Real-Time Arrival tile
    val activeHub = detailHubName
    if (activeHub != null) {
        val stState = realtimeMap[activeHub] ?: StationRealtimeState(isLoading = false)
        AlertDialog(
            onDismissRequest = { detailHubName = null },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${activeHub}역 실시간 도착", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                    IconButton(onClick = { refreshNonce++ }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "새로고침", modifier = Modifier.size(18.dp))
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (stState.isLoading && stState.trains.isEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("실시간 열차 위치를 불러오는 중...", fontSize = 13.sp)
                        }
                    } else if (stState.trains.isEmpty()) {
                        Text(
                            stState.errorMsg ?: "현재 도착 예정 열차 정보가 없습니다.",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(stState.trains) { tr ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                Box(
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(5.dp))
                                                        .background(parseColorSafe(tr.lineColorHex))
                                                        .padding(horizontal = 6.dp, vertical = 1.dp)
                                                ) {
                                                    Text(tr.lineName, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                }
                                                if (tr.isExpress) {
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(5.dp))
                                                            .background(Color(0xFFF59E0B))
                                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                                    ) {
                                                        Text("급행", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                                                    }
                                                }
                                                Text(
                                                    tr.destHeading,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 12.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (tr.currentPos.isNotBlank()) {
                                                Text(
                                                    "${tr.updnLine} · 현재 ${tr.currentPos}",
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Text(
                                            tr.arrivalMsg,
                                            color = if (tr.arrivalMsg.contains("도착") || tr.arrivalMsg.contains("진입")) Color(0xFF10B981) else Color(0xFF3B82F6),
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 13.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                detailHubName = null
                                onOpenAutoSearch(activeHub, null)
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("출발역으로", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = {
                                detailHubName = null
                                onOpenAutoSearch(null, activeHub)
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("도착역으로", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                replaceTargetHub = activeHub
                                detailHubName = null
                                showHubPicker = true
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("다른 역으로 변경", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        if (hubStations.size > 1) {
                            OutlinedButton(
                                onClick = {
                                    onUpdateHubs(hubStations.filterNot { it == activeHub })
                                    detailHubName = null
                                },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFF43F5E)),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text("카드에서 삭제", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { detailHubName = null }) {
                    Text("닫기", fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    // Station picker dialog for adding or replacing a Real-Time Arrival Hub
    if (showHubPicker) {
        var stationQuery by remember { mutableStateOf("") }
        val allNames = remember(repo) {
            repo?.stationsByName?.keys?.sorted() ?: POPULAR_HUB_SUGGESTIONS
        }
        val filteredNames = remember(stationQuery, allNames) {
            val q = stationQuery.trim().removeSuffix("역")
            if (q.isEmpty()) POPULAR_HUB_SUGGESTIONS
            else allNames.filter { it.contains(q, ignoreCase = true) }.take(20)
        }
        AlertDialog(
            onDismissRequest = {
                showHubPicker = false
                replaceTargetHub = null
            },
            title = {
                Text(
                    text = if (replaceTargetHub != null) "'${replaceTargetHub}역'을 어떤 역으로 바꿀까요?" else "실시간 도착 카드에 추가할 역 선택",
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 16.sp
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = stationQuery,
                        onValueChange = { stationQuery = it },
                        label = { Text("역 이름 검색 (예: 서울역, 부평, 신도림)") },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filteredNames) { stName ->
                            val lines = repo?.stationsByName?.get(stName)?.joinToString("·") { it.line } ?: ""
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val target = replaceTargetHub
                                        val next = if (target != null) {
                                            hubStations.map { if (it == target) stName else it }.distinct()
                                        } else {
                                            (hubStations + stName).distinct().take(12)
                                        }
                                        onUpdateHubs(next)
                                        showHubPicker = false
                                        replaceTargetHub = null
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${stName}역", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        if (lines.isNotBlank()) {
                                            Text(lines, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    Text("선택", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showHubPicker = false
                    replaceTargetHub = null
                }) {
                    Text("취소", fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
fun RealtimeArrivalTile(
    name: String,
    state: StationRealtimeState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val first = state.trains.firstOrNull()
    val second = state.trains.drop(1).firstOrNull()
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${name}역",
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                state.isLoading -> Color(0xFFF59E0B)
                                first != null -> Color(0xFF10B981)
                                else -> Color(0xFF64748B)
                            }
                        )
                )
            }
            if (state.isLoading && first == null) {
                Text("도착 정보 조회 중...", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (first != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = (if (first.isExpress) "⚡" else "") + first.destHeading,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (first.isExpress) Color(0xFFF59E0B) else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = first.arrivalMsg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (first.arrivalMsg.contains("도착") || first.arrivalMsg.contains("진입")) Color(0xFF10B981) else Color(0xFF3B82F6),
                        maxLines = 1
                    )
                }
                if (second != null) {
                    Text(
                        text = "${second.destHeading} · ${second.arrivalMsg}",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Text(
                    text = state.errorMsg ?: "도착 정보 없음",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun PlannerTabContent(
    repo: SubwayDataRepository?,
    pathFinder: SubwayPathFinder?,
    initialCustomMode: Boolean,
    externalOrigin: String?,
    externalDest: String?,
    onModeConsumed: () -> Unit,
    onLaunchOverlay: (MultimodalTrip) -> Unit,
    onSaveTrip: (MultimodalTrip) -> Unit,
    onSaveCommutePair: (MultimodalTrip) -> Unit,
    onGoHome: () -> Unit
) {
    var isCustomMode by remember { mutableStateOf(initialCustomMode) }
    LaunchedEffect(initialCustomMode) {
        if (initialCustomMode) {
            isCustomMode = true
            onModeConsumed()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = !isCustomMode,
                onClick = { isCustomMode = false },
                label = { Text("자동 경로 검색", fontWeight = FontWeight.Bold) },
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = isCustomMode,
                onClick = { isCustomMode = true },
                label = { Text("✨ 나만의 경로 만들기", fontWeight = FontWeight.Bold) },
                modifier = Modifier.weight(1f)
            )
        }

        if (isCustomMode) {
            CustomRouteBuilderSection(pathFinder, onLaunchOverlay, onSaveTrip, onSaveCommutePair, onGoHome)
        } else {
            AutoSearchSection(repo, pathFinder, externalOrigin, externalDest, onLaunchOverlay, onSaveTrip, onSaveCommutePair, onGoHome)
        }
    }
}

@Composable
fun CustomRouteBuilderSection(
    pathFinder: SubwayPathFinder?,
    onLaunchOverlay: (MultimodalTrip) -> Unit,
    onSaveTrip: (MultimodalTrip) -> Unit,
    onSaveCommutePair: (MultimodalTrip) -> Unit,
    onGoHome: () -> Unit
) {
    var routeTitle by remember { mutableStateOf("나만의 맞춤 경로") }
    var legs by remember { mutableStateOf<List<TripLeg>>(emptyList()) }
    var addBusMode by remember { mutableStateOf(true) }

    var busNo by remember { mutableStateOf("33") }
    var busBoard by remember { mutableStateOf("제일시장") }
    var busAlight by remember { mutableStateOf("제물포역") }

    var subFrom by remember { mutableStateOf("제물포") }
    var subTo by remember { mutableStateOf("구로") }
    var isExpress by remember { mutableStateOf(true) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val subFromHints = remember(subFrom, pathFinder) {
        pathFinder?.searchCandidates(subFrom)?.filter { it.kind == "subway" }?.take(4).orEmpty()
    }
    val subToHints = remember(subTo, pathFinder) {
        pathFinder?.searchCandidates(subTo)?.filter { it.kind == "subway" }?.take(4).orEmpty()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("1. 나만의 경로 이름", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                    OutlinedTextField(
                        value = routeTitle,
                        onValueChange = { routeTitle = it },
                        label = { Text("예: 주말 홍대 나들이 / 제일시장→명학 급행") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            }
        }

        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("2. 구간 하나씩 추가 (버스 / 지하철·급행)", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = addBusMode, onClick = { addBusMode = true }, label = { Text("🚌 버스 구간") }, modifier = Modifier.weight(1f))
                        FilterChip(selected = !addBusMode, onClick = { addBusMode = false }, label = { Text("🚇 지하철/급행 구간") }, modifier = Modifier.weight(1f))
                    }

                    if (addBusMode) {
                        OutlinedTextField(value = busNo, onValueChange = { busNo = it }, label = { Text("버스 번호 (예: 33, 511, 21)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(value = busBoard, onValueChange = { busBoard = it }, label = { Text("타는 정류장") }, modifier = Modifier.weight(1f), singleLine = true)
                            OutlinedTextField(value = busAlight, onValueChange = { busAlight = it }, label = { Text("내리는 정류장") }, modifier = Modifier.weight(1f), singleLine = true)
                        }
                        Button(
                            onClick = {
                                if (busNo.isNotBlank() && busBoard.isNotBlank() && busAlight.isNotBlank()) {
                                    legs = legs + BusLeg(
                                        routeNo = busNo.trim(),
                                        routeId = "R${busNo.trim()}",
                                        region = "수도권",
                                        boardStopName = busBoard.trim(),
                                        boardStopId = "CUSTOM_BS",
                                        boardArsId = null,
                                        alightStopName = busAlight.trim(),
                                        stops = listOf(busBoard.trim(), busAlight.trim()),
                                        colorHex = "#10B981",
                                        estimatedMinutes = 8,
                                        nextArrivalMinutes = 3
                                    )
                                    subFrom = busAlight.trim().removeSuffix("역")
                                    addBusMode = false
                                    feedback = "${busNo.trim()}번 버스 구간을 추가했습니다."
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("+ 이 버스 구간 추가", fontWeight = FontWeight.Bold) }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(value = subFrom, onValueChange = { subFrom = it }, label = { Text("출발역 (예: 제물포)") }, modifier = Modifier.weight(1f), singleLine = true)
                            OutlinedTextField(value = subTo, onValueChange = { subTo = it }, label = { Text("도착역 (예: 구로)") }, modifier = Modifier.weight(1f), singleLine = true)
                        }
                        if (subFromHints.isNotEmpty() || subToHints.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(subToHints.ifEmpty { subFromHints }) { cand ->
                                    SuggestionChip(
                                        onClick = {
                                            if (subToHints.isNotEmpty()) subTo = cand.name else subFrom = cand.name
                                        },
                                        label = { Text("🚇 ${cand.name}", fontSize = 11.sp) }
                                    )
                                }
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("⚡ 급행 열차로 타기 (경인급행 등)", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Switch(checked = isExpress, onCheckedChange = { isExpress = it })
                        }
                        Button(
                            onClick = {
                                val built = pathFinder?.buildCustomSubwayLeg(subFrom, subTo, isExpress)
                                if (built != null) {
                                    legs = legs + built
                                    subFrom = subTo.trim().removeSuffix("역")
                                    subTo = ""
                                    isExpress = false
                                    feedback = "${built.label} (${built.fromStation}→${built.toStation}) 구간을 추가했습니다."
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("+ 이 지하철 구간 추가", fontWeight = FontWeight.Bold) }
                    }

                    if (feedback != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(feedback ?: "", color = Color(0xFF10B981), fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            TextButton(onClick = onGoHome) {
                                Text("홈에서 보기 ›", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        if (legs.isNotEmpty()) {
            item {
                ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("조립된 나만의 경로 (${legs.size}구간)", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                            Text("초기화", fontSize = 12.sp, color = Color(0xFFF43F5E), modifier = Modifier.clickable { legs = emptyList() })
                        }
                        legs.forEachIndexed { idx, leg ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Box(modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(parseColorSafe(leg.colorHex)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                                        Text(leg.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                    Text("${leg.stopNames.firstOrNull() ?: ""} → ${leg.stopNames.lastOrNull() ?: ""} (${leg.estimatedMinutes}분)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                Text("삭제", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clickable { legs = legs.filterIndexed { i, _ -> i != idx } })
                            }
                        }
                        HorizontalDivider()
                        Button(
                            onClick = {
                                val trip = MultimodalTrip(
                                    id = "commute_work",
                                    title = routeTitle.ifBlank { "내 출근 경로" },
                                    originLabel = legs.first().stopNames.firstOrNull() ?: "출발",
                                    destLabel = legs.last().stopNames.lastOrNull() ?: "도착",
                                    legs = legs
                                )
                                onSaveCommutePair(trip)
                                feedback = "출근 경로와 반대 방향 퇴근 경로가 자동으로 함께 저장되었습니다!"
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("출근으로 저장 (퇴근 반대경로 자동 생성)", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val trip = MultimodalTrip(
                                        id = "custom_${System.currentTimeMillis()}",
                                        title = routeTitle.ifBlank { "나만의 경로" },
                                        originLabel = legs.first().stopNames.firstOrNull() ?: "출발",
                                        destLabel = legs.last().stopNames.lastOrNull() ?: "도착",
                                        legs = legs
                                    )
                                    onSaveTrip(trip)
                                    feedback = "'${trip.title}' 경로가 내 경로 목록에 추가되었습니다!"
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("별도 경로 추가", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                            FilledTonalButton(
                                onClick = {
                                    val trip = MultimodalTrip(
                                        id = "custom_${System.currentTimeMillis()}",
                                        title = routeTitle.ifBlank { "나만의 경로" },
                                        originLabel = legs.first().stopNames.firstOrNull() ?: "출발",
                                        destLabel = legs.last().stopNames.lastOrNull() ?: "도착",
                                        legs = legs
                                    )
                                    onSaveTrip(trip)
                                    onLaunchOverlay(trip)
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("추가 후 바로 안내", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AutoSearchSection(
    repo: SubwayDataRepository?,
    pathFinder: SubwayPathFinder?,
    externalOrigin: String?,
    externalDest: String?,
    onLaunchOverlay: (MultimodalTrip) -> Unit,
    onSaveTrip: (MultimodalTrip) -> Unit,
    onSaveCommutePair: (MultimodalTrip) -> Unit,
    onGoHome: () -> Unit
) {
    val keyboard = LocalSoftwareKeyboardController.current
    var originQuery by remember { mutableStateOf(externalOrigin ?: "제물포") }
    var destQuery by remember { mutableStateOf(externalDest ?: "강남") }
    var searchResult by remember { mutableStateOf<MultimodalTrip?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var savedBanner by remember { mutableStateOf<String?>(null) }

    fun runSearch(o: String = originQuery, d: String = destQuery) {
        keyboard?.hide()
        savedBanner = null
        val found = planSmartRoute(repo, pathFinder, o, d)
        searchResult = found
        statusMessage = if (found == null) "'${o}' → '${d}' 경로를 찾지 못했습니다. 추천 정류장/역을 선택해 보세요." else null
    }

    LaunchedEffect(externalOrigin, externalDest, pathFinder) {
        if (!externalOrigin.isNullOrBlank()) originQuery = externalOrigin
        if (!externalDest.isNullOrBlank()) destQuery = externalDest
        if (pathFinder != null) {
            val found = planSmartRoute(repo, pathFinder, originQuery, destQuery)
            searchResult = found
            statusMessage = null
        }
    }

    val originHints = remember(originQuery, pathFinder) { pathFinder?.searchCandidates(originQuery)?.take(4).orEmpty() }
    val destHints = remember(destQuery, pathFinder) { pathFinder?.searchCandidates(destQuery)?.take(4).orEmpty() }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("자동 경로 탐색", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                        TextButton(onClick = { val t = originQuery; originQuery = destQuery; destQuery = t; runSearch(originQuery, destQuery) }) { Text("⇄ 전환", fontWeight = FontWeight.Bold) }
                    }
                    OutlinedTextField(
                        value = originQuery,
                        onValueChange = { originQuery = it },
                        label = { Text("출발 (정류장 또는 지하철역)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
                    )
                    if (originHints.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(originHints) { cand ->
                                SuggestionChip(onClick = { originQuery = cand.name; runSearch(cand.name, destQuery) }, label = { Text("${if (cand.kind == "bus") "🚌 " else "🚇 "}${cand.name}", fontSize = 11.sp) })
                            }
                        }
                    }
                    OutlinedTextField(
                        value = destQuery,
                        onValueChange = { destQuery = it },
                        label = { Text("도착 (정류장 또는 지하철역)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { runSearch() })
                    )
                    if (destHints.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(destHints) { cand ->
                                SuggestionChip(onClick = { destQuery = cand.name; runSearch(originQuery, cand.name) }, label = { Text("${if (cand.kind == "bus") "🚌 " else "🚇 "}${cand.name}", fontSize = 11.sp) })
                            }
                        }
                    }
                    Button(onClick = { runSearch() }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("통합 경로 검색", fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
        }

        if (statusMessage != null) {
            item {
                ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(statusMessage ?: "", modifier = Modifier.padding(16.dp), fontSize = 13.sp)
                }
            }
        }

        val trip = searchResult
        if (trip != null) {
            item {
                ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(trip.title, color = MaterialTheme.colorScheme.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Text("${trip.totalMinutes}분 · 환승 ${(trip.legs.size - 1).coerceAtLeast(0)}회", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                                Text("${trip.originLabel} → ${trip.destLabel}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Button(onClick = { onLaunchOverlay(trip) }) { Text("안내 시작", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                        }
                        HorizontalDivider()
                        trip.legs.forEach { leg ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(parseColorSafe(leg.colorHex)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                                    Text(leg.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                Column {
                                    Text("${leg.stopNames.firstOrNull() ?: ""} → ${leg.stopNames.lastOrNull() ?: ""} (${leg.estimatedMinutes}분)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    val sub = when (leg) {
                                        is SubwayLeg -> "${(leg.stations.size - 1).coerceAtLeast(1)}정거장 · 빠른환승 ${leg.transferDoor ?: "3-4"} · 빠른하차 ${leg.quickExitDoor ?: "5-1"}"
                                        is BusLeg -> "${(leg.stops.size - 1).coerceAtLeast(1)}정거장 · 도착 예정 ${leg.nextArrivalMinutes}분 후"
                                    }
                                    Text(sub, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        HorizontalDivider()
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    onSaveCommutePair(trip)
                                    savedBanner = "출근 경로와 반대 방향 퇴근 경로가 자동으로 함께 저장되었습니다!"
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("출근 저장 (+퇴근 자동)", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold) }
                            OutlinedButton(
                                onClick = {
                                    onSaveTrip(trip.copy(id = "saved_${System.currentTimeMillis()}", title = "${trip.originLabel} → ${trip.destLabel}"))
                                    savedBanner = "내 경로 목록(홈 화면)에 추가되었습니다!"
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("일반 경로 추가", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        }
                        if (savedBanner != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(savedBanner ?: "", color = Color(0xFF10B981), fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                TextButton(onClick = onGoHome) {
                                    Text("홈에서 보기 ›", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val BUS_STOP_COORDS_MAP = mapOf(
    "BS_INHA_UNIV" to Pair(37.451266, 126.655847),
    "BS_JEIL_MKT" to Pair(37.459265, 126.673197),
    "BS_MICHUHOL" to Pair(37.465173, 126.650636),
    "BS_JEMULPO" to Pair(37.466769, 126.656666),
    "BS_JUAN_N" to Pair(37.465850, 126.679742),
    "BS_BUPYEONG" to Pair(37.489950, 126.724506),
    "BS_MYEONGHAK" to Pair(37.384653, 126.935433),
    "BS_ANYANG" to Pair(37.401592, 126.922874),
    "BS_SINDORIM" to Pair(37.508787, 126.891144),
    "BS_HONGDAE" to Pair(37.556790, 126.923708),
    "BS_SEOUL_ST" to Pair(37.555800, 126.972135),
    "BS_GANGNAM" to Pair(37.497990, 127.027912),
    "BS_GANGNAM_NOARS" to Pair(37.500622, 127.036456),
    "BS_SADANG" to Pair(37.476538, 126.981544),
    "BS_PANGYO" to Pair(37.394761, 127.112217)
)

@Composable
fun BusTabContent(onLaunchOverlay: (MultimodalTrip) -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var gpsStatus by remember { mutableStateOf("GPS로 가장 가까운 버스 정류장을 찾는 중...") }
    var userLatLng by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var selectedStop by remember { mutableStateOf(BusApiFixed.sampleStops.first()) }

    fun applyLocation(lat: Double, lng: Double) {
        userLatLng = Pair(lat, lng)
        val out = FloatArray(1)
        var bestStop = BusApiFixed.sampleStops.first()
        var bestDist = Float.MAX_VALUE
        for (st in BusApiFixed.sampleStops) {
            val c = BUS_STOP_COORDS_MAP[st.id] ?: continue
            android.location.Location.distanceBetween(lat, lng, c.first, c.second, out)
            if (out[0] < bestDist) {
                bestDist = out[0]
                bestStop = st
            }
        }
        selectedStop = bestStop
        val distLabel = if (bestDist < 1000f) "${bestDist.toInt()}m" else String.format("%.1fkm", bestDist / 1000f)
        gpsStatus = "📍 현재 위치 기준 가장 가까운 정류장: ${bestStop.name} ($distLabel)"
    }

    fun refreshBusGps() {
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            gpsStatus = "위치 권한을 허용하면 가까운 정류장을 자동으로 찾습니다."
            return
        }
        gpsStatus = "GPS 위치 확인 중..."
        val cached = SubwayOverlayService.currentLocationFlow.value
        if (cached != null) {
            applyLocation(cached.latitude, cached.longitude)
        }
        runCatching {
            val fused = com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(context)
            fused.getCurrentLocation(com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener { loc ->
                    if (loc != null) applyLocation(loc.latitude, loc.longitude)
                    else {
                        fused.lastLocation.addOnSuccessListener { last ->
                            if (last != null) applyLocation(last.latitude, last.longitude)
                            else gpsStatus = "GPS 신호를 잡는 중입니다. 잠시 후 다시 눌러주세요."
                        }
                    }
                }
        }
    }

    LaunchedEffect(Unit) { refreshBusGps() }

    val stops = remember(query, userLatLng) {
        val q = query.trim()
        val filtered = BusApiFixed.sampleStops.filter {
            q.isEmpty() || it.name.contains(q) || it.nearSubway.contains(q) || it.routes.any { r -> r.contains(q) }
        }
        val cur = userLatLng
        if (cur == null) filtered
        else {
            val out = FloatArray(1)
            filtered.sortedBy { st ->
                val c = BUS_STOP_COORDS_MAP[st.id]
                if (c == null) Float.MAX_VALUE
                else {
                    android.location.Location.distanceBetween(cur.first, cur.second, c.first, c.second, out)
                    out[0]
                }
            }
        }
    }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            ElevatedCard(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(gpsStatus, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF10B981), modifier = Modifier.weight(1f))
                    TextButton(onClick = { refreshBusGps() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                        Text("재탐색", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("버스 번호(33, 511, 21) 또는 정류장 검색") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(stops) { stop ->
                    FilterChip(selected = stop.id == selectedStop.id, onClick = { selectedStop = stop }, label = { Text(stop.name, fontSize = 12.sp) })
                }
            }
        }
        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${selectedStop.region} · ${if (selectedStop.arsId.isNotBlank()) "정류장 ${selectedStop.arsId}" else "stationId 자동 보완"}", fontSize = 11.sp, color = Color(0xFF10B981), fontWeight = FontWeight.Bold)
                    Text(selectedStop.name, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                    Text("🚇 ${selectedStop.nearSubway}역 도보 ${selectedStop.walkMin}분 환승 연계", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HorizontalDivider()
                    selectedStop.routes.forEachIndexed { idx, routeNo ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable {
                                    onLaunchOverlay(
                                        MultimodalTrip(
                                            id = "bus_$routeNo",
                                            title = "$routeNo 번 버스",
                                            originLabel = selectedStop.name,
                                            destLabel = "${selectedStop.nearSubway}역 환승",
                                            legs = listOf(BusLeg(routeNo, "R$routeNo", selectedStop.region, selectedStop.name, selectedStop.id, selectedStop.arsId, "${selectedStop.nearSubway}역", listOf(selectedStop.name, "${selectedStop.nearSubway}역")))
                                        )
                                    )
                                }
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${routeNo}번 버스", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                            Text("${(idx + 2)}분 후 도착 · 팝업 켜기", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsTabContent(
    settings: PopupSettings,
    permStatus: AppPermissionStatus,
    onRequestLocation: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenOnboarding: () -> Unit = {},
    onUpdate: (PopupSettings) -> Unit
) {
    val ctx = LocalContext.current
    val sp = remember { ctx.getSharedPreferences(PREF_TRIPS, Context.MODE_PRIVATE) }
    var apiKey by remember { mutableStateOf((sp.getString("bus_api_key", "") ?: "").ifBlank { DEFAULT_BUS_API_KEY }) }
    var subwayKey by remember { mutableStateOf((sp.getString(KEY_SUBWAY_API_KEY, "") ?: "").ifBlank { DEFAULT_SUBWAY_API_KEY }) }
    var keyDiagnosis by remember {
        mutableStateOf(
            if (apiKey.isNotBlank()) "✓ 저장된 인증키가 적용되어 있습니다. (${BusApiFixed.diagnoseKey(apiKey)})"
            else "공공데이터포털 / 서울시 일반 인증키를 입력해 저장·진단하세요."
        )
    }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onOpenOnboarding,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("🚀 내 출퇴근 경로 새로 설정 (10초 마법사)", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Text("필수 권한 관리 (GPS · 알림 · 팝업)", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)

                    PermissionRow(
                        title = "GPS 위치 권한",
                        subtitle = "현재 역·정류장 자동 추적에 필요",
                        granted = permStatus.hasLocation,
                        onGrant = onRequestLocation
                    )
                    PermissionRow(
                        title = "알림 권한",
                        subtitle = "하차·환승 전 상단 알림 표시",
                        granted = permStatus.hasNotification,
                        onGrant = onRequestLocation
                    )
                    PermissionRow(
                        title = "다른 앱 위에 표시",
                        subtitle = "플로팅 미니 팝업 전광판 표시",
                        granted = permStatus.hasOverlay,
                        onGrant = onOpenOverlaySettings
                    )

                    TextButton(onClick = onOpenAppSettings, modifier = Modifier.align(Alignment.End)) {
                        Text("안드로이드 앱 상세 설정 열기 ›", fontSize = 12.sp)
                    }
                }
            }
        }

        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("미니 팝업 및 알림 설정", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                    Text("팝업 진하기: ${(settings.opacity * 100).toInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Slider(value = settings.opacity, onValueChange = { onUpdate(settings.copy(opacity = it)) }, valueRange = 0.55f..1.0f)
                    Text("팝업 글자 크기: ${(settings.fontScale * 100).toInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Slider(value = settings.fontScale, onValueChange = { onUpdate(settings.copy(fontScale = it)) }, valueRange = 0.85f..1.25f)
                    var ttsTestStatus by remember { mutableStateOf<String?>(null) }
                    val testTtsHolder = remember { arrayOfNulls<TextToSpeech>(1) }
                    DisposableEffect(Unit) {
                        onDispose {
                            runCatching { testTtsHolder[0]?.stop(); testTtsHolder[0]?.shutdown() }
                            testTtsHolder[0] = null
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("음성 안내 (TTS)", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Switch(checked = settings.ttsEnabled, onCheckedChange = { onUpdate(settings.copy(ttsEnabled = it)) })
                    }
                    if (settings.ttsEnabled) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("음성 안내 범위 선택", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val actionOnly = settings.ttsActionStopsOnly
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (actionOnly) Color(0xFF2563EB) else MaterialTheme.colorScheme.surfaceVariant)
                                        .clickable { onUpdate(settings.copy(ttsActionStopsOnly = true)) }
                                        .padding(vertical = 9.dp, horizontal = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "환승·도착역만",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (actionOnly) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (!actionOnly) Color(0xFF2563EB) else MaterialTheme.colorScheme.surfaceVariant)
                                        .clickable { onUpdate(settings.copy(ttsActionStopsOnly = false)) }
                                        .padding(vertical = 9.dp, horizontal = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "매 정류장·역 모두",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (!actionOnly) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                            Text(
                                if (settings.ttsActionStopsOnly) "갈아탈 역과 최종 하차역(직전 준비 + 도착)만 음성으로 안내합니다."
                                else "지나가는 모든 역·정류장마다 다음 정차역을 음성으로 안내합니다.",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            ttsTestStatus = "음성 엔진 연결 중..."
                            runCatching { testTtsHolder[0]?.stop(); testTtsHolder[0]?.shutdown() }
                            testTtsHolder[0] = TextToSpeech(ctx.applicationContext) { status ->
                                if (status == TextToSpeech.SUCCESS) {
                                    runCatching {
                                        val eng = testTtsHolder[0] ?: return@runCatching
                                        val res = eng.setLanguage(Locale.KOREAN)
                                        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                                            eng.setLanguage(Locale.getDefault())
                                            ttsTestStatus = "⚠ 한국어 음성 데이터가 없어 기본 음성으로 재생합니다."
                                        } else {
                                            ttsTestStatus = "✓ 한국어 음성 안내가 정상 작동합니다. (미디어 볼륨 확인)"
                                        }
                                        eng.setAudioAttributes(
                                            AudioAttributes.Builder()
                                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                                .build()
                                        )
                                        val p = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
                                        eng.speak("다음 정류장은 제물포역입니다. 내릴 준비를 하세요.", TextToSpeech.QUEUE_FLUSH, p, "tts_test")
                                    }
                                } else {
                                    ttsTestStatus = "⚠ 휴대폰 TTS 엔진을 찾을 수 없습니다. 설정 > 일반 > 글자 읽어주기에서 삼성/Google TTS를 확인하세요."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("🔊 음성 안내 테스트 듣기", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    if (ttsTestStatus != null) {
                        Text(ttsTestStatus ?: "", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("API 키 저장 및 자동 진단", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = {
                            apiKey = it
                            sp.edit().putString("bus_api_key", it.trim()).apply()
                        },
                        label = { Text("공공데이터포털 버스 인증키") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = subwayKey,
                        onValueChange = {
                            subwayKey = it
                            sp.edit().putString(KEY_SUBWAY_API_KEY, it.trim()).apply()
                        },
                        label = { Text("서울시 지하철 실시간 API 키 (미입력 시 샘플키 자동)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Button(
                        onClick = {
                            val trimmed = apiKey.trim()
                            val trimmedSub = subwayKey.trim()
                            apiKey = trimmed
                            subwayKey = trimmedSub
                            sp.edit()
                                .putString("bus_api_key", trimmed)
                                .putString(KEY_SUBWAY_API_KEY, trimmedSub)
                                .apply()
                            keyDiagnosis = if (trimmed.isNotEmpty()) {
                                "✓ 인증키가 저장되었습니다. " + BusApiFixed.diagnoseKey(trimmed)
                            } else {
                                BusApiFixed.diagnoseKey(trimmed)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("인증키 저장 및 진단", fontWeight = FontWeight.Bold)
                    }
                    Text(keyDiagnosis, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun PermissionRow(title: String, subtitle: String, granted: Boolean, onGrant: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (granted) {
            Text("✓ 허용됨", color = Color(0xFF10B981), fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
        } else {
            Button(onClick = onGrant, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) {
                Text("허용하기", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun parseColorSafe(hex: String): Color = runCatching {
    Color(android.graphics.Color.parseColor(hex))
}.getOrDefault(Color(0xFF2563EB))
