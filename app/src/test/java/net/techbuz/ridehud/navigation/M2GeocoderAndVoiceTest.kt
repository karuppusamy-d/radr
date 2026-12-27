package net.techbuz.ridehud.navigation

import android.app.Application
import android.content.Context
import net.techbuz.ridehud.data.navigation.StadiaPeliasGeocoder
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.RiderSafetyPolicy
import net.techbuz.ridehud.ui.explore.PASSENGER_CARD_A11Y_TIMEOUT_MS
import net.techbuz.ridehud.ui.explore.PASSENGER_CARD_TIMEOUT_MS
import net.techbuz.ridehud.ui.explore.passengerCardTimeoutMs
import net.techbuz.ridehud.core.protocol.HapticCueStage
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.UnitSystem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class M2GeocoderAndVoiceTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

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
        assertEquals(GeoPoint(13.0500, 80.2824), parsed[0].point)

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

        val now = 1_000_000L
        fun fix(kmh: Double, ageMs: Long) = LocationFix(GeoPoint(13.0, 80.2), 5.0, kmh / 3.6, null, now - ageMs)
        assertTrue(RiderSafetyPolicy.isMoving(fix(40.0, ageMs = 2_000), now))
        assertFalse(RiderSafetyPolicy.isMoving(fix(5.0, ageMs = 2_000), now))
        assertFalse(RiderSafetyPolicy.isMoving(fix(40.0, ageMs = 60_000), now))
        assertFalse(RiderSafetyPolicy.isMoving(null, now))
    }

    @Test
    fun rideLockPolicyMatchesTheRuleTable() {
        // Not navigating (including free roam): never locked at any speed.
        assertFalse(RiderSafetyPolicy.isRideLocked(navigating = false, currentSpeedKmh = 0, lockoutEnabled = true, passengerUnlocked = false))
        assertFalse(RiderSafetyPolicy.isRideLocked(navigating = false, currentSpeedKmh = 60, lockoutEnabled = true, passengerUnlocked = false))

        // Navigating below 8 km/h: not locked.
        assertFalse(RiderSafetyPolicy.isRideLocked(navigating = true, currentSpeedKmh = 0, lockoutEnabled = true, passengerUnlocked = false))
        assertFalse(RiderSafetyPolicy.isRideLocked(navigating = true, currentSpeedKmh = 7, lockoutEnabled = true, passengerUnlocked = false))

        // Navigating at 8 km/h or more with setting on and not a passenger: locked.
        assertTrue(RiderSafetyPolicy.isRideLocked(navigating = true, currentSpeedKmh = 8, lockoutEnabled = true, passengerUnlocked = false))
        assertTrue(RiderSafetyPolicy.isRideLocked(navigating = true, currentSpeedKmh = 60, lockoutEnabled = true, passengerUnlocked = false))

        // Passenger confirmed: unlocked even at speed.
        assertFalse(RiderSafetyPolicy.isRideLocked(navigating = true, currentSpeedKmh = 60, lockoutEnabled = true, passengerUnlocked = true))

        // Lock setting off: unlocked even at speed.
        assertFalse(RiderSafetyPolicy.isRideLocked(navigating = true, currentSpeedKmh = 60, lockoutEnabled = false, passengerUnlocked = false))
    }

    @Test
    fun passengerCardTimeoutGivesTalkBackUsersMoreTime() {
        assertEquals(PASSENGER_CARD_TIMEOUT_MS, passengerCardTimeoutMs(touchExploration = false) { it })
        assertEquals(PASSENGER_CARD_A11Y_TIMEOUT_MS, passengerCardTimeoutMs(touchExploration = true) { it })
        assertEquals(30_000L, passengerCardTimeoutMs(touchExploration = false) { 30_000L })
        assertEquals(30_000L, passengerCardTimeoutMs(touchExploration = true) { 30_000L })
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
        assertEquals("In 200 meters, turn right onto Anna Salai.", VoiceCueFormatter.formatAnnouncement(context, advanceTick))

        val imminentTick = advanceTick.copy(
            hapticCue = HapticCueStage.IMMINENT,
            distanceToManeuverMeters = 30,
        )
        assertEquals("Now, turn right onto Anna Salai.", VoiceCueFormatter.formatAnnouncement(context, imminentTick))

        val slight = advanceTick.copy(maneuverType = ManeuverType.SLIGHT_LEFT, maneuverModifier = ManeuverModifier.SLIGHT_LEFT)
        assertEquals("In 200 meters, take a slight left onto Anna Salai.", VoiceCueFormatter.formatAnnouncement(context, slight))
        val fork = imminentTick.copy(maneuverType = ManeuverType.FORK, maneuverModifier = ManeuverModifier.SLIGHT_LEFT, roadName = null)
        assertEquals("Now, keep left.", VoiceCueFormatter.formatAnnouncement(context, fork))
        val merge = imminentTick.copy(maneuverType = ManeuverType.MERGE, maneuverModifier = ManeuverModifier.SLIGHT_RIGHT, roadName = null)
        assertEquals("Now, merge right.", VoiceCueFormatter.formatAnnouncement(context, merge))
        val roundabout = advanceTick.copy(maneuverType = ManeuverType.ROUNDABOUT, maneuverModifier = ManeuverModifier.RIGHT)
        assertEquals("In 200 meters, enter the roundabout.", VoiceCueFormatter.formatAnnouncement(context, roundabout))

        val stop = advanceTick.copy(maneuverType = ManeuverType.ARRIVE, roadName = "Cafe", remainingDistanceMeters = 5_000)
        assertEquals("In 200 meters, arrive at your stop.", VoiceCueFormatter.formatAnnouncement(context, stop))
        val destination = stop.copy(remainingDistanceMeters = 200)
        assertEquals("In 200 meters, arrive at your destination.", VoiceCueFormatter.formatAnnouncement(context, destination))

        val offRouteTick = advanceTick.copy(
            state = SessionState.OFF_ROUTE,
            hapticCue = HapticCueStage.OFF_ROUTE,
        )
        assertEquals("Off route. Looking for a new route.", VoiceCueFormatter.formatAnnouncement(context, offRouteTick))

        val silentTick = advanceTick.copy(hapticCue = HapticCueStage.NONE)
        assertNull(VoiceCueFormatter.formatAnnouncement(context, silentTick))
    }
}
