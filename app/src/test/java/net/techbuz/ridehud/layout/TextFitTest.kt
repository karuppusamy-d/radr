package net.techbuz.ridehud.layout

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.i18n.AppLanguage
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

// Renders every screen with the fonts Android uses, so a translation that no longer fits fails here and not on a phone.
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h3000dp-xhdpi", application = android.app.Application::class)
class TextFitTest(private val language: String, private val fontScale: Float) {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            RuntimeEnvironment.setQualifiers("+$language")
            RuntimeEnvironment.setFontScale(fontScale)
        }
    }).around(compose)

    @Test
    fun everyLabelIsReadable() = check(SCREENS.filterNot { it.deviceOnly })

    // Less the tab bar. Screens with fixed parts have to leave room for the part that scrolls.
    @Test
    @Config(qualifiers = "w360dp-h560dp-xhdpi")
    fun everythingFitsAShortPhone() = check(SCREENS.filterNot { it.deviceOnly })

    // The pill lies over the map, so more lines hide more of it. Large text may take a second line, because shrinking it would undo the rider's setting.
    @Test
    fun theSearchBarStaysShort() {
        lateinit var label: String
        compose.setContent {
            label = stringResource(R.string.explore_search_pill_placeholder)
            Box(Modifier.padding(horizontal = 12.dp)) { ScreenHost(SCREENS.single { it.name == "search pill" }) }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val lines = layouts.single().lineCount
        assertTrue("$language at $fontScale: $label takes $lines lines", lines <= if (fontScale > 1f) 2 else 1)
    }

    private fun check(screens: List<Screen>) {
        var shown by mutableStateOf(screens.first())
        // Some screens animate for as long as they are open, and waiting for those to settle never ends.
        compose.mainClock.autoAdvance = false
        compose.setContent { key(shown) { ScreenHost(shown) } }
        val problems = screens.flatMap { screen ->
            compose.runOnUiThread { shown = screen }
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(SETTLE_MS)
            compose.unreadableTexts().map { "[${screen.name}] $it" }
        }
        assertTrue("$language at $fontScale\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    companion object {
        private const val SETTLE_MS = 600L

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} x{1}")
        fun cases(): List<Array<Any>> = AppLanguage.SUPPORTED_TAGS.flatMap { tag -> listOf(1f, 1.3f).map { arrayOf(tag, it) } }
    }
}
