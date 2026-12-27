package com.radr.app.ui.explore

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.radr.app.data.entitlement.DistributionChannel
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.RadrTier
import com.radr.app.data.settings.RadrSettings
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.ui.RoutePlanState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h780dp-xhdpi", application = android.app.Application::class)
class TripSummaryTest {
    @get:Rule
    val compose = createComposeRule()

    private var minimized by mutableStateOf(false)
    private val plan = RoutePlanState(destination = GeoPoint(10.3, 76.9), label = "Valparai", stops = listOf(RouteStop(GeoPoint(10.2, 76.9), "Tea")))

    private fun show(height: Dp? = null) = compose.setContent {
        Box(Modifier.testTag("card")) {
            TripSummary(
                plan,
                EntitlementState(RadrTier.FREE, DistributionChannel.PLAY, billingAvailable = true),
                RadrSettings(),
                TripActions({}, {}, {}, {}, {}, {}, {}, {}, {}),
                modifier = if (height == null) Modifier else Modifier.height(height),
                minimized = minimized,
                onMinimize = { minimized = it },
            )
        }
    }

    @Test
    fun swipingTheCardMakesItSmallAndBigAgain() {
        show()
        compose.onNodeWithTag("card").performTouchInput { swipeDown() }
        assertTrue(minimized)
        compose.onNodeWithText("Add stop").assertDoesNotExist()
        compose.onNodeWithText("Tap any place on the map to add it as a stop.").assertIsDisplayed()

        compose.onNodeWithTag("card").performTouchInput { swipeUp() }
        assertFalse(minimized)
        compose.onNodeWithText("Add stop").assertIsDisplayed()
    }

    @Test
    fun aTapDoesTheSameForRidersWhoCannotSwipe() {
        show()
        compose.onNodeWithText("No route").performClick()
        assertTrue(minimized)
        compose.onNodeWithContentDescription("Show trip details").performClick()
        assertFalse(minimized)
    }

    @Test
    fun scrollingATallCardBackToItsTopDoesNotHideIt() {
        show(height = 200.dp)
        compose.onNodeWithText("Reverse the trip").performScrollTo()
        compose.onNodeWithTag("card").performTouchInput { swipeDown(durationMillis = 600) }
        assertFalse(minimized)
        compose.onNodeWithTag("card").performTouchInput { swipeDown(durationMillis = 600) }
        assertTrue(minimized)
    }
}
