package net.techbuz.ridehud.core.protocol

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

data class SidecarGeoPoint(
    val latitude: Double,
    val longitude: Double,
)

// Google encoded-polyline algorithm, reused for lat/lon routes and integer-meter corridor rings.
object SidecarPolyline {

    fun encodeCoordinates(points: List<SidecarGeoPoint>, precision: Int = 5): String {
        val factor = pow10(precision)
        val ints = IntArray(points.size * 2)
        points.forEachIndexed { i, p ->
            ints[i * 2] = (p.latitude * factor).roundToLong().toInt()
            ints[i * 2 + 1] = (p.longitude * factor).roundToLong().toInt()
        }
        return encodePairs(ints)
    }

    fun decodeCoordinates(encoded: String, precision: Int = 5): List<SidecarGeoPoint> {
        val factor = pow10(precision)
        val ints = decodePairs(encoded)
        return List(ints.size / 2) { i -> SidecarGeoPoint(ints[i * 2] / factor, ints[i * 2 + 1] / factor) }
    }

    // Encodes flattened [a0, b0, a1, b1, ...] pairs with per-component deltas.
    fun encodePairs(flat: IntArray): String {
        require(flat.size % 2 == 0) { "Polyline pairs must have an even number of values" }
        val sb = StringBuilder(flat.size * 2)
        var prevA = 0
        var prevB = 0
        for (i in flat.indices step 2) {
            encodeValue(flat[i] - prevA, sb)
            encodeValue(flat[i + 1] - prevB, sb)
            prevA = flat[i]
            prevB = flat[i + 1]
        }
        return sb.toString()
    }

    // Returns an empty array for malformed input instead of throwing on the watch render path.
    fun decodePairs(encoded: String): IntArray {
        val out = ArrayList<Int>(encoded.length)
        var index = 0
        var a = 0
        var b = 0
        while (index < encoded.length) {
            val da = readValue(encoded, index) ?: return IntArray(0)
            index = da.second
            val db = readValue(encoded, index) ?: return IntArray(0)
            index = db.second
            a += da.first
            b += db.first
            out.add(a)
            out.add(b)
        }
        return out.toIntArray()
    }

    private fun encodeValue(value: Int, sb: StringBuilder) {
        var v = if (value < 0) (value shl 1).inv() else value shl 1
        while (v >= 0x20) {
            sb.append(((0x20 or (v and 0x1f)) + 63).toChar())
            v = v ushr 5
        }
        sb.append((v + 63).toChar())
    }

    private fun readValue(encoded: String, start: Int): Pair<Int, Int>? {
        var index = start
        var result = 0
        var shift = 0
        while (true) {
            if (index >= encoded.length || shift > 30) return null
            val b = encoded[index++].code - 63
            if (b < 0) return null
            result = result or ((b and 0x1f) shl shift)
            shift += 5
            if (b < 0x20) break
        }
        val value = if (result and 1 != 0) (result shr 1).inv() else result shr 1
        return value to index
    }

    private fun pow10(precision: Int): Double {
        var f = 1.0
        repeat(precision.coerceIn(0, 7)) { f *= 10.0 }
        return f
    }
}

// Equirectangular tangent plane around an origin; accurate to well under 1% across a few kilometers.
class LocalMetricProjection(
    val originLatitude: Double,
    val originLongitude: Double,
) {
    private val metersPerDegLat = EARTH_RADIUS_M * PI / 180.0
    private val metersPerDegLon = metersPerDegLat * cos(originLatitude * PI / 180.0)

    fun eastMeters(longitude: Double): Double = (longitude - originLongitude) * metersPerDegLon

    fun northMeters(latitude: Double): Double = (latitude - originLatitude) * metersPerDegLat

    fun toLatitude(northMeters: Double): Double = originLatitude + northMeters / metersPerDegLat

    fun toLongitude(eastMeters: Double): Double =
        if (metersPerDegLon == 0.0) originLongitude else originLongitude + eastMeters / metersPerDegLon

    companion object {
        const val EARTH_RADIUS_M: Double = 6_371_008.8
    }
}

object SidecarGeometry {

    fun quantize(value: Double, decimals: Int = 6): Double {
        var f = 1.0
        repeat(decimals) { f *= 10.0 }
        return (value * f).roundToLong() / f
    }

    // Douglas-Peucker in local meters; raises tolerance until the point budget fits a DataItem.
    fun simplifyRoute(
        points: List<SidecarGeoPoint>,
        toleranceMeters: Double = 2.0,
        maxPoints: Int = SidecarConstants.MAX_ROUTE_POLYLINE_POINTS,
    ): List<SidecarGeoPoint> {
        if (points.size <= 2) return points
        val projection = LocalMetricProjection(points.first().latitude, points.first().longitude)
        val xs = DoubleArray(points.size) { projection.eastMeters(points[it].longitude) }
        val ys = DoubleArray(points.size) { projection.northMeters(points[it].latitude) }
        var tolerance = toleranceMeters
        var kept: BooleanArray
        do {
            kept = douglasPeucker(xs, ys, tolerance)
            tolerance *= 1.6
        } while (kept.count { it } > maxPoints && tolerance < 5_000.0)
        return points.filterIndexed { i, _ -> kept[i] }
    }

    fun encodeRoute(points: List<SidecarGeoPoint>): String? =
        if (points.size < 2) null else SidecarPolyline.encodeCoordinates(simplifyRoute(points))

    fun encodeMeters(xs: IntArray, ys: IntArray): String {
        val flat = IntArray(xs.size * 2)
        for (i in xs.indices) {
            flat[i * 2] = xs[i]
            flat[i * 2 + 1] = ys[i]
        }
        return SidecarPolyline.encodePairs(flat)
    }

    fun roundMeters(value: Double): Int = value.roundToInt()

    private fun douglasPeucker(xs: DoubleArray, ys: DoubleArray, tolerance: Double): BooleanArray {
        val keep = BooleanArray(xs.size)
        keep[0] = true
        keep[xs.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to xs.lastIndex)
        while (stack.isNotEmpty()) {
            val (start, end) = stack.removeLast()
            var maxDist = -1.0
            var maxIndex = -1
            for (i in start + 1 until end) {
                val d = segmentDistance(xs[i], ys[i], xs[start], ys[start], xs[end], ys[end])
                if (d > maxDist) {
                    maxDist = d
                    maxIndex = i
                }
            }
            if (maxIndex >= 0 && maxDist > tolerance) {
                keep[maxIndex] = true
                stack.addLast(start to maxIndex)
                stack.addLast(maxIndex to end)
            }
        }
        return keep
    }

    fun segmentDistance(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        val t = if (lenSq <= 1e-9) 0.0 else (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
        val cx = ax + t * dx - px
        val cy = ay + t * dy - py
        return sqrt(cx * cx + cy * cy)
    }

    fun normalizeHeading(deg: Double): Double {
        val h = deg % 360.0
        return if (h < 0) h + 360.0 else h
    }

    // Shortest signed angular difference in degrees, in (-180, 180].
    fun headingDelta(fromDeg: Double, toDeg: Double): Double {
        var d = (toDeg - fromDeg) % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return if (abs(d) < 1e-9) 0.0 else d
    }
}
