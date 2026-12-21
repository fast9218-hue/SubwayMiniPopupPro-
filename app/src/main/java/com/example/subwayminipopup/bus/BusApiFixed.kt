package com.example.subwayminipopup.bus

import com.example.subwayminipopup.data.BusStopSample
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.ceil

data class BusRouteSample(
    val routeNo: String,
    val type: String,
    val colorHex: String,
    val region: String,
    val stops: List<String>
)

data class BusArrivalFixed(
    val routeNo: String,
    val routeId: String,
    val predictMinutes: Int,
    val predictSeconds: Int,
    val remainStops: Int,
    val isLowPlate: Boolean = false
)

data class TagoBusStop(
    val cityCode: String,
    val nodeId: String,
    val nodeNo: String,
    val name: String,
    val lat: Double,
    val lng: Double
)

data class TagoRouteStop(
    val name: String,
    val nodeId: String,
    val lat: Double,
    val lng: Double,
    val order: Int
)

object BusApiFixed {
    private const val SEOUL_HTTPS = "https://ws.bus.go.kr/api/rest"
    private const val SEOUL_HTTP = "http://ws.bus.go.kr/api/rest"
    private const val GYEONGGI_V2 = "https://apis.data.go.kr/6410000"
    private const val TAGO_V1 = "https://apis.data.go.kr/1613000"

    val sampleStops = listOf(
        BusStopSample("BS_INHA_UNIV", "37102", "인하대후문", "인천", "인하대", 3, listOf("511", "516", "517", "21")),
        BusStopSample("BS_JEIL_MKT", "37329", "제일시장", "인천", "도화", 4, listOf("33", "511", "13", "21", "4")),
        BusStopSample("BS_MICHUHOL", "37088", "미추홀구청", "인천", "제물포", 4, listOf("511", "13", "21")),
        BusStopSample("BS_JEMULPO", "37496", "제물포역", "인천", "제물포", 2, listOf("33", "13", "21", "4", "511")),
        BusStopSample("BS_JUAN_N", "37214", "주안역북부정류장", "인천", "주안", 2, listOf("511", "514-1", "13", "21")),
        BusStopSample("BS_BUPYEONG", "40112", "부평역(북광장)", "인천", "부평", 2, listOf("30", "10", "160")),
        BusStopSample("BS_MYEONGHAK", "10042", "명학역", "경기", "명학", 2, listOf("10", "15", "350")),
        BusStopSample("BS_ANYANG", "10018", "안양역", "경기", "안양", 2, listOf("10", "15", "350", "5625")),
        BusStopSample("BS_SINDORIM", "17001", "신도림역(중)", "서울", "신도림", 2, listOf("160", "503", "600")),
        BusStopSample("BS_HONGDAE", "14015", "홍대입구역(중)", "서울", "홍대입구", 2, listOf("271", "602", "7016")),
        BusStopSample("BS_SEOUL_ST", "02003", "서울역버스환승센터", "서울", "서울역", 2, listOf("150", "402", "503")),
        BusStopSample("BS_GANGNAM", "22009", "강남역·강남역사거리", "서울", "강남", 2, listOf("146", "360", "740", "9404")),
        BusStopSample("BS_GANGNAM_NOARS", "", "역삼세무서(가상정류장)", "서울", "역삼", 3, listOf("146", "360", "740")),
        BusStopSample("BS_SADANG", "20001", "사당역(중)", "서울", "사당", 2, listOf("502", "540", "7780")),
        BusStopSample("BS_PANGYO", "207210", "판교역·낙생육교", "경기", "판교", 3, listOf("9404", "9007", "390"))
    )

    val sampleRoutes = listOf(
        BusRouteSample("33", "간선(인천)", "#10B981", "인천", listOf("제물포역", "수봉공원·수봉문화회관입구", "도화초·수봉도서관", "도화IC", "제일시장", "옛시민회관쉼터", "시민공원역")),
        BusRouteSample("511", "지선(인천)", "#10B981", "인천", listOf("인하대후문", "미추홀구청", "제일시장", "제물포역", "주안역북부정류장")),
        BusRouteSample("21", "일반(인천)", "#0EA5E9", "인천", listOf("인하대후문", "미추홀구청", "제일시장", "제물포역", "주안역북부정류장")),
        BusRouteSample("13", "일반(인천)", "#0EA5E9", "인천", listOf("제물포역", "미추홀구청", "제일시장", "주안역북부정류장")),
        BusRouteSample("4", "일반(인천)", "#0EA5E9", "인천", listOf("제물포역", "제일시장", "주안역북부정류장")),
        BusRouteSample("10", "일반(경기)", "#10B981", "경기", listOf("명학역", "안양역", "신도림역(중)")),
        BusRouteSample("146", "간선(서울)", "#2563EB", "서울", listOf("강남역·강남역사거리", "역삼세무서(가상정류장)")),
        BusRouteSample("360", "간선(서울)", "#2563EB", "서울", listOf("사당역(중)", "강남역·강남역사거리", "역삼세무서(가상정류장)")),
        BusRouteSample("160", "간선(서울)", "#2563EB", "서울", listOf("부평역(북광장)", "신도림역(중)", "서울역버스환승센터")),
        BusRouteSample("9404", "광역(서울/경기)", "#EF4444", "서울·경기", listOf("강남역·강남역사거리", "판교역·낙생육교"))
    )

    fun findDirectBusLeg(originStopName: String, destStopName: String): BusRouteSample? {
        return sampleRoutes.firstOrNull { r ->
            r.stops.any { it.contains(originStopName) || originStopName.contains(it) } &&
                r.stops.any { it.contains(destStopName) || destStopName.contains(it) }
        }
    }

    fun normalizeServiceKey(rawKey: String): String {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) return ""
        val decoded = runCatching {
            if (trimmed.contains("%")) URLDecoder.decode(trimmed, "UTF-8") else trimmed
        }.getOrDefault(trimmed)
        return URLEncoder.encode(decoded, "UTF-8")
    }

    fun diagnoseKey(rawKey: String): String {
        val trimmed = rawKey.trim()
        return when {
            trimmed.isEmpty() -> "키가 비어 있습니다. 미입력 시에도 내장 데이터로 경로 탐색/모의주행이 가능합니다."
            trimmed.contains("%") -> "✓ URL 인코딩된 일반 인증키로 인식되었습니다. 자동 디코딩 정규화 완료."
            trimmed.length >= 20 -> "✓ 디코딩된 일반 인증키로 인식되었습니다. TAGO 실시간 버스·정류장 연동 준비 완료."
            else -> "⚠ 키 길이가 너무 짧습니다. 공공데이터포털 일반 인증키를 확인해 주세요."
        }
    }

    private fun httpGetText(urlStr: String): String? = runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5500
            readTimeout = 5500
            requestMethod = "GET"
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() }
        conn.disconnect()
        if (code in 200..299) body else null
    }.getOrNull()

    private fun extractTagoItems(jsonBody: String?): List<JSONObject> {
        if (jsonBody.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(jsonBody)
            val body = root.optJSONObject("response")?.optJSONObject("body") ?: return@runCatching emptyList()
            val itemsObj = body.optJSONObject("items") ?: return@runCatching emptyList()
            val rawItem = itemsObj.opt("item") ?: return@runCatching emptyList()
            when (rawItem) {
                is JSONArray -> List(rawItem.length()) { i -> rawItem.optJSONObject(i) }.filterNotNull()
                is JSONObject -> listOf(rawItem)
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    suspend fun fetchNearbyBusStops(
        serviceKey: String,
        lat: Double,
        lng: Double
    ): List<TagoBusStop> = withContext(Dispatchers.IO) {
        val encodedKey = normalizeServiceKey(serviceKey)
        if (encodedKey.isEmpty()) return@withContext emptyList()
        val urlStr = "$TAGO_V1/BusSttnInfoInqireService/getCrdntPrxmtSttnList" +
            "?serviceKey=$encodedKey&gpsLati=$lat&gpsLong=$lng&numOfRows=20&pageNo=1&_type=json"
        val items = extractTagoItems(httpGetText(urlStr))
        items.mapNotNull { o ->
            val nodeId = o.optString("nodeid", "").trim()
            val name = o.optString("nodenm", "").trim()
            val city = o.optString("citycode", "").trim()
            val la = o.optDouble("gpslati", Double.NaN)
            val lo = o.optDouble("gpslong", Double.NaN)
            if (nodeId.isEmpty() || name.isEmpty() || la.isNaN() || lo.isNaN()) null
            else TagoBusStop(city, nodeId, o.optString("nodeno", "").trim(), name, la, lo)
        }
    }

    suspend fun fetchBusRouteStops(
        serviceKey: String,
        cityCode: String,
        routeNo: String
    ): List<TagoRouteStop> = withContext(Dispatchers.IO) {
        val encodedKey = normalizeServiceKey(serviceKey)
        if (encodedKey.isEmpty() || cityCode.isBlank()) return@withContext emptyList()
        val cleanNo = routeNo.trim().removeSuffix("번")
        val encRouteNo = runCatching { URLEncoder.encode(cleanNo, "UTF-8") }.getOrDefault(cleanNo)

        val routeListUrl = "$TAGO_V1/BusRouteInfoInqireService/getRouteNoList" +
            "?serviceKey=$encodedKey&cityCode=$cityCode&routeNo=$encRouteNo&numOfRows=15&pageNo=1&_type=json"
        val routeItems = extractTagoItems(httpGetText(routeListUrl))
        val matchedRoute = routeItems.firstOrNull {
            it.optString("routeno", "").trim().equals(cleanNo, ignoreCase = true)
        } ?: routeItems.firstOrNull() ?: return@withContext emptyList()

        val routeId = matchedRoute.optString("routeid", "").trim()
        if (routeId.isEmpty()) return@withContext emptyList()
        val encRouteId = runCatching { URLEncoder.encode(routeId, "UTF-8") }.getOrDefault(routeId)

        val stopsUrl = "$TAGO_V1/BusRouteInfoInqireService/getRouteAcctoThrghSttnList" +
            "?serviceKey=$encodedKey&cityCode=$cityCode&routeId=$encRouteId&numOfRows=250&pageNo=1&_type=json"
        val stopItems = extractTagoItems(httpGetText(stopsUrl))
        stopItems.mapNotNull { o ->
            val name = o.optString("nodenm", "").trim()
            val nodeId = o.optString("nodeid", "").trim()
            val la = o.optDouble("gpslati", Double.NaN)
            val lo = o.optDouble("gpslong", Double.NaN)
            val ord = o.optInt("nodeord", 0)
            if (name.isEmpty() || la.isNaN() || lo.isNaN()) null
            else TagoRouteStop(name, nodeId, la, lo, ord)
        }.sortedBy { it.order }
    }

    suspend fun fetchTagoArrivals(
        serviceKey: String,
        cityCode: String,
        nodeId: String,
        routeNoFilter: String? = null
    ): List<BusArrivalFixed> = withContext(Dispatchers.IO) {
        val encodedKey = normalizeServiceKey(serviceKey)
        if (encodedKey.isEmpty() || cityCode.isBlank() || nodeId.isBlank()) return@withContext emptyList()
        val encNode = runCatching { URLEncoder.encode(nodeId.trim(), "UTF-8") }.getOrDefault(nodeId.trim())
        val urlStr = "$TAGO_V1/ArvlInfoInqireService/getSttnAcctoArvlPrearngeInfoList" +
            "?serviceKey=$encodedKey&cityCode=$cityCode&nodeId=$encNode&numOfRows=30&pageNo=1&_type=json"
        val items = extractTagoItems(httpGetText(urlStr))
        val cleanFilter = routeNoFilter?.trim()?.removeSuffix("번").orEmpty()
        items.mapNotNull { o ->
            val rNo = o.optString("routeno", "").trim()
            if (rNo.isEmpty()) return@mapNotNull null
            if (cleanFilter.isNotEmpty() && !rNo.equals(cleanFilter, ignoreCase = true)) return@mapNotNull null
            val sec = o.optInt("arrtime", -1)
            if (sec < 0) return@mapNotNull null
            val min = ceil(sec / 60.0).toInt().coerceAtLeast(1)
            val prevCnt = o.optInt("arrprevstationcnt", 0)
            val low = o.optString("vehicletp", "").contains("저상")
            BusArrivalFixed(
                routeNo = rNo,
                routeId = o.optString("routeid", ""),
                predictMinutes = min,
                predictSeconds = sec,
                remainStops = prevCnt,
                isLowPlate = low
            )
        }.sortedBy { it.predictSeconds }
    }

    private fun extractSeoulItems(jsonBody: String?): List<JSONObject> {
        if (jsonBody.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(jsonBody)
            val msgBody = root.optJSONObject("msgBody") ?: return@runCatching emptyList()
            val raw = msgBody.opt("itemList") ?: return@runCatching emptyList()
            when (raw) {
                is JSONArray -> List(raw.length()) { i -> raw.optJSONObject(i) }.filterNotNull()
                is JSONObject -> listOf(raw)
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    suspend fun fetchSeoulNearbyStops(
        serviceKey: String,
        lat: Double,
        lng: Double
    ): List<TagoBusStop> = withContext(Dispatchers.IO) {
        val encodedKey = normalizeServiceKey(serviceKey)
        if (encodedKey.isEmpty()) return@withContext emptyList()
        val urlStr = "$SEOUL_HTTP/stationinfo/getStationByPos" +
            "?serviceKey=$encodedKey&tmX=$lng&tmY=$lat&radius=350&resultType=json"
        val items = extractSeoulItems(httpGetText(urlStr))
        items.mapNotNull { o ->
            val arsId = o.optString("arsId", "").trim()
            val stId = o.optString("stationId", "").trim()
            val name = o.optString("stationNm", "").trim()
            val la = o.optDouble("gpsY", Double.NaN)
            val lo = o.optDouble("gpsX", Double.NaN)
            val idVal = if (arsId.isNotEmpty() && arsId != "0") "SEOUL:$arsId" else if (stId.isNotEmpty()) "SEOUL:$stId" else ""
            if (idVal.isEmpty() || name.isEmpty() || la.isNaN() || lo.isNaN()) null
            else TagoBusStop("11", idVal, arsId, name, la, lo)
        }
    }

    suspend fun fetchSeoulBusRouteStops(
        serviceKey: String,
        routeNo: String
    ): List<TagoRouteStop> = withContext(Dispatchers.IO) {
        val encodedKey = normalizeServiceKey(serviceKey)
        if (encodedKey.isEmpty()) return@withContext emptyList()
        val cleanNo = routeNo.trim().removeSuffix("번")
        val encNo = runCatching { URLEncoder.encode(cleanNo, "UTF-8") }.getOrDefault(cleanNo)

        val listUrl = "$SEOUL_HTTP/busRouteInfo/getBusRouteList" +
            "?serviceKey=$encodedKey&strSrch=$encNo&resultType=json"
        val routes = extractSeoulItems(httpGetText(listUrl))
        val matched = routes.firstOrNull {
            it.optString("busRouteNm", "").trim().equals(cleanNo, ignoreCase = true)
        } ?: routes.firstOrNull() ?: return@withContext emptyList()

        val routeId = matched.optString("busRouteId", "").trim()
        if (routeId.isEmpty()) return@withContext emptyList()

        // Note: Seoul Open API endpoint spelling is literally "getStaionByRoute"
        val stopsUrl = "$SEOUL_HTTP/busRouteInfo/getStaionByRoute" +
            "?serviceKey=$encodedKey&busRouteId=$routeId&resultType=json"
        val stopItems = extractSeoulItems(httpGetText(stopsUrl))
        stopItems.mapNotNull { o ->
            val name = o.optString("stationNm", "").trim()
            val arsId = o.optString("arsId", "").trim()
            val stId = o.optString("station", "").trim()
            val la = o.optDouble("gpsY", Double.NaN)
            val lo = o.optDouble("gpsX", Double.NaN)
            val seq = o.optInt("seq", 0)
            val nodeId = if (arsId.isNotEmpty() && arsId != "0") "SEOUL:$arsId" else if (stId.isNotEmpty()) "SEOUL:$stId" else ""
            if (name.isEmpty() || la.isNaN() || lo.isNaN()) null
            else TagoRouteStop(name, nodeId, la, lo, seq)
        }.sortedBy { it.order }
    }

    suspend fun fetchSeoulBusArrivals(
        serviceKey: String,
        arsIdRaw: String,
        routeNoFilter: String? = null
    ): List<BusArrivalFixed> = withContext(Dispatchers.IO) {
        val encodedKey = normalizeServiceKey(serviceKey)
        val cleanArs = arsIdRaw.trim().removePrefix("SEOUL:")
        if (encodedKey.isEmpty() || cleanArs.isEmpty() || cleanArs == "0") return@withContext emptyList()
        val urlStr = "$SEOUL_HTTP/stationinfo/getStationByUid" +
            "?serviceKey=$encodedKey&arsId=$cleanArs&resultType=json"
        val items = extractSeoulItems(httpGetText(urlStr))
        val cleanFilter = routeNoFilter?.trim()?.removeSuffix("번").orEmpty()
        val out = ArrayList<BusArrivalFixed>()
        for (o in items) {
            val rNo = o.optString("rtNm", "").trim()
            if (rNo.isEmpty()) continue
            if (cleanFilter.isNotEmpty() && !rNo.equals(cleanFilter, ignoreCase = true)) continue
            val routeId = o.optString("busRouteId", "")
            val t1 = o.optInt("traTime1", -1)
            val msg1 = o.optString("arrmsg1", "")
            val t2 = o.optInt("traTime2", -1)
            val msg2 = o.optString("arrmsg2", "")
            fun addIfValid(sec: Int, msg: String) {
                val resolvedSec = when {
                    sec > 0 -> sec
                    msg.contains("곧 도착") || msg.contains("도착") -> 30
                    else -> {
                        val m = Regex("""(\d+)\s*분""").find(msg)?.groupValues?.get(1)?.toIntOrNull()
                        if (m != null) m * 60 else -1
                    }
                }
                if (resolvedSec < 0) return
                val stopsMatch = Regex("""(\d+)\s*번째\s*전""").find(msg)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                out.add(
                    BusArrivalFixed(
                        routeNo = rNo,
                        routeId = routeId,
                        predictMinutes = ceil(resolvedSec / 60.0).toInt().coerceAtLeast(1),
                        predictSeconds = resolvedSec,
                        remainStops = stopsMatch,
                        isLowPlate = msg.contains("저상")
                    )
                )
            }
            addIfValid(t1, msg1)
            addIfValid(t2, msg2)
        }
        out.sortedBy { it.predictSeconds }
    }

    suspend fun fetchArrivalsUnified(
        serviceKey: String,
        region: String,
        arsId: String?,
        stationId: String
    ): Result<List<BusArrivalFixed>> = withContext(Dispatchers.IO) {
        val encodedKey = normalizeServiceKey(serviceKey)
        if (encodedKey.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("공공데이터포털 인증키가 필요합니다."))
        }
        if (region == "인천" && stationId.startsWith("ICB")) {
            val list = fetchTagoArrivals(serviceKey, "23", stationId)
            return@withContext Result.success(list)
        }
        val urlStr = when {
            region == "서울" && !arsId.isNullOrBlank() && arsId != "0" ->
                "$SEOUL_HTTPS/stationinfo/getStationByUid?serviceKey=$encodedKey&arsId=$arsId"
            region == "서울" ->
                "$SEOUL_HTTPS/arrive/getArrInfoByRouteAll?serviceKey=$encodedKey&stId=$stationId"
            region == "경기" ->
                "$GYEONGGI_V2/busarrivalservice/v2/getBusArrivalListv2?serviceKey=$encodedKey&stationId=$stationId&format=json"
            else ->
                "$TAGO_V1/ArvlInfoInqireService/getSttnAcctoArvlPrearngeInfoList?serviceKey=$encodedKey&cityCode=23&nodeId=$stationId&_type=json"
        }
        runCatching {
            val body = httpGetText(urlStr) ?: error("네트워크 응답 없음")
            extractTagoItems(body).mapNotNull { o ->
                val rNo = o.optString("routeno", "").trim()
                val sec = o.optInt("arrtime", -1)
                if (rNo.isEmpty() || sec < 0) null
                else BusArrivalFixed(
                    routeNo = rNo,
                    routeId = o.optString("routeid", ""),
                    predictMinutes = ceil(sec / 60.0).toInt().coerceAtLeast(1),
                    predictSeconds = sec,
                    remainStops = o.optInt("arrprevstationcnt", 0),
                    isLowPlate = o.optString("vehicletp", "").contains("저상")
                )
            }
        }
    }
}
