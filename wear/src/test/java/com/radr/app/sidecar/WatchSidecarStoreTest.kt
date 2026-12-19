package com.radr.app.sidecar

import com.radr.core.protocol.FreshnessState
import com.radr.core.protocol.HapticCueStage
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.SessionStatePayload
import com.radr.core.protocol.SidecarConstants
import com.radr.core.protocol.SyncSnapshotPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchSidecarStoreTest {

    @Test
    fun gateG6DisconnectRerouteStopReconnectConvergesToIdleWithoutObsoleteFlash() {
        var nowMs = 1_000L
        val store = WatchSidecarStore(monotonicClockMs = { nowMs })

        val initialCue = store.onNavTick(
            NavTickPayload(
                sessionId = "s-1",
                routeRevision = 1,
                sequenceNumber = 5,
                timestampMs = 1_000L,
                state = SessionState.NAVIGATING,
                maneuverId = "m-1",
                maneuverType = ManeuverType.TURN_LEFT,
                distanceToManeuverMeters = 120,
                roadName = "Old Street",
                hapticCue = HapticCueStage.ADVANCE,
            )
        )
        assertEquals(HapticCueStage.ADVANCE, initialCue)
        assertEquals(SessionState.NAVIGATING, store.uiState.value.sessionState)

        // Watch disconnects while phone reroutes twice (rev 2, rev 3) and then stops into s-2 IDLE.
        store.onPhoneReachabilityChanged(false)
        assertEquals(FreshnessState.DISCONNECTED, store.uiState.value.freshness)
        assertTrue(store.uiState.value.showReconnectingBanner)

        // Watch reconnects and receives authoritative stopped sync snapshot for s-2.
        nowMs = 20_000L
        store.onPhoneReachabilityChanged(true)
        store.onSyncSnapshot(
            SyncSnapshotPayload(
                session = SessionStatePayload(
                    sessionId = "s-2",
                    routeRevision = 3,
                    state = SessionState.IDLE,
                    timestampMs = 20_000L,
                ),
                timestampMs = 20_000L,
            )
        )
        assertEquals(SessionState.IDLE, store.uiState.value.sessionState)
        assertNull(store.uiState.value.roadName)

        // Delayed DataItem or Message from s-1 rev 2 must be rejected and never resurrect stale turn.
        val lateCue = store.onNavTick(
            NavTickPayload(
                sessionId = "s-1",
                routeRevision = 2,
                sequenceNumber = 99,
                timestampMs = 19_500L,
                state = SessionState.NAVIGATING,
                maneuverId = "m-old",
                maneuverType = ManeuverType.TURN_RIGHT,
                distanceToManeuverMeters = 40,
                roadName = "Stale Street",
                hapticCue = HapticCueStage.IMMINENT,
            )
        )
        assertNull(lateCue)
        assertEquals(SessionState.IDLE, store.uiState.value.sessionState)
        assertNull(store.uiState.value.roadName)
    }

    @Test
    fun monotonicWatchdogDimsThenClearsGuidanceAndSuppressesHaptics() {
        var nowMs = 5_000L
        val store = WatchSidecarStore(monotonicClockMs = { nowMs })

        store.onNavTick(
            NavTickPayload(
                sessionId = "s-1",
                routeRevision = 1,
                sequenceNumber = 1,
                timestampMs = 5_000L,
                state = SessionState.NAVIGATING,
                maneuverId = "m-1",
                maneuverType = ManeuverType.TURN_RIGHT,
                distanceToManeuverMeters = 200,
                roadName = "MG Road",
            )
        )
        assertEquals(FreshnessState.LIVE, store.uiState.value.freshness)

        nowMs += SidecarConstants.LIVE_THRESHOLD_MS + 500L
        store.evaluateFreshness()
        assertEquals(FreshnessState.DELAYED, store.uiState.value.freshness)
        assertFalse(store.uiState.value.showReconnectingBanner)

        nowMs = 5_000L + SidecarConstants.DELAYED_THRESHOLD_MS + 1_000L
        store.evaluateFreshness()
        assertEquals(FreshnessState.STALE, store.uiState.value.freshness)
        assertTrue(store.uiState.value.showReconnectingBanner)
        assertTrue(store.uiState.value.dimGuidance)
        assertFalse(store.uiState.value.clearGuidance)

        nowMs = 5_000L + SidecarConstants.CLEAR_GUIDANCE_THRESHOLD_MS + 1_000L
        store.evaluateFreshness()
        assertTrue(store.uiState.value.clearGuidance)

        // When disconnected, even a newly received tick cannot trigger haptics.
        store.onPhoneReachabilityChanged(false)
        val suppressed = store.onNavTick(
            NavTickPayload(
                sessionId = "s-1",
                routeRevision = 1,
                sequenceNumber = 2,
                timestampMs = 30_000L,
                state = SessionState.NAVIGATING,
                maneuverId = "m-2",
                maneuverType = ManeuverType.TURN_LEFT,
                distanceToManeuverMeters = 30,
                hapticCue = HapticCueStage.IMMINENT,
            )
        )
        assertNull(suppressed)
    }
}
