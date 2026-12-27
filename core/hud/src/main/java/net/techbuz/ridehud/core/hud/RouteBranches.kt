package net.techbuz.ridehud.core.hud

import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot

// A short piece of a side road; alpha falls from 1 at the route to 0 at the end of the stub. routeAt is where it leaves the route, in route points.
class BranchPiece(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val alpha: Float, val routeAt: Float)

// Finds where other roads leave the route, so the always-on screen can show junctions without the whole street grid.
object RouteBranches {
    private const val PIECE_M = 12f
    // Both lines were simplified on the phone, so a real junction can be a few metres off.
    private const val TOUCH_M = 12f
    private const val STUB_M = 110f
    // Within this distance, a road running the same way is the route's own road or its other lane.
    private const val ALONGSIDE_M = 18f
    private const val ALONGSIDE_SINE = 0.26f

    fun find(routeXs: FloatArray, routeYs: FloatArray, corridor: RadarCorridor): List<BranchPiece> {
        val reach = corridor.radiusMeters + TOUCH_M
        val segments = (0 until routeXs.size - 1).filter { i ->
            minOf(routeXs[i], routeXs[i + 1]) <= reach && maxOf(routeXs[i], routeXs[i + 1]) >= -reach &&
                minOf(routeYs[i], routeYs[i + 1]) <= reach && maxOf(routeYs[i], routeYs[i + 1]) >= -reach &&
                (routeXs[i] != routeXs[i + 1] || routeYs[i] != routeYs[i + 1])
        }.toIntArray()
        if (segments.isEmpty()) return emptyList()
        val pieces = mutableListOf<BranchPiece>()
        for (road in corridor.roads) {
            if (road.roadClass != CorridorRoadClass.PATH) addBranches(road, routeXs, routeYs, segments, pieces)
        }
        return pieces
    }

    private fun addBranches(road: RadarLine, routeXs: FloatArray, routeYs: FloatArray, segments: IntArray, out: MutableList<BranchPiece>) {
        val xs = mutableListOf(road.xs[0])
        val ys = mutableListOf(road.ys[0])
        for (i in 1 until road.xs.size) {
            val dx = road.xs[i] - road.xs[i - 1]
            val dy = road.ys[i] - road.ys[i - 1]
            val steps = ceil(hypot(dx, dy) / PIECE_M).toInt().coerceAtLeast(1)
            for (s in 1..steps) {
                xs += road.xs[i - 1] + dx * s / steps
                ys += road.ys[i - 1] + dy * s / steps
            }
        }
        val count = xs.size - 1
        val fromRoute = FloatArray(count) { Float.MAX_VALUE }
        val routeAt = FloatArray(count)
        val lengths = FloatArray(count)
        val alongside = BooleanArray(count)
        for (p in 0 until count) {
            val dx = xs[p + 1] - xs[p]
            val dy = ys[p + 1] - ys[p]
            val length = hypot(dx, dy)
            lengths[p] = length
            if (length < 1e-3f) continue
            val midX = (xs[p] + xs[p + 1]) / 2f
            val midY = (ys[p] + ys[p + 1]) / 2f
            var nearest = Float.MAX_VALUE
            for (i in segments) {
                val rx = routeXs[i + 1] - routeXs[i]
                val ry = routeYs[i + 1] - routeYs[i]
                val routeLength = hypot(rx, ry)
                val t = (((midX - routeXs[i]) * rx + (midY - routeYs[i]) * ry) / (routeLength * routeLength)).coerceIn(0f, 1f)
                val distance = hypot(midX - routeXs[i] - rx * t, midY - routeYs[i] - ry * t)
                if (distance <= ALONGSIDE_M && abs(dx * ry - dy * rx) / (length * routeLength) < ALONGSIDE_SINE) alongside[p] = true
                if (distance < nearest) {
                    nearest = distance
                    routeAt[p] = i + t
                }
            }
            if (nearest <= TOUCH_M) fromRoute[p] = 0f
        }
        // Distance is measured along the road, so a street that merely runs close by is not drawn.
        fun reach(p: Int, neighbour: Int) {
            val distance = fromRoute[neighbour] + (lengths[neighbour] + lengths[p]) / 2f
            if (distance >= fromRoute[p]) return
            fromRoute[p] = distance
            routeAt[p] = routeAt[neighbour]
        }
        for (p in 1 until count) reach(p, p - 1)
        for (p in count - 2 downTo 0) reach(p, p + 1)
        for (p in 0 until count) {
            if (alongside[p] || fromRoute[p] >= STUB_M) continue
            out += BranchPiece(xs[p], ys[p], xs[p + 1], ys[p + 1], alpha = 1f - fromRoute[p] / STUB_M, routeAt = routeAt[p])
        }
    }
}
