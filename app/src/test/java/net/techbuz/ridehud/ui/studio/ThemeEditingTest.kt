package net.techbuz.ridehud.ui.studio

import net.techbuz.ridehud.data.settings.ThemeStudioReducer
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.data.settings.ThemeTarget
import net.techbuz.ridehud.map.MapTokenPaint
import net.techbuz.ridehud.map.RideHudMapLayers
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeEditingTest {

    @Test
    fun coloursSurviveTheSliders() {
        val colours = ThemeCatalog.ALL_BUILT_IN.flatMap { theme -> TokenField.entries.map { TokenAccess.color(theme, it).uppercase() } } + QUICK_COLOURS.map { it.first }
        (colours + listOf("#000000", "#808080", "#010203", "#FE0001")).forEach { assertEquals(it, Hsv.of(it).toHex()) }
        assertEquals("#FF0000", Hsv(360f, 1f, 1f).toHex())
    }

    @Test
    fun everyColourCanBeEditedOnThePhoneAndOnlyNamesAreMissingOnTheWatch() {
        fun fields(target: ThemeTarget) = tokenGroups(target).flatMap { group -> group.rows.map { it.field } }
        assertEquals(TokenField.entries.toSet(), fields(ThemeTarget.PHONE).toSet())
        assertEquals(TokenField.entries.size, fields(ThemeTarget.PHONE).size)
        assertEquals(TokenField.entries.toSet() - TokenField.LABELS, fields(ThemeTarget.WATCH).toSet())
    }

    @Test
    fun changingAFieldTouchesOnlyThatField() {
        val theme = ThemeCatalog.DEFAULT
        TokenField.entries.forEach { field ->
            val changed = TokenAccess.withColor(theme, field, "#ABCDEF")
            TokenField.entries.forEach { assertEquals(if (it == field) "#ABCDEF" else TokenAccess.color(theme, it), TokenAccess.color(changed, it)) }
        }
    }

    @Test
    fun sliderValuesSnapInsideTheirRange() {
        val width = SliderSpec(isWidth = true, 3.5f, 8.5f, 0.5f)
        assertEquals(4f, width.snap(4.1f), 0.001f)
        assertEquals(8.5f, width.snap(20f), 0.001f)
    }

    @Test
    fun typedColourCodesAreCleaned() {
        assertEquals("#39FF14", cleanColourCode(" #39ff14 "))
        assertEquals("#39F", cleanColourCode("#39fz"))
    }

    @Test
    fun aDraftIsChangedOnlyWhileItDiffersFromItsStart() {
        val draft = StudioDraft(ThemeTarget.PHONE, ThemeCatalog.DEFAULT)
        assertFalse(draft.isChanged)
        assertFalse(draft.isOwnTheme)
        assertTrue(draft.copy(tokens = draft.tokens.copy(hudAccent = "#ABCDEF")).isChanged)
        assertTrue(StudioDraft(ThemeTarget.PHONE, ThemeCatalog.DEFAULT.copy(id = "CUSTOM_COAST")).isOwnTheme)
    }

    @Test
    fun thePreviewHasTheColoursTheSavedThemeWillHave() {
        listOf(ThemeCatalog.DEFAULT_PHONE_DARK, ThemeCatalog.DEFAULT_PHONE_LIGHT).forEach { atlas ->
            val draft = StudioDraft(ThemeTarget.PHONE, atlas)
            val saved = ThemeStudioReducer.saveNew(ThemeStudioState(), draft.tokens, "Mine", ThemeTarget.PHONE)!!.phoneActiveTokens
            listOf(RideHudMapLayers.LANDUSE, RideHudMapLayers.BUILDINGS_3D).forEach { assertEquals(MapTokenPaint.paintFor(it, saved), MapTokenPaint.paintFor(it, draft.preview)) }
        }
    }
}
