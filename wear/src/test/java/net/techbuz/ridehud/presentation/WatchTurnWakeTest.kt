package net.techbuz.ridehud.presentation

import net.techbuz.ridehud.R
import net.techbuz.ridehud.sidecar.WatchHudUiState
import net.techbuz.ridehud.sidecar.WatchScreenMode
import net.techbuz.ridehud.core.protocol.FreshnessState
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchTurnWakeTest {

    private val wake = WatchTurnWake()

    private fun riding(distance: Int?, maneuver: String = "a", speed: Int = 54) = WatchHudUiState(
        activeSessionId = "s",
        sessionState = SessionState.NAVIGATING,
        freshness = FreshnessState.LIVE,
        screenMode = WatchScreenMode.WAKE_FOR_TURNS,
        maneuverType = ManeuverType.TURN_LEFT,
        maneuverId = maneuver,
        distanceToManeuverMeters = distance,
        speedKmh = speed,
    )

    @Test
    fun wakesBeforeATurnAndRestsFiveSecondsAfterIt() {
        assertEquals(0L, wake.restInMs(riding(211), nowMs = 0))
        assertEquals(5_000L, wake.restInMs(riding(210), nowMs = 1_000))
        assertEquals(5_000L, wake.restInMs(riding(5), nowMs = 14_000))
        assertEquals(4_000L, wake.restInMs(riding(900, maneuver = "b"), nowMs = 15_000))
        assertEquals(1L, wake.restInMs(riding(850, maneuver = "b"), nowMs = 18_999))
        assertEquals(0L, wake.restInMs(riding(840, maneuver = "b"), nowMs = 19_000))
    }

    @Test
    fun staysAwakeBetweenTwoCloseTurns() {
        wake.restInMs(riding(5), nowMs = 0)
        assertEquals(5_000L, wake.restInMs(riding(150, maneuver = "b"), nowMs = 1_000))
    }

    @Test
    fun brakingOrWaitingBeforeATurnKeepsTheScreenOn() {
        // At 100 km/h the turn is near from 389 m; at walking pace it would only be near from 180 m.
        assertEquals(5_000L, wake.restInMs(riding(380, speed = 100), nowMs = 0))
        assertEquals(5_000L, wake.restInMs(riding(300, speed = 5), nowMs = 10_000))
        assertEquals(5_000L, wake.restInMs(riding(300, speed = 0), nowMs = 120_000))
        // A position that wobbles just outside the starting distance does not end it.
        assertEquals(5_000L, wake.restInMs(riding(400, speed = 0), nowMs = 121_000))
    }

    @Test
    fun offRouteStaysAwakeUntilFiveSecondsAfterReturning() {
        val offRoute = riding(900).copy(sessionState = SessionState.OFF_ROUTE)
        assertEquals(5_000L, wake.restInMs(offRoute, nowMs = 0))
        assertEquals(5_000L, wake.restInMs(offRoute, nowMs = 60_000))
        assertEquals(5_000L, wake.restInMs(offRoute.copy(sessionState = SessionState.REROUTING), nowMs = 61_000))
        assertEquals(3_000L, wake.restInMs(riding(900), nowMs = 63_000))
        assertEquals(0L, wake.restInMs(riding(900), nowMs = 66_000))
    }

    @Test
    fun losingThePositionWakesOnceEvenBesideATurnOrOffRoute() {
        val lostStates = listOf(
            riding(100).copy(sessionState = SessionState.GPS_UNAVAILABLE, freshness = FreshnessState.GPS_UNAVAILABLE),
            riding(100).copy(freshness = FreshnessState.STALE),
            riding(100).copy(freshness = FreshnessState.DISCONNECTED),
            riding(100).copy(sessionState = SessionState.OFF_ROUTE, freshness = FreshnessState.DISCONNECTED),
        )
        for (lost in lostStates) {
            val fresh = WatchTurnWake()
            assertEquals(0L, fresh.restInMs(riding(900), nowMs = 0))
            assertEquals(5_000L, fresh.restInMs(lost, nowMs = 1_000))
            assertEquals(1_000L, fresh.restInMs(lost, nowMs = 5_000))
            assertEquals(0L, fresh.restInMs(lost, nowMs = 6_000))
            assertEquals(0L, fresh.restInMs(lost, nowMs = 60_000))
        }
    }

    @Test
    fun noRideOrNoTurnNeverWakes() {
        assertEquals(0L, wake.restInMs(WatchHudUiState(), nowMs = 0))
        assertEquals(0L, wake.restInMs(riding(null), nowMs = 0))
        assertEquals(0L, wake.restInMs(riding(null).copy(sessionState = SessionState.FREE_ROAM), nowMs = 0))
        assertEquals(0L, wake.restInMs(riding(0).copy(sessionState = SessionState.ARRIVED), nowMs = 0))
        wake.restInMs(riding(5), nowMs = 0)
        assertEquals(0L, wake.restInMs(riding(5).copy(sessionState = SessionState.IDLE), nowMs = 1_000))
    }

    @Test
    fun arrivingKeepsTheScreenOnForTheTimeLeft() {
        val arrived = riding(0).copy(sessionState = SessionState.ARRIVED)
        wake.restInMs(riding(30), nowMs = 0)
        assertEquals(4_000L, wake.restInMs(arrived, nowMs = 1_000))
        assertEquals(0L, wake.restInMs(arrived, nowMs = 5_000))
        assertEquals(0L, wake.restInMs(arrived, nowMs = 60_000))
    }

    @Test
    fun screenIsLitOncePerTurn() {
        val screen = FakeScreen()
        screen.lock.release()
        repeat(3) { screen.lock.hold("a", isMoving = true) }
        // The five seconds after a turn belong to no turn.
        screen.lock.hold(null, isMoving = true)
        assertEquals(listOf("lit"), screen.calls)
        // A palm on the screen at one turn must not hide the next, even without a rest in between.
        screen.lock.hold("b", isMoving = true)
        screen.lock.release()
        screen.lock.release()
        screen.lock.hold("b", isMoving = true)
        assertEquals(listOf("lit", "lit", "released", "lit"), screen.calls)
    }

    @Test
    fun theSameTurnNumberOnANewRouteIsAnotherTurn() {
        wake.restInMs(riding(100), nowMs = 0)
        val before = wake.nearTurn
        wake.restInMs(riding(90), nowMs = 1_000)
        assertEquals(before, wake.nearTurn)
        wake.restInMs(riding(80).copy(routeRevision = 1), nowMs = 2_000)
        assertNotEquals(before, wake.nearTurn)
    }

    @Test
    fun ridingOnAfterALongStopLightsTheSameTurnAgain() {
        val screen = FakeScreen()
        screen.lock.hold("a", isMoving = true)
        screen.held = false
        repeat(3) { screen.lock.hold("a", isMoving = false) }
        assertEquals(listOf("lit"), screen.calls)
        repeat(3) { screen.lock.hold("a", isMoving = true) }
        assertEquals(listOf("lit", "lit"), screen.calls)
    }

    @Test
    fun turnsStopLightingTheScreenOnceItShowsTheWatchFace() {
        val hud = HudPresence()
        assertFalse(hud.inFront.value)
        hud.onStart()
        hud.onStop(isScreenOn = false)
        assertTrue(hud.inFront.value)
        // Covered again before the check, so nothing is known yet.
        hud.onLit(isScreenOn = false)
        assertTrue(hud.inFront.value)
        hud.onLit(isScreenOn = true)
        assertFalse(hud.inFront.value)
        hud.onStart()
        hud.onLit(isScreenOn = true)
        assertTrue(hud.inFront.value)
        hud.onStop(isScreenOn = true)
        assertFalse(hud.inFront.value)
    }

    private class FakeScreen {
        val calls = mutableListOf<String>()
        var held = false
        val lock = TurnScreenLock(
            acquire = { held = true; calls += "lit" },
            release = { held = false; calls += "released" },
            isHeld = { held },
        )
    }

    @Test
    fun onlyAlwaysOnKeepsTheWholeRideLit() {
        assertTrue(shouldKeepScreenOn(riding(900).copy(screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = false))
        assertFalse(shouldKeepScreenOn(riding(900), isAmbient = false))
        assertFalse(shouldKeepScreenOn(riding(900).copy(screenMode = WatchScreenMode.WATCH_DECIDES), isAmbient = false))
    }

    @Test
    fun savedKeepScreenOnChoiceBecomesAScreenMode() {
        assertEquals(WatchScreenMode.ALWAYS_ON, WatchScreenMode.fromStored(null, null))
        assertEquals(WatchScreenMode.ALWAYS_ON, WatchScreenMode.fromStored(null, true))
        assertEquals(WatchScreenMode.WATCH_DECIDES, WatchScreenMode.fromStored(null, false))
        assertEquals(WatchScreenMode.WAKE_FOR_TURNS, WatchScreenMode.fromStored("WAKE_FOR_TURNS", false))
        assertEquals(WatchScreenMode.ALWAYS_ON, WatchScreenMode.fromStored("FROM_A_NEWER_VERSION", null))
        assertEquals(WatchScreenMode.entries.toList(), generateSequence(WatchScreenMode.ALWAYS_ON) { it.next() }.take(3).toList())
        assertEquals(WatchScreenMode.ALWAYS_ON, WatchScreenMode.WATCH_DECIDES.next())
    }

    @Test
    fun menusLockWhileMovingAndOpenAgainWhenTheSpeedIsUnknown() {
        assertTrue(isMotionLocked(riding(900, speed = 8), speedExpired = false))
        assertFalse(isMotionLocked(riding(900, speed = 7), speedExpired = false))
        assertTrue(isMotionLocked(riding(null, speed = 30).copy(sessionState = SessionState.FREE_ROAM), speedExpired = false))
        assertFalse(isMotionLocked(riding(900, speed = 60), speedExpired = true))
        assertFalse(isMotionLocked(riding(900, speed = 60).copy(clearGuidance = true), speedExpired = false))
        assertFalse(isMotionLocked(riding(900, speed = 60).copy(sessionState = SessionState.ARRIVED), speedExpired = false))
    }

    @Test
    fun alwaysOnNamesTheProblemInsteadOfShowingFrozenGuidance() {
        assertNull(ambientNoticeRes(riding(900)))
        assertNull(ambientNoticeRes(riding(900).copy(freshness = FreshnessState.DELAYED)))
        assertEquals(R.string.status_gps_lost, ambientNoticeRes(riding(900).copy(sessionState = SessionState.GPS_UNAVAILABLE)))
        assertEquals(R.string.ambient_reconnecting, ambientNoticeRes(riding(900).copy(freshness = FreshnessState.STALE, showReconnectingBanner = true)))
        assertEquals(R.string.ambient_off_route, ambientNoticeRes(riding(900).copy(sessionState = SessionState.OFF_ROUTE)))
        assertEquals(R.string.ambient_rerouting, ambientNoticeRes(riding(900).copy(sessionState = SessionState.REROUTING)))
    }
}
