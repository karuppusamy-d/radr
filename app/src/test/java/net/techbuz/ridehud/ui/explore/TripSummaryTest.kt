package net.techbuz.ridehud.ui.explore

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
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.ui.RoutePlanState
import org.junit.Assert.assertEquals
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

    private var mapNote by mutableStateOf<String?>(null)
    private var opened = 0
    private var rideTogether by mutableStateOf<(() -> Unit)?>(null)

    private fun show(height: Dp? = null) = compose.setContent {
        Box(Modifier.testTag("card")) {
            TripSummary(
                plan,
                EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, billingAvailable = true),
                RideHudSettings(),
                TripActions({}, {}, {}, {}, {}, {}, {}, {}, {}, onRideTogether = rideTogether),
                modifier = if (height == null) Modifier else Modifier.height(height),
                minimized = minimized,
                onMinimize = { minimized = it },
                mapNote = mapNote,
                onMapNote = { opened++ },
            )
        }
    }

    // Null while the feature is switched off.
    @Test
    fun rideTogetherIsOfferedOnlyWithTheFeature() {
        show()
        compose.onNodeWithText("Ride together").assertDoesNotExist()
        rideTogether = { opened++ }
        compose.onNodeWithText("Ride together").performScrollTo().performClick()
        assertEquals(1, opened)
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

    @Test
    fun theNoteAboutMissingMapsOpensTheirCardAndKeepsStart() {
        show()
        compose.onNodeWithText("Maps are missing").assertDoesNotExist()
        mapNote = "Maps are missing"
        compose.onNodeWithText("Maps are missing").performClick()
        assertEquals(1, opened)
        compose.onNodeWithText("Start").assertIsDisplayed()
    }
}
