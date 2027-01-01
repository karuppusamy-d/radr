package net.techbuz.ridehud.ui.studio

import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.data.settings.ThemeTarget
import net.techbuz.ridehud.ui.WatchLinkStatus
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryViewTest {
    private val voltage = ThemeCatalog.forThemeId(ThemeId.VOLTAGE)
    private val fresh = ThemeStudioState()
    private val synced = fresh.copy(shownOnWatch = fresh.activeTokens)

    private fun view(studio: ThemeStudioState, watch: WatchPresence, target: ThemeTarget = ThemeTarget.WATCH, shown: String? = null, baseStyle: MapBaseStyle = MapBaseStyle.OLED_STEALTH) =
        GalleryView.of(studio, target, shown?.let { studio.themeFor(target, it) } ?: studio.activeTokensFor(target), watch, baseStyle)

    @Test
    fun presenceRemembersAWatchThatWasHereBefore() {
        assertEquals(WatchPresence.NEVER, WatchPresence.of(WatchLinkStatus(checked = true), fresh))
        assertEquals(WatchPresence.AWAY, WatchPresence.of(WatchLinkStatus(checked = true), synced))
        assertEquals(WatchPresence.CONNECTED, WatchPresence.of(WatchLinkStatus(), synced))
        assertEquals(WatchPresence.CONNECTED, WatchPresence.of(WatchLinkStatus(checked = true, connected = true, rideHudConfirmed = true), fresh))
        // A paired watch that has never had RideHud shows none of its themes.
        assertEquals(WatchPresence.NEVER, WatchPresence.of(WatchLinkStatus(checked = true, connected = true), fresh))
        assertEquals(WatchPresence.AWAY, WatchPresence.of(WatchLinkStatus(checked = true, connected = true), synced))
    }

    @Test
    fun thePhoneAlwaysTakesANewTheme() {
        val current = view(fresh, WatchPresence.NEVER, ThemeTarget.PHONE)
        assertEquals(R.string.studio_on_phone_now, current.statusRes)
        assertEquals(R.string.studio_in_use, current.useLabelRes)
        assertFalse(current.canUse)
        assertTrue(view(fresh, WatchPresence.NEVER, ThemeTarget.PHONE, voltage.id).canUse)
    }

    @Test
    fun aWatchThemeCanBeChosenBeforeAWatchConnects() {
        val other = view(fresh, WatchPresence.NEVER, shown = voltage.id)
        assertEquals(R.string.studio_no_watch_yet, other.statusRes)
        assertTrue(other.canUse)
        assertFalse(other.canCompare)
        assertEquals(R.string.studio_chosen, view(fresh, WatchPresence.NEVER).useLabelRes)
    }

    @Test
    fun aQuickPresetLeavesNoThemeInUseOnThePhone() {
        val preset = view(fresh, WatchPresence.NEVER, ThemeTarget.PHONE, baseStyle = MapBaseStyle.DAY_CONTRAST)
        assertEquals(R.string.studio_preset_changed_colors, preset.statusRes)
        assertEquals(R.string.studio_use_on_phone, preset.useLabelRes)
        assertTrue(preset.canUse)
        assertEquals(R.string.studio_in_use, view(synced, WatchPresence.CONNECTED, baseStyle = MapBaseStyle.DAY_CONTRAST).useLabelRes)
    }

    @Test
    fun aWatchOutOfRangeSaysWhatItIsWaitingFor() {
        assertEquals(R.string.studio_watch_out_of_range, view(synced, WatchPresence.AWAY).statusRes)

        val changed = synced.copy(activeKey = voltage.id, activeTokens = voltage)
        val waiting = view(changed, WatchPresence.AWAY)
        assertEquals(R.string.studio_waiting_for_watch, waiting.statusRes)
        assertEquals(R.string.studio_waiting, waiting.useLabelRes)
        assertTrue(waiting.canCompare)
        assertEquals(R.string.studio_on_watch_now, view(changed, WatchPresence.CONNECTED).statusRes)
        // Changing the colors of the theme in use is a change too.
        assertTrue(synced.copy(activeTokens = synced.activeTokens.copy(hudAccent = "#ABCDEF")).isWaitingForWatch(WatchPresence.AWAY))
    }
}
