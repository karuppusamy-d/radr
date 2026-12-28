package net.techbuz.ridehud.data.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RideClockTest {
    private class Now(override val wallMs: Long, override val elapsedMs: Long, override val boot: Int = 1) : RideTime

    private val clock = RideClock.at(serverMs = 1_000_000, Now(wallMs = 5_000, elapsedMs = 100))

    @Test
    fun theDateOfThePhoneDoesNotCount() {
        assertEquals(1_000_050L, clock.serverNowMs(Now(wallMs = 9_999_999, elapsedMs = 150)))
        assertNull(clock.copy(serverMs = null).serverNowMs(Now(5_000, 150)))
    }

    @Test
    fun afterARestartOnlyTheDateIsLeft() {
        assertEquals(700L, clock.ageMs(Now(wallMs = 5_700, elapsedMs = 20, boot = 2)))
        assertEquals("also when the phone has been on for longer than before", 700L, clock.ageMs(Now(wallMs = 5_700, elapsedMs = 90_000, boot = 2)))
        assertEquals("a date that went back adds nothing", 0L, clock.ageMs(Now(wallMs = 10, elapsedMs = 20, boot = 2)))
    }

    @Test
    fun aServerTimeIsShownByTheClockOfThePhone() {
        assertEquals(5_500L, clock.onThisPhone(1_000_500))
        assertEquals(1_000_500L, clock.copy(serverMs = null).onThisPhone(1_000_500))
    }

    @Test
    fun aRideLastsTwelveHoursFromItsStartAtMost() {
        val state = RideServerState(RidePhase.RIDING, livePositions = false, key = 0, routeVersion = 0, startedAtMs = 10, expiresAtMs = 10 + 99 * HOUR)
        assertEquals(10 + 12 * HOUR, state.endsAtMs)
        assertEquals("the server may end it sooner", 20L, state.copy(expiresAtMs = 20).endsAtMs)
        assertEquals(10 + 99 * HOUR, state.copy(startedAtMs = null).endsAtMs)
    }
}
