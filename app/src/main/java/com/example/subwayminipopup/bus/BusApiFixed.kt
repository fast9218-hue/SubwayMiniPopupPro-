package com.example.subwayminipopup.bus

import com.example.subwayminipopup.data.BusStopSample
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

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

object BusApiFixed {
    private const val SEOUL_HTTPS = "https://ws.bus.go.kr/api/rest"
    private const val GYEONGGI_V2 = "https://apis.data.go.kr/6410000"
    private const val TAGO_V1 = "https://apis.data.go.kr/1613000"

    val sampleStops = listOf(
        BusStopSample("BS_INHA_UNIV", "37102", "인하대후문", "인천", "인하대", 3, listOf("511", "516", "517", "21")),
        BusStopSample("BS_JEIL_MKT", "37095", "제일시장", "인천", "도화", 4, listOf("511", "13", "21", "4")),
        BusStopSample("BS_MICHUHOL", "37088", "미추홀구청", "인천", "제물포", 4, listOf("511", "13", "21")),
        BusStopSample("BS_JEMULPO", "37070", "제물포역", "인천", "제물포", 2, listOf("13", "21", "4", "511")),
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
            trimmed.length >= 20 -> "✓ 디코딩된 일반 인증키로 인식되었습니다. HTTPS 통합 요청 규격 준비 완료."
            else -> "⚠ 키 길이가 너무 짧습니다. 공공데이터포털 일반 인증키를 확인해 주세요."
        }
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
        val urlStr = when {
            region == "서울" && !arsId.isNullOrBlank() && arsId != "0" ->
                "$SEOUL_HTTPS/stationinfo/getStationByUid?serviceKey=$encodedKey&arsId=$arsId"
            region == "서울" ->
                "$SEOUL_HTTPS/arrive/getArrInfoByRouteAll?serviceKey=$encodedKey&stId=$stationId"
            region == "경기" ->
                "$GYEONGGI_V2/busarrivalservice/v2/getBusArrivalListv2?serviceKey=$encodedKey&stationId=$stationId&format=json"
            else ->
                "$TAGO_V1/ArvlInfoInqireService/getSttnAcctoArvlPrearngeInfoList?serviceKey=$encodedKey&nodeId=$stationId&_type=json"
        }
        runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                requestMethod = "GET"
            }
            val code = conn.responseCode
            conn.disconnect()
            if (code !in 200..299) error("HTTP $code")
            emptyList()
        }
    }
}
