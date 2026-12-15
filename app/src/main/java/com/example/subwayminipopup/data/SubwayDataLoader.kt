package com.example.subwayminipopup.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class SubwayDataRepository(
    val stations: List<StationInfo>,
    val quickExits: Map<String, Map<String, QuickExitInfo>>,
    val lastTrains: Map<String, Map<String, String>>,
    val schematicPos: Map<String, Pair<Float, Float>>,
    val riverPoints: List<Pair<Float, Float>>
) {
    val stationsByName: Map<String, List<StationInfo>> = stations.groupBy { it.name }

    fun getLastTrain(stationName: String, dir: String = "+"): String {
        val st = stationsByName[stationName]?.firstOrNull() ?: return "23:50"
        return lastTrains[st.id]?.get(dir) ?: lastTrains[st.id]?.values?.firstOrNull() ?: "23:50"
    }

    fun getQuickExit(stationId: String, dir: String = "+"): QuickExitInfo? {
        return quickExits[stationId]?.get(dir) ?: quickExits[stationId]?.values?.firstOrNull()
    }

    companion object {
        suspend fun load(context: Context): SubwayDataRepository = withContext(Dispatchers.IO) {
            val stations = ArrayList<StationInfo>()
            runCatching {
                val stationsText = context.assets.open("stations.json").bufferedReader().use { it.readText() }
                val arr = JSONArray(stationsText)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "")
                    val name = o.optString("name", "")
                    val line = o.optString("line", "")
                    if (id.isBlank() || name.isBlank()) continue
                    stations.add(
                        StationInfo(
                            id = id,
                            name = name,
                            line = line.ifBlank { "1호선" },
                            colorHex = o.optString("color", "#0052A4"),
                            seq = o.optInt("seq", i),
                            lat = o.optDouble("lat", 37.5),
                            lng = o.optDouble("lng", 127.0),
                            mps = o.optDouble("mps", 12.5)
                        )
                    )
                }
            }

            val quickExits = HashMap<String, Map<String, QuickExitInfo>>()
            runCatching {
                val qeText = context.assets.open("quick_exit.json").bufferedReader().use { it.readText() }
                val qeObj = JSONObject(qeText)
                for (stId in qeObj.keys()) {
                    val dirObj = qeObj.optJSONObject(stId) ?: continue
                    val dirMap = HashMap<String, QuickExitInfo>()
                    for (dir in dirObj.keys()) {
                        val item = dirObj.optJSONObject(dir) ?: continue
                        val sArr = item.optJSONArray("s")
                        val eArr = item.optJSONArray("e")
                        val sList = buildList {
                            if (sArr != null) for (k in 0 until sArr.length()) {
                                val v = sArr.optString(k, "")
                                if (v.isNotBlank()) add(v)
                            }
                        }
                        val eList = buildList {
                            if (eArr != null) for (k in 0 until eArr.length()) {
                                val v = eArr.optString(k, "")
                                if (v.isNotBlank()) add(v)
                            }
                        }
                        dirMap[dir] = QuickExitInfo(sList, eList)
                    }
                    quickExits[stId] = dirMap
                }
            }

            val lastTrains = HashMap<String, Map<String, String>>()
            runCatching {
                val ltText = context.assets.open("last_trains.json").bufferedReader().use { it.readText() }
                val ltObj = JSONObject(ltText)
                for (stId in ltObj.keys()) {
                    val dirObj = ltObj.optJSONObject(stId) ?: continue
                    val dirMap = HashMap<String, String>()
                    for (dir in dirObj.keys()) {
                        val times = dirObj.optJSONArray(dir)
                        if (times != null && times.length() > 0) {
                            val firstTime = times.optString(0, "")
                            if (firstTime.isNotBlank()) dirMap[dir] = firstTime
                        }
                    }
                    lastTrains[stId] = dirMap
                }
            }

            val schematicPos = HashMap<String, Pair<Float, Float>>()
            val riverPoints = ArrayList<Pair<Float, Float>>()
            runCatching {
                val schText = context.assets.open("schematic.json").bufferedReader().use { it.readText() }
                val schObj = JSONObject(schText)
                val posObj = schObj.optJSONObject("pos")
                if (posObj != null) {
                    for (stId in posObj.keys()) {
                        val xy = posObj.optJSONArray(stId)
                        if (xy != null && xy.length() >= 2) {
                            val x = xy.optDouble(0, Double.NaN)
                            val y = xy.optDouble(1, Double.NaN)
                            if (!x.isNaN() && !y.isNaN()) {
                                schematicPos[stId] = Pair(x.toFloat(), y.toFloat())
                            }
                        }
                    }
                }
                val riverArr = schObj.optJSONArray("river")
                if (riverArr != null) {
                    for (i in 0 until riverArr.length()) {
                        val pt = riverArr.optJSONArray(i)
                        if (pt != null && pt.length() >= 2) {
                            val x = pt.optDouble(0, Double.NaN)
                            val y = pt.optDouble(1, Double.NaN)
                            if (!x.isNaN() && !y.isNaN()) {
                                riverPoints.add(Pair(x.toFloat(), y.toFloat()))
                            }
                        }
                    }
                }
            }

            SubwayDataRepository(stations, quickExits, lastTrains, schematicPos, riverPoints)
        }
    }
}
