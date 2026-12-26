package com.radr.app.ui.studio

import com.radr.app.data.settings.ThemeStudioState
import com.radr.app.data.settings.ThemeTarget
import com.radr.app.ui.WatchLinkStatus
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryViewTest {
    private val voltage = ThemeCatalog.forThemeId(ThemeId.VOLTAGE)
    private val fresh = ThemeStudioState()
    private val synced = fresh.copy(shownOnWatch = fresh.activeTokens)

    private fun view(studio: ThemeStudioState, watch: WatchPresence, target: ThemeTarget = ThemeTarget.WATCH, shown: String? = null) =
        GalleryView.of(studio, target, shown?.let { studio.themeFor(target, it) } ?: studio.activeTokensFor(target), watch)

    @Test
    fun presenceRemembersAWatchThatWasHereBefore() {
        assertEquals(WatchPresence.NEVER, WatchPresence.of(WatchLinkStatus(checked = true), fresh))
        assertEquals(WatchPresence.AWAY, WatchPresence.of(WatchLinkStatus(checked = true), synced))
        assertEquals(WatchPresence.CONNECTED, WatchPresence.of(WatchLinkStatus(), synced))
        assertEquals(WatchPresence.CONNECTED, WatchPresence.of(WatchLinkStatus(checked = true, connected = true), fresh))
    }

    @Test
    fun thePhoneAlwaysTakesANewTheme() {
        val current = view(fresh, WatchPresence.NEVER, ThemeTarget.PHONE)
        assertEquals("On your phone now", current.status)
        assertEquals("In use", current.useLabel)
        assertFalse(current.canUse)
        assertTrue(view(fresh, WatchPresence.NEVER, ThemeTarget.PHONE, voltage.id).canUse)
    }

    @Test
    fun withoutAWatchNothingCanBeUsedThere() {
        val other = view(fresh, WatchPresence.NEVER, shown = voltage.id)
        assertEquals("No watch connected yet", other.status)
        assertFalse(other.canUse)
        assertFalse(other.canCompare)
    }

    @Test
    fun aWatchOutOfRangeSaysWhatItIsWaitingFor() {
        assertEquals("Watch out of range", view(synced, WatchPresence.AWAY).status)

        val changed = synced.copy(activeKey = voltage.id, activeTokens = voltage)
        val waiting = view(changed, WatchPresence.AWAY)
        assertEquals("Waiting for your watch", waiting.status)
        assertEquals("Waiting", waiting.useLabel)
        assertTrue(waiting.canCompare)
        assertEquals("On your watch now", view(changed, WatchPresence.CONNECTED).status)
        // Changing the colours of the theme in use is a change too.
        assertTrue(synced.copy(activeTokens = synced.activeTokens.copy(hudAccent = "#ABCDEF")).isWaitingForWatch(WatchPresence.AWAY))
    }
}
