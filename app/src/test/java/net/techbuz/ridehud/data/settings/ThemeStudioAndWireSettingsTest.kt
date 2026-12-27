package net.techbuz.ridehud.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import net.techbuz.ridehud.sidecar.SidecarStatePublisher
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ThemeStudioAndWireSettingsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val start = ThemeStudioState()
    private val second = ThemeCatalog.BUILT_IN[1]

    @Test
    fun selectAppliesBuiltInsAndRejectsUnknownKeys() {
        val selected = ThemeStudioReducer.select(start, second.id)!!
        assertEquals(second.id, selected.activeKey)
        assertEquals(second, selected.activeTokens)
        assertNull(ThemeStudioReducer.select(start, "NOT_A_THEME"))
    }

    private fun ThemeStudioState.saved(name: String, tokens: ThemeTokens = second, useOn: ThemeTarget? = null): ThemeStudioState =
        ThemeStudioReducer.saveNew(this, tokens, name, useOn)!!

    @Test
    fun savingNeverDropsAnOlderTheme() {
        assertNull(ThemeStudioReducer.saveNew(start, second, "   ", null))
        var state = start
        repeat(ThemeStudioReducer.MAX_CUSTOM_THEMES) { state = state.saved("Ride $it") }
        assertFalse(ThemeStudioReducer.canSaveAs(state, "One more"))
        assertNull(ThemeStudioReducer.saveNew(state, second, "One more", ThemeTarget.PHONE))
        assertEquals("Ride 0", state.customThemes.first().label)

        // A full list still lets a theme be replaced under its own name, in its own place.
        val replaced = state.saved("ride 0", second.copy(hudAccent = "#123456"))
        assertEquals(ThemeStudioReducer.MAX_CUSTOM_THEMES, replaced.customThemes.size)
        assertEquals("#123456", replaced.customThemes.first().hudAccent)
    }

    @Test
    fun savingUsesTheThemeOnlyWhereAsked() {
        val kept = start.saved("Night rain")
        assertEquals(start.activeKey, kept.activeKey)
        assertEquals(start.phoneActiveKey, kept.phoneActiveKey)

        val used = start.saved("Night rain", useOn = ThemeTarget.WATCH)
        assertEquals("Night rain", used.activeTokens.label)
        assertEquals(start.phoneActiveKey, used.phoneActiveKey)
        assertEquals(ThemeStudioReducer.keyFor(start, "Night rain"), used.activeKey)
    }

    @Test
    fun namesThatShortenToTheSameKeyStayTwoThemes() {
        val state = start.saved("\u0BAE\u0BB4\u0BC8").saved("\u0B95\u0B9F\u0BB2\u0BCD").saved("Night rain").saved("Night-rain")
        assertEquals(4, state.customThemes.size)
        assertEquals(4, state.customThemes.map { it.id }.toSet().size)
        assertTrue(state.customThemes.all { it.id.startsWith(ThemeTokens.CUSTOM_PREFIX) })
    }

    @Test
    fun changingASavedThemeReachesEveryDeviceThatUsesIt() {
        val both = ThemeStudioReducer.selectBoth(start.saved("Coast"), ThemeStudioReducer.keyFor(start, "Coast"))!!
        val mine = both.activeTokens
        val changed = ThemeStudioReducer.saveChanges(both, mine.copy(hudAccent = "#ABCDEF"))!!
        assertEquals("#ABCDEF", changed.activeTokens.hudAccent)
        assertEquals("#ABCDEF", changed.phoneActiveTokens.hudAccent)
        assertEquals(1, changed.customThemes.size)

        val deleted = ThemeStudioReducer.deleteCustom(changed, mine.id)
        assertEquals(ThemeCatalog.DEFAULT.id, deleted.activeKey)
        assertEquals(ThemeCatalog.DEFAULT_PHONE_DARK.id, deleted.phoneActiveKey)
        assertNull(ThemeStudioReducer.saveChanges(deleted, mine))
    }

    @Test
    fun saveSanitizesMalformedTokens() {
        val saved = start.saved("Broken", second.copy(hudAccent = "red", majorRoads = second.majorRoads.copy(width = Float.NaN))).customThemes.single()
        assertEquals(ThemeCatalog.DEFAULT.hudAccent.uppercase(), saved.hudAccent)
        assertTrue(saved.majorRoads.width.isFinite())
    }

    @Test
    fun theWatchThemeIsRememberedAsShownOnlyOnceTheWatchHasIt() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { File(tmp.root, "themes.preferences_pb") })
        val repo = ThemeStudioRepository(store)
        assertNull(repo.state.first().shownOnWatch)

        repo.selectFromWatch(second.id)
        assertEquals(second, repo.state.first().shownOnWatch)

        repo.select(ThemeTarget.WATCH, ThemeId.LAPIS.name)
        assertEquals(second, repo.state.first().shownOnWatch)
        repo.markShownOnWatch(ThemeCatalog.forThemeId(ThemeId.LAPIS))
        assertEquals("Lapis", repo.state.first().shownOnWatch?.label)
    }

    @Test
    fun wireSettingsUsesStudioThemeAndOverlayGates() {
        val settings = RideHudSettings(
            themeId = ThemeId.PHOSPHOR,
            unitSystem = UnitSystem.IMPERIAL,
            hudStyle = WatchHudStyle.TURN_ONLY,
            mirrorHazards = true,
            mapOverlays = setOf(MapOverlay.BUILDINGS),
        )
        val studio = ThemeStudioReducer.select(start, second.id)!!
        val wire = SidecarStatePublisher.wireSettings(settings, studio)
        assertEquals(ThemeCatalog.themeIdFor(second.id), wire.themeId)
        assertEquals(UnitSystem.IMPERIAL, wire.unitSystem)
        assertEquals(WatchHudStyle.TURN_ONLY, wire.hudStyle)
        // Hazards mirror only when the hazard overlay itself is on.
        assertFalse(wire.mirrorHazards)
        assertTrue(wire.showBuildings)
        assertEquals(0L, wire.timestampMs)

        val withHazards = SidecarStatePublisher.wireSettings(settings.copy(mapOverlays = setOf(MapOverlay.HAZARDS)), studio)
        assertTrue(withHazards.mirrorHazards)
        assertFalse(withHazards.showBuildings)

        val withFreeRoam = SidecarStatePublisher.wireSettings(settings.copy(watchFreeRoamMap = true), studio)
        assertTrue(withFreeRoam.freeRoamMap)
    }

    @Test
    fun phoneAndWatchThemesStayIndependentUntilBothAreAskedFor() {
        assertEquals(ThemeCatalog.DEFAULT_PHONE_DARK.id, start.phoneActiveKey)
        assertEquals(ThemeCatalog.DEFAULT.id, start.activeKey)

        val phoneAtlasDay = ThemeStudioReducer.select(start, ThemeTarget.PHONE, ThemeId.ATLAS_DAY.name)!!
        assertEquals(ThemeId.ATLAS_DAY.name, phoneAtlasDay.phoneActiveKey)
        assertEquals(ThemeCatalog.DEFAULT.id, phoneAtlasDay.activeKey)

        val watchVoltage = ThemeStudioReducer.select(phoneAtlasDay, ThemeTarget.WATCH, ThemeId.VOLTAGE.name)!!
        assertEquals(ThemeId.ATLAS_DAY.name, watchVoltage.phoneActiveKey)
        assertEquals(ThemeId.VOLTAGE.name, watchVoltage.activeKey)

        val both = ThemeStudioReducer.selectBoth(watchVoltage, ThemeId.LAPIS.name)!!
        assertEquals(ThemeId.LAPIS.name, both.phoneActiveKey)
        assertEquals(ThemeId.LAPIS.name, both.activeKey)
        // The street map themes are made for the phone only.
        assertNull(ThemeStudioReducer.selectBoth(watchVoltage, ThemeId.ATLAS_NIGHT.name))
    }

    @Test
    fun appThemeModeSupportsAutoLightDarkAndMigratesLegacyBoolean() = runTest {
        assertTrue(AppThemeMode.AUTO.isDark(systemDark = true))
        assertFalse(AppThemeMode.AUTO.isDark(systemDark = false))
        assertFalse(AppThemeMode.LIGHT.isDark(systemDark = true))
        assertTrue(AppThemeMode.DARK.isDark(systemDark = false))

        val store = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "settings.preferences_pb") },
        )
        val repo = RideHudPreferencesRepository(store)
        // Fresh store defaults to Auto.
        assertEquals(AppThemeMode.AUTO, repo.settings.first().themeMode)

        // Legacy boolean preference migrates to explicit Light or Dark when mode key is absent.
        store.edit { it[booleanPreferencesKey("app_dark_theme")] = false }
        assertEquals(AppThemeMode.LIGHT, repo.settings.first().themeMode)

        repo.setThemeMode(AppThemeMode.AUTO)
        assertEquals(AppThemeMode.AUTO, repo.settings.first().themeMode)

        repo.setThemeMode(AppThemeMode.DARK)
        assertEquals(AppThemeMode.DARK, repo.settings.first().themeMode)
        assertTrue(repo.settings.first().darkTheme)
    }

    @Test
    fun ridersOnTheOldRegionalPackMoveToAutomaticAndReminderChoicesPersist() = runTest {
        val store = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "map-settings.preferences_pb") },
        )
        val repo = RideHudPreferencesRepository(store)
        store.edit { it[stringPreferencesKey("basemap_source_type")] = "OFFLINE_PACK" }
        assertEquals(BasemapSourceType.AUTOMATIC, repo.settings.first().basemap.sourceType)
        assertTrue(repo.settings.first().suggestMaps)

        repo.snoozeMapPrompt(1_234L)
        assertEquals(1_234L, repo.settings.first().mapPromptSnoozedUntilMs)
        repo.setSuggestMaps(false)
        assertFalse(repo.settings.first().suggestMaps)
        repo.setSuggestMaps(true)
        // Turning suggestions back on ends the snooze as well.
        assertEquals(0L, repo.settings.first().mapPromptSnoozedUntilMs)
    }

    @Test
    fun markersAreOnUntilTheRiderTurnsThemOff() = runTest {
        val store = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "overlays.preferences_pb") },
        )
        val repo = RideHudPreferencesRepository(store)
        assertTrue(MapOverlay.POIS in repo.settings.first().mapOverlays)

        repo.toggleOverlay(MapOverlay.POIS)
        assertEquals(DEFAULT_MAP_OVERLAYS - MapOverlay.POIS, repo.settings.first().mapOverlays)
    }

    @Test
    fun rideShowsOnTheLockScreenUntilTheRiderTurnsItOff() = runTest {
        val store = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "lock-screen.preferences_pb") },
        )
        val repo = RideHudPreferencesRepository(store)
        assertTrue(repo.settings.first().rideOnLockScreen)

        repo.setRideOnLockScreen(false)
        assertFalse(repo.settings.first().rideOnLockScreen)
    }

    @Test
    fun themesAndUnsavedColoursFromTheLastVersionAreStillThere() = runTest {
        val store = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "last-version.preferences_pb") },
        )
        val saved = second.copy(id = "CUSTOM_COAST", label = "Coast")
        val unsaved = second.copy(id = ThemeTokens.UNSAVED_CUSTOM_ID, label = "Custom", hudAccent = "#ABCDEF")
        store.edit {
            it[stringPreferencesKey("theme_custom_list")] = SidecarJson.encodeToString(listOf(saved))
            it[stringPreferencesKey("theme_active_key")] = saved.id
            it[stringPreferencesKey("phone_theme_active_key")] = unsaved.id
            it[stringPreferencesKey("phone_theme_edited_tokens")] = SidecarJson.encodeToString(unsaved)
        }
        val state = ThemeStudioRepository(store).state.first()
        assertEquals("Coast", state.activeTokens.label)
        assertEquals(listOf(saved.id), state.customThemes.map { it.id })
        assertEquals("#ABCDEF", state.phoneActiveTokens.hudAccent)
        // Only the phone has unsaved colours, so only its list starts with them.
        assertEquals(unsaved.id, state.themesFor(ThemeTarget.PHONE).first().id)
        assertEquals(state.allThemes, state.themesFor(ThemeTarget.WATCH))
    }
}
