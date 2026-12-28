package net.techbuz.ridehud.data.map.download

import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.catalog.RegionDownloadGate
import net.techbuz.ridehud.data.map.catalog.RegionEntitlementPolicy
import net.techbuz.ridehud.domain.navigation.GeoPoint

sealed interface MapDownloadPrompt {
    // True when it is about the planned route and not about where the rider is.
    val aboutRoute: Boolean get() = false

    data object Hidden : MapDownloadPrompt

    data class Offer(val entries: List<RegionCatalogEntry>) : MapDownloadPrompt

    // [leftOut] are the regions the route needs too, but the rider's plan has no room for.
    data class RouteOffer(val entries: List<RegionCatalogEntry>, val leftOut: List<RegionCatalogEntry> = emptyList()) : MapDownloadPrompt {
        override val aboutRoute: Boolean get() = true
    }

    data class LimitReached(val freeRegionQuota: Int, val routeNeeds: List<RegionCatalogEntry> = emptyList()) : MapDownloadPrompt {
        override val aboutRoute: Boolean get() = routeNeeds.isNotEmpty()
    }

    data class InProgress(val progress: RegionDownloadProgress, override val aboutRoute: Boolean = false) : MapDownloadPrompt
}

data class MapPromptInputs(
    // Null while there is no GPS fix.
    val rider: GeoPoint?,
    // Null until the downloaded regions have been checked for this position.
    val riderCovered: Boolean?,
    val riderMoving: Boolean,
    val usesAutomaticMap: Boolean,
    val suggestMaps: Boolean,
    val snoozedUntilMs: Long,
    val online: Boolean,
    val offeredRegions: List<RegionCatalogEntry>,
    val installedBuildDates: Map<String, String>,
    val downloads: Map<String, RegionDownloadProgress>,
    val hiddenProgressIds: Set<String>,
    val entitlement: EntitlementState,
    val nowMs: Long,
    val routeShown: Boolean = false,
    // Null until the downloaded regions have been checked along the shown route.
    val routeGaps: LineMapGaps? = null,
)

// Decides whether the map screen offers a download for the planned route or for where the rider is. Never asks when we could not deliver one now.
object MapDownloadPromptPolicy {
    const val SNOOZE_MS: Long = 7L * 24 * 60 * 60 * 1000

    fun evaluate(input: MapPromptInputs): MapDownloadPrompt {
        // A moving rider should be watching the road, also when no ride is running.
        if (!input.usesAutomaticMap || input.riderMoving) return MapDownloadPrompt.Hidden
        // The route wins while it is shown, because it is what the rider is about to ride.
        if (input.routeShown) return input.routeGaps?.let { forRoute(input, it) } ?: MapDownloadPrompt.Hidden
        val rider = input.rider ?: return MapDownloadPrompt.Hidden
        val here = input.offeredRegions
            .filter { it.bbox.contains(rider) && it.regionId !in input.installedBuildDates }
            // Neighbours' boxes overlap; the smallest one is the likeliest match.
            .sortedBy { (it.bbox.maxLon - it.bbox.minLon) * (it.bbox.maxLat - it.bbox.minLat) }
        val running = input.unfinished(here).firstOrNull()
        if (running != null) {
            return if (running.regionId in input.hiddenProgressIds) MapDownloadPrompt.Hidden else MapDownloadPrompt.InProgress(running)
        }
        if (input.riderCovered != false || !input.mayAsk || here.isEmpty()) return MapDownloadPrompt.Hidden

        val gate = input.gate(here.first(), input.newDownloadIds())
        return if (gate is RegionDownloadGate.QuotaReached) {
            MapDownloadPrompt.LimitReached(gate.freeRegionQuota)
        } else {
            MapDownloadPrompt.Offer(here)
        }
    }

    private fun forRoute(input: MapPromptInputs, gaps: LineMapGaps): MapDownloadPrompt {
        val missing = input.offeredRegions.filter { it.regionId !in input.installedBuildDates }
        val running = input.unfinished(missing.filter(gaps::touches))
        running.firstOrNull { it.regionId !in input.hiddenProgressIds }?.let { return MapDownloadPrompt.InProgress(it, aboutRoute = true) }
        if (!input.mayAsk) return MapDownloadPrompt.Hidden

        val needed = gaps.regionsToCover(missing, onTheWay = running.mapTo(HashSet()) { it.regionId })
        if (needed.isEmpty()) return MapDownloadPrompt.Hidden
        // Each region taken uses a slot, so the next one is judged as if this one were already downloading.
        val taken = input.newDownloadIds()
        val (fits, leftOut) = needed.partition { entry ->
            (input.gate(entry, taken) !is RegionDownloadGate.QuotaReached).also { if (it) taken += entry.regionId }
        }
        return if (fits.isEmpty()) {
            MapDownloadPrompt.LimitReached(input.entitlement.freeRegionQuota, routeNeeds = leftOut)
        } else {
            MapDownloadPrompt.RouteOffer(fits, leftOut)
        }
    }

    private val MapPromptInputs.mayAsk: Boolean get() = suggestMaps && online && nowMs >= snoozedUntilMs

    // A paused or failed download waits for the rider, so it counts as a reminder.
    private fun MapPromptInputs.unfinished(regions: List<RegionCatalogEntry>): List<RegionDownloadProgress> =
        regions.mapNotNull { downloads[it.regionId] }.filter { it.isActive || (suggestMaps && it.status != RegionDownloadStatus.COMPLETED) }

    private fun MapPromptInputs.newDownloadIds(): MutableSet<String> = downloads.values
        .filter { (it.isActive || it.status == RegionDownloadStatus.PAUSED) && it.regionId !in installedBuildDates }
        .mapTo(HashSet()) { it.regionId }

    private fun MapPromptInputs.gate(entry: RegionCatalogEntry, newDownloadIds: Set<String>): RegionDownloadGate = RegionEntitlementPolicy.evaluateDownload(
        regionId = entry.regionId,
        availableBuildDate = entry.buildDate,
        installedPackBuildDates = installedBuildDates,
        activeNewDownloadIds = newDownloadIds,
        entitlement = entitlement,
    )
}
