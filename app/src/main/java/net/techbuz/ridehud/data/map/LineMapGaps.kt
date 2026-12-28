package net.techbuz.ridehud.data.map

import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import kotlin.math.ceil

// A stretch of the line without an offline map, measured along the line. The samples are evenly spaced points on it.
data class MapGap(val fromMeters: Double, val toMeters: Double, val samples: List<GeoPoint>)

// Which parts of a line have no offline map, and which regions would cover them.
class LineMapGaps private constructor(val gaps: List<MapGap>, private val stepMeters: Double, private val shortestMeters: Double) {
    private val samples = gaps.flatMap { it.samples }

    fun touches(region: RegionCatalogEntry): Boolean = isReal(samples.count(region.bbox::contains))

    // The fewest regions that cover the gaps, the most useful first. Pass only regions that are not installed, and name the ones already downloading in [onTheWay].
    fun regionsToCover(regions: List<RegionCatalogEntry>, onTheWay: Set<String> = emptySet()): List<RegionCatalogEntry> {
        // Neighbours' boxes overlap; the smallest one is the likeliest match.
        val bySize = regions.filter(::touches).sortedBy { it.boxArea }
        val open = samples.map { point -> likelyRegions(bySize.filter { it.bbox.contains(point) }) }
            .filter { choices -> choices.isNotEmpty() && choices.none { it.regionId in onTheWay } }
        val needs = open.distinct()
        val picked = (0..needs.size).firstNotNullOfOrNull { room -> pick(needs, room) }.orEmpty().toMutableList()
        fun addedBy(region: RegionCatalogEntry) = open.count { choices -> region in choices && picked.none { it != region && it in choices } }
        // A region needed only for a sliver at a border is not worth a download.
        while (true) picked -= picked.minByOrNull(::addedBy)?.takeUnless { isReal(addedBy(it)) } ?: break
        return picked.sortedByDescending { region -> open.count { region in it } }
    }

    private fun isReal(sampleCount: Int): Boolean = sampleCount > 0 && sampleCount * stepMeters >= shortestMeters

    // Branching on the point with the fewest choices settles most regions without trying alternatives.
    private fun pick(needs: List<List<RegionCatalogEntry>>, room: Int): List<RegionCatalogEntry>? {
        val tightest = needs.minByOrNull { it.size } ?: return emptyList()
        if (room == 0) return null
        return tightest.firstNotNullOfOrNull { region -> pick(needs.filter { region !in it }, room - 1)?.plus(region) }
    }

    // A small pack in a big box is a few scattered places, like Puducherry, and would leave most of the gap open.
    private fun likelyRegions(here: List<RegionCatalogEntry>): List<RegionCatalogEntry> = here.filterNot { region ->
        // The catalog may leave a size out, which says nothing about the pack.
        region.resolvedDownloadBytes > 0 &&
            here.any { it.resolvedDownloadBytes > region.resolvedDownloadBytes && it.density > SCATTERED_RATIO * region.density }
    }

    private val RegionCatalogEntry.boxArea: Double get() = (bbox.maxLon - bbox.minLon) * (bbox.maxLat - bbox.minLat)
    private val RegionCatalogEntry.density: Double get() = resolvedDownloadBytes / boxArea

    companion object {
        private const val STEP_M = 2_000.0

        // Packs reach past their border, so anything shorter is an edge and not a part of the ride without a map.
        private const val SHORTEST_GAP_M = 5_000.0
        private const val MIN_STEPS = 10
        private const val SCATTERED_RATIO = 4.0

        // Blocking when [isCovered] reads map files. It is called once per sample, so it can also throw to cancel.
        fun along(line: List<GeoPoint>, isCovered: (GeoPoint) -> Boolean): LineMapGaps {
            val route = RouteLine(line)
            val length = route.lengthMeters
            if (length <= 0.0) return LineMapGaps(emptyList(), STEP_M, SHORTEST_GAP_M)
            val steps = ceil(length / STEP_M).toInt().coerceAtLeast(MIN_STEPS)
            val step = length / steps
            // On a short trip half of the way is a real part of it.
            val shortest = minOf(SHORTEST_GAP_M, length / 2)
            val gaps = ArrayList<MapGap>()
            var run = ArrayList<GeoPoint>()
            for (i in 0..steps + 1) {
                val point = if (i <= steps) route.pointAt(i * step) else null
                if (point != null && !isCovered(point)) {
                    run += point
                } else if (run.isNotEmpty()) {
                    // The edge of a map lies somewhere between two samples, so each end counts for half a step.
                    val from = ((i - run.size - 0.5) * step).coerceAtLeast(0.0)
                    val to = ((i - 0.5) * step).coerceAtMost(length)
                    if (to - from >= shortest) gaps += MapGap(from, to, run)
                    run = ArrayList()
                }
            }
            return LineMapGaps(gaps, step, shortest)
        }
    }
}
