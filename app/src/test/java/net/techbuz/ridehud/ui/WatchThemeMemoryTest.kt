package net.techbuz.ridehud.ui

import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.ThemeTokens
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchThemeMemoryTest {
    private val here = WatchLinkStatus(checked = true, connected = true, rideHudConfirmed = true)
    private val voltage = ThemeCatalog.forThemeId(ThemeId.VOLTAGE)
    private val studio = MutableStateFlow(ThemeStudioState())
    private val link = MutableStateFlow(here)
    private var really = here

    private fun TestScope.start() = backgroundScope.launch {
        rememberShownTheme(link, studio, { really.also { link.value = it } }) { tokens: ThemeTokens -> studio.update { it.copy(shownOnWatch = tokens) } }
    }

    @Test
    fun aThemeCountsOnceTheWatchIsStillThereAfterItWasSent() = runTest {
        start()
        advanceTimeBy(1_000)
        assertNull(studio.value.shownOnWatch)
        advanceTimeBy(1_000)
        assertEquals(ThemeCatalog.DEFAULT, studio.value.shownOnWatch)
    }

    @Test
    fun aWatchThatJustLeftKeepsItsOldThemeUntilItIsBack() = runTest {
        start()
        advanceTimeBy(2_000)
        really = WatchLinkStatus(checked = true)
        studio.update { it.copy(activeKey = voltage.id, activeTokens = voltage) }
        advanceTimeBy(10_000)
        assertEquals(ThemeCatalog.DEFAULT, studio.value.shownOnWatch)

        really = here
        link.value = here
        advanceTimeBy(2_000)
        assertEquals(voltage, studio.value.shownOnWatch)
    }

    @Test
    fun aWatchWithoutRideHudShowsNoTheme() = runTest {
        really = here.copy(rideHudConfirmed = false)
        link.value = really
        start()
        advanceTimeBy(10_000)
        assertNull(studio.value.shownOnWatch)
    }
}
