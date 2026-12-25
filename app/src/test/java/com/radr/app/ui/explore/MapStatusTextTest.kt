package com.radr.app.ui.explore

import com.radr.app.data.map.CoverageLevel
import com.radr.app.data.map.download.RegionDownloadProgress
import com.radr.app.data.map.download.RegionDownloadStatus
import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.CustomBasemapConfig
import com.radr.app.data.settings.OPENFREEMAP_ATTRIBUTION
import com.radr.app.data.settings.RadrSettings
import com.radr.app.ui.ViewCoverage
import com.radr.app.ui.settings.suggestMapsSubtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapStatusTextTest {

    private val settings = RadrSettings()
    private val partial = ViewCoverage(CoverageLevel.PARTIAL, listOf("Tamil Nadu"))

    @Test
    fun explainsABlankMapOnlyWithoutSignal() {
        assertNull(offlineGapNote(settings, online = true, coverage = partial))
        assertNull(offlineGapNote(settings, online = false, coverage = null))
        assertNull(offlineGapNote(settings, online = false, coverage = ViewCoverage(CoverageLevel.FULL, listOf("Tamil Nadu"))))
        assertEquals("No map past Tamil Nadu until you have signal.", offlineGapNote(settings, online = false, coverage = partial))
        assertEquals(
            "No map here offline. GPS still works, and the map returns with signal.",
            offlineGapNote(settings, online = false, coverage = ViewCoverage(CoverageLevel.NONE, emptyList())),
        )
        val ownServer = settings.copy(basemap = CustomBasemapConfig(sourceType = BasemapSourceType.TILE_SERVER))
        assertNull(offlineGapNote(ownServer, online = false, coverage = partial))
    }

    @Test
    fun creditsOpenFreeMapUnlessDownloadedRegionsFillTheView() {
        val automatic = CustomBasemapConfig()
        assertEquals(OPENFREEMAP_ATTRIBUTION, automatic.attributionLabel(emptyList()))
        assertEquals("Tamil Nadu + Kerala | (c) OpenStreetMap", automatic.attributionLabel(listOf("Tamil Nadu", "Kerala")))
        val full = ViewCoverage(CoverageLevel.FULL, listOf("Tamil Nadu"))
        assertEquals(listOf("Tamil Nadu"), full.fullyOfflineRegions())
        // Zoomed out, the highways on screen are OpenFreeMap's even inside a region.
        assertEquals(emptyList<String>(), full.copy(showsOnlineRoads = true).fullyOfflineRegions())
    }

    @Test
    fun suggestionSwitchSaysWhenItWillAskNext() {
        assertTrue(suggestMapsSubtitle(enabled = false, snoozedUntilMs = 0, nowMs = 5).startsWith("Off."))
        assertTrue(suggestMapsSubtitle(enabled = true, snoozedUntilMs = 6, nowMs = 5).startsWith("Next reminder "))
        assertTrue(suggestMapsSubtitle(enabled = true, snoozedUntilMs = 5, nowMs = 5).startsWith("Ask when"))
    }

    @Test
    fun aStoppedDownloadDoesNotClaimToBeRunning() {
        val running = RegionDownloadProgress("de-berlin", "Berlin", RegionDownloadStatus.DOWNLOADING)
        assertEquals("Downloading Berlin", progressTitle(running))
        assertEquals("Berlin download is paused", progressTitle(running.copy(status = RegionDownloadStatus.PAUSED)))
        assertEquals("Berlin did not download", progressTitle(running.copy(status = RegionDownloadStatus.FAILED)))
    }

    @Test
    fun aWaitingDownloadNamesItsReason() {
        val queued = RegionDownloadProgress("de-berlin", "Berlin", RegionDownloadStatus.QUEUED)
        assertEquals("Waiting for Wi-Fi. It starts by itself.", statusLine(queued))
        assertEquals("Waiting to start. It starts by itself.", statusLine(queued.copy(requiresWifi = false)))
    }
}
