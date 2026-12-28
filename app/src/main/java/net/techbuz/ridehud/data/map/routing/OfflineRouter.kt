package net.techbuz.ridehud.data.map.routing

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SidecarJson
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// A* over a RoadGraph plus turn-by-turn generation; world coordinates in, a NavigationRoute out.
internal class OfflineRouter(private val graph: RoadGraph, restrictions: List<TurnRestriction> = emptyList()) {

    internal class Snap(
        val edge: Int,
        // Absolute index into graph geometry of the segment start the snap lies on.
        val segment: Int,
        val x: Double,
        val y: Double,
        val distanceM: Double,
        val alongM: Double,
    )

    // One traversal of (part of) an edge; endNode is the junction at its end, or -1 for the final leg.
    internal class Leg(val edge: Int, val xs: DoubleArray, val ys: DoubleArray, val endNode: Int, val reverse: Boolean)

    private val mpuMin: Double
    private val bearingCache = DoubleArray(graph.edgeCount * 4) { Double.NaN }
    private val bannedTurns = BannedTurns(graph, restrictions, ::directedBearing)

    init {
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (y in graph.nodeY) {
            minY = min(minY, y)
            maxY = max(maxY, y)
        }
        mpuMin = if (graph.nodeCount == 0) 0.0 else min(WorldUnits.metersPerUnit(minY), WorldUnits.metersPerUnit(maxY)) * 0.995
    }

    fun snap(x: Double, y: Double, profile: RiderProfile, maxDistanceM: Double = MAX_SNAP_M): List<Snap> {
        val mpu = WorldUnits.metersPerUnit(y)
        val bestPerEdge = ArrayList<Snap>()
        var nearest = Double.POSITIVE_INFINITY
        for (e in 0 until graph.edgeCount) {
            if (!graph.canTraverse(e, false, profile) && !graph.canTraverse(e, true, profile)) continue
            val start = graph.edgeGeomStart[e]
            val end = graph.edgeGeomStart[e + 1] - 1
            var bestD = Double.POSITIVE_INFINITY
            var bestSeg = -1
            var bestX = 0.0
            var bestY = 0.0
            var unitsBefore = 0.0
            var bestAlongUnits = 0.0
            for (s in start until end) {
                val ax = graph.geomX[s]
                val ay = graph.geomY[s]
                val ex = graph.geomX[s + 1] - ax
                val ey = graph.geomY[s + 1] - ay
                val lenSq = ex * ex + ey * ey
                val len = kotlin.math.sqrt(lenSq)
                val t = if (lenSq <= 1e-12) 0.0 else (((x - ax) * ex + (y - ay) * ey) / lenSq).coerceIn(0.0, 1.0)
                val qx = ax + t * ex
                val qy = ay + t * ey
                val d = hypot(x - qx, y - qy)
                if (d < bestD) {
                    bestD = d
                    bestSeg = s
                    bestX = qx
                    bestY = qy
                    bestAlongUnits = unitsBefore + t * len
                }
                unitsBefore += len
            }
            val dM = bestD * mpu
            if (bestSeg < 0 || dM > maxDistanceM) continue
            nearest = min(nearest, dM)
            val along = if (unitsBefore <= 0.0) 0.0 else graph.edgeLengthM[e] * (bestAlongUnits / unitsBefore)
            bestPerEdge.add(Snap(e, bestSeg, bestX, bestY, dM, along))
        }
        return bestPerEdge.filter { it.distanceM <= nearest + SNAP_SLACK_M }.sortedBy { it.distanceM }.take(MAX_SNAP_CANDIDATES)
    }

    fun route(originX: Double, originY: Double, destX: Double, destY: Double, profile: RiderProfile, originHeading: Double? = null, avoidHighways: Boolean = false): List<Leg>? {
        // Never faster than the real speed, so the straight-line estimate below still holds.
        fun costSpeed(edge: Int): Double = graph.speedMps(edge, profile) / if (avoidHighways) highwayFactor(graph.edgeClass[edge]) else 1.0
        val origins = snap(originX, originY, profile)
        val targets = snap(destX, destY, profile)
        if (origins.isEmpty() || targets.isEmpty()) return null
        // Seconds added for starting along (index 0) or against (index 1) each origin edge, from the rider's heading.
        val startPenalty = Array(origins.size) { i -> headingPenalties(origins[i], originHeading) }
        // Search over directed edges (edge * 2 + reverse) rather than nodes, so each turn can be charged by its angle.
        val states = graph.edgeCount * 2
        val g = DoubleArray(states) { Double.POSITIVE_INFINITY }
        // Previous state, or -(2 + origin index * 2 + reverse) for a start leg.
        val prev = IntArray(states) { Int.MIN_VALUE }
        // Course on arrival, carried across very short edges so turning round through a median gap counts as one U-turn, not two right angles.
        val arrival = DoubleArray(states)
        val heap = MinHeap()
        val vmax = RoadClass.maxSpeedKmh(profile) / 3.6
        val maxTargetSnap = targets.maxOf { it.distanceM }
        fun heuristic(node: Int): Double {
            val d = hypot(graph.nodeX[node] - destX, graph.nodeY[node] - destY) * mpuMin
            return (d - maxTargetSnap).coerceAtLeast(0.0) / vmax
        }

        for ((i, o) in origins.withIndex()) {
            val speed = costSpeed(o.edge)
            val penalty = o.distanceM * SNAP_PENALTY_S_PER_M
            for (reverse in 0..1) {
                if (!graph.canTraverse(o.edge, reverse == 1, profile)) continue
                val state = o.edge * 2 + reverse
                val part = if (reverse == 1) o.alongM else graph.edgeLengthM[o.edge] - o.alongM
                val cost = part / speed + penalty + startPenalty[i][reverse]
                if (cost < g[state]) {
                    g[state] = cost
                    prev[state] = -(2 + i * 2 + reverse)
                    arrival[state] = directedBearing(state, leaving = false)
                    heap.push(cost + heuristic(head(state)), state)
                }
            }
        }

        // Ways into each destination snap: from the edge's start walking forward, or from its end walking back.
        val tailsAt = HashMap<Int, MutableList<Triple<Int, Boolean, Double>>>()
        for ((j, t) in targets.withIndex()) {
            val speed = costSpeed(t.edge)
            val penalty = t.distanceM * SNAP_PENALTY_S_PER_M
            if (graph.canTraverse(t.edge, false, profile)) {
                tailsAt.getOrPut(graph.edgeFrom[t.edge]) { ArrayList() }.add(Triple(j, false, t.alongM / speed + penalty))
            }
            if (graph.canTraverse(t.edge, true, profile)) {
                tailsAt.getOrPut(graph.edgeTo[t.edge]) { ArrayList() }.add(Triple(j, true, (graph.edgeLengthM[t.edge] - t.alongM) / speed + penalty))
            }
        }

        var best = Double.POSITIVE_INFINITY
        var bestDirect: Pair<Snap, Snap>? = null
        var bestEndState = -1
        var bestTarget = -1
        var bestTargetReverse = false
        for ((i, o) in origins.withIndex()) for (t in targets) {
            if (o.edge != t.edge) continue
            val reverse = t.alongM < o.alongM
            if (!graph.canTraverse(o.edge, reverse, profile)) continue
            val cost = abs(t.alongM - o.alongM) / costSpeed(o.edge) +
                (o.distanceM + t.distanceM) * SNAP_PENALTY_S_PER_M + startPenalty[i][if (reverse) 1 else 0]
            if (cost < best) {
                best = cost
                bestDirect = o to t
            }
        }

        while (heap.isNotEmpty()) {
            val f = heap.peekKey()
            val s = heap.pop()
            if (f >= best) break
            val u = head(s)
            if (f > g[s] + heuristic(u) + 1e-9) continue
            tailsAt[u]?.forEach { (j, reverse, tail) ->
                val last = targets[j].edge * 2 + if (reverse) 1 else 0
                val total = g[s] + turnCost(s, arrival[s], last) + tail
                if (total < best && !bannedTurns.isBanned(s, last, profile)) {
                    best = total
                    bestDirect = null
                    bestEndState = s
                    bestTarget = j
                    bestTargetReverse = reverse
                }
            }
            for (k in graph.adjStart[u] until graph.adjStart[u + 1]) {
                val next = graph.adjEntry[k]
                val e = next ushr 1
                if (!graph.canTraverse(e, (next and 1) == 1, profile) || bannedTurns.isBanned(s, next, profile)) continue
                val ng = g[s] + turnCost(s, arrival[s], next) + graph.edgeLengthM[e] / costSpeed(e)
                if (ng < g[next]) {
                    g[next] = ng
                    prev[next] = s
                    arrival[next] = if (graph.edgeLengthM[e] < SHORT_EDGE_M) arrival[s] else directedBearing(next, leaving = false)
                    heap.push(ng + heuristic(head(next)), next)
                }
            }
        }

        bestDirect?.let { (o, t) -> return listOf(directLeg(o, t)) }
        if (bestEndState < 0) return null

        val chain = ArrayList<Int>()
        var state = bestEndState
        var startMarker: Int
        while (true) {
            chain.add(state)
            val p = prev[state]
            if (p < 0) {
                startMarker = -p - 2
                break
            }
            state = p
        }
        chain.reverse()
        val origin = origins[startMarker / 2]
        val originReverse = startMarker % 2 == 1
        val legs = ArrayList<Leg>()
        legs.add(startLeg(origin, originReverse, head(chain[0])))
        for (k in 1 until chain.size) legs.add(fullLeg(chain[k] ushr 1, (chain[k] and 1) == 1))
        legs.add(endLeg(targets[bestTarget], bestTargetReverse))
        return legs.filter { it.xs.size >= 2 }
    }

    // National highways are mapped as trunk roads in much of India, so they count as well.
    private fun highwayFactor(road: RoadClass): Double = when (road) {
        RoadClass.MOTORWAY, RoadClass.MOTORWAY_LINK -> AVOID_MOTORWAY_FACTOR
        RoadClass.TRUNK, RoadClass.TRUNK_LINK -> AVOID_TRUNK_FACTOR
        else -> 1.0
    }

    private fun head(state: Int): Int = if ((state and 1) == 1) graph.edgeFrom[state ushr 1] else graph.edgeTo[state ushr 1]

    // Seconds for going from one directed edge onto the next at their shared junction, measured from the course the rider arrived with.
    private fun turnCost(from: Int, arrivalBearing: Double, to: Int): Double {
        if (from ushr 1 == to ushr 1) return UTURN_COST_S
        val delta = abs(ManeuverPlanner.normalize(directedBearing(to, leaving = true) - arrivalBearing))
        return when {
            delta < STRAIGHT_MAX_DEG -> 0.0
            delta < TURN_MAX_DEG -> TURN_COST_S
            delta < SHARP_MAX_DEG -> SHARP_TURN_COST_S
            else -> UTURN_COST_S
        }
    }

    // Travel bearing over the first (leaving) or last (arriving) stretch of a directed edge, cached; short edges near junctions are too noisy to use one segment.
    private fun directedBearing(state: Int, leaving: Boolean): Double {
        val slot = state * 2 + if (leaving) 0 else 1
        if (!bearingCache[slot].isNaN()) return bearingCache[slot]
        val e = state ushr 1
        val reverse = (state and 1) == 1
        val first = graph.edgeGeomStart[e]
        val last = graph.edgeGeomStart[e + 1] - 1
        // The junction end of the stretch, and the direction to walk from it along the edge.
        val fromStart = leaving != reverse
        val anchor = if (fromStart) first else last
        val step = if (fromStart) 1 else -1
        val limit = TURN_SAMPLE_M / WorldUnits.metersPerUnit(graph.geomY[anchor])
        var i = anchor
        var travelled = 0.0
        while (i + step in first..last && travelled < limit) {
            travelled += hypot(graph.geomX[i + step] - graph.geomX[i], graph.geomY[i + step] - graph.geomY[i])
            i += step
        }
        val result = if (leaving) {
            ManeuverPlanner.bearing(graph.geomX[anchor], graph.geomY[anchor], graph.geomX[i], graph.geomY[i])
        } else {
            ManeuverPlanner.bearing(graph.geomX[i], graph.geomY[i], graph.geomX[anchor], graph.geomY[anchor])
        }
        bearingCache[slot] = result
        return result
    }

    private fun headingPenalties(snap: Snap, heading: Double?): DoubleArray {
        if (heading == null) return DoubleArray(2)
        val s = snap.segment
        val forward = ManeuverPlanner.bearing(graph.geomX[s], graph.geomY[s], graph.geomX[s + 1], graph.geomY[s + 1])
        fun penalty(edgeBearing: Double): Double {
            val off = abs(((edgeBearing - heading) % 360.0 + 540.0) % 360.0 - 180.0)
            return HEADING_PENALTY_S * ((off - HEADING_FREE_DEG) / (HEADING_FULL_DEG - HEADING_FREE_DEG)).coerceIn(0.0, 1.0)
        }
        return doubleArrayOf(penalty(forward), penalty((forward + 180.0) % 360.0))
    }

    private fun startLeg(snap: Snap, reverse: Boolean, endNode: Int): Leg {
        val xs = DoubleBuilder()
        val ys = DoubleBuilder()
        xs.add(snap.x)
        ys.add(snap.y)
        if (reverse) {
            for (i in snap.segment downTo graph.edgeGeomStart[snap.edge]) addPoint(xs, ys, i)
        } else {
            for (i in snap.segment + 1 until graph.edgeGeomStart[snap.edge + 1]) addPoint(xs, ys, i)
        }
        return Leg(snap.edge, xs.toArray(), ys.toArray(), endNode, reverse)
    }

    private fun endLeg(snap: Snap, reverse: Boolean): Leg {
        val xs = DoubleBuilder()
        val ys = DoubleBuilder()
        if (reverse) {
            for (i in graph.edgeGeomStart[snap.edge + 1] - 1 downTo snap.segment + 1) addPoint(xs, ys, i)
        } else {
            for (i in graph.edgeGeomStart[snap.edge]..snap.segment) addPoint(xs, ys, i)
        }
        addPoint(xs, ys, snap.x, snap.y)
        return Leg(snap.edge, xs.toArray(), ys.toArray(), -1, reverse)
    }

    private fun fullLeg(edge: Int, reverse: Boolean): Leg {
        val start = graph.edgeGeomStart[edge]
        val end = graph.edgeGeomStart[edge + 1]
        val count = end - start
        val xs = DoubleArray(count) { graph.geomX[if (reverse) end - 1 - it else start + it] }
        val ys = DoubleArray(count) { graph.geomY[if (reverse) end - 1 - it else start + it] }
        return Leg(edge, xs, ys, if (reverse) graph.edgeFrom[edge] else graph.edgeTo[edge], reverse)
    }

    private fun directLeg(o: Snap, t: Snap): Leg {
        val xs = DoubleBuilder()
        val ys = DoubleBuilder()
        xs.add(o.x)
        ys.add(o.y)
        val reverse = t.alongM < o.alongM
        if (reverse) {
            for (i in o.segment downTo t.segment + 1) addPoint(xs, ys, i)
        } else {
            for (i in o.segment + 1..t.segment) addPoint(xs, ys, i)
        }
        addPoint(xs, ys, t.x, t.y)
        return Leg(o.edge, xs.toArray(), ys.toArray(), -1, reverse)
    }

    private fun addPoint(xs: DoubleBuilder, ys: DoubleBuilder, index: Int) = addPoint(xs, ys, graph.geomX[index], graph.geomY[index])

    private fun addPoint(xs: DoubleBuilder, ys: DoubleBuilder, x: Double, y: Double) {
        if (xs.size > 0 && abs(xs[xs.size - 1] - x) < 1e-7 && abs(ys[ys.size - 1] - y) < 1e-7) return
        xs.add(x)
        ys.add(y)
    }

    fun toNavigationRoute(legs: List<Leg>, destinationLabel: String, profile: RiderProfile): NavigationRoute {
        val geometry = ArrayList<GeoPoint>()
        val legStartM = DoubleArray(legs.size + 1)
        var lastX = Double.NaN
        var lastY = Double.NaN
        var total = 0.0
        for ((i, leg) in legs.withIndex()) {
            legStartM[i] = total
            for (k in leg.xs.indices) {
                val x = leg.xs[k]
                val y = leg.ys[k]
                if (!lastX.isNaN()) {
                    if (abs(x - lastX) < 1e-7 && abs(y - lastY) < 1e-7) continue
                    total += hypot(x - lastX, y - lastY) * WorldUnits.metersPerUnit(y)
                }
                geometry.add(GeoPoint(WorldUnits.lat(y), WorldUnits.lon(x)))
                lastX = x
                lastY = y
            }
        }
        legStartM[legs.size] = total
        val maneuvers = ManeuverPlanner(graph, profile).plan(legs, legStartM, destinationLabel)
        return NavigationRoute(
            routeId = "offline-${UUID.randomUUID()}",
            destinationLabel = destinationLabel,
            riderProfile = profile,
            totalDistanceMeters = total.roundToInt(),
            geometry = geometry,
            maneuvers = maneuvers,
            source = RouteSource.PHONE_BASIC,
        )
    }

    private class MinHeap {
        private var keys = DoubleArray(256)
        private var values = IntArray(256)
        private var size = 0

        fun isNotEmpty() = size > 0

        fun peekKey(): Double = keys[0]

        fun push(key: Double, value: Int) {
            if (size == keys.size) {
                keys = keys.copyOf(size * 2)
                values = values.copyOf(size * 2)
            }
            var i = size++
            while (i > 0) {
                val parent = (i - 1) / 2
                if (keys[parent] <= key) break
                keys[i] = keys[parent]
                values[i] = values[parent]
                i = parent
            }
            keys[i] = key
            values[i] = value
        }

        fun pop(): Int {
            val top = values[0]
            size -= 1
            if (size > 0) {
                val key = keys[size]
                val value = values[size]
                var i = 0
                while (true) {
                    val l = i * 2 + 1
                    if (l >= size) break
                    val c = if (l + 1 < size && keys[l + 1] < keys[l]) l + 1 else l
                    if (keys[c] >= key) break
                    keys[i] = keys[c]
                    values[i] = values[c]
                    i = c
                }
                keys[i] = key
                values[i] = value
            }
            return top
        }
    }

    companion object {
        const val MAX_SNAP_M = 600.0
        // Nearby roads within this slack are also tried, so a fix on the wrong carriageway does not force a detour.
        private const val SNAP_SLACK_M = 25.0
        private const val MAX_SNAP_CANDIDATES = 6
        private const val SNAP_PENALTY_S_PER_M = 0.5

        // How much longer an avoided road may count: a detour is taken unless it is far slower than the highway.
        private const val AVOID_MOTORWAY_FACTOR = 6.0
        private const val AVOID_TRUNK_FACTOR = 3.0
        // Starting across or against the rider's course costs up to this much, so the route begins on the road and direction they are on.
        private const val HEADING_PENALTY_S = 300.0
        private const val HEADING_FREE_DEG = 30.0
        private const val HEADING_FULL_DEG = 90.0
        // Turn costs keep routes on through roads and away from turning round in side streets, which riders and other routers avoid.
        private const val TURN_COST_S = 5.0
        private const val SHARP_TURN_COST_S = 15.0
        private const val UTURN_COST_S = 120.0
        private const val STRAIGHT_MAX_DEG = 45.0
        private const val TURN_MAX_DEG = 135.0
        private const val SHARP_MAX_DEG = 165.0
        private const val TURN_SAMPLE_M = 15.0
        private const val SHORT_EDGE_M = 30.0
    }
}

// Derives turn instructions from junction geometry, since vector tiles carry no turn data.
internal class ManeuverPlanner(private val graph: RoadGraph, private val profile: RiderProfile) {

    private class Turn(val type: ManeuverType, val modifier: ManeuverModifier, val delta: Double, val legIndex: Int, val name: String?)

    fun plan(legs: List<OfflineRouter.Leg>, legStartM: DoubleArray, destinationLabel: String): List<RouteManeuver> {
        val turns = ArrayList<Turn>()
        // Bearings are sampled along the whole path, because sub-metre junction stubs have no usable direction of their own.
        val pathX = DoubleBuilder()
        val pathY = DoubleBuilder()
        val legStartIndex = IntArray(legs.size)
        for ((i, leg) in legs.withIndex()) {
            for (k in leg.xs.indices) {
                val n = pathX.size
                if (n > 0 && abs(pathX[n - 1] - leg.xs[k]) < 1e-7 && abs(pathY[n - 1] - leg.ys[k]) < 1e-7) {
                    if (k == 0) legStartIndex[i] = n - 1
                    continue
                }
                if (k == 0) legStartIndex[i] = n
                pathX.add(leg.xs[k])
                pathY.add(leg.ys[k])
            }
        }
        val xs = pathX.toArray()
        val ys = pathY.toArray()
        // Unnamed junction stubs between two pieces of the same road must not read as a name change.
        var currentName: String? = null
        for (i in 0 until legs.lastIndex) {
            val inLeg = legs[i]
            val outLeg = legs[i + 1]
            nameOf(inLeg.edge)?.let { currentName = it }
            val node = inLeg.endNode
            if (node < 0) continue
            val at = legStartIndex[i + 1]
            val inBearing = bearingBefore(xs, ys, at)
            val outBearing = bearingAfter(xs, ys, at)
            val delta = normalize(outBearing - inBearing)
            val alternatives = ArrayList<Option>()
            for (k in graph.adjStart[node] until graph.adjStart[node + 1]) {
                val entry = graph.adjEntry[k]
                val e = entry ushr 1
                val reverse = (entry and 1) == 1
                if (e == inLeg.edge || e == outLeg.edge) continue
                if (!graph.canTraverse(e, reverse, profile)) continue
                alternatives.add(Option(e, normalize(edgeBearing(e, reverse) - inBearing)))
            }
            val (type, modifier) = classify(delta, alternatives, inLeg, outLeg, currentName) ?: continue
            // Short bridges and junction stubs rename the road for a few metres; only announce names the rider stays on.
            if (type == ManeuverType.STRAIGHT && nameRunMeters(legs, i + 1) < MIN_NAME_RUN_M) continue
            turns.add(Turn(type, modifier, delta, i + 1, graph.edgeName[outLeg.edge]))
        }
        val merged = mergeClose(turns, legStartM)
        val result = ArrayList<RouteManeuver>()
        val first = legs.first()
        result.add(
            RouteManeuver(
                maneuverId = "o-1",
                maneuverType = ManeuverType.DEPART,
                maneuverModifier = ManeuverModifier.STRAIGHT,
                roadName = roadName(aheadName(legs, 0), destinationLabel),
                location = point(first.xs[0], first.ys[0]),
                distanceFromStartMeters = 0,
            ),
        )
        for (turn in merged) {
            val leg = legs[turn.legIndex]
            result.add(
                RouteManeuver(
                    maneuverId = "o-${result.size + 1}",
                    maneuverType = turn.type,
                    maneuverModifier = turn.modifier,
                    roadName = roadName(turn.name ?: aheadName(legs, turn.legIndex), ""),
                    location = point(leg.xs[0], leg.ys[0]),
                    distanceFromStartMeters = legStartM[turn.legIndex].roundToInt(),
                ),
            )
        }
        val last = legs.last()
        result.add(
            RouteManeuver(
                maneuverId = "o-${result.size + 1}",
                maneuverType = ManeuverType.ARRIVE,
                maneuverModifier = ManeuverModifier.NONE,
                roadName = roadName(destinationLabel, destinationLabel),
                location = point(last.xs.last(), last.ys.last()),
                distanceFromStartMeters = legStartM[legs.size].roundToInt(),
            ),
        )
        return result
    }

    private class Option(val edge: Int, val delta: Double)

    private fun classify(
        delta: Double,
        alternatives: List<Option>,
        inLeg: OfflineRouter.Leg,
        outLeg: OfflineRouter.Leg,
        currentName: String?,
    ): Pair<ManeuverType, ManeuverModifier>? {
        // A junction where the only way on is the road itself is a bend, not a decision.
        if (alternatives.isEmpty()) return null
        val a = abs(delta)
        val right = delta > 0
        return when {
            a < STRAIGHT_DEG -> {
                val rival = alternatives.minByOrNull { abs(it.delta) }?.takeIf { abs(it.delta) < FORK_DEG }
                val inClass = graph.edgeClass[inLeg.edge]
                val outClass = graph.edgeClass[outLeg.edge]
                when {
                    rival != null && staysOnRoad(currentName, inLeg.edge, outLeg.edge, rival.edge) -> null
                    rival != null ->
                        ManeuverType.FORK to if (delta < rival.delta) ManeuverModifier.SLIGHT_LEFT else ManeuverModifier.SLIGHT_RIGHT
                    outClass.isLink && !inClass.isLink ->
                        ManeuverType.FORK to if (right) ManeuverModifier.SLIGHT_RIGHT else ManeuverModifier.SLIGHT_LEFT
                    inClass.isLink && !outClass.isLink -> ManeuverType.MERGE to ManeuverModifier.STRAIGHT
                    nameOf(outLeg.edge)?.let { !it.equals(currentName, ignoreCase = true) } == true ->
                        ManeuverType.STRAIGHT to ManeuverModifier.STRAIGHT
                    else -> null
                }
            }
            a < SLIGHT_DEG -> if (right) ManeuverType.SLIGHT_RIGHT to ManeuverModifier.SLIGHT_RIGHT else ManeuverType.SLIGHT_LEFT to ManeuverModifier.SLIGHT_LEFT
            a < TURN_DEG -> if (right) ManeuverType.TURN_RIGHT to ManeuverModifier.RIGHT else ManeuverType.TURN_LEFT to ManeuverModifier.LEFT
            a < SHARP_DEG -> if (right) ManeuverType.SHARP_RIGHT to ManeuverModifier.SHARP_RIGHT else ManeuverType.SHARP_LEFT to ManeuverModifier.SHARP_LEFT
            else -> ManeuverType.UTURN to ManeuverModifier.UTURN
        }
    }

    // Divided roads split one real turn across two junctions a few metres apart; fold them into one instruction.
    private fun mergeClose(turns: List<Turn>, legStartM: DoubleArray): List<Turn> {
        val out = ArrayList<Turn>()
        for (turn in turns) {
            val prev = out.lastOrNull()
            if (prev != null && legStartM[turn.legIndex] - legStartM[prev.legIndex] < MERGE_M) {
                val combined = normalize(prev.delta + turn.delta)
                val bothTurns = prev.type.isTurn() && turn.type.isTurn()
                when {
                    bothTurns -> {
                        val (type, modifier) = turnFor(combined, prev.delta + turn.delta)
                        out[out.lastIndex] = Turn(type, modifier, combined, prev.legIndex, turn.name ?: prev.name)
                        continue
                    }
                    turn.type == ManeuverType.STRAIGHT -> continue
                    prev.type == ManeuverType.STRAIGHT -> {
                        out[out.lastIndex] = turn
                        continue
                    }
                }
            }
            out.add(turn)
        }
        // A name change right before another instruction adds noise without guidance.
        return out.filterIndexed { i, t ->
            t.type != ManeuverType.STRAIGHT || i == out.lastIndex || legStartM[out[i + 1].legIndex] - legStartM[t.legIndex] >= MERGE_M * 4
        }
    }

    private fun turnFor(delta: Double, rawSum: Double): Pair<ManeuverType, ManeuverModifier> {
        val a = abs(delta)
        val right = delta > 0
        return when {
            abs(rawSum) >= SHARP_DEG -> ManeuverType.UTURN to ManeuverModifier.UTURN
            a < STRAIGHT_DEG -> ManeuverType.STRAIGHT to ManeuverModifier.STRAIGHT
            a < SLIGHT_DEG -> if (right) ManeuverType.SLIGHT_RIGHT to ManeuverModifier.SLIGHT_RIGHT else ManeuverType.SLIGHT_LEFT to ManeuverModifier.SLIGHT_LEFT
            a < TURN_DEG -> if (right) ManeuverType.TURN_RIGHT to ManeuverModifier.RIGHT else ManeuverType.TURN_LEFT to ManeuverModifier.LEFT
            else -> if (right) ManeuverType.SHARP_RIGHT to ManeuverModifier.SHARP_RIGHT else ManeuverType.SHARP_LEFT to ManeuverModifier.SHARP_LEFT
        }
    }

    private fun ManeuverType.isTurn(): Boolean = this == ManeuverType.SLIGHT_LEFT || this == ManeuverType.SLIGHT_RIGHT ||
        this == ManeuverType.TURN_LEFT || this == ManeuverType.TURN_RIGHT || this == ManeuverType.SHARP_LEFT ||
        this == ManeuverType.SHARP_RIGHT || this == ManeuverType.UTURN

    // Slip and service roads peel off main roads every few hundred metres; following the main road needs no prompt.
    private fun staysOnRoad(currentName: String?, inEdge: Int, outEdge: Int, rivalEdge: Int): Boolean {
        val inName = currentName
        val outName = nameOf(outEdge)
        val rivalName = nameOf(rivalEdge)
        if (inName != null && outName != null) {
            return inName.equals(outName, ignoreCase = true) && !inName.equals(rivalName, ignoreCase = true)
        }
        val inClass = graph.edgeClass[inEdge]
        val rivalClass = graph.edgeClass[rivalEdge]
        return inName == null && outName == null && graph.edgeClass[outEdge] == inClass && (rivalClass != inClass || rivalClass.isLink)
    }

    private fun nameOf(edge: Int): String? = graph.edgeName[edge]?.trim()?.takeIf { it.isNotEmpty() }

    private fun nameRunMeters(legs: List<OfflineRouter.Leg>, from: Int): Double {
        val name = nameOf(legs[from].edge) ?: return 0.0
        var meters = 0.0
        for (i in from until legs.size) {
            val next = nameOf(legs[i].edge)
            if (next != null && !name.equals(next, ignoreCase = true)) break
            meters += graph.edgeLengthM[legs[i].edge]
        }
        return meters
    }

    private fun aheadName(legs: List<OfflineRouter.Leg>, from: Int): String? {
        var meters = 0.0
        for (i in from until legs.size) {
            graph.edgeName[legs[i].edge]?.takeIf { it.isNotBlank() }?.let { return it }
            meters += graph.edgeLengthM[legs[i].edge]
            if (meters > NAME_LOOKAHEAD_M) break
        }
        return null
    }

    private fun roadName(name: String?, fallback: String): String = SidecarJson.truncateRoadName(name?.trim()?.takeIf { it.isNotEmpty() }) ?: fallback

    private fun edgeBearing(edge: Int, reverse: Boolean): Double {
        val start = graph.edgeGeomStart[edge]
        val end = graph.edgeGeomStart[edge + 1]
        val count = end - start
        val xs = DoubleArray(count) { graph.geomX[if (reverse) end - 1 - it else start + it] }
        val ys = DoubleArray(count) { graph.geomY[if (reverse) end - 1 - it else start + it] }
        return bearingAfter(xs, ys, 0)
    }

    private fun bearingAfter(xs: DoubleArray, ys: DoubleArray, from: Int): Double {
        val limit = BEARING_SAMPLE_M / WorldUnits.metersPerUnit(ys[from])
        var travelled = 0.0
        for (i in from + 1 until xs.size) {
            travelled += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            if (travelled >= limit || i == xs.lastIndex) return bearing(xs[from], ys[from], xs[i], ys[i])
        }
        return if (from > 0) bearingBefore(xs, ys, from) else 0.0
    }

    private fun bearingBefore(xs: DoubleArray, ys: DoubleArray, to: Int): Double {
        val limit = BEARING_SAMPLE_M / WorldUnits.metersPerUnit(ys[to])
        var travelled = 0.0
        for (i in to - 1 downTo 0) {
            travelled += hypot(xs[i + 1] - xs[i], ys[i + 1] - ys[i])
            if (travelled >= limit || i == 0) return bearing(xs[i], ys[i], xs[to], ys[to])
        }
        return if (to < xs.lastIndex) bearingAfter(xs, ys, to) else 0.0
    }

    private fun point(x: Double, y: Double) = GeoPoint(WorldUnits.lat(y), WorldUnits.lon(x))

    companion object {
        private const val STRAIGHT_DEG = 25.0
        private const val FORK_DEG = 40.0
        private const val SLIGHT_DEG = 45.0
        private const val TURN_DEG = 135.0
        private const val SHARP_DEG = 165.0
        private const val MERGE_M = 30.0
        private const val BEARING_SAMPLE_M = 15.0
        private const val NAME_LOOKAHEAD_M = 120.0
        private const val MIN_NAME_RUN_M = 400.0

        // Compass bearing in mercator units, which keep angles; north is towards smaller y.
        fun bearing(ax: Double, ay: Double, bx: Double, by: Double): Double =
            (Math.toDegrees(atan2(bx - ax, ay - by)) + 360.0) % 360.0

        fun normalize(deg: Double): Double {
            var d = deg % 360.0
            if (d > 180.0) d -= 360.0
            if (d <= -180.0) d += 360.0
            return d
        }
    }
}
