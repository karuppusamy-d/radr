package net.techbuz.ridehud.layout

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.data.settings.ThemeTarget
import net.techbuz.ridehud.ui.studio.StudioActions
import net.techbuz.ridehud.ui.studio.StudioScreen
import net.techbuz.ridehud.ui.studio.WatchPresence
import net.techbuz.ridehud.data.settings.AppSeed
import net.techbuz.ridehud.ui.theme.RideHudAppTheme
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Picking a theme changes the button labels, which must not move the picture of that theme off the screen.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "de-w384dp-h1000dp-xhdpi", application = android.app.Application::class)
class StudioPreviewTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aPickedThemeStaysInViewOnEveryScreenHeight() {
        // German at this width needs one row of buttons for the theme in use and two for any other.
        var height by mutableIntStateOf(HEIGHTS.first)
        compose.setContent {
            RideHudAppTheme(dark = true, seed = AppSeed.EMERALD) {
                key(height) {
                    Box(Modifier.height(height.dp)) {
                        StudioScreen(
                            ThemeStudioState(), WatchPresence.CONNECTED, MapBaseStyle.OLED_STEALTH, WatchHudStyle.CHASE_RADAR_3D, true, null,
                            StudioActions({ _, _ -> }, {}, { _, _, _ -> }, { _, _ -> }, {}, {}, {}), PaddingValues(),
                        )
                    }
                }
            }
        }
        for (h in HEIGHTS) {
            compose.runOnIdle { height = h }
            compose.onNodeWithText(OTHER).performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithContentDescription(OTHER, substring = true).assertIsDisplayed()
        }
    }

    private companion object {
        const val OTHER = "Atlas Day"
        val HEIGHTS = 560..860 step 20
    }
}
