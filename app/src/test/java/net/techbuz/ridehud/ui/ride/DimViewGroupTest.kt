package net.techbuz.ridehud.ui.ride

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.data.settings.BatterySaverLayout
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.layout.GroupSamples
import net.techbuz.ridehud.ui.group.GroupLine
import org.junit.Assert.assertEquals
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

    private fun open() = compose.setContent {
        BatterySaverRideOverlay(
            tick, RideHudSettings(batterySaverLayout = layout), BatterySaverTone.DIMMED, accentHex = "#39FF14", attributionLabel = "OpenStreetMap", useRouteOnlyCanvas = true,
            routeGeometry = emptyList(), rider = null, locked = locked, hiddenDestination = null, onWake = {}, onUnlock = {}, groupLine = line, sharing = GroupSamples.everything.sharing.takeIf { shares },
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
}
