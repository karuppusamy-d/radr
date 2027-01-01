package net.techbuz.ridehud.ui.ride

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import net.techbuz.ridehud.data.settings.BatterySaverDelay
import net.techbuz.ridehud.data.settings.BatterySaverLayout
import net.techbuz.ridehud.data.settings.DEFAULT_MAP_OVERLAYS
import net.techbuz.ridehud.data.settings.DimMapMotion
import net.techbuz.ridehud.data.settings.PositionRate
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.data.settings.RideHudPreferencesRepository
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.data.share.SharedLocation
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.ui.IncomingStep
import net.techbuz.ridehud.ui.incomingStep
import net.techbuz.ridehud.ui.isBlockingUiOpen
import net.techbuz.ridehud.ui.showsDialog
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.ThemeCatalog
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class BatterySaverPolicyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context get() = RuntimeEnvironment.getApplication()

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
            BatterySaverPolicy.windowBrightness(active = true, tone = BatterySaverTone.DIMMED, manualBrightness = 0.7f),
            0.001f,
        )
        assertEquals(
            0.004f,
            BatterySaverPolicy.windowBrightness(active = true, tone = BatterySaverTone.DIMMED, manualBrightness = 0.004f),
            0.0001f,
        )
        assertEquals(
            0f,
            BatterySaverPolicy.windowBrightness(active = true, tone = BatterySaverTone.DIMMED, manualBrightness = 0f),
            0.0001f,
        )
        assertEquals(
            BatterySaverPolicy.SYSTEM_SCREEN_BRIGHTNESS,
            BatterySaverPolicy.windowBrightness(active = true, tone = BatterySaverTone.BRIGHT_TURN, manualBrightness = 0.03f),
            0.001f,
        )
        assertEquals(
            BatterySaverPolicy.SYSTEM_SCREEN_BRIGHTNESS,
            BatterySaverPolicy.windowBrightness(active = false, tone = BatterySaverTone.DIMMED, manualBrightness = 0.7f),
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
    fun `turn progress advances monotonically while braking on the same maneuver`() {
        val fast = tick(distanceMeters = 200, speedKmh = 100, maneuverId = "m-1")
        val latch = BatterySaverPolicy.nextLatch(true, fast, BatterySaverTone.BRIGHT_TURN, RiderProfile.MOTORCYCLE, BrightTurnLatch())
        val progressFast = BatterySaverPolicy.turnProgress(fast, RiderProfile.MOTORCYCLE, BatterySaverTone.BRIGHT_TURN, latch)!!

        val slowerCloser = tick(distanceMeters = 150, speedKmh = 40, maneuverId = "m-1")
        val progressSlower = BatterySaverPolicy.turnProgress(slowerCloser, RiderProfile.MOTORCYCLE, BatterySaverTone.BRIGHT_TURN, latch)!!
        assertTrue("Expected progress to advance while braking: $progressFast -> $progressSlower", progressSlower > progressFast)
    }

    @Test
    fun `merge maneuvers resolve left and right arrow directions`() {
        assertEquals(ManeuverType.SLIGHT_LEFT, BatterySaverPolicy.resolveGlyphType(ManeuverType.MERGE, ManeuverModifier.SLIGHT_LEFT))
        assertEquals(ManeuverType.SLIGHT_RIGHT, BatterySaverPolicy.resolveGlyphType(ManeuverType.MERGE, ManeuverModifier.SLIGHT_RIGHT))
        assertEquals(ManeuverType.FORK, BatterySaverPolicy.resolveGlyphType(ManeuverType.FORK, ManeuverModifier.SLIGHT_LEFT))
    }

    @Test
    fun `clipRouteNearAnchor trims distant points and preserves segments near the rider`() {
        val anchor = GeoPoint(13.0604, 80.2580)
        val route = listOf(
            GeoPoint(13.0000, 80.2580),
            GeoPoint(13.0200, 80.2580),
            GeoPoint(13.0590, 80.2580),
            GeoPoint(13.0610, 80.2580),
            GeoPoint(13.1000, 80.2580),
            GeoPoint(13.1500, 80.2580),
        )
        val runs = BatterySaverPolicy.clipRouteNearAnchor(route, anchor, radiusMeters = 500.0)
        assertEquals(1, runs.size)
        assertTrue(runs.first().size < route.size)
        assertTrue(GeoPoint(13.0590, 80.2580) in runs.first())
        assertTrue(GeoPoint(13.0610, 80.2580) in runs.first())
        assertFalse(GeoPoint(13.1500, 80.2580) in runs.first())

        // A long straight segment whose endpoints are both far outside the box must still survive clipped to the window.
        val longStraight = listOf(GeoPoint(13.0000, 80.2580), GeoPoint(13.1200, 80.2580))
        val clippedLong = BatterySaverPolicy.clipRouteNearAnchor(longStraight, anchor, radiusMeters = 500.0)
        assertEquals(1, clippedLong.size)
        assertEquals(2, clippedLong.first().size)
        assertTrue(clippedLong.first()[0].latitude > 13.055 && clippedLong.first()[1].latitude < 13.066)

        // A route that leaves and re-enters the box must split into two runs without a false connecting line.
        val reentering = listOf(
            GeoPoint(13.0595, 80.2580),
            GeoPoint(13.0700, 80.2580),
            GeoPoint(13.0700, 80.2595),
            GeoPoint(13.0605, 80.2595),
        )
        val splitRuns = BatterySaverPolicy.clipRouteNearAnchor(reentering, anchor, radiusMeters = 500.0)
        assertEquals(2, splitRuns.size)
        assertTrue(BatterySaverPolicy.clipRouteNearAnchor(longStraight, anchor, radiusMeters = 0.0).isEmpty())
    }

    @Test
    fun `incoming share waiting while moving does not report blocking ui open`() {
        val place = SharedLocation.Place(SharedPoint(GeoPoint(13.06, 80.26), "Cafe"))
        val waitingStep = incomingStep(shared = place, locked = true, navigating = true)
        assertEquals(IncomingStep.WAIT_UNTIL_STOPPED, waitingStep)
        assertFalse(isBlockingUiOpen(incomingStep = waitingStep))

        val stoppedStep = incomingStep(shared = place, locked = false, navigating = true)
        assertEquals(IncomingStep.ASK_ABOUT_RIDE, stoppedStep)
        assertTrue(isBlockingUiOpen(incomingStep = stoppedStep))

        val shortLinkStep = incomingStep(shared = SharedLocation.ShortLink, locked = false, navigating = true)
        assertTrue(isBlockingUiOpen(incomingStep = shortLinkStep))

        val trialStep = incomingStep(shared = place, locked = false, navigating = false, usesTrial = true)
        assertTrue(isBlockingUiOpen(incomingStep = trialStep))

        assertFalse(isBlockingUiOpen(incomingStep = IncomingStep.NONE))
        assertFalse(isBlockingUiOpen(incomingStep = IncomingStep.OPEN))
        assertFalse(isBlockingUiOpen(incomingStep = IncomingStep.SAY_UNREADABLE))
        assertTrue(isBlockingUiOpen(showBatterySaverPrompt = true))
        assertTrue(isBlockingUiOpen(asksAboutGpx = true))
        assertTrue(IncomingStep.EXPLAIN_SHORT_LINK.showsDialog())
    }

    @Test
    fun `a stop reads as a stop, and a locked phone does not name it`() {
        val stopTick = tick(maneuver = ManeuverType.ARRIVE, modifier = ManeuverModifier.NONE, distanceMeters = 40)
            .copy(roadName = "Tea stall", remainingDistanceMeters = 5_000)

        val open = buildSaverCopy(context, stopTick, RideHudSettings(), hiddenDestination = null, locked = false)
        assertEquals("Arrive at stop", open.shortAction)
        assertEquals("Tea stall", open.streetLine)

        val locked = buildSaverCopy(context, stopTick, RideHudSettings(), hiddenDestination = "Home Base", locked = true)
        assertEquals("Arrive at stop", locked.shortAction)
        assertEquals("Arrive at stop", locked.instruction)
        assertEquals("Arrive at stop", locked.streetLine)
    }

    @Test
    fun `locked saver copy redacts destination name on arrival and destination-named roads`() {
        val arriveTick = tick(maneuver = ManeuverType.ARRIVE, modifier = ManeuverModifier.NONE, distanceMeters = 40)
            .copy(roadName = "Home Base")
        val lockedArrive = buildSaverCopy(context, arriveTick, RideHudSettings(), hiddenDestination = "Home Base", locked = true)
        assertFalse(lockedArrive.instruction.contains("Home Base", ignoreCase = true))
        assertFalse(lockedArrive.streetLine.contains("Home Base", ignoreCase = true))

        val streetTick = tick(maneuver = ManeuverType.TURN_LEFT, distanceMeters = 80).copy(roadName = "Home Base")
        val lockedStreet = buildSaverCopy(context, streetTick, RideHudSettings(), hiddenDestination = "Home Base", locked = true)
        assertFalse(lockedStreet.instruction.contains("Home Base", ignoreCase = true))
        assertFalse(lockedStreet.streetLine.contains("Home Base", ignoreCase = true))
    }

    @Test
    fun `setting battery saver delay in settings marks first-ride prompt complete`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            File(tmp.root, "battery_saver_settings_only.preferences_pb")
        }
        val repo = RideHudPreferencesRepository(dataStore)
        assertFalse(repo.settings.first().batterySaverPrompted)
        repo.setBatterySaverDelay(BatterySaverDelay.SECONDS_15)
        val after = repo.settings.first()
        assertTrue(after.batterySaverPrompted)
        assertEquals(BatterySaverDelay.SECONDS_15, after.batterySaverDelay)
    }

    @Test
    fun `positions go out every 2 seconds unless the rider picks another time`() = runTest {
        val repo = RideHudPreferencesRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "position_rate.preferences_pb") })
        assertEquals(2_000L, repo.settings.first().positionRate.everyMs)
        repo.setPositionRate(PositionRate.EVERY_10_SECONDS)
        assertEquals(RiderLook.ON_ROAD, repo.settings.first().riderLook)
        repo.setRiderLook(RiderLook.DOT)
        assertEquals(RiderLook.DOT, repo.settings.first().riderLook)
        assertEquals(10_000L, repo.settings.first().positionRate.everyMs)
    }

    @Test
    fun `dim map moves ten times a second unless the rider picks another speed`() = runTest {
        val repo = RideHudPreferencesRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "dim_motion.preferences_pb") })
        assertEquals(DimMapMotion.TEN_PER_SECOND, repo.settings.first().dimMapMotion)
        repo.setDimMapMotion(DimMapMotion.ONCE_PER_SECOND)
        assertEquals(DimMapMotion.ONCE_PER_SECOND, repo.settings.first().dimMapMotion)
    }

    @Test
    fun `map only steps while the dim view is between turns`() {
        for (chosen in DimMapMotion.entries) {
            assertEquals(chosen, BatterySaverPolicy.mapMotion(active = true, tone = BatterySaverTone.DIMMED, chosen = chosen))
            assertEquals(DimMapMotion.SMOOTH, BatterySaverPolicy.mapMotion(active = false, tone = BatterySaverTone.DIMMED, chosen = chosen))
            for (tone in BatterySaverTone.entries - BatterySaverTone.DIMMED) {
                assertEquals(DimMapMotion.SMOOTH, BatterySaverPolicy.mapMotion(active = true, tone = tone, chosen = chosen))
            }
        }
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
        val repo = RideHudPreferencesRepository(dataStore)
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
