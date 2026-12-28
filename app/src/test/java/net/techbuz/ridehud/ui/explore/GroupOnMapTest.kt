package net.techbuz.ridehud.ui.explore

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import net.techbuz.ridehud.R
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.navigation.PersistedActiveRoute
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.offline.valhalla.RideStyle
import org.junit.Assert.assertEquals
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
