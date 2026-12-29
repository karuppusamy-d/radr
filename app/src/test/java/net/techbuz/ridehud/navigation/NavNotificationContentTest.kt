package net.techbuz.ridehud.navigation

import android.app.Application
import android.content.Context
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.data.group.RideSharing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class NavNotificationContentTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private fun tick(
        meters: Int? = 280,
        type: ManeuverType = ManeuverType.TURN_RIGHT,
        state: SessionState = SessionState.NAVIGATING,
        units: UnitSystem = UnitSystem.METRIC,
        road: String? = "Anna Salai",
        maneuver: String = "m1",
    ) = NavTickPayload(
        sessionId = "s", routeRevision = 1, sequenceNumber = 1, timestampMs = 1, state = state, maneuverId = maneuver, maneuverType = type,
        distanceToManeuverMeters = meters, roadName = road, remainingDistanceMeters = 12_000, unitSystem = units,
    )

    private fun content(tick: NavTickPayload, note: String? = null) = NavNotificationFormatter.ride(context, tick, 20_000, "Home", note)

    @Test
    fun `says the next turn in the rider's units`() {
        val metric = content(tick())
        assertEquals("280 m - Turn right", metric.title)
        assertEquals("Anna Salai", metric.text)
        assertEquals("280 m", metric.chip)
        assertEquals("12.0 km left", metric.subText)
        assertEquals(40, metric.progressPercent)
        assertEquals(NavIcon.RIGHT, metric.icon)
        assertEquals("0.6 mi - Turn right", content(tick(meters = 1026, units = UnitSystem.IMPERIAL)).title)
    }

    // Sharing with a group

    private fun sharing(isConnected: Boolean = true, isSending: Boolean = true, riders: Int = 5) = RideSharing(1.takeIf { isConnected }, riders, isConnected, isSending)

    private fun shared(content: NavNotificationContent, sharing: RideSharing? = sharing(), hasArrived: Boolean = false, on: Context = context) =
        NavNotificationFormatter.withSharing(on, content, sharing, hasArrived)

    @Test
    fun `says that the group sees the rider in every state of the ride`() {
        val states = SessionState.entries.map { content(tick(state = it)) } + content(tick(meters = null)) + NavNotificationFormatter.starting(context)
        for (content in states) {
            assertEquals("Sharing location with 5 riders", shared(content).subText)
            assertEquals("Location sharing is on, no connection", shared(content, sharing(isConnected = false, isSending = false)).subText)
            assertEquals("Location sharing is on", shared(content, sharing(isSending = false)).subText)
            assertSame("not a word without sharing", content, shared(content, sharing = null))
        }
        val watchMap = NavNotificationFormatter.freeRoam(context)
        assertSame(watchMap, shared(watchMap))
    }

    @Test
    fun `opened it begins with the sharing in full, then has the road, what End ride does and what is left`() {
        val content = content(tick())
        assertEquals(listOf("Sharing location with 5 riders", "Anna Salai", "Ending the ride also leaves the group.", content.subText), shared(content).groupLines)
        assertEquals(listOf("Sharing location with 5 riders", "Anna Salai", content.subText), shared(content, hasArrived = true).groupLines)
        assertEquals(content.chip to content.progressPercent, shared(content).let { it.chip to it.progressPercent })
    }

    @Test
    fun `a swiped notification comes back when sharing starts, and not with each change of the signal`() {
        val gate = NavNotificationGate()
        val content = content(tick())
        assertTrue(gate.shouldPost(content))
        gate.onDismissed()
        assertFalse(gate.shouldPost(content))
        assertTrue(gate.shouldPost(shared(content)))
        gate.onDismissed()
        assertFalse(gate.shouldPost(shared(content, sharing(isConnected = false))))
    }

    @Test
    fun `chip text always fits the status bar`() {
        for (units in listOf(UnitSystem.METRIC, UnitSystem.IMPERIAL)) {
            for (meters in listOf(0, 9, 95, 160, 299, 300, 974, 999, 1026, 9_940, 9_960, 16_000, 123_456, 999_000)) {
                val chip = content(tick(meters = meters, units = units)).chip!!
                assertTrue("$meters $units -> $chip", chip.length < 7)
            }
        }
    }

    @Test
    fun `never names the destination on the lock screen`() {
        assertNull(content(tick(type = ManeuverType.ARRIVE, road = "Home")).text)
        assertNull(content(tick(road = "Towards Home")).text)
        // Both routers fall back to the destination when a road has no name.
        assertNull(content(tick(type = ManeuverType.DEPART, road = "home ")).text)
        val long = "Asha and Ravi's place behind the old lighthouse, second gate"
        assertNull(NavNotificationFormatter.ride(context, tick(road = SidecarJson.truncateRoadName(long)), 20_000, long, null).text)
    }

    @Test
    fun `tells a stop from the destination without naming it`() {
        val stop = content(tick(type = ManeuverType.ARRIVE, road = "Asha's place"))
        assertEquals("280 m - Arrive at stop", stop.title)
        assertNull(stop.text)
        assertEquals("280 m - Arrive", content(tick(type = ManeuverType.ARRIVE).copy(remainingDistanceMeters = 280)).title)
    }

    @Test
    fun `explains why there is no turn`() {
        assertEquals("Waiting for GPS", content(tick(meters = null)).title)
        assertEquals("GPS signal lost", content(tick(state = SessionState.GPS_UNAVAILABLE)).title)
        val offRoute = content(tick(state = SessionState.OFF_ROUTE), "rerouting")
        assertEquals("Off route" to "Rerouting", offRoute.title to offRoute.text)
        assertNull(offRoute.chip)
        assertEquals("You have arrived", content(tick(state = SessionState.ARRIVED)).title)
    }

    @Test
    fun `forks point the way they go`() {
        assertEquals(NavIcon.SLIGHT_LEFT, NavIcon.of(ManeuverType.FORK, ManeuverModifier.SLIGHT_LEFT))
        assertEquals(NavIcon.SLIGHT_RIGHT, NavIcon.of(ManeuverType.FORK, ManeuverModifier.RIGHT))
    }

    @Test
    fun `posts only when something changed`() {
        val gate = NavNotificationGate()
        assertTrue(gate.shouldPost(content(tick(meters = 620))))
        assertFalse(gate.shouldPost(content(tick(meters = 610))))
        assertTrue(gate.shouldPost(content(tick(meters = 560))))
    }

    @Test
    fun `a dismissed notification stays away until the next turn`() {
        val gate = NavNotificationGate()
        gate.shouldPost(content(tick(meters = 500)))
        gate.onDismissed()
        assertFalse(gate.shouldPost(content(tick(meters = 200))))
        assertTrue(gate.shouldPost(content(tick(meters = 900, maneuver = "m2"))))
        assertFalse(gate.mayPromote)
        gate.reset()
        assertTrue(gate.mayPromote)
    }
}
