package net.techbuz.ridehud.data.map.download

import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.catalog.RegionDownloadGate
import net.techbuz.ridehud.data.map.catalog.RegionEntitlementPolicy
import net.techbuz.ridehud.domain.navigation.GeoPoint

sealed interface MapDownloadPrompt {
    data object Hidden : MapDownloadPrompt

    data class Offer(val entries: List<RegionCatalogEntry>) : MapDownloadPrompt

    data class LimitReached(val freeRegionQuota: Int) : MapDownloadPrompt

    data class InProgress(val progress: RegionDownloadProgress) : MapDownloadPrompt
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
)

// Decides whether the map screen offers a download for where the rider is. Never asks when we could not deliver one now.
object MapDownloadPromptPolicy {
    const val SNOOZE_MS: Long = 7L * 24 * 60 * 60 * 1000

    fun evaluate(input: MapPromptInputs): MapDownloadPrompt {
        val rider = input.rider ?: return MapDownloadPrompt.Hidden
        // A moving rider should be watching the road, also when no ride is running.
        if (!input.usesAutomaticMap || input.riderMoving) return MapDownloadPrompt.Hidden
        val here = input.offeredRegions
            .filter { it.bbox.contains(rider) && it.regionId !in input.installedBuildDates }
            // Neighbours' boxes overlap; the smallest one is the likeliest match.
            .sortedBy { (it.bbox.maxLon - it.bbox.minLon) * (it.bbox.maxLat - it.bbox.minLat) }
        // A paused or failed download waits for the rider, so it counts as a reminder.
        val running = here.mapNotNull { input.downloads[it.regionId] }
            .firstOrNull { it.isActive || (input.suggestMaps && it.status != RegionDownloadStatus.COMPLETED) }
        if (running != null) {
            return if (running.regionId in input.hiddenProgressIds) MapDownloadPrompt.Hidden else MapDownloadPrompt.InProgress(running)
        }
        val wanted = input.riderCovered == false && input.suggestMaps && input.online && input.nowMs >= input.snoozedUntilMs
        if (!wanted || here.isEmpty()) return MapDownloadPrompt.Hidden

        val activeNewIds = input.downloads.values
            .filter { (it.isActive || it.status == RegionDownloadStatus.PAUSED) && it.regionId !in input.installedBuildDates }
            .mapTo(HashSet()) { it.regionId }
        val gate = RegionEntitlementPolicy.evaluateDownload(
            regionId = here.first().regionId,
            availableBuildDate = here.first().buildDate,
            installedPackBuildDates = input.installedBuildDates,
            activeNewDownloadIds = activeNewIds,
            entitlement = input.entitlement,
        )
        return if (gate is RegionDownloadGate.QuotaReached) {
            MapDownloadPrompt.LimitReached(gate.freeRegionQuota)
        } else {
            MapDownloadPrompt.Offer(here)
        }
    }
}
