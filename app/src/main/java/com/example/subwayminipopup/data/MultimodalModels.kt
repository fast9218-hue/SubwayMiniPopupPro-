package com.example.subwayminipopup.data

data class StationInfo(
    val id: String,
    val name: String,
    val line: String,
    val colorHex: String,
    val seq: Int,
    val lat: Double,
    val lng: Double,
    val mps: Double
)

data class QuickExitInfo(
    val transferDoors: List<String>,
    val exitDoors: List<String>
)

data class BusStopSample(
    val id: String,
    val arsId: String,
    val name: String,
    val region: String,
    val nearSubway: String,
    val walkMin: Int,
    val routes: List<String>
)

sealed interface TripLeg {
    val label: String
    val colorHex: String
    val estimatedMinutes: Int
    val stopNames: List<String>
    fun reversed(): TripLeg
}

data class BusLeg(
    val routeNo: String,
    val routeId: String,
    val region: String,
    val boardStopName: String,
    val boardStopId: String,
    val boardArsId: String?,
    val alightStopName: String,
    val stops: List<String>,
    override val colorHex: String = "#10B981",
    override val estimatedMinutes: Int = 10,
    val nextArrivalMinutes: Int = 3
) : TripLeg {
    override val label: String get() = "버스 $routeNo"
    override val stopNames: List<String> get() = stops
    override fun reversed(): TripLeg = copy(
        boardStopName = alightStopName,
        alightStopName = boardStopName,
        stops = stops.reversed()
    )
}

data class SubwayLeg(
    val line: String,
    val fromStation: String,
    val toStation: String,
    val stations: List<String>,
    val transferDoor: String?,
    val quickExitDoor: String?,
    val lastTrainTime: String?,
    override val colorHex: String = "#0052A4",
    override val estimatedMinutes: Int = 20,
    val isExpress: Boolean = false
) : TripLeg {
    override val label: String get() = if (isExpress) "$line 급행" else line
    override val stopNames: List<String> get() = stations
    override fun reversed(): TripLeg = copy(
        fromStation = toStation,
        toStation = fromStation,
        stations = stations.reversed()
    )
}

data class MultimodalTrip(
    val id: String,
    val title: String,
    val originLabel: String,
    val destLabel: String,
    val legs: List<TripLeg>,
    val activeLegIndex: Int = 0,
    val activeStopIndex: Int = 0
) {
    val currentLeg: TripLeg? get() = legs.getOrNull(activeLegIndex)
    val nextLeg: TripLeg? get() = legs.getOrNull(activeLegIndex + 1)
    val totalMinutes: Int get() = legs.sumOf { it.estimatedMinutes } + ((legs.size - 1).coerceAtLeast(0) * 3)

    fun reversed(): MultimodalTrip = copy(
        id = "${id}_rev",
        title = "$title (반대방향)",
        originLabel = destLabel,
        destLabel = originLabel,
        legs = legs.reversed().map { it.reversed() },
        activeLegIndex = 0,
        activeStopIndex = 0
    )
}

data class PopupSettings(
    val opacity: Float = 0.95f,
    val fontScale: Float = 1.0f,
    val alertBeforeStops: Int = 1,
    val ttsEnabled: Boolean = false,
    val ttsActionStopsOnly: Boolean = true
)
