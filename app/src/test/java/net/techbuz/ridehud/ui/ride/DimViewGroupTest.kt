package net.techbuz.ridehud.ui.ride

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SidecarColors
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.settings.BatterySaverLayout
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.layout.GroupSamples
import net.techbuz.ridehud.map.RiderMarker
import net.techbuz.ridehud.map.RiderPin
import net.techbuz.ridehud.map.RiderPinBitmaps
import net.techbuz.ridehud.ui.group.GroupLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi", application = android.app.Application::class)
class DimViewGroupTest {
    @get:Rule
    val compose = createComposeRule()

    private val tick = NavTickPayload(sessionId = "s", routeRevision = 1, sequenceNumber = 1, timestampMs = 1, state = SessionState.NAVIGATING, maneuverType = ManeuverType.TURN_LEFT, distanceToManeuverMeters = 900, roadName = "Hill Road")
    private var layout by mutableStateOf(BatterySaverLayout.TURN_ONLY)
    private var locked by mutableStateOf(false)
    private var line by mutableStateOf<GroupLine?>(null)
    private var shares by mutableStateOf(false)
    private var tone by mutableStateOf(BatterySaverTone.DIMMED)
    private var look by mutableStateOf(RiderLook.COLORS)
    private var pins by mutableStateOf(emptyList<RiderPin>())
    private val here = GeoPoint(13.0, 80.0)

    private fun open() = compose.setContent {
        BatterySaverRideOverlay(
            tick, RideHudSettings(batterySaverLayout = layout), tone, accentHex = "#39FF14", attributionLabel = "OpenStreetMap", useRouteOnlyCanvas = true,
            routeGeometry = emptyList(), rider = RiderMarker(here, 0.0), riderPins = { pins }, riderPinStyle = BatterySaverPolicy.riderPinStyle(true, tone, look), locked = locked, hiddenDestination = null, onWake = {}, onUnlock = {}, groupLine = line, sharing = GroupSamples.everything.sharing.takeIf { shares },
        )
    }

    private fun isShown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun signs() = compose.onAllNodesWithContentDescription("Sharing location with 10 riders", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun theLineIsUnderTheTurnAndOnlyOnAnUnlockedPhone() {
        open()
        for (each in BatterySaverLayout.entries) for ((sample, text) in listOf(GroupLine.Old(4, isTrying = true) to "Riders as of 4", GroupLine.Regroup(GroupSamples.cafeStop.place, 1_900) to "Regroup at Hill Cafe")) {
            layout = each
            locked = false
            line = null
            compose.waitForIdle()
            val turn = compose.onNodeWithText("Hill Road", substring = true, useUnmergedTree = true)
            assertTrue("$each", !isShown(text))
            line = sample
            compose.waitForIdle()
            val shown = compose.onNodeWithText(text, substring = true, useUnmergedTree = true)
            shown.assertIsDisplayed()
            assertTrue("$each: under the turn", shown.getUnclippedBoundsInRoot().top >= turn.getUnclippedBoundsInRoot().bottom)
            locked = true
            compose.waitForIdle()
            assertTrue("$each: a locked phone names no place", !isShown(text) && !isShown("Hill Cafe") && !isShown("Riders"))
        }
    }

    private fun north(meters: Int) = GeoPoint(here.latitude + meters / 111_320.0, here.longitude)

    // The middle of everything drawn in the colour of this rider.
    private fun middleOf(pin: RiderPin): Pair<Int, Int>? {
        compose.waitForIdle()
        val fill = SidecarColors.toArgb(RiderPinBitmaps.colors(pin, BatterySaverPolicy.riderPinStyle(true, tone, look), ThemeCatalog.DEFAULT_PHONE_DARK).fill)
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val found = (0 until image.height step 2).flatMap { y -> (0 until image.width step 2).mapNotNull { x -> (x to y).takeIf { image.getPixel(x, y) == fill } } }
        return if (found.size < 20) null else found.map { it.first }.average().toInt() to found.map { it.second }.average().toInt()
    }

    // For a map that cannot be made black. The others are drawn over the route by hand.
    @Test
    fun theOthersAreOnTheMapAlsoOnALockedPhone() {
        open()
        for (each in BatterySaverLayout.entries) for (isLocked in listOf(false, true)) for (how in listOf(BatterySaverTone.DIMMED, BatterySaverTone.BRIGHT_TURN)) {
            layout = each
            locked = isLocked
            tone = how
            val near = RiderPin(1, north(60), "M")
            val far = RiderPin(2, north(120), "J")
            pins = listOf(near, far)
            val what = "$each, locked $isLocked, $how"
            val (one, other) = middleOf(near) to middleOf(far)
            if (each == BatterySaverLayout.TURN_ONLY) {
                assertEquals("$what has no map", null to null, one to other)
                continue
            }
            assertTrue("$what: in front", checkNotNull(one) { what }.second > checkNotNull(other) { what }.second)
            assertEquals("$what: straight on", one.first.toFloat(), other.first.toFloat(), 4f)
            pins = listOf(near.copy(point = north(140)))
            assertTrue("$what: moves", checkNotNull(middleOf(near)).second < other.second)
            assertEquals("$what: gone", null, middleOf(far))
        }
    }

    // It names nobody, so the locked phone has it too, as in the notification.
    @Test
    fun theSignOfSharingIsInEveryLayout() {
        open()
        for (each in BatterySaverLayout.entries) for (isLocked in listOf(false, true)) {
            layout = each
            locked = isLocked
            shares = false
            compose.waitForIdle()
            assertEquals("$each: a rider who shares nothing", 0, signs())
            shares = true
            compose.waitForIdle()
            assertEquals("$each, locked $isLocked", 1, signs())
        }
    }

    @Test
    fun aboveTheLockScreenTheOthersAreOnlyOnTheWayOfTheGroup() {
        val own = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        assertTrue(isGroupRoute("group-1", own.copy(groupRouteId = "group-1")))
        assertFalse("to the meeting point", isGroupRoute("group-1", own))
        assertFalse(isGroupRoute("group-1", own.copy(groupRouteId = "group-2")))
        assertFalse("in no group", isGroupRoute(null, own))
        assertFalse(isGroupRoute("group-1", null))
    }
}
