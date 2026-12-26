package com.radr.app.presentation

import com.radr.app.sidecar.WatchHudUiState
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeTokens
import org.junit.Assert.assertEquals
import org.junit.Test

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
}
