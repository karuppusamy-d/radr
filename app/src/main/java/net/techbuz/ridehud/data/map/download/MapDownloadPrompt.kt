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

    // The route runs through every [needed] region and through some of the [possible] ones, which the rider has to tell. [room] is how many the plan still takes.
    // [loading] could be the right ones too, but are already on their way, so the card names them instead of offering them.
    data class RouteOffer(
        val needed: List<RegionCatalogEntry>,
        val possible: List<RegionCatalogEntry> = emptyList(),
        val room: Int = needed.size + possible.size,
        val mustChoose: Boolean = possible.isNotEmpty(),
        val loading: List<RegionDownloadProgress> = emptyList(),
    ) : MapDownloadPrompt {
        override val aboutRoute: Boolean get() = true

        // The possible regions are for a stretch that no needed one covers, so at least one of them comes on top.
        val needsMore: Boolean get() = needed.size + (if (mustChoose) 1 else 0) > room
    }

    // [routeNeeds] is empty when only the rider could tell which regions the route needs, and [routeNeedsMore] is false when a download may turn out to be enough.
    data class LimitReached(
        val freeRegionQuota: Int,
        override val aboutRoute: Boolean = false,
        val routeNeeds: List<RegionCatalogEntry> = emptyList(),
        val routeNeedsMore: Boolean = aboutRoute,
    ) : MapDownloadPrompt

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
    // The regions that were on the phone when [routeGaps] was made. It says nothing about any other region.
    val routeCheckedIds: Set<String> = emptySet(),
    // Regions that [downloads] does not list yet, or no longer.
    val startingIds: Set<String> = emptySet(),
    val finishedIds: Set<String> = emptySet(),
    // Chosen by the rider on the card of the shown route.
    val routePickedIds: Set<String> = emptySet(),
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
        if (input.riderCovered != false || !input.mayAsk || here.isEmpty() || here.any { it.regionId in input.startingIds || it.regionId in input.finishedIds }) return MapDownloadPrompt.Hidden

        val gate = input.gate(here.first(), input.newDownloadIds())
        return if (gate is RegionDownloadGate.QuotaReached) {
            MapDownloadPrompt.LimitReached(gate.freeRegionQuota)
        } else {
            MapDownloadPrompt.Offer(here)
        }
    }

    private fun forRoute(input: MapPromptInputs, gaps: LineMapGaps): MapDownloadPrompt {
        val unchecked = input.offeredRegions.filter { it.regionId !in input.routeCheckedIds }
        val unfinished = input.unfinished(unchecked)
        val arrived = (input.finishedIds + input.installedBuildDates.keys) - input.routeCheckedIds
        val onTheWay = input.startingIds + unfinished.map { it.regionId }
        // A download for another reason says nothing about where this route runs.
        val (needed, possible, loading, mustChoose) = gaps.regionsFor(unchecked, onTheWay = arrived + onTheWay, settling = arrived + (onTheWay intersect input.routePickedIds))
        val wanted = if (input.mayAsk) needed + possible else emptyList()
        // Each region taken uses a slot, so the next one is judged as if this one were already downloading.
        val taken = input.newDownloadIds()
        val room = wanted.count { entry ->
            (input.gate(entry, taken) !is RegionDownloadGate.QuotaReached).also { if (it) taken += entry.regionId }
        }
        // A download for one part of the route must not hide that another part still has no map.
        if (room > 0) {
            val progress = loading.map { input.downloads[it.regionId] ?: RegionDownloadProgress(it.regionId, it.displayName, RegionDownloadStatus.QUEUED, requiresWifi = false) }
            return MapDownloadPrompt.RouteOffer(needed, possible, room, mustChoose, progress)
        }

        val onRoute = gaps.likelyRegions(unchecked).mapTo(HashSet()) { it.regionId }
        val progress = unfinished.firstOrNull { it.regionId in onRoute && it.regionId !in input.hiddenProgressIds }
        return when {
            progress != null -> MapDownloadPrompt.InProgress(progress, aboutRoute = true)
            wanted.isEmpty() -> MapDownloadPrompt.Hidden
            else -> MapDownloadPrompt.LimitReached(
                freeRegionQuota = input.entitlement.freeRegionQuota,
                aboutRoute = true,
                routeNeeds = if (possible.isEmpty()) needed else emptyList(),
                routeNeedsMore = needed.isNotEmpty() || mustChoose,
            )
        }
    }

    private val MapPromptInputs.mayAsk: Boolean get() = suggestMaps && online && nowMs >= snoozedUntilMs

    // A paused or failed download waits for the rider, so it counts as a reminder.
    private fun MapPromptInputs.unfinished(regions: List<RegionCatalogEntry>): List<RegionDownloadProgress> =
        regions.mapNotNull { downloads[it.regionId] }.filter { it.isActive || (suggestMaps && it.status != RegionDownloadStatus.COMPLETED) }

    private fun MapPromptInputs.newDownloadIds(): MutableSet<String> = downloads.values
        .filter { it.isActive || it.status == RegionDownloadStatus.PAUSED }
        .mapTo(HashSet(startingIds + finishedIds)) { it.regionId }
        .also { it -= installedBuildDates.keys }

    private fun MapPromptInputs.gate(entry: RegionCatalogEntry, newDownloadIds: Set<String>): RegionDownloadGate = RegionEntitlementPolicy.evaluateDownload(
        regionId = entry.regionId,
        availableBuildDate = entry.buildDate,
        installedPackBuildDates = installedBuildDates,
        activeNewDownloadIds = newDownloadIds,
        entitlement = entitlement,
    )
}
