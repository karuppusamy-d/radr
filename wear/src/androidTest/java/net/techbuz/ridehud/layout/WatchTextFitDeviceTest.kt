package net.techbuz.ridehud.layout

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

// WatchTextFitTest again with the watch's own fonts. Lists are left out: a watch shows them a few rows at a time.
@RunWith(Parameterized::class)
class WatchTextFitDeviceTest(private val language: String) {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(DeviceLanguage(language)).around(compose)

    @Test
    fun everyLabelIsReadable() {
        var shown by mutableStateOf(WATCH_FACES.first())
        compose.mainClock.autoAdvance = false
        compose.setContent { key(shown) { shown.content(ROUND) } }
        val problems = WATCH_FACES.flatMap { screen ->
            compose.runOnUiThread { shown = screen }
            Snapshot.sendApplyNotifications()
            // Twice: a dialog opens its window in the first step and moves into place in the second.
            repeat(2) { compose.mainClock.advanceTimeBy(SETTLE_MS) }
            compose.waitForIdle()
            takePicture(language, screen.name)
            compose.unreadableTexts(watchFace = ROUND, clock = screen.clock).map { "[${screen.name}] $it" }
        }
        assertTrue("$language\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    companion object {
        // The emulator reports a square screen; round is the tighter fit, so check that everywhere.
        private const val ROUND = true
        private const val SETTLE_MS = 600L

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun languages(): List<String> = listOf("en", "de", "fr", "es", "it", "nl", "ja", "ko", "ta", "hi")
    }
}
