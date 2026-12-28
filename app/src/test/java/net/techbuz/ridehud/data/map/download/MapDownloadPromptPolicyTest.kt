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

    private val bengaluru = GeoPoint(12.97, 77.59)
    private val mysuru = GeoPoint(12.30, 76.65)

    private fun without(vararg places: GeoPoint) = LineMapGaps.along(places.toList()) { false }
    private fun planned(gaps: LineMapGaps?) = ready.copy(rider = null, riderCovered = null, routeShown = true, routeGaps = gaps)
    private fun entries(vararg ids: String) = ids.map { id -> ready.offeredRegions.single { it.regionId == id } }
    private fun installed(vararg ids: String) = ids.associateWith { "2026-12-20" }
    private fun answer(input: MapPromptInputs) = MapDownloadPromptPolicy.evaluate(input)

    // Panaji and the road through Hubballi lie in one box each.
    private val coast = planned(without(GeoPoint(15.49, 73.83), GeoPoint(15.36, 75.12)))
    private val coastOffer = MapDownloadPrompt.RouteOffer(entries("in-karnataka", "in-goa"))

    // Mysuru to Ooty, where no box settles which state the road is in.
    private val hills = planned(without(mysuru, GeoPoint(11.41, 76.70)))
    private val hillStates = entries("in-tamil-nadu", "in-kerala", "in-karnataka").toSet()

    @Test
    fun aShownRouteWinsOverTheRidersOwnPosition() {
        val both = coast.copy(rider = berlin, riderCovered = false)
        assertEquals(coastOffer, answer(both))
        assertEquals(MapDownloadPrompt.Hidden, answer(both.copy(routeGaps = LineMapGaps.along(listOf(chennai, bengaluru)) { true })))
        assertEquals(MapDownloadPrompt.Hidden, answer(both.copy(routeGaps = null)))
        assertEquals(listOf("de-berlin"), offered(both.copy(routeShown = false)))
    }

    @Test
    fun theRouteFollowsTheSameQuietRules() {
        val quiet = mapOf(
            "moving" to coast.copy(riderMoving = true),
            "own map source" to coast.copy(usesAutomaticMap = false),
            "do not remind" to coast.copy(suggestMaps = false),
            "snoozed" to coast.copy(snoozedUntilMs = 1_001),
            "offline" to coast.copy(online = false),
            "download server missing" to coast.copy(offeredRegions = emptyList()),
            "no region covers it" to planned(without(GeoPoint(0.0, 0.0), GeoPoint(0.0, 1.0))),
        )
        quiet.forEach { (why, input) -> assertEquals(why, MapDownloadPrompt.Hidden, answer(input)) }
    }

    @Test
    fun aFreeRiderIsToldWhatDoesNotFit() {
        val oneUsed = answer(coast.copy(installedBuildDates = installed("de-berlin"), routeCheckedIds = setOf("de-berlin"))) as MapDownloadPrompt.RouteOffer
        assertEquals(coastOffer.copy(room = 1), oneUsed)
        assertTrue(oneUsed.needsMore)
        assertFalse(coastOffer.needsMore)

        val full = installed("de-berlin", "us-delaware")
        val noRoom = coast.copy(installedBuildDates = full, routeCheckedIds = full.keys)
        assertEquals(MapDownloadPrompt.LimitReached(2, aboutRoute = true, routeNeeds = coastOffer.needed), answer(noRoom))
        assertEquals(coastOffer, answer(noRoom.copy(entitlement = pro)))
    }

    @Test
    fun aFreeRiderTicksAsManyUnclearRegionsAsThePlanTakes() {
        val two = answer(hills) as MapDownloadPrompt.RouteOffer
        assertEquals(emptyList<RegionCatalogEntry>(), two.needed)
        assertEquals(hillStates, two.possible.toSet())
        assertEquals(2, two.room)

        val one = answer(hills.copy(installedBuildDates = installed("de-berlin"), routeCheckedIds = setOf("de-berlin")))
        assertEquals(two.copy(room = 1), one)

        val full = installed("de-berlin", "us-delaware")
        // It cannot name what is missing, because only the rider could tell.
        assertEquals(MapDownloadPrompt.LimitReached(2, aboutRoute = true), answer(hills.copy(installedBuildDates = full, routeCheckedIds = full.keys)))
        assertEquals(3, (answer(hills.copy(entitlement = pro)) as MapDownloadPrompt.RouteOffer).room)
    }

    @Test
    fun aFullPlanDoesNotNameOnlyPartOfWhatIsMissing() {
        val mixed = planned(without(chennai, bengaluru, GeoPoint(15.49, 73.83)))
        val offer = answer(mixed.copy(entitlement = pro)) as MapDownloadPrompt.RouteOffer
        assertEquals(entries("in-goa", "in-karnataka").toSet(), offer.needed.toSet())
        assertEquals(entries("in-tamil-nadu", "in-andhra-pradesh").toSet(), offer.possible.toSet())
        val full = installed("de-berlin", "us-delaware")
        assertEquals(MapDownloadPrompt.LimitReached(2, aboutRoute = true), answer(mixed.copy(installedBuildDates = full, routeCheckedIds = full.keys)))
    }

    @Test
    fun aRouteWithAnUnclearStretchNeedsMoreThanItsCertainRegions() {
        val offer = MapDownloadPrompt.RouteOffer(entries("in-goa"), entries("in-kerala", "in-tamil-nadu"), room = 1)
        assertTrue(offer.needsMore)
        assertFalse(offer.copy(room = 2).needsMore)
    }

    @Test
    fun aDownloadDoesNotHideThatAnotherRegionIsMissing() {
        for (status in listOf(RegionDownloadStatus.QUEUED, RegionDownloadStatus.DOWNLOADING, RegionDownloadStatus.PAUSED, RegionDownloadStatus.FAILED)) {
            val rest = answer(coast.copy(downloads = download("in-goa", status))) as MapDownloadPrompt.RouteOffer
            assertEquals("$status", entries("in-karnataka"), rest.needed + rest.possible)
        }
    }

    @Test
    fun theRoutesOwnDownloadsShowAsProgressOnceNothingIsLeftToOffer() {
        val both = coast.copy(downloads = download("in-goa", RegionDownloadStatus.DOWNLOADING) + download("in-karnataka", RegionDownloadStatus.QUEUED))
        val shown = answer(both) as MapDownloadPrompt.InProgress
        assertEquals("in-karnataka", shown.progress.regionId)
        assertTrue(shown.aboutRoute)
        // Following a download needs no signal and no reminders.
        assertEquals(shown, answer(both.copy(online = false, suggestMaps = false)))
        assertEquals("in-goa", (answer(both.copy(hiddenProgressIds = setOf("in-karnataka"))) as MapDownloadPrompt.InProgress).progress.regionId)
        assertEquals(MapDownloadPrompt.Hidden, answer(both.copy(hiddenProgressIds = setOf("in-goa", "in-karnataka"))))

        // The first region holds the last slot, so there is nothing to offer for the other one yet.
        val last = coast.copy(downloads = download("in-goa", RegionDownloadStatus.DOWNLOADING), installedBuildDates = installed("de-berlin"), routeCheckedIds = setOf("de-berlin"))
        assertEquals("in-goa", (answer(last) as MapDownloadPrompt.InProgress).progress.regionId)
    }

    @Test
    fun aStoppedDownloadForTheRouteIsOnlyMentionedWhileRemindersAreOn() {
        val goa = planned(without(GeoPoint(15.70, 73.80), GeoPoint(15.00, 73.95)))
        for (status in listOf(RegionDownloadStatus.PAUSED, RegionDownloadStatus.FAILED)) {
            val stopped = goa.copy(downloads = download("in-goa", status))
            assertEquals("$status", "in-goa", (answer(stopped) as MapDownloadPrompt.InProgress).progress.regionId)
            assertEquals("$status", MapDownloadPrompt.Hidden, answer(stopped.copy(suggestMaps = false)))
        }
    }

    @Test
    fun aDownloadThatOnlyTouchesTheRouteByItsBoxIsNotAboutIt() {
        val offer = answer(hills)
        for (status in listOf(RegionDownloadStatus.QUEUED, RegionDownloadStatus.PAUSED, RegionDownloadStatus.FAILED)) {
            val puducherry = hills.copy(downloads = download("in-puducherry", status))
            assertEquals("$status", hillStates, (answer(puducherry) as MapDownloadPrompt.RouteOffer).possible.toSet())
            assertEquals("$status", MapDownloadPrompt.Hidden, answer(puducherry.copy(online = false)))
        }
        assertTrue(offer is MapDownloadPrompt.RouteOffer)
    }

    @Test
    fun aRegionThatJustArrivedIsNeitherOfferedAgainNorReplacedByItsNeighbour() {
        // Tamil Nadu holds this whole ride, and so do Karnataka's and Kerala's boxes.
        val ride = planned(without(bengaluru, mysuru))
        val loading = ride.copy(downloads = download("in-karnataka", RegionDownloadStatus.EXTRACTING))
        assertTrue(answer(loading) is MapDownloadPrompt.InProgress)
        // The download has left the list, but the region is not in the installed ones yet.
        assertEquals(MapDownloadPrompt.Hidden, answer(ride.copy(comingIds = setOf("in-karnataka"))))
        // It is installed now, but the route was last checked without it.
        val arrived = ride.copy(comingIds = setOf("in-karnataka"), installedBuildDates = installed("in-karnataka"))
        assertEquals(MapDownloadPrompt.Hidden, answer(arrived))
        // Checked again with it, a gap that is left is real.
        val rest = answer(arrived.copy(routeCheckedIds = setOf("in-karnataka"))) as MapDownloadPrompt.RouteOffer
        assertFalse(entries("in-karnataka").single() in rest.needed + rest.possible)
        assertEquals(1, rest.room)
    }

    @Test
    fun aRegionThatJustArrivedIsNotOfferedForTheRidersPositionEither() {
        assertEquals(MapDownloadPrompt.Hidden, answer(ready.copy(comingIds = setOf("de-berlin"))))
        assertEquals(listOf("de-berlin"), offered(ready.copy(comingIds = setOf("in-goa"))))
    }

    @Test
    fun guestsAreOnlyOfferedRegionsWeBuild() {
        val config = listOf("../tools/region-builder/config/regions.json", "tools/region-builder/config/regions.json").map(::File).first { it.isFile }
        val built = Json.parseToJsonElement(config.readText()).jsonObject.getValue("regions").jsonArray
            .map { it.jsonObject.getValue("region_id").jsonPrimitive.content }
        assertEquals(emptyList<String>(), BundledRegionCatalog.downloadableRegions.map { it.regionId } - built.toSet())
    }
}
