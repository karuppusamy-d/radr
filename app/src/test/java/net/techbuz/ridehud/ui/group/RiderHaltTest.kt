package net.techbuz.ridehud.ui.group

import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RiderHaltTest {
    private val halt = RiderHalt()
    private var now = 1_000_000L

    // One reading, and whether it is a halt after [forMs] of it.
    private fun ride(speedKmh: Int?, forMs: Long = 1_000, hasDirections: Boolean = false): Boolean {
        halt.onSpeed(speedKmh, hasDirections, now)
        now += forMs
        return halt.msLeft(now) == 0L
    }

    @Test
    fun `a slow rider has not stopped`() {
        assertEquals(List(8) { false }, listOf(7, 8, 7, 8, 3, 7, 8, 7).map { ride(it, forMs = 10_000) })
    }

    @Test
    fun `a halt takes five seconds without a break`() {
        ride(30)
        assertEquals(false, ride(0, forMs = 4_000))
        assertEquals(1_000L, halt.msLeft(now))
        assertEquals(true, ride(0, forMs = 1_000))
        assertEquals(false, ride(3))
        assertEquals(false, ride(0, forMs = 4_999))
    }

    @Test
    fun `rolling a little is still one halt`() {
        ride(30)
        assertEquals(listOf(false, false, false, false, true), listOf(0, 1, 2, 0, 0).map { ride(it) })
    }

    @Test
    fun `a phone that has not moved is at a halt at once`() {
        assertEquals(0L, halt.msLeft(now))
        assertEquals(true, ride(null, forMs = 0))
        assertEquals(true, ride(0, forMs = 0))
    }

    @Test
    fun `a position that is lost during directions is no halt`() {
        assertEquals(false, ride(null, forMs = 60_000, hasDirections = true))
        assertEquals(false, ride(0, forMs = 4_000, hasDirections = true))
        assertEquals(true, ride(0, hasDirections = true))
    }

    // Under a roof after a ride, or in a tunnel without directions.
    @Test
    fun `a position that is lost without directions changes nothing`() {
        ride(30)
        assertEquals(false, ride(null, forMs = 60_000))
        ride(0, forMs = 5_000)
        assertEquals(true, ride(null))
    }

    private fun speed(tick: NavTickPayload?, fix: LocationFix?, hasDirections: Boolean = true) = riderSpeedKmh(tick, hasDirections, fix, now)

    private fun tick(speedKmh: Int, state: SessionState = SessionState.NAVIGATING) =
        NavTickPayload(sessionId = "s", routeRevision = 1, sequenceNumber = 1, timestampMs = now, state = state, speedKmh = speedKmh)

    private fun fix(speedMps: Double, ageMs: Long = 0, accuracy: Double = 5.0) = LocationFix(GeoPoint(13.0, 80.0), accuracy, speedMps, null, now - ageMs)

    @Test
    fun `the speed is what the phone knows now`() {
        assertEquals(36, speed(null, fix(10.0), hasDirections = false))
        assertNull("an old position", speed(null, fix(10.0, ageMs = 30_001), hasDirections = false))
        assertNull(speed(null, null, hasDirections = false))
        assertEquals("the faster one, because they come one after the other", 40, speed(tick(40), fix(0.0)))
        assertEquals("a demo ride has no position of its own", 40, speed(tick(40), null))
        assertNull("before the first position", speed(null, fix(0.0)))
    }

    // After 30 seconds without a position the directions say 0.
    @Test
    fun `a tunnel reads as unknown and not as 0`() {
        assertNull(speed(tick(0, SessionState.GPS_UNAVAILABLE), fix(20.0, ageMs = 31_000)))
        assertNull("a position from phone masts has no speed", speed(tick(0), fix(0.0, accuracy = 900.0)))
    }
}
