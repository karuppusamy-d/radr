package net.techbuz.ridehud.ui.explore

import android.app.Application
import android.content.Context
import net.techbuz.ridehud.data.map.CoverageLevel
import net.techbuz.ridehud.data.map.download.RegionDownloadProgress
import net.techbuz.ridehud.data.map.download.RegionDownloadStatus
import net.techbuz.ridehud.data.settings.BasemapSourceType
import net.techbuz.ridehud.data.settings.CustomBasemapConfig
import net.techbuz.ridehud.data.settings.OPENFREEMAP_ATTRIBUTION
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.ui.ViewCoverage
import net.techbuz.ridehud.ui.settings.suggestMapsSubtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class MapStatusTextTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val settings = RideHudSettings()
    private val partial = ViewCoverage(CoverageLevel.PARTIAL, listOf("Tamil Nadu"))

    @Test
    fun explainsABlankMapOnlyWithoutSignal() {
        assertNull(offlineGapNote(context, settings, online = true, coverage = partial))
        assertNull(offlineGapNote(context, settings, online = false, coverage = null))
        assertNull(offlineGapNote(context, settings, online = false, coverage = ViewCoverage(CoverageLevel.FULL, listOf("Tamil Nadu"))))
        assertEquals("No map past Tamil Nadu until you have signal.", offlineGapNote(context, settings, online = false, coverage = partial))
        assertEquals(
            "No map here offline. GPS still works, and the map returns with signal.",
            offlineGapNote(context, settings, online = false, coverage = ViewCoverage(CoverageLevel.NONE, emptyList())),
        )
        val ownServer = settings.copy(basemap = CustomBasemapConfig(sourceType = BasemapSourceType.TILE_SERVER))
        assertNull(offlineGapNote(context, ownServer, online = false, coverage = partial))
    }

    @Test
    fun creditsOpenFreeMapUnlessDownloadedRegionsFillTheView() {
        val automatic = CustomBasemapConfig()
        assertEquals(OPENFREEMAP_ATTRIBUTION, automatic.attributionLabel(context, emptyList()))
        assertEquals("Tamil Nadu + Kerala | (c) OpenStreetMap", automatic.attributionLabel(context, listOf("Tamil Nadu", "Kerala")))
        val full = ViewCoverage(CoverageLevel.FULL, listOf("Tamil Nadu"))
        assertEquals(listOf("Tamil Nadu"), full.fullyOfflineRegions())
        // Zoomed out, the highways on screen are OpenFreeMap's even inside a region.
        assertEquals(emptyList<String>(), full.copy(showsOnlineRoads = true).fullyOfflineRegions())
    }

    @Test
    fun suggestionSwitchSaysWhenItWillAskNext() {
        assertTrue(suggestMapsSubtitle(context, enabled = false, snoozedUntilMs = 0, nowMs = 5).startsWith("Off."))
        assertTrue(suggestMapsSubtitle(context, enabled = true, snoozedUntilMs = 6, nowMs = 5).startsWith("Next reminder "))
        assertTrue(suggestMapsSubtitle(context, enabled = true, snoozedUntilMs = 5, nowMs = 5).startsWith("Ask when"))
    }

    @Test
    fun aStoppedDownloadDoesNotClaimToBeRunning() {
        val running = RegionDownloadProgress("de-berlin", "Berlin", RegionDownloadStatus.DOWNLOADING)
        assertEquals("Downloading Berlin", progressTitle(context, running))
        assertEquals("Berlin download is paused", progressTitle(context, running.copy(status = RegionDownloadStatus.PAUSED)))
        assertEquals("Berlin did not download", progressTitle(context, running.copy(status = RegionDownloadStatus.FAILED)))
    }

    @Test
    fun aWaitingDownloadNamesItsReason() {
        val queued = RegionDownloadProgress("de-berlin", "Berlin", RegionDownloadStatus.QUEUED)
        assertEquals("Waiting for Wi-Fi. It starts by itself.", statusLine(context, queued))
        assertEquals("Waiting to start. It starts by itself.", statusLine(context, queued.copy(requiresWifi = false)))
    }
}
