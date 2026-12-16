package com.example.subwayminipopup

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
    var permStatus by remember { mutableStateOf(checkPermissions(context)) }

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
    }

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
                        onClick = { savedTrips.firstOrNull()?.let { onLaunchOverlay(it) } },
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
                    savedTrips = savedTrips,
                    permStatus = permStatus,
                    onRequestLocation = { requestLocationAndNotif() },
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onLaunchOverlay = onLaunchOverlay,
                    onDeleteTrip = { id ->
                        val next = savedTrips.filterNot { it.id == id }
                        if (next.isNotEmpty()) persistTrips(next)
                    },
                    onOpenCustomBuilder = {
                        openCustomBuilder = true
                        currentTab = AppTab.PLANNER
                    }
                )
                AppTab.PLANNER -> PlannerTabContent(
                    pathFinder = pathFinder,
                    initialCustomMode = openCustomBuilder,
                    externalOrigin = mapPickedOrigin,
                    externalDest = mapPickedDest,
                    onModeConsumed = { openCustomBuilder = false },
                    onLaunchOverlay = onLaunchOverlay,
                    onSaveTrip = { newTrip ->
                        persistTrips(listOf(newTrip) + savedTrips.filterNot { it.id == newTrip.id })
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
                    }
                )
                AppTab.BUS -> BusTabContent(onLaunchOverlay)
                AppTab.SETTINGS -> SettingsTabContent(
                    settings = settings,
                    permStatus = permStatus,
                    onRequestLocation = { requestLocationAndNotif() },
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onOpenAppSettings = onOpenAppSettings,
                    onUpdate = {
                        settings = it
                        TripStorage.saveSettings(context, it)
                        SubwayOverlayService.settingsFlow.value = it
                    }
                )
            }
        }
    }
}

@Composable
fun HomeTabContent(
    repo: SubwayDataRepository?,
    savedTrips: List<MultimodalTrip>,
    permStatus: AppPermissionStatus,
    onRequestLocation: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onLaunchOverlay: (MultimodalTrip) -> Unit,
    onDeleteTrip: (String) -> Unit,
    onOpenCustomBuilder: () -> Unit
) {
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
                    Text("제일시장→제물포(급행)→구로→명학처럼 나만의 경유역·급행 경로를 저장해 바로 실행하세요.", color = Color(0xFFE0E7FF), fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { savedTrips.firstOrNull()?.let { onLaunchOverlay(it) } },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF1D4ED8)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("첫 경로 안내 켜기", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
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

        items(savedTrips, key = { it.id }) { trip ->
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(trip.title, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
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

        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "주요 환승역 막차 가드 (${repo?.stations?.size ?: 930}개 역 실데이터)",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 14.sp
                    )
                    val hubs = listOf("제물포", "구로", "명학", "강남")
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        hubs.take(2).forEach { name ->
                            HubLastTrainTile(name, repo?.getLastTrain(name) ?: "23:53", Modifier.weight(1f))
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        hubs.drop(2).forEach { name ->
                            HubLastTrainTile(name, repo?.getLastTrain(name) ?: "00:05", Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HubLastTrainTile(name: String, time: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("${name}역", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(time, color = Color(0xFFF43F5E), fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
        }
    }
}

@Composable
fun PlannerTabContent(
    pathFinder: SubwayPathFinder?,
    initialCustomMode: Boolean,
    externalOrigin: String?,
    externalDest: String?,
    onModeConsumed: () -> Unit,
    onLaunchOverlay: (MultimodalTrip) -> Unit,
    onSaveTrip: (MultimodalTrip) -> Unit,
    onSaveCommutePair: (MultimodalTrip) -> Unit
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
            CustomRouteBuilderSection(pathFinder, onLaunchOverlay, onSaveTrip, onSaveCommutePair)
        } else {
            AutoSearchSection(pathFinder, externalOrigin, externalDest, onLaunchOverlay, onSaveTrip, onSaveCommutePair)
        }
    }
}

@Composable
fun CustomRouteBuilderSection(
    pathFinder: SubwayPathFinder?,
    onLaunchOverlay: (MultimodalTrip) -> Unit,
    onSaveTrip: (MultimodalTrip) -> Unit,
    onSaveCommutePair: (MultimodalTrip) -> Unit
) {
    var routeTitle by remember { mutableStateOf("내 맞춤 출근길") }
    var legs by remember { mutableStateOf<List<TripLeg>>(emptyList()) }
    var addBusMode by remember { mutableStateOf(true) }

    var busNo by remember { mutableStateOf("511") }
    var busBoard by remember { mutableStateOf("제일시장") }
    var busAlight by remember { mutableStateOf("제물포역") }

    var subFrom by remember { mutableStateOf("제물포") }
    var subTo by remember { mutableStateOf("구로") }
    var isExpress by remember { mutableStateOf(true) }
    var feedback by remember { mutableStateOf<String?>(null) }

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
                        label = { Text("예: 제일시장→명학 급행 출근") },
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
                        OutlinedTextField(value = busNo, onValueChange = { busNo = it }, label = { Text("버스 번호 (예: 511, 21)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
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
                        Text(feedback ?: "", color = Color(0xFF10B981), fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
                                    feedback = "'${trip.title}' 일반 경로로 저장되었습니다!"
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("일반 저장", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                            FilledTonalButton(
                                onClick = {
                                    val trip = MultimodalTrip(
                                        id = "custom_${System.currentTimeMillis()}",
                                        title = routeTitle.ifBlank { "나만의 경로" },
                                        originLabel = legs.first().stopNames.firstOrNull() ?: "출발",
                                        destLabel = legs.last().stopNames.lastOrNull() ?: "도착",
                                        legs = legs
                                    )
                                    onSaveCommutePair(trip)
                                    onLaunchOverlay(trip)
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("저장 후 바로 안내", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AutoSearchSection(
    pathFinder: SubwayPathFinder?,
    externalOrigin: String?,
    externalDest: String?,
    onLaunchOverlay: (MultimodalTrip) -> Unit,
    onSaveTrip: (MultimodalTrip) -> Unit,
    onSaveCommutePair: (MultimodalTrip) -> Unit
) {
    val keyboard = LocalSoftwareKeyboardController.current
    var originQuery by remember { mutableStateOf(externalOrigin ?: "인하대후문") }
    var destQuery by remember { mutableStateOf(externalDest ?: "제일시장") }
    LaunchedEffect(externalOrigin, externalDest) {
        if (!externalOrigin.isNullOrBlank()) originQuery = externalOrigin
        if (!externalDest.isNullOrBlank()) destQuery = externalDest
    }
    var searchResult by remember { mutableStateOf<MultimodalTrip?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var savedBanner by remember { mutableStateOf<String?>(null) }

    fun runSearch() {
        keyboard?.hide()
        savedBanner = null
        val pf = pathFinder ?: return
        val found = pf.planMultimodal(originQuery, destQuery)
        searchResult = found
        statusMessage = if (found == null) "'${originQuery}' → '${destQuery}' 경로를 찾지 못했습니다. 추천 정류장/역을 선택해 보세요." else null
    }

    LaunchedEffect(pathFinder) {
        if (pathFinder != null && searchResult == null) {
            searchResult = pathFinder.planMultimodal(originQuery, destQuery)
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
                        TextButton(onClick = { val t = originQuery; originQuery = destQuery; destQuery = t; runSearch() }) { Text("⇄ 전환", fontWeight = FontWeight.Bold) }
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
                                SuggestionChip(onClick = { originQuery = cand.name; runSearch() }, label = { Text("${if (cand.kind == "bus") "🚌 " else "🚇 "}${cand.name}", fontSize = 11.sp) })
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
                                SuggestionChip(onClick = { destQuery = cand.name; runSearch() }, label = { Text("${if (cand.kind == "bus") "🚌 " else "🚇 "}${cand.name}", fontSize = 11.sp) })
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
                                    savedBanner = "내 경로 목록(홈 화면)에 저장되었습니다!"
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("일반 경로 저장", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        }
                        if (savedBanner != null) Text(savedBanner ?: "", color = Color(0xFF10B981), fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
                label = { Text("버스 번호(511, 21) 또는 정류장 검색") },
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
    onUpdate: (PopupSettings) -> Unit
) {
    val ctx = LocalContext.current
    val sp = remember { ctx.getSharedPreferences("smp_pro_trips", Context.MODE_PRIVATE) }
    var apiKey by remember { mutableStateOf(sp.getString("bus_api_key", "") ?: "") }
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
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("음성 안내 (TTS)", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Switch(checked = settings.ttsEnabled, onCheckedChange = { onUpdate(settings.copy(ttsEnabled = it)) })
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
                        label = { Text("일반 인증키 (인코딩·디코딩 무관)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Button(
                        onClick = {
                            val trimmed = apiKey.trim()
                            apiKey = trimmed
                            sp.edit().putString("bus_api_key", trimmed).apply()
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
