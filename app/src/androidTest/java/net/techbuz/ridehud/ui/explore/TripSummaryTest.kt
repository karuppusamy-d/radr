package net.techbuz.ridehud.ui.explore

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RadrTier
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.settings.RadrSettings
import net.techbuz.ridehud.ui.RoutePlanState
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TripSummaryTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun startRemainsReachableInShortLandscapePreview() {
        var started = false
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        compose.setContent {
            Box(Modifier.size(width = 480.dp, height = 136.dp)) {
                TripSummary(
                    plan = RoutePlanState(label = "Beach", route = route, requestedStyle = RideStyle.CURVY),
                    entitlement = EntitlementState(RadrTier.PRO_LIFETIME, DistributionChannel.PLAY, true),
                    settings = RadrSettings(developerReplayEnabled = true),
                    actions = TripActions({}, {}, {}, null, {}, {}, {}, {}, onStart = { started = it }),
                )
            }
        }
        compose.onNodeWithText("Start").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(started) }
    }
}
