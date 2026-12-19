package com.radr.app.sidecar

import com.radr.core.protocol.CorridorLine
import com.radr.core.protocol.CorridorPayload
import com.radr.core.protocol.CorridorRoadClass
import com.radr.core.protocol.FreshnessState
import com.radr.core.protocol.HapticCueStage
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.RouteMetadataPayload
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.SessionStatePayload
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.SidecarConstants
import com.radr.core.protocol.SidecarGeoPoint
import com.radr.core.protocol.SidecarGeometry
import com.radr.core.protocol.SyncSnapshotPayload
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.ThemeTokensPayload
import com.radr.core.protocol.WatchHudStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

        // When disconnected, a cached non-live DataItem cannot trigger haptics or clear Reconnecting.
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
            ),
            fromLiveMessage = false,
        )
        assertNull(suppressed)
        assertTrue(store.uiState.value.showReconnectingBanner)

        // A live MessageClient tick proves reachability and restores LIVE freshness immediately.
        val recoveredCue = store.onNavTick(
            NavTickPayload(
                sessionId = "s-1",
                routeRevision = 1,
                sequenceNumber = 3,
                timestampMs = 31_000L,
                state = SessionState.NAVIGATING,
                maneuverId = "m-2",
                maneuverType = ManeuverType.TURN_LEFT,
                distanceToManeuverMeters = 25,
                hapticCue = HapticCueStage.IMMINENT,
            ),
            fromLiveMessage = true,
        )
        assertEquals(HapticCueStage.IMMINENT, recoveredCue)
        assertEquals(FreshnessState.LIVE, store.uiState.value.freshness)
        assertFalse(store.uiState.value.showReconnectingBanner)
    }

    @Test
    fun interpolatesDistanceWhileLiveAndFreezesWhenDelayed() {
        var nowMs = 10_000L
        val store = WatchSidecarStore(monotonicClockMs = { nowMs })

        // 72 km/h = 20 m/s; starting at 200 m.
        store.onNavTick(
            NavTickPayload(
                sessionId = "s-interp",
                routeRevision = 1,
                sequenceNumber = 1,
                timestampMs = 10_000L,
                state = SessionState.NAVIGATING,
                maneuverId = "m-1",
                maneuverType = ManeuverType.TURN_RIGHT,
                distanceToManeuverMeters = 200,
                speedKmh = 72,
            ),
            fromLiveMessage = true,
        )
        assertEquals(200, store.uiState.value.distanceToManeuverMeters)

        // After 2 seconds while LIVE -> 200 - 40 = 160 m.
        nowMs = 12_000L
        store.evaluateFreshness()
        assertEquals(FreshnessState.LIVE, store.uiState.value.freshness)
        assertEquals(160, store.uiState.value.distanceToManeuverMeters)

        // After 5 seconds -> DELAYED, distance must freeze at last live interpolated value (160 m).
        nowMs = 15_000L
        store.evaluateFreshness()
        assertEquals(FreshnessState.DELAYED, store.uiState.value.freshness)
        assertEquals(160, store.uiState.value.distanceToManeuverMeters)
    }

    @Test
    fun directionalHapticPatternsDifferentiateLeftRightAndOffRoute() {
        val leftAdv = WatchHapticsController.patternFor(HapticCueStage.ADVANCE, ManeuverType.TURN_LEFT)!!
        val rightAdv = WatchHapticsController.patternFor(HapticCueStage.ADVANCE, ManeuverType.TURN_RIGHT)!!
        val leftImm = WatchHapticsController.patternFor(HapticCueStage.IMMINENT, ManeuverType.TURN_LEFT)!!
        val rightImm = WatchHapticsController.patternFor(HapticCueStage.IMMINENT, ManeuverType.TURN_RIGHT)!!
        val offRoute = WatchHapticsController.patternFor(HapticCueStage.OFF_ROUTE, ManeuverType.STRAIGHT)!!

        assertFalse(leftAdv.contentEquals(rightAdv))
        assertFalse(leftImm.contentEquals(rightImm))
        assertTrue(offRoute.size >= 4)
        assertNull(WatchHapticsController.patternFor(HapticCueStage.NONE, ManeuverType.TURN_LEFT))
    }

    private fun route(sid: String, rev: Int) = RouteMetadataPayload(
        sessionId = sid,
        routeId = "r-$sid",
        routeRevision = rev,
        destinationLabel = "Marina Beach",
        riderProfile = RiderProfile.MOTORCYCLE,
        totalDistanceMeters = 700,
        timestampMs = 1L,
        encodedPolyline = SidecarGeometry.encodeRoute(
            listOf(SidecarGeoPoint(13.0580, 80.2540), SidecarGeoPoint(13.0604, 80.2540), SidecarGeoPoint(13.0604, 80.2580)),
        ),
    )

    private fun corridor(sid: String, seq: Long) = CorridorPayload(
        sessionId = sid,
        corridorSequence = seq,
        originLatitude = 13.0580,
        originLongitude = 80.2540,
        roads = listOf(CorridorLine(CorridorRoadClass.MAJOR, SidecarGeometry.encodeMeters(intArrayOf(0, 0), intArrayOf(-300, 300)))),
        timestampMs = seq,
    )

    private fun poseTick(sid: String, seq: Long, theme: ThemeId = ThemeId.GREEN_CRT) = NavTickPayload(
        sessionId = sid,
        routeRevision = 1,
        sequenceNumber = seq,
        timestampMs = seq,
        state = SessionState.NAVIGATING,
        maneuverId = "m-1",
        maneuverType = ManeuverType.TURN_RIGHT,
        distanceToManeuverMeters = 150,
        themeId = theme,
        latitude = 13.0590,
        longitude = 80.2540,
        headingDeg = 2,
        legDistanceMeters = 270,
    )

    @Test
    fun nextSessionRouteThatArrivesBeforeItsSessionStateIsKeptForChaseRadar() {
        var nowMs = 1_000L
        val store = WatchSidecarStore(monotonicClockMs = { nowMs })
        store.onSessionState(SessionStatePayload(sessionId = "s-1", routeRevision = 4, state = SessionState.IDLE, timestampMs = 1L))

        // The phone puts /route then /session; the route for s-2 lands while s-1 (rev 4) is still current.
        store.onRouteMetadata(route("s-2", 1))
        store.onCorridor(corridor("s-2", 1))
        assertNull(store.uiState.value.route)

        nowMs = 2_000L
        store.onSessionState(SessionStatePayload(sessionId = "s-2", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 2L))
        val state = store.uiState.value
        assertEquals("Marina Beach", state.destinationLabel)
        assertEquals(3, state.route?.size)
        assertEquals("s-2", state.corridor?.sessionId)
    }

    @Test
    fun poseRouteAndCorridorDriveChaseRadarAndIdleClearsThem() {
        val store = WatchSidecarStore(monotonicClockMs = { 5_000L })
        store.onRouteMetadata(route("s-1", 1))
        store.onNavTick(poseTick("s-1", 1), fromLiveMessage = true)
        assertTrue(store.uiState.value.canDrawRadar)
        assertEquals(270, store.uiState.value.legDistanceMeters)
        assertEquals(2, store.uiState.value.riderHeadingDeg)

        assertTrue(store.onCorridor(corridor("s-1", 2)))
        // Out-of-order corridor sequences and other sessions never replace the newer corridor.
        assertFalse(store.onCorridor(corridor("s-1", 1)))
        assertFalse(store.onCorridor(corridor("s-9", 5)))
        assertEquals(2L, store.uiState.value.corridor?.sequence)

        // A legacy tick without pose keeps the last pose instead of blanking the radar.
        store.onNavTick(poseTick("s-1", 2).copy(latitude = null, longitude = null, headingDeg = null), fromLiveMessage = true)
        assertNotNull(store.uiState.value.riderLatitude)

        store.onSessionState(SessionStatePayload(sessionId = "s-1", routeRevision = 1, state = SessionState.IDLE, timestampMs = 9L))
        val idle = store.uiState.value
        assertNull(idle.route)
        assertNull(idle.corridor)
        assertNull(idle.riderLatitude)
        assertFalse(idle.canDrawRadar)
    }

    @Test
    fun themeTokensCustomThemesAndLegacyThemeIdsResolveToOneTokenSet() {
        var nowMs = 1_000L
        val store = WatchSidecarStore(monotonicClockMs = { nowMs })

        store.onSettings(SettingsPayload(themeId = ThemeId.CITY_GLOW, hudStyle = WatchHudStyle.TURN_ONLY, timestampMs = 1L))
        assertEquals("City Glow", store.uiState.value.themeTokens.label)
        assertEquals(WatchHudStyle.TURN_ONLY, store.uiState.value.hudStyle)
        store.onSettings(SettingsPayload(themeId = ThemeId.CITY_GLOW, hudStyle = WatchHudStyle.UNKNOWN, timestampMs = 2L))
        assertEquals(WatchHudStyle.TURN_ONLY, store.uiState.value.hudStyle)

        val custom = ThemeCatalog.DEFAULT.copy(id = "CUSTOM_COASTAL", label = "Coastal", hudAccent = "#ff00aa")
        store.onThemeTokens(ThemeTokensPayload(activeThemeKey = custom.id, activeTokens = custom, themes = ThemeCatalog.BUILT_IN + custom, timestampMs = 3L))
        assertEquals(ThemeId.CUSTOM, store.uiState.value.themeId)
        assertEquals("#FF00AA", store.uiState.value.themeTokens.hudAccent)
        assertEquals(11, store.uiState.value.themeChoices.size)

        // Ticks echo CUSTOM for saved custom themes and must not reset the tokens to a built-in.
        store.onNavTick(poseTick("s-1", 1, ThemeId.CUSTOM), fromLiveMessage = true)
        assertEquals("CUSTOM_COASTAL", store.uiState.value.themeKey)

        // NEXT THEME on the watch applies at once and survives ticks queued before the phone handled it.
        store.selectThemeLocally(ThemeCatalog.forThemeId(ThemeId.SONAR))
        store.onNavTick(poseTick("s-1", 2, ThemeId.CUSTOM), fromLiveMessage = true)
        assertEquals(ThemeId.SONAR.name, store.uiState.value.themeKey)

        nowMs += 5_000L
        store.onNavTick(poseTick("s-1", 3, ThemeId.STREET_MAP), fromLiveMessage = true)
        assertEquals("Street Map", store.uiState.value.themeTokens.label)
    }

    @Test
    fun keepScreenOnDefaultsTrueAndPersistsAcrossSessionTransitions() {
        val store = WatchSidecarStore(monotonicClockMs = { 1_000L })
        assertTrue(store.uiState.value.keepScreenOn)

        store.setKeepScreenOn(false)
        assertFalse(store.uiState.value.keepScreenOn)

        store.onSessionState(SessionStatePayload(sessionId = "s-1", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 1L))
        assertFalse(store.uiState.value.keepScreenOn)

        store.onSessionState(SessionStatePayload(sessionId = "s-1", routeRevision = 1, state = SessionState.IDLE, timestampMs = 2L))
        assertFalse(store.uiState.value.keepScreenOn)

        store.setKeepScreenOn(true)
        assertTrue(store.uiState.value.keepScreenOn)
    }

    @Test
    fun persistedSettingsAndDegradedReasonFollowSessionLifecycle() {
        val store = WatchSidecarStore(monotonicClockMs = { 1_000L })
        assertFalse(store.uiState.value.settingsLoaded)
        assertFalse(store.uiState.value.notificationPrompted)
        assertNull(store.uiState.value.serviceDegradedReason)

        store.applyPersistedSettings(
            settings = SettingsPayload(themeId = ThemeId.CITY_GLOW, timestampMs = 1L),
            themeTokens = null,
            keepScreenOn = false,
            notificationPrompted = true,
        )
        assertTrue(store.uiState.value.settingsLoaded)
        assertFalse(store.uiState.value.keepScreenOn)
        assertTrue(store.uiState.value.notificationPrompted)
        assertEquals("City Glow", store.uiState.value.themeTokens.label)

        store.onSessionState(SessionStatePayload(sessionId = "s-1", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 2L))
        store.setServiceDegradedReason(WatchServiceDegradedReason.FGS_TIMEOUT)
        assertEquals(WatchServiceDegradedReason.FGS_TIMEOUT, store.uiState.value.serviceDegradedReason)

        store.onSessionState(SessionStatePayload(sessionId = "s-1", routeRevision = 1, state = SessionState.ARRIVED, timestampMs = 3L))
        assertNull(store.uiState.value.serviceDegradedReason)

        store.onSessionState(SessionStatePayload(sessionId = "s-2", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 4L))
        store.setServiceDegradedReason(WatchServiceDegradedReason.BACKGROUND_START_BLOCKED)
        assertEquals(WatchServiceDegradedReason.BACKGROUND_START_BLOCKED, store.uiState.value.serviceDegradedReason)

        store.onSessionState(SessionStatePayload(sessionId = "s-2", routeRevision = 1, state = SessionState.IDLE, timestampMs = 5L))
        assertNull(store.uiState.value.serviceDegradedReason)
        assertNull(store.uiState.value.maneuverId)

        store.onNavTick(poseTick("s-3", 1), fromLiveMessage = true)
        assertEquals("m-1", store.uiState.value.maneuverId)
        store.onNavTick(poseTick("s-3", 2).copy(state = SessionState.IDLE), fromLiveMessage = true)
        assertNull(store.uiState.value.maneuverId)
    }

    @Test
    fun staleNavigatingPacketsAfterArrivalNeverRequestServiceRestart() {
        val store = WatchSidecarStore(monotonicClockMs = { 10_000L })

        val arrived = poseTick("s-10", 10).copy(state = SessionState.ARRIVED, routeRevision = 2)
        val (_, runOnArrival) = applyNavTickAndShouldRunService(store, arrived, fromLiveMessage = true)
        assertFalse(runOnArrival)

        // Delayed older navigating heartbeat must be rejected and keep service stopped.
        val lateHeartbeat = poseTick("s-10", 9).copy(state = SessionState.NAVIGATING, routeRevision = 2)
        val (lateCue, runOnLateHeartbeat) = applyNavTickAndShouldRunService(store, lateHeartbeat, fromLiveMessage = true)
        assertNull(lateCue)
        assertFalse(runOnLateHeartbeat)
        assertEquals(SessionState.ARRIVED, store.uiState.value.sessionState)

        // Delayed older session payload with lower revision must also keep service stopped.
        val runOnOldSession = applySessionAndShouldRunService(
            store,
            SessionStatePayload(sessionId = "s-10", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 8L),
        )
        assertFalse(runOnOldSession)
        assertEquals(SessionState.ARRIVED, store.uiState.value.sessionState)

        // Delayed sync snapshot from a retired session must also keep service stopped.
        store.onSessionState(SessionStatePayload(sessionId = "s-11", routeRevision = 1, state = SessionState.IDLE, timestampMs = 11L))
        val (syncCue, runOnOldSync) = applySyncSnapshotAndShouldRunService(
            store,
            SyncSnapshotPayload(
                session = SessionStatePayload(sessionId = "s-10", routeRevision = 2, state = SessionState.NAVIGATING, timestampMs = 9L),
                nav = lateHeartbeat,
                timestampMs = 9L,
            ),
        )
        assertNull(syncCue)
        assertFalse(runOnOldSync)
        assertEquals(SessionState.IDLE, store.uiState.value.sessionState)
    }
}
