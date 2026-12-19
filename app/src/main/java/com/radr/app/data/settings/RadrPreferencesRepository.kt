package com.radr.app.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.UnitSystem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Locale

private val Context.radrDataStore: DataStore<Preferences> by preferencesDataStore(name = "radr_settings")

data class RadrSettings(
    val themeId: ThemeId = ThemeId.GREEN_CRT,
    val unitSystem: UnitSystem = defaultUnitSystemForLocale(Locale.getDefault()),
    val riderProfile: RiderProfile = RiderProfile.MOTORCYCLE,
    val hapticsEnabled: Boolean = true,
    val ttsEnabled: Boolean = false,
    val safetyNoticeAccepted: Boolean = false,
    val activeRegionFileName: String? = null,
) {
    fun toWirePayload(timestampMs: Long = System.currentTimeMillis()): SettingsPayload = SettingsPayload(
        themeId = themeId,
        unitSystem = unitSystem,
        hapticsEnabled = hapticsEnabled,
        riderProfile = riderProfile,
        timestampMs = timestampMs,
    )
}

fun defaultUnitSystemForLocale(locale: Locale): UnitSystem = when (locale.country.uppercase(Locale.US)) {
    "US", "LR", "MM" -> UnitSystem.IMPERIAL
    else -> UnitSystem.METRIC
}

class RadrPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
    private val defaultLocale: () -> Locale = { Locale.getDefault() },
) {
    constructor(context: Context) : this(context.applicationContext.radrDataStore)

    val settings: Flow<RadrSettings> = dataStore.data.map { prefs ->
        RadrSettings(
            themeId = prefs[KEY_THEME]?.let { runCatching { ThemeId.valueOf(it) }.getOrNull() }
                ?.takeIf { it != ThemeId.UNKNOWN } ?: ThemeId.GREEN_CRT,
            unitSystem = prefs[KEY_UNITS]?.let { runCatching { UnitSystem.valueOf(it) }.getOrNull() }
                ?.takeIf { it != UnitSystem.UNKNOWN } ?: defaultUnitSystemForLocale(defaultLocale()),
            riderProfile = prefs[KEY_PROFILE]?.let { runCatching { RiderProfile.valueOf(it) }.getOrNull() }
                ?.takeIf { it != RiderProfile.UNKNOWN } ?: RiderProfile.MOTORCYCLE,
            hapticsEnabled = prefs[KEY_HAPTICS] ?: true,
            ttsEnabled = prefs[KEY_TTS] ?: false,
            safetyNoticeAccepted = prefs[KEY_SAFETY_ACCEPTED] ?: false,
            activeRegionFileName = prefs[KEY_ACTIVE_REGION],
        )
    }

    suspend fun setTheme(themeId: ThemeId) {
        if (themeId == ThemeId.UNKNOWN) return
        dataStore.edit { it[KEY_THEME] = themeId.name }
    }

    suspend fun setUnitSystem(unitSystem: UnitSystem) {
        if (unitSystem == UnitSystem.UNKNOWN) return
        dataStore.edit { it[KEY_UNITS] = unitSystem.name }
    }

    suspend fun setRiderProfile(profile: RiderProfile) {
        if (profile == RiderProfile.UNKNOWN) return
        dataStore.edit { it[KEY_PROFILE] = profile.name }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_HAPTICS] = enabled }
    }

    suspend fun setTtsEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_TTS] = enabled }
    }

    suspend fun setSafetyNoticeAccepted(accepted: Boolean) {
        dataStore.edit { it[KEY_SAFETY_ACCEPTED] = accepted }
    }

    suspend fun setActiveRegion(fileName: String?) {
        dataStore.edit { prefs ->
            if (fileName == null) prefs.remove(KEY_ACTIVE_REGION) else prefs[KEY_ACTIVE_REGION] = fileName
        }
    }

    private companion object {
        val KEY_THEME = stringPreferencesKey("theme_id")
        val KEY_UNITS = stringPreferencesKey("unit_system")
        val KEY_PROFILE = stringPreferencesKey("rider_profile")
        val KEY_HAPTICS = booleanPreferencesKey("haptics_enabled")
        val KEY_TTS = booleanPreferencesKey("tts_enabled")
        val KEY_SAFETY_ACCEPTED = booleanPreferencesKey("safety_notice_accepted")
        val KEY_ACTIVE_REGION = stringPreferencesKey("active_region_file")
    }
}
