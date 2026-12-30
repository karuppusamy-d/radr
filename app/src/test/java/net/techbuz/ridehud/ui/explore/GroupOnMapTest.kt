package net.techbuz.ridehud.ui.explore

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.navigation.PersistedActiveRoute
import net.techbuz.ridehud.data.group.RideSharing
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.layout.GroupSamples
import net.techbuz.ridehud.offline.valhalla.RideStyle
import net.techbuz.ridehud.ui.group.GroupLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// What the map itself says and offers for a group ride.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h640dp-xhdpi", application = android.app.Application::class)
class GroupOnMapTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aSharedRouteIsResumedAndNotReplanned() {
        val curvy = PersistedActiveRoute("s", 1, "r", "Beach", RiderProfile.MOTORCYCLE, 700, emptyList(), emptyList(), 0L, rideStyle = RideStyle.CURVY.name)
        var route by mutableStateOf(curvy)
        compose.setContent { RecoverySnackbar(route, EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, billingAvailable = true), {}, {}) }
        compose.onNodeWithText("Replan").assertExists()
        route = curvy.copy(groupRouteId = "group-1")
        compose.onNodeWithText("Resume").assertExists()
        compose.onNodeWithText("Replan").assertDoesNotExist()
    }

    @Test
    fun theLineAboutTheGroupNeverMovesTheTurn() {
        val tick = NavTickPayload(sessionId = "s", routeRevision = 1, sequenceNumber = 1, timestampMs = 1, state = SessionState.NAVIGATING, maneuverType = ManeuverType.TURN_LEFT, distanceToManeuverMeters = 900, roadName = "Hill Road")
        var line by mutableStateOf<GroupLine?>(null)
        compose.setContent { Column(Modifier.width(360.dp)) { TurnAndGroup(tick, RideHudSettings(), {}, line) } }
        fun turn() = compose.onNodeWithText("Hill Road", substring = true).getUnclippedBoundsInRoot()
        val alone = turn()
        for (sample in GroupSamples.lines) {
            line = sample
            compose.waitForIdle()
            assertEquals(alone, turn())
        }
        line = GroupLine.Riding(1)
        val text = compose.onNodeWithText("Group ride, 1 rider")
        assertTrue(text.getUnclippedBoundsInRoot().top >= alone.bottom)
        text.assertHasNoClickAction()
    }

    // Seen without reading, and told to TalkBack in the words of the notification. No notification is needed for it.
    @Test
    fun theLineShowsThatThisRiderShares() {
        val sharing = checkNotNull(GroupSamples.everything.sharing)
        var now by mutableStateOf<RideSharing?>(null)
        compose.setContent { Column(Modifier.width(360.dp)) { TurnAndGroup(null, RideHudSettings(), {}, GroupLine.Riding(6), now) } }
        fun signs() = compose.onAllNodesWithContentDescription("haring", substring = true).fetchSemanticsNodes().size
        assertEquals("a rider who shares nothing", 0, signs())
        for ((state, text) in listOf(
            sharing to "Sharing location with 10 riders",
            sharing.copy(isSending = false) to "Location sharing is on",
            sharing.copy(isConnected = false) to "Location sharing is on, no connection",
        )) {
            now = state
            compose.onNodeWithContentDescription(text).assertIsDisplayed()
            compose.onNodeWithText("Group ride, 6 riders").assertIsDisplayed()
        }
        now = null
        compose.waitForIdle()
        assertEquals(0, signs())
    }

    @Test
    fun aMovingRiderLeavesTheGroupWithoutScrolling() {
        var left = 0
        compose.setContent {
            RideBar(null, RideHudSettings(), "", true, {}, {}, "Tea", true, RideMenuActions({}, {}, {}, {}, {}, groupText = R.string.group_menu_riders, onLeaveGroup = { left += 1 }))
        }
        compose.onNodeWithText("Leave group").assertIsDisplayed().performClick()
        assertEquals(1, left)
    }

    @Test
    fun theRideMenuNamesAndOpensWhatWaits() {
        var opened = 0
        val menu = RideMenuActions({}, {}, {}, {}, {}, groupText = R.string.group_card_invite, onOpenGroup = { opened += 1 })
        compose.setContent { RideBar(null, RideHudSettings(), "", true, {}, {}, null, false, menu) }
        compose.onNodeWithText("Riders").assertDoesNotExist()
        compose.onNodeWithText("Leave group").assertDoesNotExist()
        compose.onNodeWithText("An invite is waiting").performClick()
        assertEquals(1, opened)
    }
}
