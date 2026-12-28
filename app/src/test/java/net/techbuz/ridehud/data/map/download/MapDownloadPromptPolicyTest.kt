package net.techbuz.ridehud.data.map.download

import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.domain.navigation.GeoPoint
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MapDownloadPromptPolicyTest {

    private val free = EntitlementState(RideHudTier.FREE, DistributionChannel.FOSS, billingAvailable = false, freeRegionQuota = 2)
    private val pro = free.copy(tier = RideHudTier.PRO_LIFETIME, channel = DistributionChannel.PLAY)
    private val berlin = GeoPoint(52.52, 13.40)
    private val chennai = GeoPoint(13.06, 80.25)

    private val ready = MapPromptInputs(
        rider = berlin,
        riderCovered = false,
        riderMoving = false,
        usesAutomaticMap = true,
        suggestMaps = true,
        snoozedUntilMs = 0,
        online = true,
        offeredRegions = BundledRegionCatalog.downloadableRegions,
        installedBuildDates = emptyMap(),
        downloads = emptyMap(),
        hiddenProgressIds = emptySet(),
        entitlement = free,
        nowMs = 1_000,
    )

    private fun offered(input: MapPromptInputs) = (MapDownloadPromptPolicy.evaluate(input) as MapDownloadPrompt.Offer).entries.map { it.regionId }

    private fun download(id: String, status: RegionDownloadStatus) = mapOf(id to RegionDownloadProgress(id, id, status))

    @Test
    fun offersTheRegionsAroundTheRider() {
        assertEquals(listOf("de-berlin"), offered(ready))
        val several = offered(ready.copy(rider = chennai))
        assertEquals("in-tamil-nadu", several.first())
        assertTrue(several.size > 1)
    }

    @Test
    fun staysQuietWheneverAskingWouldNotHelp() {
        val quiet = mapOf(
            "no position" to ready.copy(rider = null),
            "coverage unknown" to ready.copy(riderCovered = null),
            "already covered" to ready.copy(riderCovered = true),
            "moving" to ready.copy(riderMoving = true),
            "moving during a download" to ready.copy(riderMoving = true, downloads = download("de-berlin", RegionDownloadStatus.DOWNLOADING)),
            "own map source" to ready.copy(usesAutomaticMap = false),
            "do not remind" to ready.copy(suggestMaps = false),
            "snoozed" to ready.copy(snoozedUntilMs = 1_001),
            "offline" to ready.copy(online = false),
            "no region here" to ready.copy(rider = GeoPoint(0.0, 0.0)),
            "region already installed" to ready.copy(installedBuildDates = mapOf("de-berlin" to "2026-12-20")),
            "download server missing" to ready.copy(offeredRegions = emptyList()),
        )
        quiet.forEach { (why, input) -> assertEquals(why, MapDownloadPrompt.Hidden, MapDownloadPromptPolicy.evaluate(input)) }
        assertEquals(listOf("de-berlin"), offered(ready.copy(snoozedUntilMs = 1_000)))
    }

    @Test
    fun explainsTheFreeLimitInsteadOfOfferingADownloadThatWouldFail() {
        val full = ready.copy(installedBuildDates = mapOf("in-kerala" to "2026-12-20", "in-goa" to "2026-12-20"))
        assertEquals(MapDownloadPrompt.LimitReached(2), MapDownloadPromptPolicy.evaluate(full))
        val oneRunning = ready.copy(
            installedBuildDates = mapOf("in-kerala" to "2026-12-20"),
            downloads = download("in-goa", RegionDownloadStatus.DOWNLOADING),
        )
        assertEquals(MapDownloadPrompt.LimitReached(2), MapDownloadPromptPolicy.evaluate(oneRunning))
        assertEquals(listOf("de-berlin"), offered(full.copy(entitlement = pro)))
    }

    @Test
    fun followsARunningDownloadEvenAfterRemindersAreOffUntilHidden() {
        val running = ready.copy(downloads = download("de-berlin", RegionDownloadStatus.DOWNLOADING), suggestMaps = false, online = false)
        assertEquals("de-berlin", (MapDownloadPromptPolicy.evaluate(running) as MapDownloadPrompt.InProgress).progress.regionId)
        assertEquals(MapDownloadPrompt.Hidden, MapDownloadPromptPolicy.evaluate(running.copy(hiddenProgressIds = setOf("de-berlin"))))
    }

    @Test
    fun aStoppedDownloadIsOnlyMentionedWhileRemindersAreOn() {
        listOf(RegionDownloadStatus.PAUSED, RegionDownloadStatus.FAILED).forEach { status ->
            val stopped = ready.copy(downloads = download("de-berlin", status))
            assertTrue(MapDownloadPromptPolicy.evaluate(stopped) is MapDownloadPrompt.InProgress)
            assertEquals(MapDownloadPrompt.Hidden, MapDownloadPromptPolicy.evaluate(stopped.copy(suggestMaps = false)))
        }
    }

    // Chennai to Bengaluru to Panaji with nothing downloaded.
    private val longRoute = LineMapGaps.along(listOf(chennai, GeoPoint(12.97, 77.59), GeoPoint(15.49, 73.83))) { false }
    private val planned = ready.copy(rider = null, riderCovered = null, routeShown = true, routeGaps = longRoute)
    private val routeRegions = longRoute.regionsToCover(ready.offeredRegions).map { it.regionId }

    private fun routeOffer(input: MapPromptInputs) = MapDownloadPromptPolicy.evaluate(input) as MapDownloadPrompt.RouteOffer
    private fun List<RegionCatalogEntry>.ids() = map { it.regionId }

    @Test
    fun aShownRouteWinsOverTheRidersOwnPosition() {
        val both = planned.copy(rider = berlin, riderCovered = false)
        assertEquals(routeRegions, routeOffer(both.copy(entitlement = pro)).entries.ids())
        val covered = LineMapGaps.along(listOf(chennai, GeoPoint(12.97, 77.59))) { true }
        assertEquals(MapDownloadPrompt.Hidden, MapDownloadPromptPolicy.evaluate(both.copy(routeGaps = covered)))
        assertEquals(MapDownloadPrompt.Hidden, MapDownloadPromptPolicy.evaluate(both.copy(routeGaps = null)))
        assertEquals(listOf("de-berlin"), offered(both.copy(routeShown = false)))
    }

    @Test
    fun theRouteFollowsTheSameQuietRules() {
        val quiet = mapOf(
            "moving" to planned.copy(riderMoving = true),
            "own map source" to planned.copy(usesAutomaticMap = false),
            "do not remind" to planned.copy(suggestMaps = false),
            "snoozed" to planned.copy(snoozedUntilMs = 1_001),
            "offline" to planned.copy(online = false),
            "download server missing" to planned.copy(offeredRegions = emptyList()),
            "everything installed" to planned.copy(installedBuildDates = routeRegions.associateWith { "2026-12-20" }, entitlement = pro, offeredRegions = ready.offeredRegions.filter { it.regionId in routeRegions }),
            "no region covers it" to planned.copy(routeGaps = LineMapGaps.along(listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 1.0))) { false }),
        )
        quiet.forEach { (why, input) -> assertEquals(why, MapDownloadPrompt.Hidden, MapDownloadPromptPolicy.evaluate(input)) }
    }

    @Test
    fun aFreeRiderIsOfferedWhatFitsAndToldWhatDoesNot() {
        assertEquals(3, routeRegions.size)
        val fresh = routeOffer(planned)
        assertEquals(routeRegions.take(2), fresh.entries.ids())
        assertEquals(routeRegions.drop(2), fresh.leftOut.ids())

        val oneUsed = routeOffer(planned.copy(installedBuildDates = mapOf("de-berlin" to "2026-12-20")))
        assertEquals(routeRegions.take(1), oneUsed.entries.ids())
        assertEquals(routeRegions.drop(1), oneUsed.leftOut.ids())

        val full = MapDownloadPromptPolicy.evaluate(planned.copy(installedBuildDates = mapOf("de-berlin" to "2026-12-20", "us-delaware" to "2026-12-20")))
        assertEquals(routeRegions, (full as MapDownloadPrompt.LimitReached).routeNeeds.ids())
        assertTrue(full.aboutRoute)

        assertEquals(emptyList<RegionCatalogEntry>(), routeOffer(planned.copy(entitlement = pro)).leftOut)
    }

    @Test
    fun aDownloadForTheRouteShowsAsProgressAndIsNotOfferedAgain() {
        val running = planned.copy(downloads = download("in-goa", RegionDownloadStatus.DOWNLOADING))
        val shown = MapDownloadPromptPolicy.evaluate(running) as MapDownloadPrompt.InProgress
        assertEquals("in-goa", shown.progress.regionId)
        assertTrue(shown.aboutRoute)

        val hidden = running.copy(hiddenProgressIds = setOf("in-goa"))
        assertEquals(MapDownloadPrompt.Hidden, MapDownloadPromptPolicy.evaluate(hidden.copy(suggestMaps = false)))
        // The running download already holds one of the two free slots.
        val rest = routeOffer(hidden)
        assertEquals(1, rest.entries.size)
        assertFalse("in-goa" in (rest.entries + rest.leftOut).ids())

        val elsewhere = planned.copy(downloads = download("de-berlin", RegionDownloadStatus.DOWNLOADING))
        assertTrue(MapDownloadPromptPolicy.evaluate(elsewhere) is MapDownloadPrompt.RouteOffer)
    }

    @Test
    fun guestsAreOnlyOfferedRegionsWeBuild() {
        val config = listOf("../tools/region-builder/config/regions.json", "tools/region-builder/config/regions.json").map(::File).first { it.isFile }
        val built = Json.parseToJsonElement(config.readText()).jsonObject.getValue("regions").jsonArray
            .map { it.jsonObject.getValue("region_id").jsonPrimitive.content }
        assertEquals(emptyList<String>(), BundledRegionCatalog.downloadableRegions.map { it.regionId } - built.toSet())
    }
}
