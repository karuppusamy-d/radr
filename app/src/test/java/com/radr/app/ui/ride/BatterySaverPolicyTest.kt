package com.radr.app.ui.ride

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.radr.app.data.settings.BatterySaverDelay
import com.radr.app.data.settings.BatterySaverLayout
import com.radr.app.data.settings.DEFAULT_MAP_OVERLAYS
import com.radr.app.data.settings.MapBaseStyle
import com.radr.app.data.settings.MapRenderSpec
import com.radr.app.data.settings.RadrPreferencesRepository
import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.ThemeCatalog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

class BatterySaverPolicyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun tick(
        state: SessionState = SessionState.NAVIGATING,
        distanceMeters: Int? = 1_400,
        speedKmh: Int = 54,
        maneuver: ManeuverType = ManeuverType.TURN_LEFT,
        modifier: ManeuverModifier = ManeuverModifier.LEFT,
        maneuverId: String = "m-1",
    ) = NavTickPayload(
        sessionId = "s-1",
        routeRevision = 1,
        sequenceNumber = 1L,
        timestampMs = 1_000L,
        state = state,
        maneuverType = maneuver,
        maneuverModifier = modifier,
        maneuverId = maneuverId,
        distanceToManeuverMeters = distanceMeters,
        remainingDistanceMeters = 5_300,
        speedKmh = speedKmh,
        etaEpochSeconds = 1_700_000_000L,
        roadName = "General Hospital Road",
    )

    @Test
    fun `lead distance scales with speed and profile within bounds`() {
        assertEquals(180, BatterySaverPolicy.leadDistanceMeters(20, RiderProfile.MOTORCYCLE, ManeuverType.TURN_LEFT))
        assertEquals(210, BatterySaverPolicy.leadDistanceMeters(54, RiderProfile.MOTORCYCLE, ManeuverType.TURN_LEFT))
        assertEquals(450, BatterySaverPolicy.leadDistanceMeters(130, RiderProfile.MOTORCYCLE, ManeuverType.TURN_LEFT))
        assertEquals(100, BatterySaverPolicy.leadDistanceMeters(15, RiderProfile.BICYCLE, ManeuverType.TURN_LEFT))
        assertEquals(220, BatterySaverPolicy.leadDistanceMeters(80, RiderProfile.BICYCLE, ManeuverType.TURN_LEFT))
        assertEquals(200, BatterySaverPolicy.leadDistanceMeters(0, RiderProfile.MOTORCYCLE, ManeuverType.ARRIVE))
    }

    @Test
    fun `braking on approach stays bright and next maneuver dims immediately`() {
        val approachFast = tick(distanceMeters = 380, speedKmh = 100, maneuverId = "m-1")
        val toneFast = BatterySaverPolicy.resolveTone(approachFast, RiderProfile.MOTORCYCLE)
        assertEquals(BatterySaverTone.BRIGHT_TURN, toneFast)
        val latch = BatterySaverPolicy.nextLatch(true, approachFast, toneFast, RiderProfile.MOTORCYCLE, BrightTurnLatch())

        // Brief GPS loss on approach preserves the pre-turn latch so regaining GPS after braking stays bright.
        val gpsLost = tick(state = SessionState.GPS_UNAVAILABLE, distanceMeters = 320, speedKmh = 0, maneuverId = "m-1")
        val afterGpsLoss = BatterySaverPolicy.nextLatch(true, gpsLost, BatterySaverTone.WARN_GPS_LOST, RiderProfile.MOTORCYCLE, latch)
        assertEquals(latch, afterGpsLoss)

        // Braking from 100 km/h down to 55 km/h shrinks raw lead distance to 214 m, but the latch keeps the turn bright at 280 m.
        val braking = tick(distanceMeters = 280, speedKmh = 55, maneuverId = "m-1")
        assertEquals(BatterySaverTone.BRIGHT_TURN, BatterySaverPolicy.resolveTone(braking, RiderProfile.MOTORCYCLE, afterGpsLoss))

        // After passing the turn onto a new maneuver, distance 280 m at 55 km/h dims immediately without carrying the latch.
        val nextLeg = tick(distanceMeters = 280, speedKmh = 55, maneuverId = "m-2")
        assertEquals(BatterySaverTone.DIMMED, BatterySaverPolicy.resolveTone(nextLeg, RiderProfile.MOTORCYCLE, latch))
    }

    @Test
    fun `rerouting, gps loss, null distance and arrival pick expected tones`() {
        assertEquals(
            BatterySaverTone.ALERT_REROUTING,
            BatterySaverPolicy.resolveTone(tick(state = SessionState.REROUTING), RiderProfile.MOTORCYCLE),
        )
        assertEquals(
            BatterySaverTone.ALERT_REROUTING,
            BatterySaverPolicy.resolveTone(tick(state = SessionState.OFF_ROUTE), RiderProfile.MOTORCYCLE),
        )
        assertEquals(
            BatterySaverTone.WARN_GPS_LOST,
            BatterySaverPolicy.resolveTone(tick(state = SessionState.GPS_UNAVAILABLE), RiderProfile.MOTORCYCLE),
        )
        assertEquals(
            BatterySaverTone.BRIGHT_TURN,
            BatterySaverPolicy.resolveTone(tick(state = SessionState.ARRIVED, distanceMeters = 0), RiderProfile.MOTORCYCLE),
        )
        assertEquals(BatterySaverTone.DIMMED, BatterySaverPolicy.resolveTone(tick(distanceMeters = null), RiderProfile.MOTORCYCLE))
        assertEquals(BatterySaverTone.DIMMED, BatterySaverPolicy.resolveTone(null, RiderProfile.MOTORCYCLE))
    }

    @Test
    fun `brightness dims in idle state without brightening past darker manual settings`() {
        assertEquals(
            BatterySaverPolicy.DIM_SCREEN_BRIGHTNESS,
            BatterySaverPolicy.windowBrightness(active = true, tone = BatterySaverTone.DIMMED, systemBrightnessFraction = 0.7f),
            0.001f,
        )
        assertEquals(
            0.004f,
            BatterySaverPolicy.windowBrightness(active = true, tone = BatterySaverTone.DIMMED, systemBrightnessFraction = 0.004f),
            0.0001f,
        )
        assertEquals(
            0f,
            BatterySaverPolicy.windowBrightness(active = true, tone = BatterySaverTone.DIMMED, systemBrightnessFraction = 0f),
            0.0001f,
        )
        assertEquals(
            BatterySaverPolicy.SYSTEM_SCREEN_BRIGHTNESS,
            BatterySaverPolicy.windowBrightness(active = true, tone = BatterySaverTone.BRIGHT_TURN, systemBrightnessFraction = 0.03f),
            0.001f,
        )
        assertEquals(
            BatterySaverPolicy.SYSTEM_SCREEN_BRIGHTNESS,
            BatterySaverPolicy.windowBrightness(active = false, tone = BatterySaverTone.DIMMED, systemBrightnessFraction = 0.7f),
            0.001f,
        )
    }

    @Test
    fun `turn progress is present only for pre-turn bright and rerouting`() {
        assertNull(BatterySaverPolicy.turnProgress(tick(distanceMeters = 1_400), RiderProfile.MOTORCYCLE, BatterySaverTone.DIMMED))
        val near = BatterySaverPolicy.turnProgress(tick(distanceMeters = 80), RiderProfile.MOTORCYCLE, BatterySaverTone.BRIGHT_TURN)
        assertNotNull(near)
        assertTrue(near!! in 0.5f..0.8f)
        assertEquals(1f, BatterySaverPolicy.turnProgress(tick(state = SessionState.ARRIVED, distanceMeters = 0), RiderProfile.MOTORCYCLE, BatterySaverTone.BRIGHT_TURN)!!, 0.001f)
        assertNotNull(BatterySaverPolicy.turnProgress(tick(state = SessionState.REROUTING), RiderProfile.MOTORCYCLE, BatterySaverTone.ALERT_REROUTING))
    }

    @Test
    fun `burn-in pixel shift stays bounded and cycles deterministically`() {
        assertEquals(0f to 0f, BatterySaverPolicy.burnInOffsetDp(0))
        val seen = mutableSetOf<Pair<Float, Float>>()
        for (step in -5..20) {
            val (x, y) = BatterySaverPolicy.burnInOffsetDp(step)
            assertTrue("x=$x out of bounds", abs(x) <= 6f)
            assertTrue("y=$y out of bounds", abs(y) <= 6f)
            seen += x to y
        }
        assertTrue(seen.size >= 5)
    }

    @Test
    fun `wireframe map spec strips fills, buildings and overlays and honors hud accent`() {
        val base = MapRenderSpec(
            tokens = ThemeCatalog.DEFAULT_PHONE_LIGHT,
            overlays = DEFAULT_MAP_OVERLAYS,
            baseStyle = MapBaseStyle.DAY_CONTRAST,
            camera3d = true,
        )
        val dimSpec = BatterySaverPolicy.wireframeMapSpec(base, BatterySaverTone.DIMMED, hudAccentHex = "#39FF14")
        assertEquals("#000000", dimSpec.effectiveTokens.background)
        assertTrue(dimSpec.overlays.isEmpty())
        assertFalse(dimSpec.camera3d)
        assertEquals(0f, dimSpec.effectiveTokens.water.opacity, 0.001f)
        assertEquals(0f, dimSpec.effectiveTokens.buildings.opacity, 0.001f)
        assertEquals(0f, dimSpec.effectiveTokens.routeGlow.opacity, 0.001f)

        val brightSpec = BatterySaverPolicy.wireframeMapSpec(base, BatterySaverTone.BRIGHT_TURN, hudAccentHex = "#39FF14")
        assertEquals("#39FF14", brightSpec.effectiveTokens.hudAccent)
        assertEquals("#39FF14", brightSpec.effectiveTokens.routeCore.color)
        assertTrue(brightSpec.effectiveTokens.routeCore.width > dimSpec.effectiveTokens.routeCore.width)
        assertEquals(BatterySaverPolicy.ALERT_COLOR_HEX, BatterySaverPolicy.wireframeMapSpec(base, BatterySaverTone.ALERT_REROUTING).effectiveTokens.hudAccent)
        assertEquals(BatterySaverPolicy.WARN_COLOR_HEX, BatterySaverPolicy.wireframeMapSpec(base, BatterySaverTone.WARN_GPS_LOST).effectiveTokens.hudAccent)
    }

    @Test
    fun `first-ride prompt requires unlocked stationary ride and respects per-ride dismissal`() {
        assertTrue(
            BatterySaverPolicy.shouldShowFirstRidePrompt(
                settingsLoaded = true,
                safetyNoticeAccepted = true,
                prompted = false,
                dismissedForRide = false,
                isNavigating = true,
                isLocked = false,
                isMoving = false,
            ),
        )
        assertFalse(BatterySaverPolicy.shouldShowFirstRidePrompt(true, true, prompted = true, dismissedForRide = false, isNavigating = true, isLocked = false, isMoving = false))
        assertFalse(BatterySaverPolicy.shouldShowFirstRidePrompt(true, true, prompted = false, dismissedForRide = true, isNavigating = true, isLocked = false, isMoving = false))
        assertFalse(BatterySaverPolicy.shouldShowFirstRidePrompt(true, true, prompted = false, dismissedForRide = false, isNavigating = true, isLocked = true, isMoving = false))
        assertFalse(BatterySaverPolicy.shouldShowFirstRidePrompt(true, true, prompted = false, dismissedForRide = false, isNavigating = true, isLocked = false, isMoving = true))
    }

    @Test
    fun `preferences persist delay, layout and first-ride prompt state`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            File(tmp.root, "battery_saver.preferences_pb")
        }
        val repo = RadrPreferencesRepository(dataStore)
        val initial = repo.settings.first()
        assertEquals(BatterySaverDelay.OFF, initial.batterySaverDelay)
        assertEquals(BatterySaverLayout.WIREFRAME_MAP, initial.batterySaverLayout)
        assertFalse(initial.batterySaverPrompted)

        repo.completeBatterySaverPrompt(BatterySaverDelay.SECONDS_30, BatterySaverLayout.CORRIDOR_STRIP)
        val afterPrompt = repo.settings.first()
        assertTrue(afterPrompt.batterySaverPrompted)
        assertEquals(BatterySaverDelay.SECONDS_30, afterPrompt.batterySaverDelay)
        assertEquals(BatterySaverLayout.CORRIDOR_STRIP, afterPrompt.batterySaverLayout)

        repo.setBatterySaverLayout(BatterySaverLayout.TURN_ONLY)
        repo.setBatterySaverDelay(BatterySaverDelay.SECONDS_60)
        val updated = repo.settings.first()
        assertEquals(BatterySaverLayout.TURN_ONLY, updated.batterySaverLayout)
        assertEquals(BatterySaverDelay.SECONDS_60, updated.batterySaverDelay)
    }
}
