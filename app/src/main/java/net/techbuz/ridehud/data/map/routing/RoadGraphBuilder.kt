package net.techbuz.ridehud.data.map.routing

import net.techbuz.ridehud.core.protocol.RiderProfile
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

// Junction-to-junction road graph in world units; adjacency entries are edge shl 1, with bit 0 set when walked to -> from.
internal class RoadGraph(
    val nodeX: DoubleArray,
    val nodeY: DoubleArray,
    val edgeFrom: IntArray,
    val edgeTo: IntArray,
    val edgeClass: Array<RoadClass>,
    val edgeName: Array<String?>,
    val edgeOneway: ByteArray,
    val edgeLengthM: DoubleArray,
    // Geometry of edge e is points edgeGeomStart[e] until edgeGeomStart[e + 1].
    val edgeGeomStart: IntArray,
    val geomX: DoubleArray,
    val geomY: DoubleArray,
    val adjStart: IntArray,
    val adjEntry: IntArray,
) {
    val nodeCount: Int get() = nodeX.size
    val edgeCount: Int get() = edgeFrom.size

    fun speedMps(edge: Int, profile: RiderProfile): Double = edgeClass[edge].speedKmh(profile) / 3.6

    fun canTraverse(edge: Int, reverse: Boolean, profile: RiderProfile): Boolean {
        if (edgeClass[edge].speedKmh(profile) <= 0.0) return false
        val oneway = edgeOneway[edge].toInt()
        return oneway == 0 || (oneway > 0) != reverse
    }
}

// Turns raw tile polylines into a routable graph: Protomaps drops collinear junction vertices and tiles cut roads at their edges, so junctions are rebuilt geometrically.
internal class RoadGraphBuilder(
    private val lines: List<RoadLine>,
    private val vertexTolerance: Double = DEFAULT_VERTEX_TOLERANCE,
    private val endpointTolerance: Double = DEFAULT_ENDPOINT_TOLERANCE,
    private val mergeTolerance: Double = DEFAULT_MERGE_TOLERANCE,
) {
    private val lineCount = lines.size
    private val lineStart = IntArray(lineCount + 1)
    private val px: DoubleArray
    private val py: DoubleArray
    private val vLine: IntArray

    init {
        var total = 0
        for ((i, line) in lines.withIndex()) {
            lineStart[i] = total
            total += line.xs.size
        }
        lineStart[lineCount] = total
        require(total < (1 shl SEG_BITS)) { "Road network too large for offline routing" }
        px = DoubleArray(total)
        py = DoubleArray(total)
        vLine = IntArray(total)
        for ((i, line) in lines.withIndex()) {
            val base = lineStart[i]
            line.xs.copyInto(px, base)
            line.ys.copyInto(py, base)
            for (k in line.xs.indices) vLine[base + k] = i
        }
    }

    fun build(): RoadGraph {
        val splits = SplitList()
        val unions = IntBuilder()
        if (px.isNotEmpty()) {
            val grid = SegmentGrid()
            findCrossings(grid, splits)
            snapVertices(grid, splits, unions)
        }
        return assemble(splits, unions)
    }

    private fun isSegment(v: Int): Boolean = v + 1 < lineStart[vLine[v] + 1]

    private fun isLineEnd(v: Int): Boolean {
        val line = vLine[v]
        return v == lineStart[line] || v == lineStart[line + 1] - 1
    }

    private fun adjacentSegments(a: Int, b: Int, line: Int): Boolean {
        if (abs(a - b) == 1) return true
        val first = lineStart[line]
        val last = lineStart[line + 1] - 1
        val closed = px[first] == px[last] && py[first] == py[last]
        return closed && ((a == first && b == last - 1) || (b == first && a == last - 1))
    }

    private fun findCrossings(grid: SegmentGrid, splits: SplitList) {
        grid.forEachCell { cellKey, segs, count ->
            for (i in 0 until count) {
                val a = segs[i]
                val la = vLine[a]
                if (lines[la].layered) continue
                for (j in i + 1 until count) {
                    val b = segs[j]
                    val lb = vLine[b]
                    if (lines[lb].layered) continue
                    if (la == lb && adjacentSegments(a, b, la)) continue
                    crossing(a, b, cellKey, grid, splits)
                }
            }
        }
    }

    private fun crossing(a: Int, b: Int, cellKey: Long, grid: SegmentGrid, splits: SplitList) {
        val ax = px[a]
        val ay = py[a]
        val bx = px[a + 1]
        val by = py[a + 1]
        val cx = px[b]
        val cy = py[b]
        val dx = px[b + 1]
        val dy = py[b + 1]
        if (max(ax, bx) < min(cx, dx) || max(cx, dx) < min(ax, bx)) return
        if (max(ay, by) < min(cy, dy) || max(cy, dy) < min(ay, by)) return
        val rx = bx - ax
        val ry = by - ay
        val sx = dx - cx
        val sy = dy - cy
        val denom = rx * sy - ry * sx
        if (abs(denom) < 1e-9) return
        val qx = cx - ax
        val qy = cy - ay
        val t = (qx * sy - qy * sx) / denom
        val u = (qx * ry - qy * rx) / denom
        if (t <= 0.0 || t >= 1.0 || u <= 0.0 || u >= 1.0) return
        val lenA = hypot(rx, ry)
        val lenB = hypot(sx, sy)
        // Crossings this close to a vertex are T-junctions; the vertex pass joins them without a sliver edge.
        if (t * lenA <= mergeTolerance || (1 - t) * lenA <= mergeTolerance) return
        if (u * lenB <= mergeTolerance || (1 - u) * lenB <= mergeTolerance) return
        val ix = ax + t * rx
        val iy = ay + t * ry
        if (grid.cellKeyOf(ix, iy) != cellKey) return
        splits.add(a, t, ix, iy)
        splits.add(b, u, ix, iy)
    }

    private fun snapVertices(grid: SegmentGrid, splits: SplitList, unions: IntBuilder) {
        val counts = LongIntMap(px.size)
        val countOf = IntBuilder()
        val vertexKey = IntArray(px.size)
        for (v in px.indices) {
            val idx = counts.getOrPut(quantize(px[v], py[v]), countOf.size)
            if (idx == countOf.size) countOf.add(0)
            countOf[idx] = countOf[idx] + 1
            vertexKey[v] = idx
        }
        val buf = IntBuilder()
        for (v in px.indices) {
            val line = vLine[v]
            val isEnd = isLineEnd(v)
            val layered = lines[line].layered
            if (layered && !isEnd) continue
            // Shared vertices are already junctions.
            if (countOf[vertexKey[v]] >= 2) continue
            val tol = if (isEnd) endpointTolerance else vertexTolerance
            grid.segmentsAt(px[v], py[v], buf)
            var bestD = Double.POSITIVE_INFINITY
            var bestSeg = -1
            var bestT = 0.0
            var bestNearA = false
            var bestNearB = false
            for (k in 0 until buf.size) {
                val s = buf[k]
                val sl = vLine[s]
                if (sl == line && (s == v || s == v - 1)) continue
                val ax = px[s]
                val ay = py[s]
                val ex = px[s + 1] - ax
                val ey = py[s + 1] - ay
                val lenSq = ex * ex + ey * ey
                val t = if (lenSq <= 1e-12) 0.0 else (((px[v] - ax) * ex + (py[v] - ay) * ey) / lenSq).coerceIn(0.0, 1.0)
                val qx = ax + t * ex
                val qy = ay + t * ey
                val d = hypot(px[v] - qx, py[v] - qy)
                if (d > tol) continue
                val nearA = hypot(qx - ax, qy - ay) <= mergeTolerance
                val nearB = hypot(qx - px[s + 1], qy - py[s + 1]) <= mergeTolerance
                // A road passing under a flyover must not join it; only the flyover's own ends touch the ground.
                if (lines[sl].layered && !layered) {
                    val atLineEnd = (nearA && s == lineStart[sl]) || (nearB && s + 1 == lineStart[sl + 1] - 1)
                    if (!atLineEnd) continue
                }
                if (isEnd) {
                    if (d < bestD) {
                        bestD = d
                        bestSeg = s
                        bestT = t
                        bestNearA = nearA
                        bestNearB = nearB
                    }
                } else {
                    join(v, s, t, nearA, nearB, splits, unions)
                }
            }
            if (bestSeg >= 0) join(v, bestSeg, bestT, bestNearA, bestNearB, splits, unions)
        }
    }

    private fun join(v: Int, s: Int, t: Double, nearA: Boolean, nearB: Boolean, splits: SplitList, unions: IntBuilder) {
        when {
            nearA -> {
                unions.add(v)
                unions.add(s)
            }
            nearB -> {
                unions.add(v)
                unions.add(s + 1)
            }
            else -> splits.add(s, t, px[v], py[v])
        }
    }

    private fun assemble(splits: SplitList, unions: IntBuilder): RoadGraph {
        val order = splits.sortedOrder()
        val keys = LongIntMap(px.size + splits.size)
        val keyX = DoubleBuilder()
        val keyY = DoubleBuilder()
        val keyCount = IntBuilder()
        val keyNode = BoolBuilder()
        val seqX = DoubleBuilder()
        val seqY = DoubleBuilder()
        val seqKey = IntBuilder()
        val seqStart = IntArray(lineCount + 1)

        fun append(x: Double, y: Double, node: Boolean, lineFirst: Int) {
            val n = seqX.size
            if (n > lineFirst && abs(seqX[n - 1] - x) < 1e-7 && abs(seqY[n - 1] - y) < 1e-7) {
                if (node) keyNode[seqKey[n - 1]] = true
                return
            }
            val idx = keys.getOrPut(quantize(x, y), keyX.size)
            if (idx == keyX.size) {
                keyX.add(x)
                keyY.add(y)
                keyCount.add(0)
                keyNode.add(false)
            }
            keyCount[idx] = keyCount[idx] + 1
            if (node) keyNode[idx] = true
            seqX.add(x)
            seqY.add(y)
            seqKey.add(idx)
        }

        var sp = 0
        for (line in 0 until lineCount) {
            val first = seqX.size
            seqStart[line] = first
            val end = lineStart[line + 1]
            for (v in lineStart[line] until end) {
                append(px[v], py[v], node = v == lineStart[line] || v == end - 1, lineFirst = first)
                while (sp < order.size && splits.seg[order[sp]] == v) {
                    val s = order[sp]
                    append(splits.x[s], splits.y[s], node = true, lineFirst = first)
                    sp += 1
                }
            }
            // A line that collapsed to one point carries no edge; its last point still marks the end.
            if (seqX.size > first) keyNode[seqKey[seqX.size - 1]] = true
        }
        seqStart[lineCount] = seqX.size

        val keyTotal = keyX.size
        val parent = IntArray(keyTotal) { it }
        fun find(k: Int): Int {
            var r = k
            while (parent[r] != r) r = parent[r]
            var c = k
            while (parent[c] != r) {
                val next = parent[c]
                parent[c] = r
                c = next
            }
            return r
        }
        var u = 0
        while (u + 1 < unions.size) {
            val a = keys.get(quantize(px[unions[u]], py[unions[u]]))
            val b = keys.get(quantize(px[unions[u + 1]], py[unions[u + 1]]))
            if (a >= 0 && b >= 0) {
                keyNode[a] = true
                keyNode[b] = true
                val ra = find(a)
                val rb = find(b)
                if (ra != rb) parent[rb] = ra
            }
            u += 2
        }
        val rootIsNode = BooleanArray(keyTotal)
        for (k in 0 until keyTotal) {
            if (keyNode[k] || keyCount[k] >= 2) rootIsNode[find(k)] = true
        }
        val nodeOfRoot = IntArray(keyTotal) { -1 }
        val nodeX = DoubleBuilder()
        val nodeY = DoubleBuilder()
        fun nodeOf(k: Int): Int {
            val r = find(k)
            if (!rootIsNode[r]) return -1
            if (nodeOfRoot[r] < 0) {
                nodeOfRoot[r] = nodeX.size
                nodeX.add(keyX[r])
                nodeY.add(keyY[r])
            }
            return nodeOfRoot[r]
        }

        val edgeFrom = IntBuilder()
        val edgeTo = IntBuilder()
        val edgeLine = IntBuilder()
        val edgeLength = DoubleBuilder()
        val edgeGeomStart = IntBuilder()
        val geomX = DoubleBuilder()
        val geomY = DoubleBuilder()
        for (line in 0 until lineCount) {
            val first = seqStart[line]
            val end = seqStart[line + 1]
            if (end - first < 2) continue
            val mpu = WorldUnits.metersPerUnit(seqY[first])
            var startIdx = first
            var startNode = nodeOf(seqKey[first])
            for (p in first + 1 until end) {
                val node = nodeOf(seqKey[p])
                if (node < 0) continue
                if (node != startNode && startNode >= 0) {
                    edgeGeomStart.add(geomX.size)
                    var units = 0.0
                    for (q in startIdx..p) {
                        val x = if (q == startIdx) nodeX[startNode] else if (q == p) nodeX[node] else seqX[q]
                        val y = if (q == startIdx) nodeY[startNode] else if (q == p) nodeY[node] else seqY[q]
                        if (q > startIdx) units += hypot(x - geomX[geomX.size - 1], y - geomY[geomY.size - 1])
                        geomX.add(x)
                        geomY.add(y)
                    }
                    edgeFrom.add(startNode)
                    edgeTo.add(node)
                    edgeLine.add(line)
                    edgeLength.add(units * mpu)
                }
                startIdx = p
                startNode = node
            }
        }
        edgeGeomStart.add(geomX.size)

        val edgeCount = edgeFrom.size
        val nodeCount = nodeX.size
        val degree = IntArray(nodeCount + 1)
        for (e in 0 until edgeCount) {
            degree[edgeFrom[e]] += 1
            degree[edgeTo[e]] += 1
        }
        val adjStart = IntArray(nodeCount + 1)
        for (n in 0 until nodeCount) adjStart[n + 1] = adjStart[n] + degree[n]
        val fill = adjStart.copyOf()
        val adjEntry = IntArray(adjStart[nodeCount])
        for (e in 0 until edgeCount) {
            adjEntry[fill[edgeFrom[e]]++] = e shl 1
            adjEntry[fill[edgeTo[e]]++] = (e shl 1) or 1
        }
        return RoadGraph(
            nodeX = nodeX.toArray(),
            nodeY = nodeY.toArray(),
            edgeFrom = edgeFrom.toArray(),
            edgeTo = edgeTo.toArray(),
            edgeClass = Array(edgeCount) { lines[edgeLine[it]].roadClass },
            edgeName = Array(edgeCount) { lines[edgeLine[it]].name },
            edgeOneway = ByteArray(edgeCount) { lines[edgeLine[it]].oneway.toByte() },
            edgeLengthM = edgeLength.toArray(),
            edgeGeomStart = edgeGeomStart.toArray(),
            geomX = geomX.toArray(),
            geomY = geomY.toArray(),
            adjStart = adjStart,
            adjEntry = adjEntry,
        )
    }

    // Uniform grid of segment ids; long diagonal segments are sampled so they only claim cells along their path.
    private inner class SegmentGrid {
        private val pad = max(endpointTolerance, vertexTolerance)
        private val originX: Double
        private val originY: Double
        private val entries: LongArray
        private val entryCount: Int

        init {
            var minX = Double.POSITIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            for (i in px.indices) {
                minX = min(minX, px[i])
                minY = min(minY, py[i])
                maxX = max(maxX, px[i])
                maxY = max(maxY, py[i])
            }
            originX = minX - pad - CELL
            originY = minY - pad - CELL
            require((maxX - originX) / CELL < CELL_LIMIT && (maxY - originY) / CELL < CELL_LIMIT) { "Road network spans too far" }
            val out = LongBuilder()
            val reach = pad + CELL / 4.0
            for (v in px.indices) {
                if (!isSegment(v)) continue
                val ax = px[v]
                val ay = py[v]
                val bx = px[v + 1]
                val by = py[v + 1]
                val cx0 = cell(min(ax, bx) - pad, originX)
                val cx1 = cell(max(ax, bx) + pad, originX)
                val cy0 = cell(min(ay, by) - pad, originY)
                val cy1 = cell(max(ay, by) + pad, originY)
                if ((cx1 - cx0 + 1) * (cy1 - cy0 + 1) <= 4) {
                    for (cx in cx0..cx1) for (cy in cy0..cy1) out.add(entry(cx, cy, v))
                } else {
                    val steps = ceil(hypot(bx - ax, by - ay) / (CELL / 2.0)).toInt().coerceAtLeast(1)
                    for (k in 0..steps) {
                        val f = k.toDouble() / steps
                        val sx = ax + (bx - ax) * f
                        val sy = ay + (by - ay) * f
                        for (cx in cell(sx - reach, originX)..cell(sx + reach, originX)) {
                            for (cy in cell(sy - reach, originY)..cell(sy + reach, originY)) out.add(entry(cx, cy, v))
                        }
                    }
                }
            }
            // Sorted where they are: this is the largest array of the build, and a trimmed copy would double it.
            entries = out.backing
            entryCount = out.size
            entries.sort(0, entryCount)
        }

        private fun cell(value: Double, origin: Double): Int = floor((value - origin) / CELL).toInt()

        private fun entry(cx: Int, cy: Int, seg: Int): Long =
            (((cx.toLong() shl CELL_BITS) or cy.toLong()) shl SEG_BITS) or seg.toLong()

        fun cellKeyOf(x: Double, y: Double): Long = (cell(x, originX).toLong() shl CELL_BITS) or cell(y, originY).toLong()

        fun forEachCell(action: (cellKey: Long, segs: IntArray, count: Int) -> Unit) {
            var buf = IntArray(64)
            var i = 0
            while (i < entryCount) {
                val key = entries[i] ushr SEG_BITS
                var count = 0
                var last = -1
                while (i < entryCount && entries[i] ushr SEG_BITS == key) {
                    val seg = (entries[i] and SEG_MASK).toInt()
                    if (seg != last) {
                        if (count == buf.size) buf = buf.copyOf(count * 2)
                        buf[count++] = seg
                        last = seg
                    }
                    i += 1
                }
                action(key, buf, count)
            }
        }

        fun segmentsAt(x: Double, y: Double, out: IntBuilder) {
            out.clear()
            val key = cellKeyOf(x, y)
            if (key < 0) return
            var lo = 0
            var hi = entryCount
            val target = key shl SEG_BITS
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (entries[mid] < target) lo = mid + 1 else hi = mid
            }
            var last = -1
            while (lo < entryCount && entries[lo] ushr SEG_BITS == key) {
                val seg = (entries[lo] and SEG_MASK).toInt()
                if (seg != last) out.add(seg)
                last = seg
                lo += 1
            }
        }
    }

    private class SplitList {
        val seg = IntBuilder()
        val t = DoubleBuilder()
        val x = DoubleBuilder()
        val y = DoubleBuilder()
        val size: Int get() = seg.size

        fun add(segment: Int, param: Double, px: Double, py: Double) {
            seg.add(segment)
            t.add(param)
            x.add(px)
            y.add(py)
        }

        fun sortedOrder(): IntArray = (0 until size).sortedWith(compareBy<Int>({ seg[it] }, { t[it] })).toIntArray()
    }

    companion object {
        // In world units (about 0.29 m each at Chennai's latitude).
        const val DEFAULT_VERTEX_TOLERANCE = 1.5
        const val DEFAULT_ENDPOINT_TOLERANCE = 8.0
        const val DEFAULT_MERGE_TOLERANCE = 1.0
        private const val CELL = 64.0
        private const val SEG_BITS = 23
        private const val CELL_BITS = 20
        private const val CELL_LIMIT = (1 shl CELL_BITS).toDouble()
        private const val SEG_MASK = (1L shl SEG_BITS) - 1

        // Eighth-unit keys so split points computed once for both roads hash identically.
        fun quantize(x: Double, y: Double): Long = ((x * 8.0).roundToLong() shl 32) or ((y * 8.0).roundToLong() and 0xFFFFFFFFL)
    }
}

internal class IntBuilder(capacity: Int = 16) {
    private var data = IntArray(capacity.coerceAtLeast(4))
    var size = 0
        private set

    fun add(value: Int) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = value
    }

    operator fun get(i: Int): Int = data[i]

    operator fun set(i: Int, value: Int) {
        data[i] = value
    }

    fun clear() {
        size = 0
    }

    fun toArray(): IntArray = data.copyOf(size)
}

internal class DoubleBuilder(capacity: Int = 16) {
    private var data = DoubleArray(capacity.coerceAtLeast(4))
    var size = 0
        private set

    fun add(value: Double) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = value
    }

    operator fun get(i: Int): Double = data[i]

    fun clear() {
        size = 0
    }

    fun toArray(): DoubleArray = data.copyOf(size)
}

internal class LongBuilder(capacity: Int = 16) {
    private var data = LongArray(capacity.coerceAtLeast(4))
    var size = 0
        private set
    val backing: LongArray get() = data

    fun add(value: Long) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = value
    }
}

internal class BoolBuilder(capacity: Int = 16) {
    private var data = BooleanArray(capacity.coerceAtLeast(4))
    var size = 0
        private set

    fun add(value: Boolean) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = value
    }

    operator fun get(i: Int): Boolean = data[i]

    operator fun set(i: Int, value: Boolean) {
        data[i] = value
    }
}
