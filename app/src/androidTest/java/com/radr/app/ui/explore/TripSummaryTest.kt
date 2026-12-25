package com.radr.app.ui.explore

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.radr.app.data.entitlement.DistributionChannel
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.RadrTier
import com.radr.app.data.navigation.ReplayNavigationEngine
import com.radr.app.data.settings.RadrSettings
import com.radr.app.ui.RoutePlanState
import com.radr.core.protocol.RiderProfile
import com.radr.offline.valhalla.RideStyle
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
                    motionLocked = false,
                    settings = RadrSettings(developerReplayEnabled = true),
                    actions = TripActions({}, {}, {}, null, {}, {}, {}, {}, onStart = { started = it }),
                )
            }
        }
        compose.onNodeWithText("Start").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(started) }
    }
}
