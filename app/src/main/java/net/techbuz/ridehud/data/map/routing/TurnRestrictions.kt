package net.techbuz.ridehud.data.map.routing

import net.techbuz.ridehud.data.map.pmtiles.MvtGeomType
import net.techbuz.ridehud.data.map.pmtiles.MvtLayer
import net.techbuz.ridehud.core.protocol.RiderProfile
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

// One turn ban from the map: at (x, y), a rider arriving on fromBearing may not (or, for "only", must) leave on toBearing.
internal class TurnRestriction(
    val x: Double,
    val y: Double,
    val onlyThisTurn: Boolean,
    val fromBearing: Double,
    val toBearing: Double,
    val motorcycle: Boolean = true,
    val bicycle: Boolean = true,
)

// RideHud's own regional packs carry these; plain Protomaps files have no such layer, and then no turn is known to be banned.
internal object TurnRestrictionReader {
    const val LAYER = "restrictions"

    fun read(layer: MvtLayer, z: Int, tileX: Int, tileY: Int, out: MutableList<TurnRestriction>) {
        val size = WorldUnits.unitsPerTile(z)
        val unit = size / layer.extent
        for (feature in layer.features) {
            if (feature.type != MvtGeomType.POINT) continue
            val only = when (layer.property(feature, "kind")) {
                "no" -> false
                "only" -> true
                else -> continue
            }
            val from = (layer.property(feature, "from_bearing") as? Number)?.toDouble() ?: continue
            val to = (layer.property(feature, "to_bearing") as? Number)?.toDouble() ?: continue
            val profile = layer.property(feature, "profile")
            val at = feature.parts.firstOrNull()?.takeIf { it.size >= 2 } ?: continue
            // The neighbouring tile holds the original of a point in the buffer.
            if (at[0] !in 0..layer.extent || at[1] !in 0..layer.extent) continue
            out.add(
                TurnRestriction(
                    x = tileX * size + at[0] * unit,
                    y = tileY * size + at[1] * unit,
                    onlyThisTurn = only,
                    fromBearing = from,
                    toBearing = to,
                    motorcycle = profile == null || profile == "motorcycle",
                    bicycle = profile == null || profile == "bicycle",
                ),
            )
        }
    }
}

// Turn bans resolved to pairs of directed edges (edge * 2 + reverse), as the search sees them.
internal class BannedTurns(
    private val graph: RoadGraph,
    restrictions: List<TurnRestriction>,
    private val bearing: (state: Int, leaving: Boolean) -> Double,
) {
    private val fromAny = BooleanArray(if (restrictions.isEmpty()) 0 else graph.edgeCount * 2)
    private val profilesByTurn = HashMap<Long, Int>()

    init {
        if (restrictions.isNotEmpty()) resolve(restrictions)
    }

    fun isBanned(from: Int, to: Int, profile: RiderProfile): Boolean {
        if (fromAny.isEmpty() || !fromAny[from]) return false
        val profiles = profilesByTurn[key(from, to)] ?: return false
        return profiles and (if (profile == RiderProfile.BICYCLE) BICYCLE else MOTORCYCLE) != 0
    }

    private fun resolve(restrictions: List<TurnRestriction>) {
        val radius = MATCH_RADIUS_M / restrictions.maxOf { WorldUnits.metersPerUnit(it.y) }
        val byCell = restrictions.groupBy { cell(it.x, it.y, radius) }
        val nodes = HashMap<TurnRestriction, MutableList<Int>>()
        for (n in 0 until graph.nodeCount) {
            for (dx in -1..1) for (dy in -1..1) {
                byCell[cell(graph.nodeX[n] + dx * radius, graph.nodeY[n] + dy * radius, radius)]?.forEach { r ->
                    if (distance(n, r) <= radius) nodes.getOrPut(r) { ArrayList(2) }.add(n)
                }
            }
        }
        for ((restriction, near) in nodes) {
            // Carriageways of one junction lie close together, so the nearest node may not have both roads.
            val nearest = near.sortedBy { distance(it, restriction) }
            if (restriction.motorcycle) nearest.any { apply(restriction, it, RiderProfile.MOTORCYCLE) }
            if (restriction.bicycle) nearest.any { apply(restriction, it, RiderProfile.BICYCLE) }
        }
    }

    // Each profile matches only roads it can use, or a footpath beside the road would take its ban.
    private fun apply(restriction: TurnRestriction, node: Int, profile: RiderProfile): Boolean {
        val leaving = graph.adjEntry.copyOfRange(graph.adjStart[node], graph.adjStart[node + 1])
        val from = closest(leaving.map { it xor 1 }, restriction.fromBearing, leaving = false, profile) ?: return false
        val to = closest(leaving.toList(), restriction.toBearing, leaving = true, profile) ?: return false
        val profiles = if (profile == RiderProfile.BICYCLE) BICYCLE else MOTORCYCLE
        for (exit in leaving) {
            if ((exit == to) == restriction.onlyThisTurn) continue
            fromAny[from] = true
            profilesByTurn.merge(key(from, exit), profiles) { a, b -> a or b }
        }
        return true
    }

    private fun closest(states: List<Int>, wanted: Double, leaving: Boolean, profile: RiderProfile): Int? {
        fun off(state: Int) = abs(ManeuverPlanner.normalize(bearing(state, leaving) - wanted))
        return states.filter { graph.canTraverse(it ushr 1, it and 1 == 1, profile) && off(it) <= MATCH_BEARING_DEG }.minByOrNull(::off)
    }

    private fun distance(node: Int, r: TurnRestriction) = hypot(graph.nodeX[node] - r.x, graph.nodeY[node] - r.y)

    private fun cell(x: Double, y: Double, size: Double): Long =
        (floor(x / size).toLong() shl 32) xor (floor(y / size).toLong() and 0xFFFFFFFFL)

    private fun key(from: Int, to: Int): Long = (from.toLong() shl 32) or to.toLong()

    private companion object {
        const val MOTORCYCLE = 1
        const val BICYCLE = 2
        // Tiles round positions to about a metre, and joining roads can move a junction by a few more.
        const val MATCH_RADIUS_M = 12.0
        const val MATCH_BEARING_DEG = 30.0
    }
}
