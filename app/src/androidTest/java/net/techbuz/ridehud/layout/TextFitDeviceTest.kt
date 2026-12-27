package net.techbuz.ridehud.layout

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import net.techbuz.ridehud.i18n.AppLanguage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

// TextFitTest again with the phone's own fonts and windows, and with the screens a JVM cannot draw.
@RunWith(Parameterized::class)
class TextFitDeviceTest(private val language: String) {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(DeviceLanguage(language)).around(compose)

    @Test
    fun everyLabelIsReadable() {
        var shown by mutableStateOf(SCREENS.first())
        compose.mainClock.autoAdvance = false
        compose.setContent { key(shown) { ScreenHost(shown) } }
        val problems = SCREENS.flatMap { screen ->
            compose.runOnUiThread { shown = screen }
            Snapshot.sendApplyNotifications()
            // Twice: a dialog opens its window in the first step and moves into place in the second.
            repeat(2) { compose.mainClock.advanceTimeBy(SETTLE_MS) }
            compose.waitForIdle()
            takePicture(language, screen.name)
            compose.unreadableTexts().map { "[${screen.name}] $it" }
        }
        assertTrue("$language\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    companion object {
        private const val SETTLE_MS = 600L

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun languages(): List<String> = AppLanguage.SUPPORTED_TAGS.toList()
    }
}
