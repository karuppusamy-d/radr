package net.techbuz.ridehud.layout

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import net.techbuz.ridehud.presentation.TURN_ARROW_TAG
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// The smallest round watch on sale, in every language, at the normal and a large text size.
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = android.app.Application::class)
class WatchTextFitTest(private val language: String, private val fontScale: Float) {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            RuntimeEnvironment.setQualifiers("+$language")
            RuntimeEnvironment.setFontScale(fontScale)
        }
    }).around(compose)

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-watch-xhdpi")
    fun facesAreReadable() = check(WATCH_FACES, isFace = true)

    @Test
    @Config(qualifiers = "w192dp-h2400dp-round-watch-xhdpi")
    fun listsAreReadable() = check(WATCH_LISTS, isFace = false)

    private fun check(screens: List<WatchScreen>, isFace: Boolean) {
        var shown by mutableStateOf(screens.first())
        // Some screens animate for as long as they are open, and waiting for those to settle never ends.
        compose.mainClock.autoAdvance = false
        compose.setContent { key(shown) { shown.content(true) } }
        val problems = screens.flatMap { screen ->
            compose.runOnUiThread { shown = screen }
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(SETTLE_MS)
            (compose.unreadableTexts(watchFace = isFace, clock = screen.clock) + smallArrows()).map { "[${screen.name}] $it" }
        }
        assertTrue("$language at $fontScale\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    // The arrow gives way to the words, but the rider still has to see which way it points.
    private fun smallArrows() = compose.onAllNodesWithTag(TURN_ARROW_TAG, useUnmergedTree = true).fetchSemanticsNodes()
        .map { it.size.height / compose.density.density }
        .filter { it < MIN_ARROW_DP }
        .map { "too small: arrow of ${it.toInt()} dp" }

    companion object {
        // The arrow fills about 60 percent of its box.
        private const val MIN_ARROW_DP = 23f
        private const val SETTLE_MS = 600L

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} x{1}")
        fun cases(): List<Array<Any>> =
            listOf("en", "de", "fr", "es", "it", "nl", "ja", "ko", "ta", "hi").flatMap { tag -> listOf(1f, 1.24f).map { arrayOf(tag, it) } }
    }
}
