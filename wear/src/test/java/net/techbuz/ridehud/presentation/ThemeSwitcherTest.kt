package net.techbuz.ridehud.presentation

import net.techbuz.ridehud.sidecar.WatchHudUiState
import net.techbuz.ridehud.sidecar.themeAnswered
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeTokens
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThemeSwitcherTest {

    @Test
    fun theButtonSaysWhatATapWouldDo() {
        assertEquals(ThemeButton.USE, themeButton(isCurrent = false, sending = false, phoneReachable = true, unanswered = false))
        assertEquals(ThemeButton.CURRENT, themeButton(isCurrent = true, sending = false, phoneReachable = false, unanswered = false))
        assertEquals(ThemeButton.SENDING, themeButton(isCurrent = false, sending = true, phoneReachable = true, unanswered = false))
        assertEquals(ThemeButton.OFFLINE, themeButton(isCurrent = false, sending = false, phoneReachable = false, unanswered = true))
        assertEquals(ThemeButton.RETRY, themeButton(isCurrent = false, sending = false, phoneReachable = true, unanswered = true))
    }

    @Test
    fun coloursWithoutASavedNameStillHaveAPlace() {
        assertEquals(ThemeCatalog.BUILT_IN, switcherThemes(WatchHudUiState()))
        val unsaved = ThemeCatalog.DEFAULT.copy(id = ThemeTokens.UNSAVED_CUSTOM_ID, label = "Custom")
        val themes = switcherThemes(WatchHudUiState(themeKey = unsaved.id, themeTokens = unsaved))
        assertEquals(unsaved, themes.first())
        assertEquals(ThemeCatalog.BUILT_IN.size + 1, themes.size)
    }

    @Test
    fun theWaitForThePhoneIncludesSending() = runTest {
        val state = MutableStateFlow(WatchHudUiState())
        assertFalse(themeAnswered(state, "NEW") { false })

        assertFalse(themeAnswered(state, "NEW") { delay(3_000); true })
        assertEquals(4_000L, currentTime)

        assertTrue(themeAnswered(state, "NEW") { state.value = WatchHudUiState(themeKey = "NEW"); true })
    }
}
