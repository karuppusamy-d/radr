package com.radr.app.sidecar

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.UnitSystem
import kotlinx.coroutines.flow.first
import java.util.Locale

private val Context.wearSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "radr_wear_settings")

// Persists synced theme, unit system, and haptic preferences on the watch across process restarts.
class WatchPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.wearSettingsDataStore)

    suspend fun load(): SettingsPayload {
        val prefs = dataStore.data.first()
        val defaultUnits = when (Locale.getDefault().country.uppercase(Locale.US)) {
            "US", "LR", "MM" -> UnitSystem.IMPERIAL
            else -> UnitSystem.METRIC
        }
        return SettingsPayload(
            themeId = prefs[KEY_THEME]?.let { runCatching { ThemeId.valueOf(it) }.getOrNull() }
                ?.takeIf { it != ThemeId.UNKNOWN } ?: ThemeId.GREEN_CRT,
            unitSystem = prefs[KEY_UNITS]?.let { runCatching { UnitSystem.valueOf(it) }.getOrNull() }
                ?.takeIf { it != UnitSystem.UNKNOWN } ?: defaultUnits,
            hapticsEnabled = prefs[KEY_HAPTICS] ?: true,
            timestampMs = 0L,
        )
    }

    suspend fun save(settings: SettingsPayload) {
        dataStore.edit { prefs ->
            if (settings.themeId != ThemeId.UNKNOWN) prefs[KEY_THEME] = settings.themeId.name
            if (settings.unitSystem != UnitSystem.UNKNOWN) prefs[KEY_UNITS] = settings.unitSystem.name
            prefs[KEY_HAPTICS] = settings.hapticsEnabled
        }
    }

    private companion object {
        val KEY_THEME = stringPreferencesKey("theme_id")
        val KEY_UNITS = stringPreferencesKey("unit_system")
        val KEY_HAPTICS = booleanPreferencesKey("haptics_enabled")
    }
}
