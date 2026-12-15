package com.example.subwayminipopup.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.subwayminipopup.data.StationInfo
import com.example.subwayminipopup.data.SubwayDataRepository
import kotlin.math.hypot

private val FEATURED_LINES = listOf(
    "전체", "1호선", "2호선", "3호선", "4호선", "5호선", "6호선", "7호선", "8호선", "9호선",
    "인천1호선", "인천2호선", "수인분당선", "신분당선", "공항철도"
)

@Composable
fun LineMapScreen(
    repo: SubwayDataRepository?,
    isDark: Boolean,
    onPickOrigin: (String) -> Unit,
    onPickDest: (String) -> Unit
) {
    if (repo == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    var selectedLine by remember { mutableStateOf("전체") }
    var searchQuery by remember { mutableStateOf("") }
    var selectedStation by remember { mutableStateOf<StationInfo?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }

    // Pan & Zoom state in schematic world coordinates
    var scale by remember { mutableStateOf(0.055f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    // Pre-group stations by line & compute schematic bounds
    val stationsByLine = remember(repo) {
        repo.stations.groupBy { it.line }.mapValues { (_, list) -> list.sortedBy { it.seq } }
    }
    val transferNames = remember(repo) {
        repo.stationsByName.filter { it.value.size > 1 }.keys
    }

    fun focusOnStation(st: StationInfo) {
        val pt = repo.schematicPos[st.id] ?: return
        val targetScale = 0.14f
        scale = targetScale
        pan = Offset(-pt.first * targetScale, -pt.second * targetScale)
        selectedStation = st
    }

    val searchHits = remember(searchQuery, repo) {
        val q = searchQuery.trim().removeSuffix("역")
        if (q.isEmpty()) emptyList()
        else repo.stations.filter { it.name.contains(q, ignoreCase = true) }.distinctBy { it.name }.take(6)
    }

    val mapBg = if (isDark) Color(0xFF0A0F1A) else Color(0xFFF3F6FC)
    val riverColor = if (isDark) Color(0xFF173A5E) else Color(0xFFBBDDFB)
    val labelColorInt = if (isDark) android.graphics.Color.parseColor("#E2E8F0") else android.graphics.Color.parseColor("#0F172A")
    val labelHaloInt = if (isDark) android.graphics.Color.parseColor("#CC0A0F1A") else android.graphics.Color.parseColor("#DDFFFFFF")

    Box(modifier = Modifier.fillMaxSize().background(mapBg)) {
        // Interactive Schematic Canvas
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { canvasSize = it }
                .pointerInput(Unit) {
                    detectTransformGestures { _, panChange, zoomChange, _ ->
                        val newScale = (scale * zoomChange).coerceIn(0.022f, 0.35f)
                        scale = newScale
                        pan += panChange
                    }
                }
                .pointerInput(repo, scale, pan, selectedLine, canvasSize) {
                    detectTapGestures { tap ->
                        val cx = canvasSize.width / 2f
                        val cy = canvasSize.height / 2f
                        var best: StationInfo? = null
                        var bestDist = 42f
                        for (st in repo.stations) {
                            if (selectedLine != "전체" && !st.line.startsWith(selectedLine)) continue
                            val pt = repo.schematicPos[st.id] ?: continue
                            val sx = cx + pan.x + pt.first * scale
                            val sy = cy + pan.y + pt.second * scale
                            val d = hypot(tap.x - sx, tap.y - sy)
                            if (d < bestDist) {
                                bestDist = d
                                best = st
                            }
                        }
                        selectedStation = best
                    }
                }
        ) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            fun toScreen(pt: Pair<Float, Float>): Offset = Offset(cx + pan.x + pt.first * scale, cy + pan.y + pt.second * scale)

            // 1. Draw Han River ribbon
            if (repo.riverPoints.size >= 2) {
                val riverPath = Path()
                val first = toScreen(repo.riverPoints.first())
                riverPath.moveTo(first.x, first.y)
                for (i in 1 until repo.riverPoints.size) {
                    val p = toScreen(repo.riverPoints[i])
                    riverPath.lineTo(p.x, p.y)
                }
                drawPath(
                    path = riverPath,
                    color = riverColor,
                    style = Stroke(width = (14f * (scale / 0.06f)).coerceIn(8f, 38f), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }

            // 2. Draw all subway lines
            val baseStroke = (4.5f * (scale / 0.06f)).coerceIn(2.6f, 11f)
            for ((lineName, stList) in stationsByLine) {
                val isHighlighted = selectedLine == "전체" || lineName.startsWith(selectedLine)
                val lineColor = parseHexSafe(stList.firstOrNull()?.colorHex ?: "#0052A4")
                    .copy(alpha = if (isHighlighted) 0.95f else 0.14f)
                val path = Path()
                var started = false
                for (st in stList) {
                    val pt = repo.schematicPos[st.id] ?: continue
                    val p = toScreen(pt)
                    if (!started) {
                        path.moveTo(p.x, p.y)
                        started = true
                    } else {
                        path.lineTo(p.x, p.y)
                    }
                }
                if (lineName == "2호선" && stList.size > 10) {
                    repo.schematicPos[stList.first().id]?.let {
                        val p = toScreen(it)
                        path.lineTo(p.x, p.y)
                    }
                }
                if (started) {
                    drawPath(
                        path = path,
                        color = lineColor,
                        style = Stroke(
                            width = if (isHighlighted && selectedLine != "전체") baseStroke * 1.45f else baseStroke,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }
            }

            // 3. Draw stations + smart labels
            val showAllLabels = scale >= 0.11f || selectedLine != "전체"
            val showTransferLabels = scale >= 0.06f
            val drawnLabels = HashSet<String>()

            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = labelColorInt
                textSize = (22f * (scale / 0.08f)).coerceIn(18f, 32f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val haloPaint = Paint(textPaint).apply {
                color = labelHaloInt
                style = Paint.Style.STROKE
                strokeWidth = 6f
            }

            val dotR = (3.6f * (scale / 0.06f)).coerceIn(2.2f, 8.5f)
            for (st in repo.stations) {
                val isHighlighted = selectedLine == "전체" || st.line.startsWith(selectedLine)
                if (!isHighlighted) continue
                val pt = repo.schematicPos[st.id] ?: continue
                val p = toScreen(pt)
                if (p.x < -80f || p.x > size.width + 80f || p.y < -80f || p.y > size.height + 80f) continue

                val isSelected = selectedStation?.name == st.name
                val isTransfer = st.name in transferNames
                val stColor = parseHexSafe(st.colorHex)

                if (isSelected) {
                    drawCircle(color = Color(0xFF3B82F6).copy(alpha = 0.3f), radius = dotR * 3.1f, center = p)
                }
                if (isTransfer || isSelected) {
                    drawCircle(color = if (isDark) Color(0xFF0F172A) else Color.White, radius = dotR * 1.65f, center = p)
                    drawCircle(color = if (isSelected) Color(0xFF3B82F6) else stColor, radius = dotR * 1.65f, center = p, style = Stroke(width = 2.6f))
                } else {
                    drawCircle(color = Color.White, radius = dotR, center = p)
                    drawCircle(color = stColor, radius = dotR, center = p, style = Stroke(width = 1.8f))
                }

                val shouldLabel = isSelected || showAllLabels || (showTransferLabels && isTransfer)
                if (shouldLabel && drawnLabels.add(st.name)) {
                    val tx = p.x + dotR + 6f
                    val ty = p.y + (textPaint.textSize * 0.35f)
                    drawContext.canvas.nativeCanvas.drawText(st.name, tx, ty, haloPaint)
                    drawContext.canvas.nativeCanvas.drawText(st.name, tx, ty, textPaint)
                }
            }
        }

        // Top Search & Line Filter Overlay
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                tonalElevation = 6.dp,
                shadowElevation = 6.dp,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("노선도에서 역 찾기 (예: 제물포, 구로, 명학)", fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "지우기", modifier = Modifier.size(18.dp))
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (searchHits.isNotEmpty()) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                        ) {
                            items(searchHits) { st ->
                                SuggestionChip(
                                    onClick = {
                                        focusOnStation(st)
                                        searchQuery = ""
                                    },
                                    label = { Text("${st.name} (${st.line})", fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(FEATURED_LINES) { line ->
                    FilterChip(
                        selected = selectedLine == line,
                        onClick = {
                            selectedLine = line
                            if (line != "전체") {
                                val first = repo.stations.firstOrNull { it.line.startsWith(line) }
                                if (first != null) {
                                    repo.schematicPos[first.id]?.let { pt ->
                                        scale = 0.085f
                                        pan = Offset(-pt.first * scale, -pt.second * scale)
                                    }
                                }
                            } else {
                                scale = 0.055f
                                pan = Offset.Zero
                            }
                        },
                        label = { Text(line, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                    )
                }
            }
        }

        // Right-side Zoom Controls
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SmallFloatingActionButton(
                onClick = { scale = (scale * 1.35f).coerceAtMost(0.35f) },
                shape = CircleShape
            ) { Icon(Icons.Rounded.Add, contentDescription = "확대") }
            SmallFloatingActionButton(
                onClick = { scale = (scale / 1.35f).coerceAtLeast(0.022f) },
                shape = CircleShape
            ) { Icon(Icons.Rounded.Remove, contentDescription = "축소") }
            SmallFloatingActionButton(
                onClick = { scale = 0.055f; pan = Offset.Zero; selectedLine = "전체" },
                shape = CircleShape
            ) { Icon(Icons.Rounded.MyLocation, contentDescription = "전체 보기") }
        }

        // Bottom Station Info Sheet when a station is tapped
        val picked = selectedStation
        if (picked != null) {
            val linesAtStation = repo.stationsByName[picked.name].orEmpty()
            val qe = repo.getQuickExit(picked.id, "+")
            val lastPlus = repo.getLastTrain(picked.name, "+")
            val lastMinus = repo.getLastTrain(picked.name, "-")

            ElevatedCard(
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(14.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("${picked.name}역", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                                linesAtStation.take(3).forEach { ls ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(parseHexSafe(ls.colorHex))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(ls.line, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            Text(
                                text = "막차 상행 $lastPlus · 하행 $lastMinus" +
                                    (qe?.exitDoors?.firstOrNull()?.let { " · 빠른하차 $it" } ?: ""),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { selectedStation = null }) {
                            Icon(Icons.Rounded.Close, contentDescription = "닫기")
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onPickOrigin(picked.name) },
                            modifier = Modifier.weight(1f)
                        ) { Text("출발역으로 설정", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                        Button(
                            onClick = { onPickDest(picked.name) },
                            modifier = Modifier.weight(1f)
                        ) { Text("도착역으로 설정", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}

private fun parseHexSafe(hex: String): Color = runCatching {
    Color(android.graphics.Color.parseColor(hex))
}.getOrDefault(Color(0xFF0052A4))
