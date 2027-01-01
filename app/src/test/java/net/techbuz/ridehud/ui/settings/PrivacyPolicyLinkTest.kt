package net.techbuz.ridehud.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import net.techbuz.ridehud.data.settings.AppSeed
import net.techbuz.ridehud.layout.SCREENS
import net.techbuz.ridehud.layout.ScreenHost
import net.techbuz.ridehud.ui.theme.RideHudAppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class PrivacyPolicyLinkTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun opensThePolicyAndSurvivesAPhoneWithoutABrowser() {
        val opened = mutableListOf<String>()
        val noBrowser = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
                throw IllegalArgumentException("Can't open $uri.")
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides noBrowser) {
                RideHudAppTheme(dark = true, seed = AppSeed.EMERALD) {
                    Column {
                        PrivacyPolicyLink()
                        TermsOfUseLink()
                    }
                }
            }
        }
        compose.onNodeWithText("Privacy policy").performClick()
        compose.onNodeWithText("Terms of use").performClick()
        compose.runOnIdle { assertEquals(listOf("https://ridehud.techbuz.net/privacy", "https://ridehud.techbuz.net/terms"), opened) }
    }

    @Test
    fun signInShowsTheLink() = assertShown("welcome")

    @Test
    fun settingsShowTheLink() = assertShown("settings: attribution")

    private fun assertShown(screen: String) {
        compose.setContent { ScreenHost(SCREENS.single { it.name == screen }) }
        compose.onNodeWithText("Privacy policy").performScrollTo().assertIsDisplayed()
    }
}
