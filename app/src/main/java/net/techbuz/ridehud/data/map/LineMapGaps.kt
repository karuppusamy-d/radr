package net.techbuz.ridehud.data.map

import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import kotlin.math.ceil

// A stretch of the line without an offline map, measured along the line. The samples are evenly spaced points on it.
data class MapGap(val fromMeters: Double, val toMeters: Double, val samples: List<GeoPoint>)

// [needed] regions are the only likely ones for some stretch. For the rest of the gaps only the rider knows which of the [possible] ones the line runs through.
// [loading] are as likely as the [possible] ones, but already on their way. [mustChoose] is false when one of them may be the right one for each of those stretches.
data class RegionsForGaps(val needed: List<RegionCatalogEntry>, val possible: List<RegionCatalogEntry>, val loading: List<RegionCatalogEntry>, val mustChoose: Boolean)

// Which parts of a line have no offline map, and which regions would cover them.
class LineMapGaps private constructor(val gaps: List<MapGap>, private val stepMeters: Double, private val shortestMeters: Double) {
    private val samples = gaps.flatMap { it.samples }

    // Pass only regions without a map on the phone, and name the ones already downloading in [onTheWay].
    // The [settling] ones are known to be right for this line, so they also answer the stretches where the boxes leave a choice.
    fun regionsFor(regions: List<RegionCatalogEntry>, onTheWay: Set<String> = emptySet(), settling: Set<String> = emptySet()): RegionsForGaps {
        val choices = choicesAlong(regions)
        val likely = choices.flatten().flatten().groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
        val needed = likely.filter { region -> choices.stretches { it.singleOrNull() == region }.isNotEmpty() }
        val settled = settling + needed.map { it.regionId }
        // The boxes of neighbours overlap, so they cannot tell which region this stretch is in.
        fun isUnclear(here: List<RegionCatalogEntry>) = here.isNotEmpty() && here.none { it.regionId in settled }
        val unclear = choices.stretches(::isUnclear).flatten().flatten().toSet()
        val (loading, possible) = likely.filter { it in unclear }.partition { it.regionId in onTheWay }
        return RegionsForGaps(
            needed = needed.filter { it.regionId !in onTheWay },
            possible = possible,
            loading = loading,
            mustChoose = choices.stretches { here -> isUnclear(here) && here.none { it.regionId in onTheWay } }.isNotEmpty(),
        )
    }

    // The regions that may really cover a part of the gaps, and not only with an empty corner of their box.
    fun likelyRegions(regions: List<RegionCatalogEntry>): List<RegionCatalogEntry> {
        val choices = choicesAlong(regions).flatten()
        return regions.filter { region -> isReal(choices.count { region in it }) }
    }

    // For each sample of each gap, the regions it may be in.
    private fun choicesAlong(regions: List<RegionCatalogEntry>): List<List<List<RegionCatalogEntry>>> {
        val useful = regions.filter { region -> isReal(samples.count(region.bbox::contains)) }.sortedBy { it.boxArea }
        return gaps.map { gap -> gap.samples.map { point -> withoutScattered(useful.filter { it.bbox.contains(point) }) } }
    }

    private fun List<List<List<RegionCatalogEntry>>>.stretches(test: (List<RegionCatalogEntry>) -> Boolean): List<List<List<RegionCatalogEntry>>> =
        flatMap { gap ->
            val runs = arrayListOf(ArrayList<List<RegionCatalogEntry>>())
            gap.forEach { if (test(it)) runs.last() += it else runs += ArrayList<List<RegionCatalogEntry>>() }
            runs.filter { isReal(it.size) }
        }

    private fun isReal(sampleCount: Int): Boolean = sampleCount > 0 && sampleCount * stepMeters >= shortestMeters

    // A small pack in a big box is a few scattered places, like Puducherry, and would leave most of the gap open.
    private fun withoutScattered(here: List<RegionCatalogEntry>): List<RegionCatalogEntry> = here.filterNot { region ->
        // The catalog may leave a size out, which says nothing about the pack.
        region.resolvedDownloadBytes > 0 && here.any {
            it.boxArea > 0 && it.resolvedDownloadBytes >= SCATTERED_BYTES_RATIO * region.resolvedDownloadBytes && it.density > SCATTERED_DENSITY_RATIO * region.density
        }
    }

    private val RegionCatalogEntry.boxArea: Double get() = (bbox.maxLon - bbox.minLon) * (bbox.maxLat - bbox.minLat)
    private val RegionCatalogEntry.density: Double get() = resolvedDownloadBytes / boxArea

    companion object {
        private const val STEP_M = 2_000.0

        // Packs reach past their border, so anything shorter is an edge and not a part of the ride without a map. Between two samples up to 6 km can go unseen.
        private const val SHORTEST_GAP_M = 5_000.0
        private const val MIN_STEPS = 10
        private const val SCATTERED_DENSITY_RATIO = 4.0

        // A city pack is dense too, but not much bigger than the thinly mapped state around it.
        private const val SCATTERED_BYTES_RATIO = 3

        // Each uncovered point of [places] is a gap of its own, however small the hole in the map is. The distances are along straight lines between them.
        fun atPlaces(places: List<GeoPoint>, isCovered: (GeoPoint) -> Boolean): LineMapGaps {
            var along = 0.0
            val gaps = places.mapIndexedNotNull { i, place ->
                if (i > 0) along += ReplayNavigationEngine.haversineMeters(places[i - 1], place)
                if (isCovered(place)) null else MapGap(along, along, listOf(place))
            }
            return LineMapGaps(gaps, STEP_M, shortestMeters = 0.0)
        }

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
