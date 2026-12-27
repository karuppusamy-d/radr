package net.techbuz.ridehud.sidecar

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.ThemeTokensPayload
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import kotlinx.coroutines.flow.first
import java.util.Locale

private val Context.wearSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "ridehud_wear_settings")

data class PersistedWatchState(
    val settings: SettingsPayload,
    val themeTokens: ThemeTokensPayload?,
    val screenMode: WatchScreenMode = WatchScreenMode.ALWAYS_ON,
    val notificationPrompted: Boolean = false,
)

// Persists synced settings, HUD style, and the last theme token set so the watch renders correctly before the phone reconnects.
class WatchPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.wearSettingsDataStore)

    suspend fun load(): PersistedWatchState {
        val prefs = dataStore.data.first()
        val defaultUnits = when (Locale.getDefault().country.uppercase(Locale.US)) {
            "US", "LR", "MM" -> UnitSystem.IMPERIAL
            else -> UnitSystem.METRIC
        }
        val settings = SettingsPayload(
            themeId = enumOrNull<ThemeId>(prefs[KEY_THEME])?.takeIf { it != ThemeId.UNKNOWN } ?: ThemeId.PHOSPHOR,
            unitSystem = enumOrNull<UnitSystem>(prefs[KEY_UNITS])?.takeIf { it != UnitSystem.UNKNOWN } ?: defaultUnits,
            hapticsEnabled = prefs[KEY_HAPTICS] ?: true,
            riderProfile = enumOrNull<RiderProfile>(prefs[KEY_PROFILE])?.takeIf { it != RiderProfile.UNKNOWN } ?: RiderProfile.MOTORCYCLE,
            hudStyle = enumOrNull<WatchHudStyle>(prefs[KEY_HUD])?.takeIf { it != WatchHudStyle.UNKNOWN } ?: WatchHudStyle.CHASE_RADAR_3D,
            mirrorHazards = prefs[KEY_HAZARDS] ?: true,
            showBuildings = prefs[KEY_BUILDINGS] ?: true,
            freeRoamMap = prefs[KEY_FREE_ROAM] ?: false,
            languageTag = prefs[KEY_LANGUAGE_TAG],
            timestampMs = 0L,
        )
        val tokens = prefs[KEY_TOKENS]?.let { json ->
            runCatching { SidecarJson.decodeFromString<ThemeTokensPayload>(json) }.getOrNull()
        }
        return PersistedWatchState(
            settings = settings,
            themeTokens = tokens,
            screenMode = WatchScreenMode.fromStored(prefs[KEY_SCREEN_MODE], prefs[KEY_KEEP_SCREEN_ON]),
            notificationPrompted = prefs[KEY_NOTIFICATION_PROMPTED] ?: false,
        )
    }

    suspend fun save(settings: SettingsPayload) {
        dataStore.edit { prefs ->
            if (settings.themeId != ThemeId.UNKNOWN) prefs[KEY_THEME] = settings.themeId.name
            if (settings.unitSystem != UnitSystem.UNKNOWN) prefs[KEY_UNITS] = settings.unitSystem.name
            if (settings.riderProfile != RiderProfile.UNKNOWN) prefs[KEY_PROFILE] = settings.riderProfile.name
            if (settings.hudStyle != WatchHudStyle.UNKNOWN) prefs[KEY_HUD] = settings.hudStyle.name
            prefs[KEY_HAPTICS] = settings.hapticsEnabled
            prefs[KEY_HAZARDS] = settings.mirrorHazards
            prefs[KEY_BUILDINGS] = settings.showBuildings
            prefs[KEY_FREE_ROAM] = settings.freeRoamMap
            val lang = settings.languageTag?.takeIf { it.isNotBlank() }
            if (lang == null) prefs.remove(KEY_LANGUAGE_TAG) else prefs[KEY_LANGUAGE_TAG] = lang
        }
    }

    suspend fun savePrefsUpdate(
        unitSystem: UnitSystem? = null,
        hapticsEnabled: Boolean? = null,
        mirrorHazards: Boolean? = null,
        freeRoamMap: Boolean? = null,
    ) {
        dataStore.edit { prefs ->
            unitSystem?.takeIf { it != UnitSystem.UNKNOWN }?.let { prefs[KEY_UNITS] = it.name }
            hapticsEnabled?.let { prefs[KEY_HAPTICS] = it }
            mirrorHazards?.let { prefs[KEY_HAZARDS] = it }
            freeRoamMap?.let { prefs[KEY_FREE_ROAM] = it }
        }
    }

    suspend fun saveHudStyle(style: WatchHudStyle) {
        if (style == WatchHudStyle.UNKNOWN) return
        dataStore.edit { prefs -> prefs[KEY_HUD] = style.name }
    }

    suspend fun saveThemeTokens(payload: ThemeTokensPayload) {
        dataStore.edit { prefs -> prefs[KEY_TOKENS] = SidecarJson.encodeToString(payload) }
    }

    suspend fun saveScreenMode(mode: WatchScreenMode) {
        dataStore.edit { prefs -> prefs[KEY_SCREEN_MODE] = mode.name }
    }

    suspend fun saveNotificationPrompted(prompted: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_NOTIFICATION_PROMPTED] = prompted }
    }

    private inline fun <reified T : Enum<T>> enumOrNull(name: String?): T? =
        name?.let { raw -> enumValues<T>().firstOrNull { it.name == raw } }

    private companion object {
        val KEY_THEME = stringPreferencesKey("theme_id")
        val KEY_UNITS = stringPreferencesKey("unit_system")
        val KEY_HAPTICS = booleanPreferencesKey("haptics_enabled")
        val KEY_PROFILE = stringPreferencesKey("rider_profile")
        val KEY_HUD = stringPreferencesKey("hud_style")
        val KEY_HAZARDS = booleanPreferencesKey("mirror_hazards")
        val KEY_BUILDINGS = booleanPreferencesKey("show_buildings")
        val KEY_FREE_ROAM = booleanPreferencesKey("free_roam_map")
        val KEY_LANGUAGE_TAG = stringPreferencesKey("language_tag")
        val KEY_TOKENS = stringPreferencesKey("theme_tokens_json")
        // Only read, for riders who set it before the screen modes existed.
        val KEY_KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val KEY_SCREEN_MODE = stringPreferencesKey("screen_mode")
        val KEY_NOTIFICATION_PROMPTED = booleanPreferencesKey("notification_prompted")
    }
}
