package net.techbuz.ridehud.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SidecarStateRulesTest {

    private fun tick(
        sid: String = "s-1",
        rev: Int = 1,
        seq: Long = 1L,
        state: SessionState = SessionState.NAVIGATING,
    ): NavTickPayload = NavTickPayload(
        sessionId = sid,
        routeRevision = rev,
        sequenceNumber = seq,
        timestampMs = 10_000L + seq,
        state = state,
    )

    @Test
    fun orderingGuardRejectsStaleSequenceRevisionAndRetiredSession() {
        val guard = SidecarOrderingGuard()

        assertTrue(guard.acceptNavTick(tick(sid = "s-1", rev = 1, seq = 10)))
        assertFalse(guard.acceptNavTick(tick(sid = "s-1", rev = 1, seq = 10)))
        assertFalse(guard.acceptNavTick(tick(sid = "s-1", rev = 1, seq = 9)))
        assertTrue(guard.acceptNavTick(tick(sid = "s-1", rev = 1, seq = 11)))

        // Reroute bumps revision and resets sequence ordering.
        assertTrue(guard.acceptNavTick(tick(sid = "s-1", rev = 2, seq = 1)))
        assertFalse(guard.acceptNavTick(tick(sid = "s-1", rev = 1, seq = 999)))

        // Authoritative new session retires s-1 so delayed s-1 packets cannot resurrect it.
        assertTrue(
            guard.acceptAuthoritativeSession(
                SessionStatePayload(
                    sessionId = "s-2",
                    routeRevision = 0,
                    state = SessionState.IDLE,
                    timestampMs = 20_000L,
                )
            )
        )
        assertFalse(guard.acceptNavTick(tick(sid = "s-1", rev = 3, seq = 50)))
        assertTrue(guard.acceptNavTick(tick(sid = "s-2", rev = 0, seq = 1)))
    }

    @Test
    fun freshnessEvaluatorFollowsMonotonicThresholdsAndSuppressesStaleHaptics() {
        val live = WatchFreshnessEvaluator.evaluate(
            sessionState = SessionState.NAVIGATING,
            isPhoneReachable = true,
            lastPacketElapsedRealtimeMs = 10_000L,
            nowElapsedRealtimeMs = 13_500L,
        )
        assertEquals(FreshnessState.LIVE, live.freshness)
        assertTrue(live.allowHaptics)
        assertTrue(live.allowDistanceInterpolation)
        assertFalse(live.showReconnectingBanner)

        val delayed = WatchFreshnessEvaluator.evaluate(
            sessionState = SessionState.NAVIGATING,
            isPhoneReachable = true,
            lastPacketElapsedRealtimeMs = 10_000L,
            nowElapsedRealtimeMs = 15_500L,
        )
        assertEquals(FreshnessState.DELAYED, delayed.freshness)
        assertFalse(delayed.allowDistanceInterpolation)
        assertFalse(delayed.showReconnectingBanner)

        val staleDimmed = WatchFreshnessEvaluator.evaluate(
            sessionState = SessionState.NAVIGATING,
            isPhoneReachable = true,
            lastPacketElapsedRealtimeMs = 10_000L,
            nowElapsedRealtimeMs = 18_500L,
        )
        assertEquals(FreshnessState.STALE, staleDimmed.freshness)
        assertFalse(staleDimmed.allowHaptics)
        assertTrue(staleDimmed.dimGuidance)
        assertFalse(staleDimmed.clearGuidance)
        assertTrue(staleDimmed.showReconnectingBanner)

        val staleCleared = WatchFreshnessEvaluator.evaluate(
            sessionState = SessionState.NAVIGATING,
            isPhoneReachable = true,
            lastPacketElapsedRealtimeMs = 10_000L,
            nowElapsedRealtimeMs = 26_000L,
        )
        assertEquals(FreshnessState.STALE, staleCleared.freshness)
        assertTrue(staleCleared.clearGuidance)
        assertFalse(staleCleared.allowHaptics)

        val disconnected = WatchFreshnessEvaluator.evaluate(
            sessionState = SessionState.NAVIGATING,
            isPhoneReachable = false,
            lastPacketElapsedRealtimeMs = 10_000L,
            nowElapsedRealtimeMs = 11_000L,
        )
        assertEquals(FreshnessState.DISCONNECTED, disconnected.freshness)
        assertFalse(disconnected.allowHaptics)
        assertTrue(disconnected.showReconnectingBanner)
        assertTrue(disconnected.dimGuidance)

        val gpsLost = WatchFreshnessEvaluator.evaluate(
            sessionState = SessionState.GPS_UNAVAILABLE,
            isPhoneReachable = true,
            lastPacketElapsedRealtimeMs = 10_000L,
            nowElapsedRealtimeMs = 11_000L,
        )
        assertEquals(FreshnessState.GPS_UNAVAILABLE, gpsLost.freshness)
        assertFalse(gpsLost.allowHaptics)
        assertFalse(gpsLost.showReconnectingBanner)
    }

    @Test
    fun hapticDeduplicatorFiresOncePerManeuverStage() {
        val dedup = HapticCueDeduplicator()
        val adv = HapticCueKey("s-1", 1, "m-1", HapticCueStage.ADVANCE)
        val imm = HapticCueKey("s-1", 1, "m-1", HapticCueStage.IMMINENT)
        val none = HapticCueKey("s-1", 1, "m-1", HapticCueStage.NONE)

        assertFalse(dedup.shouldFire(none))
        assertTrue(dedup.shouldFire(adv))
        assertFalse(dedup.shouldFire(adv))
        assertTrue(dedup.shouldFire(imm))
        assertFalse(dedup.shouldFire(imm))
    }

    @Test
    fun speedAwareHapticPolicyScalesForMotorcycleAndBicycle() {
        // Motorcycle at 72 km/h (20 m/s): advance <= 160m, imminent <= 60m.
        assertEquals(HapticCueStage.NONE, SpeedAwareHapticPolicy.computeCueStage(200, 72, RiderProfile.MOTORCYCLE))
        assertEquals(HapticCueStage.ADVANCE, SpeedAwareHapticPolicy.computeCueStage(150, 72, RiderProfile.MOTORCYCLE))
        assertEquals(HapticCueStage.IMMINENT, SpeedAwareHapticPolicy.computeCueStage(55, 72, RiderProfile.MOTORCYCLE))

        // Bicycle at 18 km/h (5 m/s): advance <= 40m, imminent <= 15m.
        assertEquals(HapticCueStage.NONE, SpeedAwareHapticPolicy.computeCueStage(50, 18, RiderProfile.BICYCLE))
        assertEquals(HapticCueStage.ADVANCE, SpeedAwareHapticPolicy.computeCueStage(35, 18, RiderProfile.BICYCLE))
        assertEquals(HapticCueStage.IMMINENT, SpeedAwareHapticPolicy.computeCueStage(14, 18, RiderProfile.BICYCLE))
    }
}
