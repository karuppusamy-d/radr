package net.techbuz.ridehud.navigation

import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.core.protocol.SessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ArrivalPolicyTest {
    @Test
    fun aLateWatchMapStopDoesNotEndTheRideThatReplacedIt() {
        assertEquals(WatchMapStop.KEEP_RIDE, watchMapStop(running = true, freeRoam = false))
        assertEquals(WatchMapStop.STOP_MAP, watchMapStop(running = true, freeRoam = true))
        assertEquals(WatchMapStop.CLOSE_SERVICE, watchMapStop(running = false, freeRoam = false))
    }

    private fun rodeOn(state: SessionState, speed: Int, remaining: Int?) = ArrivalPolicy.rodeOn(
        NavigationProgress(state = state, speedKmh = speed, remainingDistanceMeters = remaining),
    )

    @Test
    fun `parking, walking away and losing GPS do not restart a finished ride`() {
        assertFalse(rodeOn(SessionState.ARRIVED, 30, 0))
        assertFalse(rodeOn(SessionState.GPS_UNAVAILABLE, 40, 500))
        assertFalse(rodeOn(SessionState.OFF_ROUTE, 5, 300))
        assertFalse(rodeOn(SessionState.NAVIGATING, 20, 40))
        assertFalse(rodeOn(SessionState.OFF_ROUTE, 30, null))
    }

    @Test
    fun `riding past the destination continues the ride`() {
        assertTrue(rodeOn(SessionState.NAVIGATING, 30, 400))
        assertTrue(rodeOn(SessionState.NAVIGATING, 12, 400))
        assertTrue(rodeOn(SessionState.OFF_ROUTE, 30, 150))
    }

    @Test
    fun `the ride ends 30 seconds after the first arrival`() = runTest {
        var finished = 0
        val countdown = ArrivalCountdown(backgroundScope, now = { 5_000L })
        countdown.onState(SessionState.ARRIVED, { false }) { finished += 1 }
        advanceTimeBy(20_000)
        countdown.onState(SessionState.ARRIVED, { false }) { finished += 1 }
        advanceTimeBy(9_000)
        assertEquals(0, finished)
        advanceTimeBy(2_000)
        assertEquals(1, finished)
        // The ride log still needs the arrival time after the countdown is over.
        assertEquals(5_000L, countdown.arrivedAtEpochMs)
    }

    @Test
    fun `riding on stops the countdown`() = runTest {
        var finished = 0
        val countdown = ArrivalCountdown(backgroundScope)
        countdown.onState(SessionState.ARRIVED, { false }) { finished += 1 }
        countdown.onState(SessionState.NAVIGATING, { false }) { finished += 1 }
        advanceTimeBy(60_000)
        assertEquals(0, finished)
        assertFalse(countdown.isRunning)
    }

    @Test
    fun `a slow rider going past the destination keeps the ride until they stop`() = runTest {
        var finished = 0
        var moving = true
        val countdown = ArrivalCountdown(backgroundScope)
        countdown.onState(SessionState.ARRIVED, { moving }) { finished += 1 }
        // At 12 km/h it takes 37 seconds to get 100 m past a destination that counted as reached 25 m early.
        advanceTimeBy(37_500)
        assertEquals(0, finished)
        moving = false
        advanceTimeBy(1_100)
        assertEquals(1, finished)
    }

    @Test
    fun `an old ride cannot end the ride that replaced it`() = runTest {
        val slot = RideSlot<String>(backgroundScope)
        val ended = mutableListOf<String>()
        slot.current = "old"
        slot.whileCurrent("old", load = { kotlinx.coroutines.delay(100) }) { ended += "old" }
        runCurrent()
        slot.current = "new"
        slot.whileCurrent("old") { ended += "late" }
        advanceTimeBy(1_000)
        assertEquals(emptyList<String>(), ended)
        slot.whileCurrent("new") { ended += "new" }
        runCurrent()
        assertEquals(listOf("new"), ended)
    }
}
