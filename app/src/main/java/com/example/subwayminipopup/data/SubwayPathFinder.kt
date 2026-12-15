package com.example.subwayminipopup.data

import com.example.subwayminipopup.bus.BusApiFixed
import java.util.PriorityQueue
import kotlin.math.max
import kotlin.math.roundToInt

data class PlaceCandidate(
    val kind: String, // "bus" or "subway"
    val name: String,
    val subLabel: String,
    val busStop: BusStopSample? = null
)

class SubwayPathFinder(private val repo: SubwayDataRepository) {

    private data class Edge(val toId: String, val cost: Double)
    private data class Node(val id: String, val dist: Double) : Comparable<Node> {
        override fun compareTo(other: Node): Int = dist.compareTo(other.dist)
    }

    private val stationById: Map<String, StationInfo> = repo.stations.associateBy { it.id }
    private val adj: Map<String, List<Edge>> = buildGraph()

    private fun buildGraph(): Map<String, List<Edge>> {
        val map = HashMap<String, MutableList<Edge>>()
        fun add(u: String, v: String, cost: Double) {
            map.getOrPut(u) { mutableListOf() }.add(Edge(v, cost))
        }

        val byLine = repo.stations.groupBy { it.line }
        for ((line, list) in byLine) {
            val sorted = list.sortedBy { it.seq }
            for (i in 0 until sorted.lastIndex) {
                add(sorted[i].id, sorted[i + 1].id, 2.2)
                add(sorted[i + 1].id, sorted[i].id, 2.2)
            }
            if (line == "2호선" && sorted.size > 10) {
                add(sorted.first().id, sorted.last().id, 2.2)
                add(sorted.last().id, sorted.first().id, 2.2)
            }
        }

        for ((_, group) in repo.stationsByName) {
            if (group.size > 1) {
                for (i in group.indices) {
                    for (j in i + 1 until group.size) {
                        add(group[i].id, group[j].id, 4.5)
                        add(group[j].id, group[i].id, 4.5)
                    }
                }
            }
        }
        return map
    }


    companion object {
        val LINE1_GYEONGIN_EXPRESS = listOf(
            "동인천", "제물포", "주안", "동암", "부평", "송내", "부천", "역곡", "개봉", "구로", "신도림", "영등포", "노량진", "용산"
        )
    }

    fun buildCustomSubwayLeg(fromName: String, toName: String, isExpress: Boolean): SubwayLeg? {
        val cleanO = fromName.trim().removeSuffix("역")
        val cleanD = toName.trim().removeSuffix("역")
        if (cleanO.isEmpty() || cleanD.isEmpty() || cleanO == cleanD) return null

        if (isExpress) {
            val i1 = LINE1_GYEONGIN_EXPRESS.indexOf(cleanO)
            val i2 = LINE1_GYEONGIN_EXPRESS.indexOf(cleanD)
            if (i1 >= 0 && i2 >= 0) {
                val stops = if (i1 <= i2) LINE1_GYEONGIN_EXPRESS.subList(i1, i2 + 1)
                else LINE1_GYEONGIN_EXPRESS.subList(i2, i1 + 1).reversed()
                val est = max(4, (stops.size - 1) * 3)
                return SubwayLeg(
                    line = "1호선",
                    fromStation = cleanO,
                    toStation = cleanD,
                    stations = stops,
                    transferDoor = "4-2",
                    quickExitDoor = "5-1",
                    lastTrainTime = repo.getLastTrain(cleanO, if (i1 <= i2) "+" else "-"),
                    colorHex = "#0052A4",
                    estimatedMinutes = est,
                    isExpress = true
                )
            }
        }

        val legs = findSubwayLegs(cleanO, cleanD)
        val first = legs.firstOrNull() ?: return SubwayLeg(
            line = "지하철",
            fromStation = cleanO,
            toStation = cleanD,
            stations = listOf(cleanO, cleanD),
            transferDoor = "4-2",
            quickExitDoor = "5-1",
            lastTrainTime = "23:50",
            colorHex = "#0052A4",
            estimatedMinutes = 12,
            isExpress = isExpress
        )
        return if (legs.size == 1) {
            first.copy(
                isExpress = isExpress,
                estimatedMinutes = if (isExpress) max(3, (first.estimatedMinutes * 0.75).roundToInt()) else first.estimatedMinutes
            )
        } else {
            // Combine stations if user requested a custom single segment across lines
            val combined = legs.flatMapIndexed { idx, l -> if (idx == 0) l.stations else l.stations.drop(1) }
            first.copy(
                toStation = cleanD,
                stations = combined,
                estimatedMinutes = legs.sumOf { it.estimatedMinutes },
                isExpress = isExpress
            )
        }
    }

    fun searchCandidates(rawQuery: String): List<PlaceCandidate> {
        val q = rawQuery.trim()
        if (q.isEmpty()) return emptyList()
        val out = mutableListOf<PlaceCandidate>()

        for (b in BusApiFixed.sampleStops) {
            if (b.name.contains(q, ignoreCase = true) || b.routes.any { it.contains(q) }) {
                out.add(PlaceCandidate("bus", b.name, "${b.region} 정류장 · ${b.routes.take(3).joinToString(",")}", b))
            }
        }

        val seen = HashSet<String>()
        for (st in repo.stations) {
            val cleanQ = q.removeSuffix("역")
            if ((st.name.contains(q, ignoreCase = true) || (cleanQ.isNotEmpty() && st.name.contains(cleanQ, ignoreCase = true))) && seen.add(st.name)) {
                val lines = repo.stationsByName[st.name]?.joinToString("·") { it.line } ?: st.line
                out.add(PlaceCandidate("subway", st.name, "지하철 · $lines"))
                if (out.size >= 10) break
            }
        }
        return out.take(10)
    }

    fun findSubwayLegs(originName: String, destName: String): List<SubwayLeg> {
        val cleanO = originName.trim().removeSuffix("역")
        val cleanD = destName.trim().removeSuffix("역")
        val starts = repo.stationsByName[cleanO] ?: return emptyList()
        val ends = (repo.stationsByName[cleanD] ?: return emptyList()).map { it.id }.toSet()
        if (cleanO == cleanD) return emptyList()

        val dist = HashMap<String, Double>()
        val prev = HashMap<String, String>()
        val pq = PriorityQueue<Node>()
        for (s in starts) {
            dist[s.id] = 0.0
            pq.add(Node(s.id, 0.0))
        }

        var reachedId: String? = null
        while (pq.isNotEmpty()) {
            val cur = pq.poll() ?: break
            if (cur.dist > (dist[cur.id] ?: Double.MAX_VALUE)) continue
            if (cur.id in ends) {
                reachedId = cur.id
                break
            }
            for (e in adj[cur.id].orEmpty()) {
                val nd = cur.dist + e.cost
                if (nd < (dist[e.toId] ?: Double.MAX_VALUE)) {
                    dist[e.toId] = nd
                    prev[e.toId] = cur.id
                    pq.add(Node(e.toId, nd))
                }
            }
        }

        val targetId = reachedId ?: return emptyList()
        val chain = mutableListOf<StationInfo>()
        var curr: String? = targetId
        while (curr != null) {
            stationById[curr]?.let { chain.add(it) }
            curr = prev[curr]
        }
        chain.reverse()
        if (chain.size < 2) return emptyList()

        val legs = mutableListOf<SubwayLeg>()
        var seg = mutableListOf(chain.first())
        for (i in 1 until chain.size) {
            if (chain[i].line == seg.last().line) {
                seg.add(chain[i])
            } else {
                if (seg.size > 1) legs.add(buildLeg(seg))
                seg = mutableListOf(chain[i])
            }
        }
        if (seg.size > 1) legs.add(buildLeg(seg))
        return legs
    }

    private fun buildLeg(seg: List<StationInfo>): SubwayLeg {
        val first = seg.first()
        val last = seg.last()
        val dir = if (last.seq >= first.seq) "+" else "-"
        val qe = repo.getQuickExit(last.id, dir)
        val lt = repo.getLastTrain(first.name, dir)
        return SubwayLeg(
            line = first.line,
            fromStation = first.name,
            toStation = last.name,
            stations = seg.map { it.name },
            transferDoor = qe?.transferDoors?.firstOrNull() ?: "4-2",
            quickExitDoor = qe?.exitDoors?.firstOrNull() ?: "5-1",
            lastTrainTime = lt,
            colorHex = first.colorHex,
            estimatedMinutes = max(2, ((seg.size - 1) * 2.1).roundToInt())
        )
    }

    fun planMultimodal(originQuery: String, destQuery: String): MultimodalTrip? {
        val oCand = searchCandidates(originQuery).firstOrNull() ?: return null
        val dCand = searchCandidates(destQuery).firstOrNull() ?: return null
        if (oCand.name == dCand.name) return null

        // 1. Direct bus route check (e.g., 인하대후문 -> 제일시장)
        if (oCand.kind == "bus" && dCand.kind == "bus") {
            val direct = BusApiFixed.findDirectBusLeg(oCand.name, dCand.name)
            if (direct != null) {
                val i1 = direct.stops.indexOfFirst { it.contains(oCand.name) || oCand.name.contains(it) }
                val i2 = direct.stops.indexOfFirst { it.contains(dCand.name) || dCand.name.contains(it) }
                val subStops = if (i1 >= 0 && i2 >= 0) {
                    if (i1 <= i2) direct.stops.subList(i1, i2 + 1)
                    else direct.stops.subList(i2, i1 + 1).reversed()
                } else listOf(oCand.name, dCand.name)
                val est = max(4, (subStops.size - 1) * 4)
                return MultimodalTrip(
                    id = "plan_bus_${direct.routeNo}",
                    title = "직통 버스 추천",
                    originLabel = oCand.name,
                    destLabel = dCand.name,
                    legs = listOf(
                        BusLeg(
                            routeNo = direct.routeNo,
                            routeId = "R${direct.routeNo}",
                            region = direct.region,
                            boardStopName = subStops.first(),
                            boardStopId = oCand.busStop?.id ?: "BS",
                            boardArsId = oCand.busStop?.arsId,
                            alightStopName = subStops.last(),
                            stops = subStops,
                            colorHex = direct.colorHex,
                            estimatedMinutes = est,
                            nextArrivalMinutes = 3
                        )
                    )
                )
            }
        }

        // 2. Multimodal: optional Bus -> Subway -> optional Bus
        val legs = mutableListOf<TripLeg>()
        val originSubway = if (oCand.kind == "subway") oCand.name else (oCand.busStop?.nearSubway ?: "주안")
        val destSubway = if (dCand.kind == "subway") dCand.name else (dCand.busStop?.nearSubway ?: "강남")

        if (oCand.kind == "bus" && oCand.busStop != null) {
            val b = oCand.busStop
            val routeNo = b.routes.firstOrNull() ?: "511"
            val rObj = BusApiFixed.sampleRoutes.firstOrNull { it.routeNo == routeNo }
            val hubName = "${originSubway}역"
            legs.add(
                BusLeg(
                    routeNo = routeNo,
                    routeId = "R$routeNo",
                    region = b.region,
                    boardStopName = b.name,
                    boardStopId = b.id,
                    boardArsId = b.arsId,
                    alightStopName = hubName,
                    stops = listOf(b.name, hubName),
                    colorHex = rObj?.colorHex ?: "#10B981",
                    estimatedMinutes = 8,
                    nextArrivalMinutes = 3
                )
            )
        }

        if (originSubway != destSubway) {
            val subLegs = findSubwayLegs(originSubway, destSubway)
            legs.addAll(subLegs)
        }

        if (dCand.kind == "bus" && dCand.busStop != null) {
            val b = dCand.busStop
            val routeNo = b.routes.firstOrNull() ?: "146"
            val rObj = BusApiFixed.sampleRoutes.firstOrNull { it.routeNo == routeNo }
            val hubName = "${destSubway}역"
            legs.add(
                BusLeg(
                    routeNo = routeNo,
                    routeId = "R$routeNo",
                    region = b.region,
                    boardStopName = hubName,
                    boardStopId = b.id,
                    boardArsId = b.arsId,
                    alightStopName = b.name,
                    stops = listOf(hubName, b.name),
                    colorHex = rObj?.colorHex ?: "#2563EB",
                    estimatedMinutes = 7,
                    nextArrivalMinutes = 4
                )
            )
        }

        if (legs.isEmpty()) return null
        return MultimodalTrip(
            id = "plan_${oCand.name}_${dCand.name}",
            title = "최적 통합 경로",
            originLabel = oCand.name,
            destLabel = dCand.name,
            legs = legs
        )
    }
}
