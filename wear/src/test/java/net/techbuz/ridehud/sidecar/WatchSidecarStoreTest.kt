package net.techbuz.ridehud.sidecar

import net.techbuz.ridehud.R
import net.techbuz.ridehud.presentation.shouldKeepScreenOn
import net.techbuz.ridehud.core.protocol.CorridorLine
import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import net.techbuz.ridehud.core.protocol.FreshnessState
import net.techbuz.ridehud.core.protocol.HapticCueStage
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.RidersPayload
import net.techbuz.ridehud.core.protocol.RouteMetadataPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SessionStatePayload
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.SidecarConstants
import net.techbuz.ridehud.core.protocol.SidecarGeoPoint
import net.techbuz.ridehud.core.protocol.SidecarGeometry
import net.techbuz.ridehud.core.protocol.SyncSnapshotPayload
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.ThemeTokensPayload
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import net.techbuz.ridehud.core.protocol.WatchRider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
    fun countdownNeverJumpsBackWhenAPositionArrivesLate() {
        var nowMs = 10_000L
        val store = WatchSidecarStore(monotonicClockMs = { nowMs })
        fun shown() = store.uiState.value.distanceToManeuverMeters
        fun tick(seq: Long, meters: Int, speedKmh: Int = 54, turn: String = "m-1") =
            store.onNavTick(poseTick("s-1", seq).copy(maneuverId = turn, distanceToManeuverMeters = meters, speedKmh = speedKmh), fromLiveMessage = true)

        tick(1, 560)
        nowMs += 2_000
        store.evaluateFreshness()
        assertEquals(530, shown())

        // 15 m/s from 560 m, but the late position is only 15 m on: hold until the rider catches up.
        tick(2, 545)
        assertEquals(530, shown())
        nowMs += 1_000
        store.evaluateFreshness()
        assertEquals(530, shown())
        nowMs += 1_000
        store.evaluateFreshness()
        assertEquals(515, shown())

        // A rider who stopped short, turned back a long way, or has a new turn ahead sees the real distance at once.
        tick(3, 525, speedKmh = 0)
        assertEquals(525, shown())
        tick(4, 700)
        assertEquals(700, shown())
        tick(5, 710, turn = "m-2")
        assertEquals(710, shown())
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

    private fun poseTick(sid: String, seq: Long, theme: ThemeId = ThemeId.PHOSPHOR) = NavTickPayload(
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

        store.onSettings(SettingsPayload(themeId = ThemeId.VOLTAGE, hudStyle = WatchHudStyle.TURN_ONLY, timestampMs = 1L))
        assertEquals("Voltage", store.uiState.value.themeTokens.label)
        assertEquals(WatchHudStyle.TURN_ONLY, store.uiState.value.hudStyle)
        store.onSettings(SettingsPayload(themeId = ThemeId.VOLTAGE, hudStyle = WatchHudStyle.UNKNOWN, timestampMs = 2L))
        assertEquals(WatchHudStyle.TURN_ONLY, store.uiState.value.hudStyle)

        val custom = ThemeCatalog.DEFAULT.copy(id = "CUSTOM_COASTAL", label = "Coastal", hudAccent = "#ff00aa")
        store.onThemeTokens(ThemeTokensPayload(activeThemeKey = custom.id, activeTokens = custom, themes = ThemeCatalog.BUILT_IN + custom, timestampMs = 3L))
        assertEquals(ThemeId.CUSTOM, store.uiState.value.themeId)
        assertEquals("#FF00AA", store.uiState.value.themeTokens.hudAccent)
        assertEquals(11, store.uiState.value.themeChoices.size)

        // Ticks echo CUSTOM for saved custom themes and must not reset the tokens to a built-in.
        store.onNavTick(poseTick("s-1", 1, ThemeId.CUSTOM), fromLiveMessage = true)
        assertEquals("CUSTOM_COASTAL", store.uiState.value.themeKey)

        // The phone's new theme survives ticks it queued before the change.
        val deepSweep = ThemeCatalog.forThemeId(ThemeId.DEEP_SWEEP)
        store.onThemeTokens(ThemeTokensPayload(activeThemeKey = deepSweep.id, activeTokens = deepSweep, themes = ThemeCatalog.BUILT_IN, timestampMs = 4L))
        store.onNavTick(poseTick("s-1", 2, ThemeId.VOLTAGE), fromLiveMessage = true)
        assertEquals(ThemeId.DEEP_SWEEP.name, store.uiState.value.themeKey)

        nowMs += 5_000L
        store.onNavTick(poseTick("s-1", 3, ThemeId.DUSK_SLATE), fromLiveMessage = true)
        assertEquals("Dusk Slate", store.uiState.value.themeTokens.label)
    }

    @Test
    fun aNewThemeStaysWhenItsSettingsArriveBeforeItsColours() {
        fun colours(id: ThemeId, at: Long) = ThemeCatalog.forThemeId(id).let { ThemeTokensPayload(activeThemeKey = it.id, activeTokens = it, themes = ThemeCatalog.BUILT_IN, timestampMs = at) }
        // A new watch has no colours of its own yet.
        listOf(colours(ThemeId.VOLTAGE, 1L), null).forEach { saved ->
            val store = WatchSidecarStore(monotonicClockMs = { 1_000L })
            store.applyPersistedSettings(SettingsPayload(themeId = ThemeId.VOLTAGE, timestampMs = 1L), saved, WatchScreenMode.ALWAYS_ON, notificationPrompted = false)
            store.onSettings(SettingsPayload(themeId = ThemeId.LAPIS, timestampMs = 2L))
            store.onThemeTokens(colours(ThemeId.LAPIS, 2L))
            store.onNavTick(poseTick("s-1", 1, ThemeId.VOLTAGE), fromLiveMessage = true)
            assertEquals("Lapis", store.uiState.value.themeTokens.label)
        }
    }

    @Test
    fun coloursSavedOnTheWatchDoNotHoldBackThePhonesFirstMessage() {
        val store = WatchSidecarStore(monotonicClockMs = { 1_000L })
        val saved = ThemeCatalog.forThemeId(ThemeId.VOLTAGE)
        store.applyPersistedSettings(
            settings = SettingsPayload(themeId = ThemeId.DEEP_SWEEP, timestampMs = 1L),
            themeTokens = ThemeTokensPayload(activeThemeKey = saved.id, activeTokens = saved, themes = ThemeCatalog.BUILT_IN, timestampMs = 1L),
            screenMode = WatchScreenMode.ALWAYS_ON,
            notificationPrompted = false,
        )
        store.onSettings(SettingsPayload(themeId = ThemeId.LAPIS, timestampMs = 2L))
        assertEquals("Lapis", store.uiState.value.themeTokens.label)
    }

    @Test
    fun screenStaysOnByDefaultAndTheChoicePersistsAcrossSessionTransitions() {
        val store = WatchSidecarStore(monotonicClockMs = { 1_000L })
        assertEquals(WatchScreenMode.ALWAYS_ON, store.uiState.value.screenMode)

        store.setScreenMode(WatchScreenMode.WATCH_DECIDES)
        assertEquals(WatchScreenMode.WATCH_DECIDES, store.uiState.value.screenMode)

        store.onSessionState(SessionStatePayload(sessionId = "s-1", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 1L))
        assertEquals(WatchScreenMode.WATCH_DECIDES, store.uiState.value.screenMode)

        store.onSessionState(SessionStatePayload(sessionId = "s-1", routeRevision = 1, state = SessionState.IDLE, timestampMs = 2L))
        assertEquals(WatchScreenMode.WATCH_DECIDES, store.uiState.value.screenMode)

        store.setScreenMode(WatchScreenMode.ALWAYS_ON)
        assertEquals(WatchScreenMode.ALWAYS_ON, store.uiState.value.screenMode)
    }

    @Test
    fun persistedSettingsAndDegradedReasonFollowSessionLifecycle() {
        val store = WatchSidecarStore(monotonicClockMs = { 1_000L })
        assertFalse(store.uiState.value.settingsLoaded)
        assertFalse(store.uiState.value.notificationPrompted)
        assertNull(store.uiState.value.serviceDegradedReason)

        store.applyPersistedSettings(
            settings = SettingsPayload(themeId = ThemeId.VOLTAGE, timestampMs = 1L),
            themeTokens = null,
            screenMode = WatchScreenMode.WATCH_DECIDES,
            notificationPrompted = true,
        )
        assertTrue(store.uiState.value.settingsLoaded)
        assertEquals(WatchScreenMode.WATCH_DECIDES, store.uiState.value.screenMode)
        assertTrue(store.uiState.value.notificationPrompted)
        assertEquals("Voltage", store.uiState.value.themeTokens.label)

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
        val (_, runOnArrival, _) = applyNavTickAndShouldRunService(store, arrived, fromLiveMessage = true)
        assertFalse(runOnArrival)

        // Delayed older navigating heartbeat must be rejected and keep service stopped.
        val lateHeartbeat = poseTick("s-10", 9).copy(state = SessionState.NAVIGATING, routeRevision = 2)
        val (lateCue, runOnLateHeartbeat, shouldRequestSync) = applyNavTickAndShouldRunService(store, lateHeartbeat, fromLiveMessage = true)
        assertNull(lateCue)
        assertFalse(runOnLateHeartbeat)
        assertFalse(shouldRequestSync)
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

    @Test
    fun localScreenModeSurvivesDelayedPersistedLoadAndIncomingPackets() {
        val store = WatchSidecarStore(monotonicClockMs = { 1_000L })
        store.setScreenMode(WatchScreenMode.WATCH_DECIDES)

        // A delayed initial DataStore load carrying true must not revert the user's toggle.
        store.applyPersistedSettings(
            settings = SettingsPayload(themeId = ThemeId.VOLTAGE, timestampMs = 1L),
            themeTokens = null,
            screenMode = WatchScreenMode.ALWAYS_ON,
            notificationPrompted = false,
        )
        assertEquals(WatchScreenMode.WATCH_DECIDES, store.uiState.value.screenMode)

        store.onSettings(SettingsPayload(themeId = ThemeId.PHOSPHOR, timestampMs = 2L))
        assertEquals(WatchScreenMode.WATCH_DECIDES, store.uiState.value.screenMode)

        store.onNavTick(poseTick("s-keep", 1), fromLiveMessage = true)
        assertEquals(WatchScreenMode.WATCH_DECIDES, store.uiState.value.screenMode)

        store.onSyncSnapshot(
            SyncSnapshotPayload(
                session = SessionStatePayload(sessionId = "s-keep", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 3L),
                nav = poseTick("s-keep", 2),
                timestampMs = 3L,
            ),
        )
        assertEquals(WatchScreenMode.WATCH_DECIDES, store.uiState.value.screenMode)
    }

    @Test
    fun recoveryFromStaleOrDisconnectedTriggersSyncAndJumpsToLiveLocation() {
        var nowMs = 1_000L
        val store = WatchSidecarStore(monotonicClockMs = { nowMs })
        val firstResult = applyNavTickAndShouldRunService(store, poseTick("s-bt", 5), fromLiveMessage = true)
        assertFalse(firstResult.shouldRequestSync)
        assertEquals(13.0590, store.uiState.value.riderLatitude!!, 1e-6)

        // Simulate BT off > 15 s so the watch enters STALE with clearGuidance=true and DISCONNECTED.
        nowMs += SidecarConstants.CLEAR_GUIDANCE_THRESHOLD_MS + 1_000L
        store.evaluateFreshness()
        assertEquals(FreshnessState.STALE, store.uiState.value.freshness)
        assertTrue(store.uiState.value.clearGuidance)
        store.onPhoneReachabilityChanged(false)
        assertEquals(FreshnessState.DISCONNECTED, store.uiState.value.freshness)

        // First backlogged live tick after reconnect requests an authoritative SyncSnapshot.
        val backlogged = poseTick("s-bt", 6).copy(latitude = 13.0591, longitude = 80.2541)
        val recoverResult = applyNavTickAndShouldRunService(store, backlogged, fromLiveMessage = true)
        assertTrue(recoverResult.shouldRequestSync)
        assertEquals(FreshnessState.LIVE, store.uiState.value.freshness)

        // Authoritative SyncSnapshot jumps to live position and higher sequence number.
        val liveTick = poseTick("s-bt", 20).copy(latitude = 13.0604, longitude = 80.2575)
        store.onSyncSnapshot(
            SyncSnapshotPayload(
                session = SessionStatePayload(sessionId = "s-bt", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = nowMs),
                nav = liveTick,
                corridor = corridor("s-bt", 3),
                timestampMs = nowMs,
            ),
        )
        assertEquals(13.0604, store.uiState.value.riderLatitude!!, 1e-6)
        assertEquals(3L, store.uiState.value.corridor?.sequence)

        // Remaining older backlogged ticks in the queue are dropped.
        for (staleSeq in 7L..19L) {
            val dropped = store.onNavTickDetailed(
                poseTick("s-bt", staleSeq).copy(latitude = 13.0592, longitude = 80.2542),
                fromLiveMessage = true,
            )
            assertFalse(dropped.accepted)
            assertFalse(dropped.recoveredFromSignalLoss)
        }
        assertEquals(13.0604, store.uiState.value.riderLatitude!!, 1e-6)

        // Routine LIVE -> LIVE updates do not trigger REQUEST_SYNC.
        val nextLive = applyNavTickAndShouldRunService(
            store,
            poseTick("s-bt", 21).copy(latitude = 13.0605, longitude = 80.2576),
            fromLiveMessage = true,
        )
        assertFalse(nextLive.shouldRequestSync)
    }

    @Test
    fun dataSnapshotAfterSignalLossRequestsAuthoritativeSync() {
        var nowMs = 1_000L
        val store = WatchSidecarStore(monotonicClockMs = { nowMs })
        store.onNavTick(poseTick("s-snap", 1), fromLiveMessage = true)

        nowMs += SidecarConstants.CLEAR_GUIDANCE_THRESHOLD_MS + 500L
        store.evaluateFreshness()
        assertEquals(FreshnessState.STALE, store.uiState.value.freshness)

        val result = applyNavTickAndShouldRunService(
            store,
            poseTick("s-snap", 2).copy(latitude = 13.0595, longitude = 80.2545),
            fromLiveMessage = false,
        )
        assertTrue(result.shouldRequestSync)
    }

    @Test
    fun sameRevisionStaleSyncCannotResurrectArrivedSession() {
        val store = WatchSidecarStore(monotonicClockMs = { 10_000L })
        applyNavTickAndShouldRunService(
            store,
            poseTick("s-arr", 100).copy(routeRevision = 2, state = SessionState.NAVIGATING),
            fromLiveMessage = true,
        )
        val (_, runOnArrival, _) = applyNavTickAndShouldRunService(
            store,
            poseTick("s-arr", 101).copy(routeRevision = 2, state = SessionState.ARRIVED),
            fromLiveMessage = true,
        )
        assertFalse(runOnArrival)

        // Delayed sync created before arrival carries same revision and older sequence number.
        val (_, runAfterStaleSync) = applySyncSnapshotAndShouldRunService(
            store,
            SyncSnapshotPayload(
                session = SessionStatePayload(sessionId = "s-arr", routeRevision = 2, state = SessionState.NAVIGATING, timestampMs = 9L),
                nav = poseTick("s-arr", 100).copy(routeRevision = 2, state = SessionState.NAVIGATING),
                timestampMs = 9L,
            ),
        )
        assertFalse(runAfterStaleSync)
        assertEquals(SessionState.ARRIVED, store.uiState.value.sessionState)
        assertFalse(shouldKeepScreenOn(store.uiState.value, isAmbient = false))

        // Unsequenced same-revision active session or sync without nav cannot resurrect ARRIVED either.
        val (_, runAfterNavlessSync) = applySyncSnapshotAndShouldRunService(
            store,
            SyncSnapshotPayload(
                session = SessionStatePayload(sessionId = "s-arr", routeRevision = 2, state = SessionState.NAVIGATING, timestampMs = 11L),
                nav = null,
                timestampMs = 11L,
            ),
        )
        assertFalse(runAfterNavlessSync)
        assertEquals(SessionState.ARRIVED, store.uiState.value.sessionState)
        assertFalse(
            applySessionAndShouldRunService(
                store,
                SessionStatePayload(sessionId = "s-arr", routeRevision = 2, state = SessionState.NAVIGATING, timestampMs = 12L),
            ),
        )
        assertEquals(SessionState.ARRIVED, store.uiState.value.sessionState)

        // Same-revision transition to IDLE and higher-revision reroute still work.
        store.onSessionState(SessionStatePayload(sessionId = "s-arr", routeRevision = 2, state = SessionState.IDLE, timestampMs = 13L))
        assertEquals(SessionState.IDLE, store.uiState.value.sessionState)
        store.onSessionState(SessionStatePayload(sessionId = "s-arr", routeRevision = 3, state = SessionState.NAVIGATING, timestampMs = 14L))
        assertEquals(SessionState.NAVIGATING, store.uiState.value.sessionState)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun failedReconnectSyncRetriesWithoutAnotherDegradedTransition() = runTest {
        var nowMs = 10_000L
        var sendCount = 0
        val results = ArrayDeque(listOf(false, true, true, true))
        val coordinator = WatchSyncRecoveryCoordinator(
            scope = this,
            sendSync = {
                sendCount += 1
                results.removeFirstOrNull() ?: false
            },
            monotonicClockMs = { nowMs },
            cooldownMs = 3_000L,
            retryDelayMs = 1_500L,
            maxRetries = 2,
        )

        // Initial reconnect request fails, then a delayed tick arrives inside cooldown with no new degraded edge later.
        coordinator.markRecoveryNeededAndRequest()
        runCurrent()
        assertEquals(1, sendCount)

        nowMs += 500L
        coordinator.markRecoveryNeededAndRequest()
        runCurrent()
        assertEquals(1, sendCount)

        // Trailing retry fires automatically after retryDelayMs without another degraded transition.
        advanceTimeBy(1_499L)
        runCurrent()
        assertEquals(1, sendCount)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, sendCount)

        // Once snapshot arrives, pending retries are cancelled.
        coordinator.onSyncSnapshotReceived()
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(2, sendCount)

        // Unanswered recovery stops at maxRetries.
        var failCount = 0
        val bounded = WatchSyncRecoveryCoordinator(
            scope = this,
            sendSync = {
                failCount += 1
                false
            },
            monotonicClockMs = { nowMs },
            cooldownMs = 3_000L,
            retryDelayMs = 1_500L,
            maxRetries = 2,
        )
        bounded.markRecoveryNeededAndRequest()
        runCurrent()
        assertEquals(1, failCount)
        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(3, failCount)

        // Session termination cancels scheduled retries.
        var cancelCount = 0
        val cancelling = WatchSyncRecoveryCoordinator(
            scope = this,
            sendSync = {
                cancelCount += 1
                false
            },
            monotonicClockMs = { nowMs },
            cooldownMs = 3_000L,
            retryDelayMs = 1_500L,
            maxRetries = 3,
        )
        cancelling.markRecoveryNeededAndRequest()
        runCurrent()
        assertEquals(1, cancelCount)
        cancelling.onSessionEnded()
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1, cancelCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun serviceStartupAndCapabilityRecoveryIssueOnlyOneSync() = runTest {
        var nowMs = 10_000L
        var sendCount = 0
        val coordinator = WatchSyncRecoveryCoordinator(
            scope = this,
            sendSync = {
                sendCount += 1
                true
            },
            monotonicClockMs = { nowMs },
            cooldownMs = 3_000L,
            retryDelayMs = 1_500L,
            maxRetries = 3,
        )

        coordinator.markRecoveryNeededAndRequest()
        coordinator.requestStartupSync()
        coordinator.requestStartupSync()
        runCurrent()
        assertEquals(1, sendCount)
        coordinator.onSyncSnapshotReceived()

        // After cooldown expires and no send is in flight, a subsequent startup sync is allowed.
        nowMs += 3_000L
        coordinator.requestStartupSync()
        runCurrent()
        assertEquals(2, sendCount)

        assertFalse(shouldRequestSyncOnPhoneReachable(WatchHudUiState(sessionState = SessionState.NAVIGATING, isPhoneReachable = false), isReachable = false))
        assertTrue(shouldRequestSyncOnPhoneReachable(WatchHudUiState(sessionState = SessionState.NAVIGATING, isPhoneReachable = false), isReachable = true))
        assertTrue(shouldRequestSyncOnPhoneReachable(WatchHudUiState(sessionState = SessionState.NAVIGATING, isPhoneReachable = true, freshness = FreshnessState.STALE), isReachable = true))
        assertTrue(shouldRequestSyncOnPhoneReachable(WatchHudUiState(sessionState = SessionState.NAVIGATING, isPhoneReachable = true, clearGuidance = true), isReachable = true))
        assertFalse(shouldRequestSyncOnPhoneReachable(WatchHudUiState(sessionState = SessionState.NAVIGATING, isPhoneReachable = true, freshness = FreshnessState.LIVE), isReachable = true))
    }

    @Test
    fun idlePhoneReachableRequestsSingleSyncInsteadOfRecoveryRetries() {
        val idle = WatchHudUiState(sessionState = SessionState.IDLE, isPhoneReachable = false)
        assertFalse(shouldRequestSyncOnPhoneReachable(idle, isReachable = true))
        assertTrue(shouldRequestIdleSyncOnPhoneReachable(idle, isReachable = true))
        assertFalse(shouldRequestIdleSyncOnPhoneReachable(idle, isReachable = false))
        assertFalse(shouldRequestIdleSyncOnPhoneReachable(WatchHudUiState(sessionState = SessionState.NAVIGATING), isReachable = true))
    }

    @Test
    fun terminalSessionDataItemBeforeTerminalTickBlocksDelayedActiveNav() {
        val store = WatchSidecarStore(monotonicClockMs = { 10_000L })
        applyNavTickAndShouldRunService(store, poseTick("s-term", 100), fromLiveMessage = true)
        // Unsequenced ARRIVED session DataItem lands before the terminal NAV tick.
        assertFalse(
            applySessionAndShouldRunService(
                store,
                SessionStatePayload(sessionId = "s-term", routeRevision = 1, state = SessionState.ARRIVED, timestampMs = 11L),
            ),
        )

        val (_, runAfterSync) = applySyncSnapshotAndShouldRunService(
            store,
            SyncSnapshotPayload(
                session = SessionStatePayload(sessionId = "s-term", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 10L),
                nav = poseTick("s-term", 101),
                corridor = corridor("s-term", 5),
                timestampMs = 10L,
            ),
        )
        assertFalse(runAfterSync)
        assertEquals(SessionState.ARRIVED, store.uiState.value.sessionState)
        assertNull(store.uiState.value.corridor)

        val delayedLive = applyNavTickAndShouldRunService(store, poseTick("s-term", 102), fromLiveMessage = true)
        assertFalse(delayedLive.shouldRunService)
        assertEquals(SessionState.ARRIVED, store.uiState.value.sessionState)

        // A reroute on a higher revision still starts guidance again.
        val reroute = applyNavTickAndShouldRunService(store, poseTick("s-term", 103).copy(routeRevision = 2), fromLiveMessage = true)
        assertTrue(reroute.shouldRunService)
        assertEquals(SessionState.NAVIGATING, store.uiState.value.sessionState)
    }

    @Test
    fun overtakenSyncSnapshotStillAppliesRouteAndCorridor() {
        val store = WatchSidecarStore(monotonicClockMs = { 10_000L })
        store.onSessionState(SessionStatePayload(sessionId = "s-ov", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 1L))
        store.onNavTick(poseTick("s-ov", 6).copy(latitude = 13.0600), fromLiveMessage = true)

        store.onSyncSnapshot(
            SyncSnapshotPayload(
                session = SessionStatePayload(sessionId = "s-ov", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 2L),
                route = route("s-ov", 1),
                nav = poseTick("s-ov", 5),
                corridor = corridor("s-ov", 2),
                timestampMs = 2L,
            ),
        )
        assertNotNull(store.uiState.value.route)
        assertEquals(2L, store.uiState.value.corridor?.sequence)
        assertEquals(13.0600, store.uiState.value.riderLatitude!!, 1e-6)
        assertEquals(SessionState.NAVIGATING, store.uiState.value.sessionState)
    }

    @Test
    fun overtakenSyncCannotReplaceNewerRerouteGeometry() {
        val store = WatchSidecarStore(monotonicClockMs = { 10_000L })
        store.onSessionState(SessionStatePayload(sessionId = "s-rr", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 1L))
        store.onNavTick(poseTick("s-rr", 6), fromLiveMessage = true)
        // Reroute geometry lands ahead of its session state and first NAV tick.
        store.onRouteMetadata(route("s-rr", 2))
        assertEquals(2, store.uiState.value.route?.revision)

        store.onSyncSnapshot(
            SyncSnapshotPayload(
                session = SessionStatePayload(sessionId = "s-rr", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 2L),
                route = route("s-rr", 1),
                nav = poseTick("s-rr", 5),
                timestampMs = 2L,
            ),
        )
        assertEquals(2, store.uiState.value.route?.revision)
    }

    @Test
    fun navGapFromPreviousRideDoesNotTriggerRecoveryOnNewSession() {
        var nowMs = 1_000L
        val store = WatchSidecarStore(monotonicClockMs = { nowMs })
        store.onNavTick(poseTick("s-a", 1), fromLiveMessage = true)
        store.onSessionState(SessionStatePayload(sessionId = "s-a", routeRevision = 1, state = SessionState.IDLE, timestampMs = 2L))

        nowMs += SidecarConstants.DELAYED_THRESHOLD_MS + 5_000L
        store.onSessionState(SessionStatePayload(sessionId = "s-b", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 3L))
        assertFalse(applyNavTickAndShouldRunService(store, poseTick("s-b", 1), fromLiveMessage = true).shouldRequestSync)
    }

    @Test
    fun sessionDataItemDuringSignalLossStillTriggersRecoverySync() {
        var nowMs = 1_000L
        val store = WatchSidecarStore(monotonicClockMs = { nowMs })
        store.onNavTick(poseTick("s-gap", 1), fromLiveMessage = true)

        nowMs += SidecarConstants.CLEAR_GUIDANCE_THRESHOLD_MS + 500L
        store.evaluateFreshness()
        assertTrue(store.uiState.value.clearGuidance)
        // A session DataItem refreshes packet age without carrying a pose.
        store.onSessionState(SessionStatePayload(sessionId = "s-gap", routeRevision = 1, state = SessionState.OFF_ROUTE, timestampMs = 2L))
        assertFalse(store.uiState.value.clearGuidance)
        assertTrue(applyNavTickAndShouldRunService(store, poseTick("s-gap", 2), fromLiveMessage = true).shouldRequestSync)

        // Same gap without any freshness evaluation in between.
        nowMs += SidecarConstants.DELAYED_THRESHOLD_MS + 500L
        assertTrue(applyNavTickAndShouldRunService(store, poseTick("s-gap", 3), fromLiveMessage = true).shouldRequestSync)
        nowMs += 1_000L
        assertFalse(applyNavTickAndShouldRunService(store, poseTick("s-gap", 4), fromLiveMessage = true).shouldRequestSync)
    }

    @Test
    fun freeRoamSessionDrawsRadarWithoutRouteAndSyncsWatchPrefs() {
        val store = WatchSidecarStore(monotonicClockMs = { 10_000L })
        store.onSettings(SettingsPayload(freeRoamMap = true, hapticsEnabled = true, unitSystem = UnitSystem.METRIC, timestampMs = 1L))
        assertTrue(store.uiState.value.freeRoamMap)

        store.applyLocalPrefs(unitSystem = UnitSystem.IMPERIAL, hapticsEnabled = false, mirrorHazards = false, freeRoamMap = true)
        assertEquals(UnitSystem.IMPERIAL, store.uiState.value.unitSystem)
        assertFalse(store.uiState.value.hapticsEnabled)
        assertFalse(store.uiState.value.mirrorHazards)

        store.onSessionState(SessionStatePayload(sessionId = "s-fr", routeRevision = 1, state = SessionState.FREE_ROAM, timestampMs = 2L))
        store.onCorridor(
            CorridorPayload(
                sessionId = "s-fr",
                corridorSequence = 1L,
                originLatitude = 13.0580,
                originLongitude = 80.2540,
                roads = listOf(CorridorLine(CorridorRoadClass.MAJOR, SidecarGeometry.encodeMeters(intArrayOf(0, 0), intArrayOf(-100, 100)))),
                timestampMs = 3L,
            ),
        )
        val cue = store.onNavTick(
            NavTickPayload(
                sessionId = "s-fr",
                routeRevision = 1,
                sequenceNumber = 1,
                timestampMs = 4L,
                state = SessionState.FREE_ROAM,
                latitude = 13.0580,
                longitude = 80.2540,
                headingDeg = 90,
                speedKmh = 42,
                maneuverId = "m-ignored",
                hapticCue = HapticCueStage.IMMINENT,
            ),
            fromLiveMessage = true,
        )
        assertNull(cue)
        assertEquals(SessionState.FREE_ROAM, store.uiState.value.sessionState)
        assertTrue(store.uiState.value.canDrawRadar)
        assertEquals(OngoingStatusSpec.Fixed(R.string.ongoing_free_roam_map), WatchNavigationService.ongoingStatusSpec(store.uiState.value))
    }

    private fun riding(sid: String, seq: Long, state: SessionState = SessionState.NAVIGATING) =
        NavTickPayload(sessionId = sid, routeRevision = 1, sequenceNumber = seq, timestampMs = seq, state = state)

    private fun riders(sid: String, seq: Long, vararg marks: String) =
        RidersPayload(sessionId = sid, sequenceNumber = seq, riders = marks.mapIndexed { i, mark -> WatchRider(i, 13.0, 80.0, mark, headingDeg = 90) })

    @Test
    fun theOthersAreThereAsLongAsThePhoneRepeatsThem() {
        var nowMs = 1_000L
        val store = WatchSidecarStore(monotonicClockMs = { nowMs })
        fun marks() = store.uiState.value.riders.map { it.mark }
        store.onRiders(riders("s-1", 1, "J"))
        assertEquals("no ride yet", emptyList<String>(), marks())
        store.onNavTick(riding("s-1", 1), fromLiveMessage = true)
        store.onRiders(riders("s-1", 2, "J", "A"))
        assertEquals(listOf("J", "A"), marks())
        store.onRiders(riders("s-1", 1, "X"))
        store.onRiders(riders("s-0", 9, "X"))
        assertEquals("late, and of another ride", listOf("J", "A"), marks())

        // Ticks go on, so only their own age says that they are old.
        nowMs += 2 * SidecarConstants.HEARTBEAT_INTERVAL_MS + 200
        store.evaluateFreshness()
        assertFalse("one message was lost", store.uiState.value.riders.any { it.isOld })
        nowMs += 800
        store.onNavTick(riding("s-1", 2), fromLiveMessage = true)
        assertTrue(store.uiState.value.riders.all { it.isOld && it.headingDeg == null })
        store.onRiders(riders("s-1", 3, "J", "A"))
        assertFalse(store.uiState.value.riders.any { it.isOld })
        nowMs += 7_001
        store.evaluateFreshness()
        assertEquals(emptyList<String>(), marks())
        assertEquals("no place is kept", emptyList<WatchRider>(), store.lastRiders?.riders)
        store.onRiders(riders("s-1", 4, "J"))
        assertEquals(listOf("J"), marks())
        store.onRiders(riders("s-1", 5))
        assertEquals("the phone says that there is nobody", emptyList<String>(), marks())
    }

    @Test
    fun theOthersGoWithTheRide() {
        for (next in listOf(riding("s-1", 2, SessionState.IDLE), riding("s-1", 2, SessionState.ARRIVED))) {
            val store = WatchSidecarStore(monotonicClockMs = { 1_000L })
            store.onNavTick(riding("s-1", 1), fromLiveMessage = true)
            store.onRiders(riders("s-1", 1, "J"))
            store.onNavTick(next, fromLiveMessage = true)
            assertEquals(next.state.name, 0, store.uiState.value.riders.size)
            store.onRiders(riders("s-1", 2, "J"))
            assertEquals(0, store.uiState.value.riders.size)
        }
        val store = WatchSidecarStore(monotonicClockMs = { 1_000L })
        store.onNavTick(riding("s-1", 1), fromLiveMessage = true)
        store.onRiders(riders("s-1", 50, "J"))
        store.onSessionState(SessionStatePayload(sessionId = "s-2", routeRevision = 1, state = SessionState.NAVIGATING, timestampMs = 2L))
        assertEquals("a new ride", 0, store.uiState.value.riders.size)
        store.onRiders(riders("s-2", 1, "J"))
        assertEquals("it counts from the start again", 1, store.uiState.value.riders.size)
    }
}
