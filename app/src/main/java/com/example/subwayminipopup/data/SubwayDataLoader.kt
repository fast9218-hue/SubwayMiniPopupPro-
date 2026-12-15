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
            val stationsText = context.assets.open("stations.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(stationsText)
            val stations = ArrayList<StationInfo>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                stations.add(
                    StationInfo(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        line = o.getString("line"),
                        colorHex = o.optString("color", "#0052A4"),
                        seq = o.optInt("seq", i),
                        lat = o.optDouble("lat", 37.5),
                        lng = o.optDouble("lng", 127.0),
                        mps = o.optDouble("mps", 12.5)
                    )
                )
            }

            val qeText = context.assets.open("quick_exit.json").bufferedReader().use { it.readText() }
            val qeObj = JSONObject(qeText)
            val quickExits = HashMap<String, Map<String, QuickExitInfo>>()
            for (stId in qeObj.keys()) {
                val dirObj = qeObj.getJSONObject(stId)
                val dirMap = HashMap<String, QuickExitInfo>()
                for (dir in dirObj.keys()) {
                    val item = dirObj.getJSONObject(dir)
                    val sArr = item.optJSONArray("s")
                    val eArr = item.optJSONArray("e")
                    val sList = buildList {
                        if (sArr != null) for (k in 0 until sArr.length()) add(sArr.getString(k))
                    }
                    val eList = buildList {
                        if (eArr != null) for (k in 0 until eArr.length()) add(eArr.getString(k))
                    }
                    dirMap[dir] = QuickExitInfo(sList, eList)
                }
                quickExits[stId] = dirMap
            }

            val ltText = context.assets.open("last_trains.json").bufferedReader().use { it.readText() }
            val ltObj = JSONObject(ltText)
            val lastTrains = HashMap<String, Map<String, String>>()
            for (stId in ltObj.keys()) {
                val dirObj = ltObj.getJSONObject(stId)
                val dirMap = HashMap<String, String>()
                for (dir in dirObj.keys()) {
                    val times = dirObj.optJSONArray(dir)
                    if (times != null && times.length() > 0) {
                        dirMap[dir] = times.getString(0)
                    }
                }
                lastTrains[stId] = dirMap
            }

            val schText = context.assets.open("schematic.json").bufferedReader().use { it.readText() }
            val schObj = JSONObject(schText)
            val posObj = schObj.optJSONObject("pos")
            val schematicPos = HashMap<String, Pair<Float, Float>>()
            if (posObj != null) {
                for (stId in posObj.keys()) {
                    val xy = posObj.optJSONArray(stId)
                    if (xy != null && xy.length() >= 2) {
                        schematicPos[stId] = Pair(xy.getDouble(0).toFloat(), xy.getDouble(1).toFloat())
                    }
                }
            }
            val riverArr = schObj.optJSONArray("river")
            val riverPoints = ArrayList<Pair<Float, Float>>()
            if (riverArr != null) {
                for (i in 0 until riverArr.length()) {
                    val pt = riverArr.optJSONArray(i)
                    if (pt != null && pt.length() >= 2) {
                        riverPoints.add(Pair(pt.getDouble(0).toFloat(), pt.getDouble(1).toFloat()))
                    }
                }
            }

            SubwayDataRepository(stations, quickExits, lastTrains, schematicPos, riverPoints)
        }
    }
}
