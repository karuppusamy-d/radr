package com.radr.app.navigation

import com.radr.app.data.navigation.StadiaPeliasGeocoder
import com.radr.app.domain.navigation.RiderSafetyPolicy
import com.radr.core.protocol.HapticCueStage
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.UnitSystem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M2GeocoderAndVoiceTest {

    @Test
    fun parsesPeliasGeoJsonAndSupportsOfflineChennaiFallback() = runTest {
        val sampleGeoJson = """
            {
              "features": [
                {
                  "geometry": { "coordinates": [80.2824, 13.0500] },
                  "properties": {
                    "id": "osm:way:123",
                    "name": "Marina Beach",
                    "label": "Marina Beach, Chennai, TN, India"
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = StadiaPeliasGeocoder.parsePeliasGeoJson(sampleGeoJson)
        assertEquals(1, parsed.size)
        assertEquals("Marina Beach", parsed[0].title)
        assertEquals(13.0500, parsed[0].point.latitude, 1e-4)
        assertEquals(80.2824, parsed[0].point.longitude, 1e-4)

        // Blank API key uses deterministic local Chennai POIs.
        val offlineGeocoder = StadiaPeliasGeocoder(apiKey = "")
        val localMatches = offlineGeocoder.search("Marina").getOrThrow()
        assertTrue(localMatches.any { it.title == "Marina Beach" })
        assertTrue(offlineGeocoder.search("a").getOrThrow().isEmpty())
    }

    @Test
    fun motionLockoutPolicyGuardsTextEntryWhileMoving() {
        assertFalse(RiderSafetyPolicy.isTextEntryLockedOut(0))
        assertFalse(RiderSafetyPolicy.isTextEntryLockedOut(7))
        assertTrue(RiderSafetyPolicy.isTextEntryLockedOut(8))
        assertTrue(RiderSafetyPolicy.isTextEntryLockedOut(54))
    }

    @Test
    fun voiceCueFormatterProducesExpectedMetricImperialAndStatePrompts() {
        val advanceTick = NavTickPayload(
            sessionId = "s-1",
            routeRevision = 1,
            sequenceNumber = 1,
            timestampMs = 1_000L,
            state = SessionState.NAVIGATING,
            maneuverId = "m-1",
            maneuverType = ManeuverType.TURN_RIGHT,
            distanceToManeuverMeters = 200,
            roadName = "Anna Salai",
            hapticCue = HapticCueStage.ADVANCE,
            unitSystem = UnitSystem.METRIC,
        )
        assertEquals("In 200 meters, turn right onto Anna Salai.", VoiceCueFormatter.formatAnnouncement(advanceTick))

        val imminentTick = advanceTick.copy(
            hapticCue = HapticCueStage.IMMINENT,
            distanceToManeuverMeters = 30,
        )
        assertEquals("Now, turn right onto Anna Salai.", VoiceCueFormatter.formatAnnouncement(imminentTick))

        val offRouteTick = advanceTick.copy(
            state = SessionState.OFF_ROUTE,
            hapticCue = HapticCueStage.OFF_ROUTE,
        )
        assertEquals("Off route. Waiting for signal.", VoiceCueFormatter.formatAnnouncement(offRouteTick))

        val silentTick = advanceTick.copy(hapticCue = HapticCueStage.NONE)
        assertNull(VoiceCueFormatter.formatAnnouncement(silentTick))
    }
}
