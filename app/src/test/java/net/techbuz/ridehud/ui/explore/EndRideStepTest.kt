package net.techbuz.ridehud.ui.explore

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import net.techbuz.ridehud.data.settings.RideHudSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class EndRideStepTest {
    @get:Rule
    val compose = createComposeRule()

    private val warning = "Ending the ride also leaves the group."
    private var ended = 0

    private fun show(leavesGroup: Boolean) = compose.setContent { ActiveNavSheet(null, RideHudSettings(), "", { ended++ }, leavesGroup = leavesGroup) }

    @Test
    fun `the second step above the lock screen says that the group is left too`() {
        show(leavesGroup = true)
        compose.onNodeWithText(warning).assertDoesNotExist()
        compose.onNodeWithText("End Ride").performClick()
        compose.onNodeWithText(warning).assertIsDisplayed()
        assertEquals(0, ended)
    }

    @Test
    fun `without a group ride it says nothing of a group`() {
        show(leavesGroup = false)
        compose.onNodeWithText("End Ride").performClick()
        compose.onNodeWithText(warning).assertDoesNotExist()
        assertEquals(0, ended)
    }
}
