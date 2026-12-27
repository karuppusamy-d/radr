package net.techbuz.ridehud.core.hud

class ProjectedBuilding(
    val baseXs: FloatArray,
    val baseYs: FloatArray,
    val topXs: FloatArray,
    val topYs: FloatArray,
    val depthKey: Float,
    // Wall indices ordered back-to-front so nearer walls occlude farther ones.
    val wallOrder: IntArray,
    val wallLit: BooleanArray,
)

// Painter's-algorithm projection for extruded footprints: far buildings first, then far walls, then the roof.
object RadarBuildingProjector {

    fun project(
        camera: ChaseCamera,
        buildings: List<RadarBuilding>,
        riderX: Float,
        riderY: Float,
        extrude: Boolean,
        cullMarginPx: Float,
    ): List<ProjectedBuilding> {
        val out = ArrayList<ProjectedBuilding>(buildings.size)
        val tmp = FloatArray(2)
        val minX = -cullMarginPx
        val maxX = camera.widthPx + cullMarginPx
        val minY = -cullMarginPx
        val maxY = camera.heightPx + cullMarginPx
        for (b in buildings) {
            camera.project(b.centroidX - riderX, b.centroidY - riderY, 0f, tmp)
            val cy = tmp[1]
            if (tmp[0] < minX || tmp[0] > maxX || cy < minY || cy > maxY) continue
            val n = ringSize(b.xs, b.ys)
            if (n < 3) continue
            val baseXs = FloatArray(n)
            val baseYs = FloatArray(n)
            val topXs = FloatArray(n)
            val topYs = FloatArray(n)
            val h = if (extrude) b.heightMeters else 0f
            for (i in 0 until n) {
                val dx = b.xs[i] - riderX
                val dy = b.ys[i] - riderY
                camera.project(dx, dy, 0f, tmp)
                baseXs[i] = tmp[0]
                baseYs[i] = tmp[1]
                if (extrude) {
                    camera.project(dx, dy, h, tmp)
                    topXs[i] = tmp[0]
                    topYs[i] = tmp[1]
                } else {
                    topXs[i] = baseXs[i]
                    topYs[i] = baseYs[i]
                }
            }
            val mids = FloatArray(n) { e -> (baseYs[e] + baseYs[(e + 1) % n]) * 0.5f }
            val order = (0 until n).sortedBy { mids[it] }.toIntArray()
            val lit = BooleanArray(n) { e -> -(baseYs[(e + 1) % n] - baseYs[e]) >= 0f }
            out.add(ProjectedBuilding(baseXs, baseYs, topXs, topYs, cy, order, lit))
        }
        out.sortBy { it.depthKey }
        return out
    }

    // Drops the duplicated closing vertex when a ring is explicitly closed.
    private fun ringSize(xs: FloatArray, ys: FloatArray): Int {
        val n = xs.size
        if (n >= 2 && xs[0] == xs[n - 1] && ys[0] == ys[n - 1]) return n - 1
        return n
    }
}
