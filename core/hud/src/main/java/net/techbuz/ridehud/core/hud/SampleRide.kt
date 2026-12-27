package net.techbuz.ridehud.core.hud

import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import net.techbuz.ridehud.core.protocol.LocalMetricProjection
import kotlin.math.hypot
import kotlin.math.max

class SamplePlace(val name: String, val kind: String, val x: Float, val y: Float)

// horizontal puts a road's name along the line at that x; otherwise it runs up the road at that y.
class SampleRoadName(val name: String, val road: RadarLine, val at: Float, val horizontal: Boolean)

// One made-up junction in metres, y north, so every theme picture on the phone and the watch shows the same moment: 120 m before a right turn.
object SampleRide {
    const val RIDER_X = 0f
    const val RIDER_Y = -120f
    const val SPEED_KMH = 42
    const val LEG_PROGRESS = 0.62f
    const val DISTANCE = "120 m"
    const val ROAD_NAME = "Lake Road"
    const val TELEMETRY = "42 km/h | 18:24"

    // Far enough for the 3D view to run out of screen before it runs out of road.
    private const val FAR = 2300f
    private const val EDGE = 900f

    private fun line(roadClass: CorridorRoadClass, vararg points: Int) =
        RadarLine(roadClass, FloatArray(points.size / 2) { points[it * 2].toFloat() }, FloatArray(points.size / 2) { points[it * 2 + 1].toFloat() }).also {
            // Roads that end at the edge of the map are carried on to the horizon.
            if (it.ys.last() == EDGE) it.ys[it.ys.lastIndex] = FAR
        }

    private fun polygon(vararg points: Int) =
        RadarPolygon(FloatArray(points.size / 2) { points[it * 2].toFloat() }, FloatArray(points.size / 2) { points[it * 2 + 1].toFloat() })

    private val station = line(CorridorRoadClass.MAJOR, -14, -900, -10, -420, 0, -120, 0, 0, 6, 150, -6, 360, 4, 900)
    private val lakeRoad = line(CorridorRoadClass.MEDIUM, 0, 0, 70, 14, 170, 52, 300, 70, 470, 60, 900, 120)
    private val millStreet = line(CorridorRoadClass.MEDIUM, -900, -50, -420, -34, -180, -8, 0, 0)
    private val hillRoad = line(CorridorRoadClass.MEDIUM, -300, -900, -292, -300, -286, -22, -300, 260, -280, 900)
    private val canalRoad = line(CorridorRoadClass.MEDIUM, 250, -900, 242, -420, 236, -120, 232, 62)
    private val northRoad = line(CorridorRoadClass.MEDIUM, -292, 330, -6, 342, 130, 372, 420, 392, 900, 380)

    private val streets: List<RadarLine> = buildList {
        fun street(vararg points: Int) = add(line(CorridorRoadClass.MINOR, *points))
        for (x in listOf(-222, -150, -74)) street(x - 4, -900, x, -300, x + 2, millStreet.yAt(x))
        for (x in listOf(-222, -74)) street(x, 334, x - 6, 900)
        for (x in listOf(82, 160)) street(x + 4, -900, x, -320, x, lakeRoad.yAt(x))
        for (x in listOf(330, 410)) street(x, -900, x, lakeRoad.yAt(x))
        for (x in listOf(90, 180, 270, 360)) street(x, 360 + x * 6 / 100, x - 6, 900)
        for (x in listOf(-560, -470, -380)) street(x, -900, x + 3, 900)
        for (y in listOf(-90, -186, -280, -376, -470, -566, -662, -760)) {
            street(-900, y - 10, -290, y - 4, -6, y)
            street(-6, if (y == -90) y - 14 else y, 240, y + 8, 900, y + 14)
        }
        for (y in listOf(60, 150, 240)) street(-900, y, -296, y + 4)
        for (y in listOf(430, 520, 610, 700, 790, 900, 1020, 1150, 1300, 1460, 1640, 1840)) street(-1500, y, 0, y + 4, 1500, y + 10)
    }

    private val cycleways = listOf(
        line(CorridorRoadClass.PATH, -24, -900, -22, -420, -14, -120, -14, 10, -18, 150, -22, 330),
        line(CorridorRoadClass.PATH, 2, 2, 24, 24, 46, 52, 36, 130, 50, 226, 116, 302, 250, 332, 420, 336, 640, 280),
    )

    val roads: List<RadarLine> = streets + cycleways + listOf(lakeRoad, millStreet, hillRoad, canalRoad, northRoad, station)
    val lake: RadarPolygon = polygon(64, 64, 120, 66, 190, 92, 300, 112, 430, 104, 560, 120, 600, 190, 540, 270, 410, 322, 250, 318, 120, 290, 60, 220, 44, 130)
    val park: RadarPolygon = polygon(-268, 26, -150, 14, -24, 26, -20, 140, -26, 300, -150, 306, -276, 300)
    val route: RadarLine = line(CorridorRoadClass.MAJOR, 0, -120, 0, 0, 70, 14, 170, 52, 300, 70, 372, 65)
    val hazardXs = floatArrayOf(3f, 236f)
    val hazardYs = floatArrayOf(86f, -60f)

    val stops = listOf(
        SamplePlace("Lakeside Fuel", "fuel", 116f, -34f),
        SamplePlace("City Hospital", "hospital", -112f, -62f),
        SamplePlace("Tea Corner", "cafe", -40f, -214f),
    )
    val areas = listOf(
        SamplePlace("Central Park", "park", -150f, 170f),
        SamplePlace("Mirror Lake", "lake", 300f, 212f),
        SamplePlace("LAKESIDE", "district", 122f, -206f),
    )
    val roadNames = listOf(
        SampleRoadName("Station Road", station, -272f, horizontal = false),
        SampleRoadName(ROAD_NAME, lakeRoad, 262f, horizontal = true),
        SampleRoadName("Mill Street", millStreet, -136f, horizontal = true),
    )

    val buildings: List<RadarBuilding> by lazy { placeBuildings() }

    val scene: RadarScene by lazy {
        val corridor = RadarCorridor(
            sessionId = "sample",
            sequence = 0L,
            originLatitude = 0.0,
            originLongitude = 0.0,
            radiusMeters = FAR.toInt(),
            roads = roads,
            water = listOf(lake),
            buildings = buildings,
            hazardXs = hazardXs,
            hazardYs = hazardYs,
        )
        RadarScene(LocalMetricProjection(0.0, 0.0), route.xs, route.ys, corridor)
    }

    // Fills the blocks with houses that keep clear of roads, water and the park. The seed is fixed, so the town never changes.
    private fun placeBuildings(): List<RadarBuilding> {
        val random = Dice(7L)
        val wide = listOf(station, lakeRoad, millStreet, hillRoad, canalRoad, northRoad)
        val out = mutableListOf<RadarBuilding>()
        for (gridX in -600 until 620 step 33) for (gridY in -880 until 880 step 31) {
            val w = 15f + random.next() * 11f
            val h = 13f + random.next() * 11f
            val x = gridX + random.next() * 6f
            val y = gridY + random.next() * 6f
            if (random.next() < 0.16f) continue
            val r = max(w, h) / 2f
            val blocked = wide.any { it.isWithin(x, y, r + 13f) } || streets.any { it.isWithin(x, y, r + 6f) } || cycleways.any { it.isWithin(x, y, r + 3f) } ||
                lake.isNear(x, y, r + 8f) || park.isNear(x, y, r + 4f)
            if (blocked) continue
            val height = 7f + random.next() * 20f
            if (x < -340f || x > 460f || y < -260f || y > 340f) continue
            out += RadarBuilding(floatArrayOf(x - w / 2, x + w / 2, x + w / 2, x - w / 2), floatArrayOf(y - h / 2, y - h / 2, y + h / 2, y + h / 2), height, x, y)
        }
        return out
    }

    private class Dice(private var seed: Long) {
        fun next(): Float {
            seed = seed * 16_807L % 2_147_483_647L
            return seed / 2_147_483_647f
        }
    }
}

private fun RadarLine.yAt(x: Int): Int = yAt(x.toFloat()).toInt()

internal fun RadarLine.segmentAt(x: Float): Int = (1 until xs.size).firstOrNull { x >= xs[it - 1] && x <= xs[it] } ?: 1

internal fun RadarLine.yAt(x: Float): Float {
    val i = segmentAt(x)
    return ys[i - 1] + (ys[i] - ys[i - 1]) * (x - xs[i - 1]) / (xs[i] - xs[i - 1])
}

private fun segmentsNear(xs: FloatArray, ys: FloatArray, x: Float, y: Float, distance: Float, closed: Boolean): Boolean {
    for (i in (if (closed) 0 else 1) until xs.size) {
        val j = if (i == 0) xs.size - 1 else i - 1
        val dx = xs[i] - xs[j]
        val dy = ys[i] - ys[j]
        val t = (((x - xs[j]) * dx + (y - ys[j]) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
        if (hypot(x - xs[j] - t * dx, y - ys[j] - t * dy) < distance) return true
    }
    return false
}

internal fun RadarLine.isWithin(x: Float, y: Float, distance: Float): Boolean = segmentsNear(xs, ys, x, y, distance, closed = false)

internal fun RadarPolygon.isNear(x: Float, y: Float, distance: Float): Boolean = contains(x, y) || segmentsNear(xs, ys, x, y, distance, closed = true)

private fun RadarPolygon.contains(x: Float, y: Float): Boolean {
    var inside = false
    var j = xs.size - 1
    for (i in xs.indices) {
        if ((ys[i] > y) != (ys[j] > y) && x < (xs[j] - xs[i]) * (y - ys[i]) / (ys[j] - ys[i]) + xs[i]) inside = !inside
        j = i
    }
    return inside
}
