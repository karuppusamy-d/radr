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
import com.radr.core.protocol.WatchHudStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Locale

internal val Context.radrDataStore: DataStore<Preferences> by preferencesDataStore(name = "radr_settings")

data class RadrSettings(
    val themeId: ThemeId = ThemeId.GREEN_CRT,
    val unitSystem: UnitSystem = defaultUnitSystemForLocale(Locale.getDefault()),
    val riderProfile: RiderProfile = RiderProfile.MOTORCYCLE,
    val hapticsEnabled: Boolean = true,
    val ttsEnabled: Boolean = false,
    val safetyNoticeAccepted: Boolean = false,
    val activeRegionFileName: String? = null,
    val darkTheme: Boolean = true,
    val seed: AppSeed = AppSeed.EMERALD,
    val hudStyle: WatchHudStyle = WatchHudStyle.CHASE_RADAR_3D,
    val camera3d: Boolean = true,
    val mapOverlays: Set<MapOverlay> = DEFAULT_MAP_OVERLAYS,
    val mapBaseStyle: MapBaseStyle = MapBaseStyle.OLED_STEALTH,
    // Null once the rider hand-tunes overlays, matching the prototype's CUSTOM preset state.
    val mapPreset: MapLayerPreset? = null,
    val mirrorHazards: Boolean = true,
    val motionLockout: Boolean = true,
    val locationPermissionPrompted: Boolean = false,
    val notificationPermissionPrompted: Boolean = false,
    val wifiOnlyDownloads: Boolean = true,
) {
    fun toWirePayload(timestampMs: Long = System.currentTimeMillis()): SettingsPayload = SettingsPayload(
        themeId = themeId,
        unitSystem = unitSystem,
        hapticsEnabled = hapticsEnabled,
        riderProfile = riderProfile,
        timestampMs = timestampMs,
        hudStyle = hudStyle,
        mirrorHazards = mirrorHazards && MapOverlay.HAZARDS in mapOverlays,
        showBuildings = MapOverlay.BUILDINGS in mapOverlays,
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
            darkTheme = prefs[KEY_DARK] ?: true,
            seed = enumOrNull<AppSeed>(prefs[KEY_SEED]) ?: AppSeed.EMERALD,
            hudStyle = enumOrNull<WatchHudStyle>(prefs[KEY_HUD])?.takeIf { it != WatchHudStyle.UNKNOWN } ?: WatchHudStyle.CHASE_RADAR_3D,
            camera3d = prefs[KEY_CAMERA_3D] ?: true,
            mapOverlays = prefs[KEY_OVERLAYS]?.let { raw -> raw.split(',').mapNotNull { enumOrNull<MapOverlay>(it) }.toSet() }
                ?: DEFAULT_MAP_OVERLAYS,
            mapBaseStyle = enumOrNull<MapBaseStyle>(prefs[KEY_BASE_STYLE]) ?: MapBaseStyle.OLED_STEALTH,
            mapPreset = enumOrNull<MapLayerPreset>(prefs[KEY_PRESET]),
            mirrorHazards = prefs[KEY_MIRROR_HAZARDS] ?: true,
            motionLockout = prefs[KEY_MOTION_LOCKOUT] ?: true,
            locationPermissionPrompted = prefs[KEY_LOCATION_PROMPTED] ?: false,
            notificationPermissionPrompted = prefs[KEY_NOTIFICATION_PROMPTED] ?: false,
            wifiOnlyDownloads = prefs[KEY_WIFI_ONLY_DOWNLOADS] ?: true,
        )
    }

    suspend fun setDarkTheme(dark: Boolean) {
        dataStore.edit { it[KEY_DARK] = dark }
    }

    suspend fun setSeed(seed: AppSeed) {
        dataStore.edit { it[KEY_SEED] = seed.name }
    }

    suspend fun setHudStyle(style: WatchHudStyle) {
        if (style == WatchHudStyle.UNKNOWN) return
        dataStore.edit { it[KEY_HUD] = style.name }
    }

    suspend fun setCamera3d(enabled: Boolean) {
        dataStore.edit { it[KEY_CAMERA_3D] = enabled }
    }

    suspend fun setMirrorHazards(enabled: Boolean) {
        dataStore.edit { it[KEY_MIRROR_HAZARDS] = enabled }
    }

    suspend fun setMotionLockout(enabled: Boolean) {
        dataStore.edit { it[KEY_MOTION_LOCKOUT] = enabled }
    }

    suspend fun setLocationPermissionPrompted(prompted: Boolean) {
        dataStore.edit { it[KEY_LOCATION_PROMPTED] = prompted }
    }

    suspend fun setNotificationPermissionPrompted(prompted: Boolean) {
        dataStore.edit { it[KEY_NOTIFICATION_PROMPTED] = prompted }
    }

    suspend fun setWifiOnlyDownloads(enabled: Boolean) {
        dataStore.edit { it[KEY_WIFI_ONLY_DOWNLOADS] = enabled }
    }

    suspend fun toggleOverlay(overlay: MapOverlay) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_OVERLAYS]?.split(',')?.mapNotNull { enumOrNull<MapOverlay>(it) }?.toSet() ?: DEFAULT_MAP_OVERLAYS
            val next = if (overlay in current) current - overlay else current + overlay
            prefs[KEY_OVERLAYS] = next.joinToString(",") { it.name }
            prefs.remove(KEY_PRESET)
        }
    }

    suspend fun setBaseStyle(style: MapBaseStyle) {
        dataStore.edit { prefs ->
            prefs[KEY_BASE_STYLE] = style.name
            prefs.remove(KEY_PRESET)
        }
    }

    suspend fun applyPreset(preset: MapLayerPreset) {
        dataStore.edit { prefs ->
            prefs[KEY_OVERLAYS] = preset.overlays.joinToString(",") { it.name }
            prefs[KEY_BASE_STYLE] = preset.baseStyle.name
            prefs[KEY_PRESET] = preset.name
        }
    }

    private inline fun <reified T : Enum<T>> enumOrNull(name: String?): T? =
        name?.let { raw -> enumValues<T>().firstOrNull { it.name == raw } }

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
        val KEY_DARK = booleanPreferencesKey("app_dark_theme")
        val KEY_SEED = stringPreferencesKey("app_seed")
        val KEY_HUD = stringPreferencesKey("watch_hud_style")
        val KEY_CAMERA_3D = booleanPreferencesKey("map_camera_3d")
        val KEY_OVERLAYS = stringPreferencesKey("map_overlays")
        val KEY_BASE_STYLE = stringPreferencesKey("map_base_style")
        val KEY_PRESET = stringPreferencesKey("map_preset")
        val KEY_MIRROR_HAZARDS = booleanPreferencesKey("mirror_hazards")
        val KEY_MOTION_LOCKOUT = booleanPreferencesKey("motion_lockout")
        val KEY_LOCATION_PROMPTED = booleanPreferencesKey("location_permission_prompted")
        val KEY_NOTIFICATION_PROMPTED = booleanPreferencesKey("notification_permission_prompted")
        val KEY_WIFI_ONLY_DOWNLOADS = booleanPreferencesKey("wifi_only_downloads")
    }
}
