package com.radr.app.presentation

import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.compose.foundation.AmbientMode
import com.radr.app.presentation.radar.RadarPose
import com.radr.app.sidecar.OngoingStatusSnapshot
import com.radr.app.sidecar.OngoingStatusThrottler
import com.radr.app.sidecar.StartCommandDecision
import com.radr.app.sidecar.WatchHudUiState
import com.radr.app.sidecar.WatchNavigationService
import com.radr.app.sidecar.WatchScreenMode
import com.radr.app.sidecar.WatchServiceDegradedReason
import com.radr.core.protocol.FreshnessState
import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.UnitSystem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchAmbientAndOngoingTest {

    @Test
    fun forkAndMergeLabelsNameTheSide() {
        assertEquals("KEEP L", HudFormatters.maneuverLabel(ManeuverType.FORK, ManeuverModifier.SLIGHT_LEFT, SessionState.NAVIGATING))
        assertEquals("KEEP R", HudFormatters.maneuverLabel(ManeuverType.FORK, ManeuverModifier.SLIGHT_RIGHT, SessionState.NAVIGATING))
        assertEquals("MERGE L", HudFormatters.maneuverLabel(ManeuverType.MERGE, ManeuverModifier.SLIGHT_LEFT, SessionState.NAVIGATING))
        assertEquals("MERGE", HudFormatters.maneuverLabel(ManeuverType.MERGE, ManeuverModifier.STRAIGHT, SessionState.NAVIGATING))
        assertEquals("DEST", HudFormatters.maneuverLabel(ManeuverType.ARRIVE, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals("STOP", HudFormatters.maneuverLabel(ManeuverType.ARRIVE, ManeuverModifier.NONE, SessionState.NAVIGATING, isStop = true))
        assertEquals("ARRIVED", HudFormatters.maneuverLabel(ManeuverType.ARRIVE, ManeuverModifier.NONE, SessionState.ARRIVED, isStop = true))
        assertEquals("FORK", HudFormatters.maneuverLabel(ManeuverType.FORK, ManeuverModifier.NONE, SessionState.NAVIGATING))
    }

    @Test
    fun platformAmbientModeManagerRequiresApi36AndWearSdkAmbientManager() {
        assertFalse(usePlatformAmbientModeManager(30, hasPlatformAmbientManager = true))
        assertFalse(usePlatformAmbientModeManager(33, hasPlatformAmbientManager = true))
        assertFalse(usePlatformAmbientModeManager(34, hasPlatformAmbientManager = true))
        assertFalse(usePlatformAmbientModeManager(35, hasPlatformAmbientManager = true))
        assertTrue(usePlatformAmbientModeManager(36, hasPlatformAmbientManager = true))
        assertFalse(usePlatformAmbientModeManager(36, hasPlatformAmbientManager = false))
        assertTrue(usePlatformAmbientModeManager(37, hasPlatformAmbientManager = true))
    }

    @Test
    fun keepScreenOnAppliesOnlyDuringActiveInteractiveRides() {
        assertTrue(shouldKeepScreenOn(WatchHudUiState(sessionState = SessionState.NAVIGATING, screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = false))
        assertTrue(shouldKeepScreenOn(WatchHudUiState(sessionState = SessionState.OFF_ROUTE, screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = false))
        assertFalse(shouldKeepScreenOn(WatchHudUiState(sessionState = SessionState.IDLE, screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = false))
        assertFalse(shouldKeepScreenOn(WatchHudUiState(sessionState = SessionState.ARRIVED, screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = false))
        assertFalse(shouldKeepScreenOn(WatchHudUiState(sessionState = SessionState.NAVIGATING, screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = true))
        assertFalse(shouldKeepScreenOn(WatchHudUiState(sessionState = SessionState.NAVIGATING, screenMode = WatchScreenMode.WATCH_DECIDES), isAmbient = false))
        assertFalse(shouldKeepScreenOn(WatchHudUiState(sessionState = SessionState.NAVIGATING, screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = false, isResumed = false))
    }

    @Test
    fun keepScreenOnControllerClearsOnIdleArrivedToggleOffAndAmbient() {
        var added = 0
        var cleared = 0
        var windowFlagOn = false
        val controller = WatchKeepScreenOnController(
            addFlag = {
                added += 1
                windowFlagOn = true
            },
            clearFlag = {
                cleared += 1
                windowFlagOn = false
            },
        )

        // 3.2: cold start IDLE clears immediately without adding FLAG_KEEP_SCREEN_ON.
        controller.update(shouldKeepScreenOn(WatchHudUiState(sessionState = SessionState.IDLE, screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = false, isResumed = true))
        assertFalse(windowFlagOn)
        assertEquals(0, added)
        assertEquals(1, cleared)

        // 3.1: entering NAVIGATING adds the flag once across repeated active updates.
        val activeState = WatchHudUiState(sessionState = SessionState.NAVIGATING, screenMode = WatchScreenMode.ALWAYS_ON)
        controller.update(shouldKeepScreenOn(activeState, isAmbient = false, isResumed = true))
        controller.update(shouldKeepScreenOn(activeState, isAmbient = false, isResumed = true))
        assertTrue(windowFlagOn)
        assertEquals(1, added)
        assertEquals(1, cleared)

        // 3.2: transitioning NAVIGATING -> IDLE clears the flag immediately.
        controller.update(shouldKeepScreenOn(WatchHudUiState(sessionState = SessionState.IDLE, screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = false, isResumed = true))
        assertFalse(windowFlagOn)
        assertEquals(2, cleared)

        // 3.2: transitioning NAVIGATING -> ARRIVED clears the flag immediately.
        controller.update(shouldKeepScreenOn(activeState, isAmbient = false, isResumed = true))
        assertTrue(windowFlagOn)
        controller.update(shouldKeepScreenOn(WatchHudUiState(sessionState = SessionState.ARRIVED, screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = false, isResumed = true))
        assertFalse(windowFlagOn)
        assertEquals(3, cleared)

        // 3.3: leaving Always on clears immediately; toggling back ON re-adds.
        controller.update(shouldKeepScreenOn(activeState, isAmbient = false, isResumed = true))
        assertTrue(windowFlagOn)
        val toggleOffState = activeState.copy(screenMode = WatchScreenMode.WATCH_DECIDES)
        controller.update(shouldKeepScreenOn(toggleOffState, isAmbient = false, isResumed = true))
        assertFalse(windowFlagOn)
        assertEquals(4, cleared)
        controller.update(shouldKeepScreenOn(toggleOffState.copy(screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = false, isResumed = true))
        assertTrue(windowFlagOn)

        // 3.4: ambient mode and pause clear immediately; exit ambient restores only when active and enabled.
        controller.update(shouldKeepScreenOn(activeState, isAmbient = true, isResumed = true))
        assertFalse(windowFlagOn)
        controller.update(shouldKeepScreenOn(activeState, isAmbient = false, isResumed = true))
        assertTrue(windowFlagOn)
        controller.clear()
        assertFalse(windowFlagOn)
        controller.update(shouldKeepScreenOn(activeState, isAmbient = false, isResumed = false))
        assertFalse(windowFlagOn)
        controller.update(shouldKeepScreenOn(toggleOffState, isAmbient = false, isResumed = true))
        assertFalse(windowFlagOn)
        controller.update(shouldKeepScreenOn(WatchHudUiState(sessionState = SessionState.IDLE, screenMode = WatchScreenMode.ALWAYS_ON), isAmbient = false, isResumed = true))
        assertFalse(windowFlagOn)
    }

    @Test
    fun shouldSnapPoseSnapsOnAmbientAndLargeReconnectJumps() {
        val origin = RadarPose(x = 0f, y = 0f, headingDeg = 0f)
        assertFalse(shouldSnapPose(origin, RadarPose(x = 30f, y = 40f, headingDeg = 10f), isAmbient = false))
        assertFalse(shouldSnapPose(origin, RadarPose(x = 79f, y = 0f, headingDeg = 10f), isAmbient = false))
        assertTrue(shouldSnapPose(origin, RadarPose(x = POSE_SNAP_DISTANCE_M, y = 0f, headingDeg = 10f), isAmbient = false))
        assertTrue(shouldSnapPose(origin, RadarPose(x = 60f, y = 80f, headingDeg = 10f), isAmbient = false))
        assertTrue(shouldSnapPose(origin, RadarPose(x = 1f, y = 1f, headingDeg = 10f), isAmbient = true))
    }

    @Test
    fun pauseResumeWithoutIntermediateCompositionRestoresWindowFlag() {
        var added = 0
        var cleared = 0
        var windowFlagOn = false
        val controller = WatchKeepScreenOnController(
            addFlag = {
                added += 1
                windowFlagOn = true
            },
            clearFlag = {
                cleared += 1
                windowFlagOn = false
            },
        )
        val activeState = WatchHudUiState(sessionState = SessionState.NAVIGATING, screenMode = WatchScreenMode.ALWAYS_ON)
        val initialKey = keepScreenOnSyncKey(
            active = shouldKeepScreenOn(activeState, isAmbient = false, isResumed = true),
            resumeGeneration = 1,
        )
        controller.update(initialKey.active)
        assertTrue(windowFlagOn)
        assertEquals(1, added)

        // Rapid onPause + onResume clears the flag synchronously while the next composed active flag stays true.
        controller.clear()
        assertFalse(windowFlagOn)
        assertEquals(1, cleared)

        val resumedKey = keepScreenOnSyncKey(
            active = shouldKeepScreenOn(activeState, isAmbient = false, isResumed = true),
            resumeGeneration = 2,
        )
        assertTrue(resumedKey != initialKey)
        // Reconciling via SideEffect re-applies the flag even with no intermediate update(false).
        controller.update(resumedKey.active)
        assertTrue(windowFlagOn)
        assertEquals(2, added)
    }

    @Test
    fun notificationPromptAndSettingsRoutingRespectApiGrantSessionAndRationale() {
        assertFalse(shouldAutoPromptNotifications(sdkInt = 32, granted = false, alreadyPrompted = false, isActiveSession = false))
        assertFalse(shouldAutoPromptNotifications(sdkInt = 33, granted = true, alreadyPrompted = false, isActiveSession = false))
        assertFalse(shouldAutoPromptNotifications(sdkInt = 33, granted = false, alreadyPrompted = true, isActiveSession = false))
        assertFalse(shouldAutoPromptNotifications(sdkInt = 33, granted = false, alreadyPrompted = false, isActiveSession = true))
        assertTrue(shouldAutoPromptNotifications(sdkInt = 33, granted = false, alreadyPrompted = false, isActiveSession = false))

        assertFalse(shouldOpenNotificationSettings(sdkInt = 32, granted = false, alreadyPrompted = true, shouldShowRationale = false))
        assertFalse(shouldOpenNotificationSettings(sdkInt = 33, granted = true, alreadyPrompted = true, shouldShowRationale = false))
        assertFalse(shouldOpenNotificationSettings(sdkInt = 33, granted = false, alreadyPrompted = false, shouldShowRationale = false))
        assertFalse(shouldOpenNotificationSettings(sdkInt = 33, granted = false, alreadyPrompted = true, shouldShowRationale = true))
        assertTrue(shouldOpenNotificationSettings(sdkInt = 33, granted = false, alreadyPrompted = true, shouldShowRationale = false))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun legacyAmbientModeManagerTracksModeAndOneShotTicks() = runTest {
        val manager = LegacyAmbientModeManager()
        assertEquals(AmbientMode.Interactive, manager.currentAmbientMode)

        manager.callback.onEnterAmbient(
            AmbientLifecycleObserver.AmbientDetails(
                burnInProtectionRequired = true,
                deviceHasLowBitAmbient = true,
            ),
        )
        assertEquals(AmbientMode.Ambient(isBurnInProtectionRequired = true, isLowBitAmbientSupported = true), manager.currentAmbientMode)

        var tickCount = 0
        val waitingTick = async { manager.withAmbientTick { tickCount++ } }
        var cancelledTickCalled = false
        val cancelledTick = launch { manager.withAmbientTick { cancelledTickCalled = true } }
        runCurrent()

        assertFalse(waitingTick.isCompleted)
        cancelledTick.cancel()
        runCurrent()

        manager.callback.onUpdateAmbient()
        waitingTick.await()
        assertEquals(1, tickCount)
        assertFalse(cancelledTickCalled)

        // One-shot callbacks are cleared on delivery, so a second tick must not re-fire the first.
        manager.callback.onUpdateAmbient()
        assertEquals(1, tickCount)

        manager.callback.onExitAmbient()
        assertEquals(AmbientMode.Interactive, manager.currentAmbientMode)
    }

    @Test
    fun ongoingStatusTextReflectsManeuverUnitsAndAlerts() {
        assertEquals("Radr HUD active", WatchNavigationService.ongoingStatusText(WatchHudUiState()))
        assertEquals(
            "RIGHT 150 m",
            WatchNavigationService.ongoingStatusText(
                WatchHudUiState(
                    sessionState = SessionState.NAVIGATING,
                    maneuverType = ManeuverType.TURN_RIGHT,
                    distanceToManeuverMeters = 150,
                    unitSystem = UnitSystem.METRIC,
                ),
            ),
        )
        assertEquals(
            "LEFT 328 ft",
            WatchNavigationService.ongoingStatusText(
                WatchHudUiState(
                    sessionState = SessionState.NAVIGATING,
                    maneuverType = ManeuverType.TURN_LEFT,
                    distanceToManeuverMeters = 100,
                    unitSystem = UnitSystem.IMPERIAL,
                ),
            ),
        )
        assertEquals(
            "Off route",
            WatchNavigationService.ongoingStatusText(
                WatchHudUiState(sessionState = SessionState.OFF_ROUTE, distanceToManeuverMeters = 150),
            ),
        )
        assertEquals(
            "Rerouting",
            WatchNavigationService.ongoingStatusText(
                WatchHudUiState(sessionState = SessionState.REROUTING, distanceToManeuverMeters = 150),
            ),
        )
        assertEquals(
            "GPS lost",
            WatchNavigationService.ongoingStatusText(
                WatchHudUiState(
                    sessionState = SessionState.NAVIGATING,
                    freshness = FreshnessState.GPS_UNAVAILABLE,
                    distanceToManeuverMeters = 150,
                ),
            ),
        )
        assertEquals(
            "Reconnecting...",
            WatchNavigationService.ongoingStatusText(
                WatchHudUiState(
                    sessionState = SessionState.NAVIGATING,
                    clearGuidance = true,
                    distanceToManeuverMeters = 150,
                ),
            ),
        )
        assertEquals(
            "Reconnecting...",
            WatchNavigationService.ongoingStatusText(
                WatchHudUiState(
                    sessionState = SessionState.NAVIGATING,
                    showReconnectingBanner = true,
                    distanceToManeuverMeters = 150,
                ),
            ),
        )
        assertEquals(
            "Reconnecting...",
            WatchNavigationService.ongoingStatusText(
                WatchHudUiState(
                    sessionState = SessionState.NAVIGATING,
                    freshness = FreshnessState.DISCONNECTED,
                    distanceToManeuverMeters = 150,
                ),
            ),
        )
        assertEquals(
            "Reconnecting...",
            WatchNavigationService.ongoingStatusText(
                WatchHudUiState(
                    sessionState = SessionState.NAVIGATING,
                    freshness = FreshnessState.STALE,
                    distanceToManeuverMeters = 150,
                ),
            ),
        )
    }

    @Test
    fun startCommandDecisionStopsUninitializedRefreshAndStop() {
        assertEquals(
            StartCommandDecision.STOP_UNINITIALIZED,
            WatchNavigationService.resolveStartCommandAction(WatchNavigationService.ACTION_REFRESH, sessionInitialized = false),
        )
        assertEquals(
            StartCommandDecision.STOP_UNINITIALIZED,
            WatchNavigationService.resolveStartCommandAction(WatchNavigationService.ACTION_STOP, sessionInitialized = false),
        )
        assertEquals(
            StartCommandDecision.REFRESH_ONGOING,
            WatchNavigationService.resolveStartCommandAction(WatchNavigationService.ACTION_REFRESH, sessionInitialized = true),
        )
        assertEquals(
            StartCommandDecision.STOP_CLEANLY,
            WatchNavigationService.resolveStartCommandAction(WatchNavigationService.ACTION_STOP, sessionInitialized = true),
        )
        assertEquals(
            StartCommandDecision.INITIALIZE,
            WatchNavigationService.resolveStartCommandAction(WatchNavigationService.ACTION_START, sessionInitialized = false),
        )
        assertEquals(
            StartCommandDecision.NO_OP,
            WatchNavigationService.resolveStartCommandAction(WatchNavigationService.ACTION_START, sessionInitialized = true),
        )
    }

    @Test
    fun ongoingStatusThrottlerThrottlesRoutineTicksAndFlushesStructuralChanges() {
        val throttler = OngoingStatusThrottler(minRoutineIntervalMs = 5_000L)
        val start = OngoingStatusSnapshot(text = "RIGHT 200 m", structuralKey = "NAVIGATING|LIVE|false|false|TURN_RIGHT")
        throttler.recordPublished(start, nowElapsedMs = 1_000L)

        // Identical text is suppressed even after the interval expires.
        assertFalse(throttler.shouldPublish(start, nowElapsedMs = 10_000L))

        // Routine distance changes within 5 s are throttled.
        val routine1s = OngoingStatusSnapshot(text = "RIGHT 180 m", structuralKey = start.structuralKey)
        assertFalse(throttler.shouldPublish(routine1s, nowElapsedMs = 2_000L))
        assertFalse(throttler.shouldPublish(routine1s, nowElapsedMs = 5_999L))

        // After 5 s the routine distance update publishes.
        assertTrue(throttler.shouldPublish(routine1s, nowElapsedMs = 6_000L))

        // Maneuver or alert transitions publish immediately regardless of interval.
        val newManeuver = OngoingStatusSnapshot(text = "LEFT 150 m", structuralKey = "NAVIGATING|LIVE|false|false|TURN_LEFT")
        assertTrue(throttler.shouldPublish(newManeuver, nowElapsedMs = 6_500L))
        val reconnecting = OngoingStatusSnapshot(text = "Reconnecting...", structuralKey = "NAVIGATING|DISCONNECTED|true|true|TURN_LEFT")
        assertTrue(throttler.shouldPublish(reconnecting, nowElapsedMs = 6_600L))

        // Remaining delay tracks when a suppressed routine update should flush.
        val routineA = OngoingStatusSnapshot(text = "LEFT 140 m", structuralKey = "NAVIGATING|LIVE|false|false|TURN_LEFT|m-1")
        throttler.recordPublished(routineA, nowElapsedMs = 10_000L)
        val routineB = OngoingStatusSnapshot(text = "LEFT 120 m", structuralKey = routineA.structuralKey)
        assertFalse(throttler.shouldPublish(routineB, nowElapsedMs = 12_000L))
        assertEquals(3_000L, throttler.remainingDelayMs(routineB, nowElapsedMs = 12_000L))
        assertEquals(0L, throttler.remainingDelayMs(routineA, nowElapsedMs = 12_000L))
        assertEquals(0L, throttler.remainingDelayMs(routineB, nowElapsedMs = 15_000L))
    }

    @Test
    fun consecutiveSameDirectionManeuversWithDistinctIdsFlushImmediately() {
        val throttler = OngoingStatusThrottler(minRoutineIntervalMs = 5_000L)
        val firstTurn = WatchNavigationService.ongoingStatusSnapshot(
            WatchHudUiState(
                sessionState = SessionState.NAVIGATING,
                freshness = FreshnessState.LIVE,
                maneuverType = ManeuverType.TURN_RIGHT,
                maneuverId = "m-1",
                distanceToManeuverMeters = 20,
            ),
        )
        throttler.recordPublished(firstTurn, nowElapsedMs = 1_000L)

        val secondTurn = WatchNavigationService.ongoingStatusSnapshot(
            WatchHudUiState(
                sessionState = SessionState.NAVIGATING,
                freshness = FreshnessState.LIVE,
                maneuverType = ManeuverType.TURN_RIGHT,
                maneuverId = "m-2",
                distanceToManeuverMeters = 150,
            ),
        )
        assertTrue(throttler.shouldPublish(secondTurn, nowElapsedMs = 1_500L))
    }

    @Test
    fun backgroundAutoStartStopsWhileDegradedOrBlocked() {
        assertTrue(WatchNavigationService.shouldAutoStartFromBackground(isRunning = false, degradedReason = null, backgroundStartBlocked = false))
        assertFalse(WatchNavigationService.shouldAutoStartFromBackground(isRunning = true, degradedReason = null, backgroundStartBlocked = false))
        assertFalse(WatchNavigationService.shouldAutoStartFromBackground(isRunning = false, degradedReason = WatchServiceDegradedReason.FGS_TIMEOUT, backgroundStartBlocked = false))
        assertFalse(WatchNavigationService.shouldAutoStartFromBackground(isRunning = false, degradedReason = WatchServiceDegradedReason.BACKGROUND_START_BLOCKED, backgroundStartBlocked = false))
        assertFalse(WatchNavigationService.shouldAutoStartFromBackground(isRunning = false, degradedReason = null, backgroundStartBlocked = true))
    }

    @Test
    fun statusForShowsPausedBannerAfterFgsTimeoutAndBlockedStart() {
        val timeoutStatus = statusFor(
            WatchHudUiState(
                sessionState = SessionState.NAVIGATING,
                freshness = FreshnessState.LIVE,
                serviceDegradedReason = WatchServiceDegradedReason.FGS_TIMEOUT,
            ),
        )
        assertEquals("HUD paused - tap to resume", timeoutStatus?.first)

        val blockedStatus = statusFor(
            WatchHudUiState(
                sessionState = SessionState.NAVIGATING,
                freshness = FreshnessState.LIVE,
                serviceDegradedReason = WatchServiceDegradedReason.BACKGROUND_START_BLOCKED,
            ),
        )
        assertEquals("HUD paused - tap to resume", blockedStatus?.first)
    }
}
