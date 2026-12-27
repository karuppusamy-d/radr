package net.techbuz.ridehud.data.map.download

import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.domain.navigation.GeoPoint
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MapDownloadPromptPolicyTest {

    private val free = EntitlementState(RideHudTier.FREE, DistributionChannel.FOSS, billingAvailable = false, freeRegionQuota = 2)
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
        val pro = free.copy(tier = RideHudTier.PRO_LIFETIME, channel = DistributionChannel.PLAY)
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

    @Test
    fun guestsAreOnlyOfferedRegionsWeBuild() {
        val config = listOf("../tools/region-builder/config/regions.json", "tools/region-builder/config/regions.json").map(::File).first { it.isFile }
        val built = Json.parseToJsonElement(config.readText()).jsonObject.getValue("regions").jsonArray
            .map { it.jsonObject.getValue("region_id").jsonPrimitive.content }
        assertEquals(emptyList<String>(), BundledRegionCatalog.downloadableRegions.map { it.regionId } - built.toSet())
    }
}
