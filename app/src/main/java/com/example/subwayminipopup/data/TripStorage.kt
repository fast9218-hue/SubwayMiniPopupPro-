package com.example.subwayminipopup.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object TripStorage {
    private const val PREF_NAME = "smp_pro_trips"
    private const val KEY_TRIPS = "custom_trips_v1"

    fun defaultTrips(): List<MultimodalTrip> = listOf(
        MultimodalTrip(
            id = "custom_jeil_myeonghak",
            title = "출근 (제일시장→명학 급행)",
            originLabel = "제일시장 (버스 33)",
            destLabel = "명학역 (1호선)",
            legs = listOf(
                BusLeg(
                    routeNo = "33",
                    routeId = "R33",
                    region = "인천",
                    boardStopName = "제일시장",
                    boardStopId = "BS_JEIL_MKT",
                    boardArsId = "37329",
                    alightStopName = "제물포역",
                    stops = listOf("제일시장", "도화1동행정복지센터", "도화초·수봉도서관", "수봉공원·수봉문화회관입구", "제물포역"),
                    colorHex = "#10B981",
                    estimatedMinutes = 8,
                    nextArrivalMinutes = 3
                ),
                SubwayLeg(
                    line = "1호선",
                    fromStation = "제물포",
                    toStation = "구로",
                    stations = listOf("제물포", "주안", "동암", "부평", "송내", "부천", "역곡", "개봉", "구로"),
                    transferDoor = "4-2",
                    quickExitDoor = "5-1",
                    lastTrainTime = "23:48",
                    colorHex = "#0052A4",
                    estimatedMinutes = 24,
                    isExpress = true
                ),
                SubwayLeg(
                    line = "1호선(경부)",
                    fromStation = "구로",
                    toStation = "명학",
                    stations = listOf("구로", "가산디지털단지", "독산", "금천구청", "석수", "관악", "안양", "명학"),
                    transferDoor = "3-4",
                    quickExitDoor = "4-4",
                    lastTrainTime = "00:05",
                    colorHex = "#0052A4",
                    estimatedMinutes = 18,
                    isExpress = false
                )
            )
        ),
        MultimodalTrip(
            id = "custom_myeonghak_jeil",
            title = "퇴근 (명학→제일시장 급행)",
            originLabel = "명학역 (1호선)",
            destLabel = "제일시장 (버스 33)",
            legs = listOf(
                SubwayLeg(
                    line = "1호선(경부)",
                    fromStation = "명학",
                    toStation = "구로",
                    stations = listOf("명학", "안양", "관악", "석수", "금천구청", "독산", "가산디지털단지", "구로"),
                    transferDoor = "4-2",
                    quickExitDoor = "5-1",
                    lastTrainTime = "23:55",
                    colorHex = "#0052A4",
                    estimatedMinutes = 18,
                    isExpress = false
                ),
                SubwayLeg(
                    line = "1호선",
                    fromStation = "구로",
                    toStation = "제물포",
                    stations = listOf("구로", "개봉", "역곡", "부천", "송내", "부평", "동암", "주안", "제물포"),
                    transferDoor = "3-4",
                    quickExitDoor = "4-4",
                    lastTrainTime = "00:08",
                    colorHex = "#0052A4",
                    estimatedMinutes = 24,
                    isExpress = true
                ),
                BusLeg(
                    routeNo = "33",
                    routeId = "R33",
                    region = "인천",
                    boardStopName = "제물포역",
                    boardStopId = "BS_JEMULPO",
                    boardArsId = "37496",
                    alightStopName = "제일시장",
                    stops = listOf("제물포역", "수봉공원·수봉문화회관입구", "도화초·수봉도서관", "도화IC", "제일시장"),
                    colorHex = "#10B981",
                    estimatedMinutes = 8,
                    nextArrivalMinutes = 4
                )
            )
        )
    )

    fun load(context: Context): List<MultimodalTrip> {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getString(KEY_TRIPS, null)
            ?: return defaultTrips()
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<MultimodalTrip>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val legsArr = o.getJSONArray("legs")
                val legs = mutableListOf<TripLeg>()
                for (j in 0 until legsArr.length()) {
                    val lo = legsArr.getJSONObject(j)
                    val stopsArr = lo.getJSONArray("stops")
                    val stops = List(stopsArr.length()) { k -> stopsArr.getString(k) }
                    if (lo.getString("type") == "bus") {
                        legs.add(
                            BusLeg(
                                routeNo = lo.getString("routeNo"),
                                routeId = lo.optString("routeId", "R"),
                                region = lo.optString("region", "수도권"),
                                boardStopName = lo.getString("boardStopName"),
                                boardStopId = lo.optString("boardStopId", "BS"),
                                boardArsId = lo.optString("boardArsId", "").ifBlank { null },
                                alightStopName = lo.getString("alightStopName"),
                                stops = stops,
                                colorHex = lo.optString("colorHex", "#10B981"),
                                estimatedMinutes = lo.optInt("estimatedMinutes", 8),
                                nextArrivalMinutes = lo.optInt("nextArrivalMinutes", 3)
                            )
                        )
                    } else {
                        legs.add(
                            SubwayLeg(
                                line = lo.getString("line"),
                                fromStation = lo.getString("fromStation"),
                                toStation = lo.getString("toStation"),
                                stations = stops,
                                transferDoor = lo.optString("transferDoor", "4-2"),
                                quickExitDoor = lo.optString("quickExitDoor", "5-1"),
                                lastTrainTime = lo.optString("lastTrainTime", "23:50"),
                                colorHex = lo.optString("colorHex", "#0052A4"),
                                estimatedMinutes = lo.optInt("estimatedMinutes", 20),
                                isExpress = lo.optBoolean("isExpress", false)
                            )
                        )
                    }
                }
                list.add(
                    MultimodalTrip(
                        id = o.getString("id"),
                        title = o.getString("title"),
                        originLabel = o.getString("originLabel"),
                        destLabel = o.getString("destLabel"),
                        legs = legs
                    )
                )
            }
            if (list.isEmpty()) defaultTrips() else list
        }.getOrElse { defaultTrips() }
    }

    fun save(context: Context, trips: List<MultimodalTrip>) {
        val arr = JSONArray()
        for (t in trips) {
            val o = JSONObject()
            o.put("id", t.id)
            o.put("title", t.title)
            o.put("originLabel", t.originLabel)
            o.put("destLabel", t.destLabel)
            val legsArr = JSONArray()
            for (l in t.legs) {
                val lo = JSONObject()
                val sArr = JSONArray()
                l.stopNames.forEach { sArr.put(it) }
                lo.put("stops", sArr)
                lo.put("colorHex", l.colorHex)
                lo.put("estimatedMinutes", l.estimatedMinutes)
                when (l) {
                    is BusLeg -> {
                        lo.put("type", "bus")
                        lo.put("routeNo", l.routeNo)
                        lo.put("routeId", l.routeId)
                        lo.put("region", l.region)
                        lo.put("boardStopName", l.boardStopName)
                        lo.put("boardStopId", l.boardStopId)
                        lo.put("boardArsId", l.boardArsId ?: "")
                        lo.put("alightStopName", l.alightStopName)
                        lo.put("nextArrivalMinutes", l.nextArrivalMinutes)
                    }
                    is SubwayLeg -> {
                        lo.put("type", "subway")
                        lo.put("line", l.line)
                        lo.put("fromStation", l.fromStation)
                        lo.put("toStation", l.toStation)
                        lo.put("transferDoor", l.transferDoor ?: "4-2")
                        lo.put("quickExitDoor", l.quickExitDoor ?: "5-1")
                        lo.put("lastTrainTime", l.lastTrainTime ?: "23:50")
                        lo.put("isExpress", l.isExpress)
                    }
                }
                legsArr.put(lo)
            }
            o.put("legs", legsArr)
            arr.put(o)
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TRIPS, arr.toString())
            .apply()
    }

    private const val KEY_OPACITY = "popup_opacity"
    private const val KEY_FONT_SCALE = "popup_font_scale"
    private const val KEY_ALERT_STOPS = "popup_alert_stops"
    private const val KEY_TTS = "popup_tts_enabled"
    private const val KEY_TTS_ACTION_ONLY = "popup_tts_action_only"
    private const val KEY_POS_X = "popup_pos_x"
    private const val KEY_POS_Y = "popup_pos_y"

    private const val KEY_LAST_CRASH = "last_crash_log"

    fun loadSettings(context: Context): PopupSettings = runCatching {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        PopupSettings(
            opacity = sp.getFloat(KEY_OPACITY, 0.92f).coerceIn(0.65f, 0.98f),
            fontScale = sp.getFloat(KEY_FONT_SCALE, 1.0f).coerceIn(0.85f, 1.35f),
            alertBeforeStops = sp.getInt(KEY_ALERT_STOPS, 1).coerceIn(1, 3),
            ttsEnabled = sp.getBoolean(KEY_TTS, false),
            ttsActionStopsOnly = sp.getBoolean(KEY_TTS_ACTION_ONLY, true)
        )
    }.getOrDefault(PopupSettings())

    fun saveSettings(context: Context, settings: PopupSettings) {
        runCatching {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putFloat(KEY_OPACITY, settings.opacity)
                .putFloat(KEY_FONT_SCALE, settings.fontScale)
                .putInt(KEY_ALERT_STOPS, settings.alertBeforeStops)
                .putBoolean(KEY_TTS, settings.ttsEnabled)
                .putBoolean(KEY_TTS_ACTION_ONLY, settings.ttsActionStopsOnly)
                .apply()
        }
    }

    fun loadPopupPos(context: Context): Pair<Int, Int>? = runCatching {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (!sp.contains(KEY_POS_X) || !sp.contains(KEY_POS_Y)) return null
        Pair(sp.getInt(KEY_POS_X, 28), sp.getInt(KEY_POS_Y, 140))
    }.getOrNull()

    fun savePopupPos(context: Context, x: Int, y: Int) {
        runCatching {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_POS_X, x)
                .putInt(KEY_POS_Y, y)
                .apply()
        }
    }

    fun saveLastCrash(context: Context, log: String) {
        runCatching {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_CRASH, log.take(800))
                .commit()
        }
    }

    fun popLastCrash(context: Context): String? = runCatching {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val msg = sp.getString(KEY_LAST_CRASH, null)
        if (msg != null) sp.edit().remove(KEY_LAST_CRASH).apply()
        msg
    }.getOrNull()
}
