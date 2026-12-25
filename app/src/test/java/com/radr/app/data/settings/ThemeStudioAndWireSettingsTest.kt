package com.radr.app.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.radr.app.sidecar.SidecarStatePublisher
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.ThemeTokens
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.WatchHudStyle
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

    @Test
    fun editKeepsBaseAcrossEditsAndResetReturnsToIt() {
        val selected = ThemeStudioReducer.select(start, second.id)!!
        val once = ThemeStudioReducer.edit(selected, selected.activeTokens.copy(hudAccent = "#123456"))
        val twice = ThemeStudioReducer.edit(once, once.activeTokens.copy(background = "#010203"))
        assertTrue(twice.isUnsavedEdit)
        assertEquals(second.id, twice.baseKey)
        assertEquals("#123456", twice.activeTokens.hudAccent)
        assertEquals(ThemeId.CUSTOM, twice.themeId)

        val reset = ThemeStudioReducer.reset(twice)
        assertEquals(second.id, reset.activeKey)
        assertEquals(second, reset.activeTokens)
    }

    @Test
    fun editSanitizesMalformedTokens() {
        val edited = ThemeStudioReducer.edit(start, start.activeTokens.copy(hudAccent = "red", majorRoads = start.activeTokens.majorRoads.copy(width = Float.NaN)))
        assertEquals(ThemeCatalog.DEFAULT.hudAccent.uppercase(), edited.activeTokens.hudAccent)
        assertTrue(edited.activeTokens.majorRoads.width.isFinite())
    }

    @Test
    fun saveCustomCapsListAndDeleteFallsBackToDefault() {
        assertNull(ThemeStudioReducer.saveCustom(start, "   "))
        var state = start
        repeat(ThemeStudioReducer.MAX_CUSTOM_THEMES + 3) { i ->
            state = ThemeStudioReducer.saveCustom(ThemeStudioReducer.edit(state, state.activeTokens), "Ride $i")!!
        }
        assertEquals(ThemeStudioReducer.MAX_CUSTOM_THEMES, state.customThemes.size)
        assertTrue(state.activeKey.startsWith(ThemeTokens.CUSTOM_PREFIX))
        assertEquals("Ride ${ThemeStudioReducer.MAX_CUSTOM_THEMES + 2}", state.activeTokens.label)

        val deleted = ThemeStudioReducer.deleteCustom(state, state.activeKey)
        assertEquals(ThemeCatalog.DEFAULT.id, deleted.activeKey)
        assertFalse(deleted.customThemes.any { it.id == state.activeKey })
    }

    @Test
    fun wireSettingsUsesStudioThemeAndOverlayGates() {
        val settings = RadrSettings(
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
    fun phoneAndWatchThemesStayIndependentAndCopyCleanly() {
        assertEquals(ThemeCatalog.DEFAULT_PHONE_DARK.id, start.phoneActiveKey)
        assertEquals(ThemeCatalog.DEFAULT.id, start.activeKey)

        val phoneAtlasDay = ThemeStudioReducer.select(start, ThemeTarget.PHONE, ThemeId.ATLAS_DAY.name)!!
        assertEquals(ThemeId.ATLAS_DAY.name, phoneAtlasDay.phoneActiveKey)
        assertEquals(ThemeCatalog.DEFAULT.id, phoneAtlasDay.activeKey)

        val watchVoltage = ThemeStudioReducer.select(phoneAtlasDay, ThemeTarget.WATCH, ThemeId.VOLTAGE.name)!!
        assertEquals(ThemeId.ATLAS_DAY.name, watchVoltage.phoneActiveKey)
        assertEquals(ThemeId.VOLTAGE.name, watchVoltage.activeKey)

        val copiedToPhone = ThemeStudioReducer.copyToOther(watchVoltage, ThemeTarget.WATCH)
        assertEquals(ThemeId.VOLTAGE.name, copiedToPhone.phoneActiveKey)
        assertEquals(ThemeId.VOLTAGE.name, copiedToPhone.activeKey)

        // Copying a phone-only built-in theme to Watch must become an unsaved watch edit rather than selecting a missing watch key.
        val phoneAtlasNight = ThemeStudioReducer.select(start, ThemeTarget.PHONE, ThemeId.ATLAS_NIGHT.name)!!
        val copiedPhoneOnlyToWatch = ThemeStudioReducer.copyToOther(phoneAtlasNight, ThemeTarget.PHONE)
        assertTrue(copiedPhoneOnlyToWatch.isUnsavedEdit)
        assertEquals(ThemeCatalog.forThemeId(ThemeId.ATLAS_NIGHT).background, copiedPhoneOnlyToWatch.activeTokens.background)
        assertFalse(copiedPhoneOnlyToWatch.activeKey == ThemeId.ATLAS_NIGHT.name)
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
        val repo = RadrPreferencesRepository(store)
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
        val repo = RadrPreferencesRepository(store)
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
        val repo = RadrPreferencesRepository(store)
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
        val repo = RadrPreferencesRepository(store)
        assertTrue(repo.settings.first().rideOnLockScreen)

        repo.setRideOnLockScreen(false)
        assertFalse(repo.settings.first().rideOnLockScreen)
    }
}
