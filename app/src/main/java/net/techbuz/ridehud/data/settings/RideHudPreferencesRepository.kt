package net.techbuz.ridehud.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.util.Locale

internal val Context.rideHudDataStore: DataStore<Preferences> by preferencesDataStore(name = "ridehud_settings")

data class RideHudSettings(
    val themeId: ThemeId = ThemeId.PHOSPHOR,
    val unitSystem: UnitSystem = defaultUnitSystemForLocale(Locale.getDefault()),
    val riderProfile: RiderProfile = RiderProfile.MOTORCYCLE,
    val hapticsEnabled: Boolean = true,
    val ttsEnabled: Boolean = false,
    val safetyNoticeAccepted: Boolean = false,
    // The terms of use for group rides, in their newest version.
    val groupTermsAccepted: Boolean = false,
    val themeMode: AppThemeMode = AppThemeMode.AUTO,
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
    val suggestMaps: Boolean = true,
    val mapPromptSnoozedUntilMs: Long = 0L,
    val watchFreeRoamMap: Boolean = false,
    val keepScreenOn: Boolean = true,
    val rideOnLockScreen: Boolean = true,
    val batterySaverDelay: BatterySaverDelay = BatterySaverDelay.OFF,
    val batterySaverLayout: BatterySaverLayout = BatterySaverLayout.WIREFRAME_MAP,
    val batterySaverPrompted: Boolean = false,
    val dimMapMotion: DimMapMotion = DimMapMotion.TEN_PER_SECOND,
    val positionRate: PositionRate = PositionRate.DEFAULT,
    val riderLook: RiderLook = RiderLook.DEFAULT,
    val developerReplayEnabled: Boolean = false,
    val studioHonorUnlocked: Boolean = false,
    // The rider chose Continue free in the support popup that the free features share.
    val supportPromptAnswered: Boolean = false,
    val basemap: CustomBasemapConfig = CustomBasemapConfig(),
    val routeAvoid: RouteAvoid = RouteAvoid(),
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
        freeRoamMap = watchFreeRoamMap,
    )
}

fun defaultUnitSystemForLocale(locale: Locale): UnitSystem = when (locale.country.uppercase(Locale.US)) {
    "US", "LR", "MM" -> UnitSystem.IMPERIAL
    else -> UnitSystem.METRIC
}

class RideHudPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
    private val defaultLocale: () -> Locale = { Locale.getDefault() },
) {
    constructor(context: Context) : this(
        context.applicationContext.rideHudDataStore,
        defaultLocale = { AppLocales.systemLocale(context.applicationContext) },
    )

    val settings: Flow<RideHudSettings> = dataStore.data.map { prefs ->
        RideHudSettings(
            themeId = prefs[KEY_THEME]?.let { runCatching { ThemeId.valueOf(it) }.getOrNull() }
                ?.takeIf { it != ThemeId.UNKNOWN } ?: ThemeId.PHOSPHOR,
            unitSystem = prefs[KEY_UNITS]?.let { runCatching { UnitSystem.valueOf(it) }.getOrNull() }
                ?.takeIf { it != UnitSystem.UNKNOWN } ?: defaultUnitSystemForLocale(defaultLocale()),
            riderProfile = prefs[KEY_PROFILE]?.let { runCatching { RiderProfile.valueOf(it) }.getOrNull() }
                ?.takeIf { it != RiderProfile.UNKNOWN } ?: RiderProfile.MOTORCYCLE,
            hapticsEnabled = prefs[KEY_HAPTICS] ?: true,
            ttsEnabled = prefs[KEY_TTS] ?: false,
            safetyNoticeAccepted = prefs[KEY_SAFETY_ACCEPTED] ?: false,
            groupTermsAccepted = (prefs[KEY_GROUP_TERMS] ?: 0) >= GROUP_TERMS_VERSION,
            themeMode = enumOrNull<AppThemeMode>(prefs[KEY_THEME_MODE])
                ?: prefs[KEY_DARK]?.let { if (it) AppThemeMode.DARK else AppThemeMode.LIGHT }
                ?: AppThemeMode.AUTO,
            darkTheme = when (enumOrNull<AppThemeMode>(prefs[KEY_THEME_MODE])) {
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.AUTO, null -> prefs[KEY_DARK] ?: true
            },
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
            suggestMaps = prefs[KEY_SUGGEST_MAPS] ?: true,
            mapPromptSnoozedUntilMs = prefs[KEY_MAP_PROMPT_SNOOZED_UNTIL] ?: 0L,
            watchFreeRoamMap = prefs[KEY_WATCH_FREE_ROAM] ?: false,
            keepScreenOn = prefs[KEY_KEEP_SCREEN_ON] ?: true,
            rideOnLockScreen = prefs[KEY_RIDE_ON_LOCK_SCREEN] ?: true,
            batterySaverDelay = enumOrNull<BatterySaverDelay>(prefs[KEY_BATTERY_SAVER_DELAY]) ?: BatterySaverDelay.OFF,
            batterySaverLayout = enumOrNull<BatterySaverLayout>(prefs[KEY_BATTERY_SAVER_LAYOUT]) ?: BatterySaverLayout.WIREFRAME_MAP,
            batterySaverPrompted = prefs[KEY_BATTERY_SAVER_PROMPTED] ?: false,
            dimMapMotion = enumOrNull<DimMapMotion>(prefs[KEY_DIM_MAP_MOTION]) ?: DimMapMotion.TEN_PER_SECOND,
            positionRate = enumOrNull<PositionRate>(prefs[KEY_POSITION_RATE]) ?: PositionRate.DEFAULT,
            riderLook = enumOrNull<RiderLook>(prefs[KEY_RIDER_LOOK]) ?: RiderLook.DEFAULT,
            developerReplayEnabled = prefs[KEY_DEV_REPLAY] ?: false,
            studioHonorUnlocked = prefs[KEY_STUDIO_HONOR_UNLOCKED] ?: false,
            supportPromptAnswered = prefs[KEY_SUPPORT_PROMPT_ANSWERED] ?: false,
            routeAvoid = RouteAvoid(
                highways = prefs[KEY_AVOID_HIGHWAYS] ?: false,
                tolls = prefs[KEY_AVOID_TOLLS] ?: false,
                ferries = prefs[KEY_AVOID_FERRIES] ?: false,
            ),
            basemap = CustomBasemapConfig(
                sourceType = enumOrNull<BasemapSourceType>(prefs[KEY_BASEMAP_SOURCE]) ?: BasemapSourceType.AUTOMATIC,
                customPmtilesPath = prefs[KEY_BASEMAP_PMTILES].orEmpty(),
                tileServerKind = enumOrNull<TileServerKind>(prefs[KEY_BASEMAP_TILE_KIND]) ?: TileServerKind.VECTOR,
                tileServerUrl = prefs[KEY_BASEMAP_TILE_URL] ?: CURATED_TILE_SERVER_PRESETS.first().url,
                tileServerLabel = prefs[KEY_BASEMAP_TILE_LABEL] ?: CURATED_TILE_SERVER_PRESETS.first().label,
                tileServerAttribution = prefs[KEY_BASEMAP_TILE_ATTRIBUTION] ?: CURATED_TILE_SERVER_PRESETS.first().attribution,
            ),
        )
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        dataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = mode.name
            when (mode) {
                AppThemeMode.DARK -> prefs[KEY_DARK] = true
                AppThemeMode.LIGHT -> prefs[KEY_DARK] = false
                AppThemeMode.AUTO -> prefs.remove(KEY_DARK)
            }
        }
    }

    suspend fun setDarkTheme(dark: Boolean) {
        setThemeMode(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT)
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

    // Turning suggestions back on also ends a snooze, so the rider sees the effect right away.
    suspend fun setSuggestMaps(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_SUGGEST_MAPS] = enabled
            prefs.remove(KEY_MAP_PROMPT_SNOOZED_UNTIL)
        }
    }

    suspend fun snoozeMapPrompt(untilEpochMs: Long) {
        dataStore.edit { it[KEY_MAP_PROMPT_SNOOZED_UNTIL] = untilEpochMs }
    }

    suspend fun setWatchFreeRoamMap(enabled: Boolean) {
        dataStore.edit { it[KEY_WATCH_FREE_ROAM] = enabled }
    }

    suspend fun setKeepScreenOn(enabled: Boolean) {
        dataStore.edit { it[KEY_KEEP_SCREEN_ON] = enabled }
    }

    suspend fun setRideOnLockScreen(enabled: Boolean) {
        dataStore.edit { it[KEY_RIDE_ON_LOCK_SCREEN] = enabled }
    }

    // Choosing a delay in Settings settles the preference, so the first-ride prompt is skipped.
    suspend fun setBatterySaverDelay(delay: BatterySaverDelay) {
        dataStore.edit { prefs ->
            prefs[KEY_BATTERY_SAVER_DELAY] = delay.name
            prefs[KEY_BATTERY_SAVER_PROMPTED] = true
        }
    }

    suspend fun setBatterySaverLayout(layout: BatterySaverLayout) {
        dataStore.edit { it[KEY_BATTERY_SAVER_LAYOUT] = layout.name }
    }

    suspend fun setPositionRate(rate: PositionRate) {
        dataStore.edit { it[KEY_POSITION_RATE] = rate.name }
    }

    suspend fun setRiderLook(look: RiderLook) {
        dataStore.edit { it[KEY_RIDER_LOOK] = look.name }
    }

    suspend fun setDimMapMotion(motion: DimMapMotion) {
        dataStore.edit { it[KEY_DIM_MAP_MOTION] = motion.name }
    }

    suspend fun completeBatterySaverPrompt(delay: BatterySaverDelay, layout: BatterySaverLayout) {
        dataStore.edit { prefs ->
            prefs[KEY_BATTERY_SAVER_PROMPTED] = true
            prefs[KEY_BATTERY_SAVER_DELAY] = delay.name
            prefs[KEY_BATTERY_SAVER_LAYOUT] = layout.name
        }
    }

    // Persists a combined watch SET_PREFS patch atomically in one DataStore transaction.
    suspend fun applyWatchPrefs(
        unitSystem: UnitSystem? = null,
        hapticsEnabled: Boolean? = null,
        mirrorHazards: Boolean? = null,
        watchFreeRoamMap: Boolean? = null,
    ) {
        dataStore.edit { prefs ->
            unitSystem?.takeIf { it != UnitSystem.UNKNOWN }?.let { prefs[KEY_UNITS] = it.name }
            hapticsEnabled?.let { prefs[KEY_HAPTICS] = it }
            mirrorHazards?.let { prefs[KEY_MIRROR_HAZARDS] = it }
            watchFreeRoamMap?.let { prefs[KEY_WATCH_FREE_ROAM] = it }
        }
    }

    suspend fun setDeveloperReplayEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_DEV_REPLAY] = enabled }
    }

    suspend fun setStudioHonorUnlocked(unlocked: Boolean) {
        dataStore.edit { it[KEY_STUDIO_HONOR_UNLOCKED] = unlocked }
    }

    suspend fun setSupportPromptAnswered() {
        dataStore.edit { it[KEY_SUPPORT_PROMPT_ANSWERED] = true }
    }

    suspend fun setBasemap(config: CustomBasemapConfig) {
        dataStore.edit { prefs ->
            prefs[KEY_BASEMAP_SOURCE] = config.sourceType.name
            prefs[KEY_BASEMAP_PMTILES] = config.customPmtilesPath.trim()
            prefs[KEY_BASEMAP_TILE_KIND] = config.tileServerKind.name
            prefs[KEY_BASEMAP_TILE_URL] = config.tileServerUrl.trim()
            prefs[KEY_BASEMAP_TILE_LABEL] = config.tileServerLabel.trim()
            prefs[KEY_BASEMAP_TILE_ATTRIBUTION] = config.tileServerAttribution.trim()
        }
    }

    suspend fun toggleOverlay(overlay: MapOverlay) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_OVERLAYS]?.split(',')?.mapNotNull { enumOrNull<MapOverlay>(it) }?.toSet() ?: DEFAULT_MAP_OVERLAYS
            val next = if (overlay in current) current - overlay else current + overlay
            prefs[KEY_OVERLAYS] = next.joinToString(",") { it.name }
            prefs.remove(KEY_PRESET)
        }
    }

    suspend fun setRouteAvoid(avoid: RouteAvoid) {
        dataStore.edit { prefs ->
            prefs[KEY_AVOID_HIGHWAYS] = avoid.highways
            prefs[KEY_AVOID_TOLLS] = avoid.tolls
            prefs[KEY_AVOID_FERRIES] = avoid.ferries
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

    suspend fun acceptGroupTerms() {
        try {
            dataStore.edit { it[KEY_GROUP_TERMS] = GROUP_TERMS_VERSION }
        } catch (_: IOException) {
            // A full phone asks again with the next ride.
        }
    }

    private companion object {
        val KEY_THEME = stringPreferencesKey("theme_id")
        val KEY_UNITS = stringPreferencesKey("unit_system")
        val KEY_PROFILE = stringPreferencesKey("rider_profile")
        val KEY_HAPTICS = booleanPreferencesKey("haptics_enabled")
        val KEY_TTS = booleanPreferencesKey("tts_enabled")
        val KEY_SAFETY_ACCEPTED = booleanPreferencesKey("safety_notice_accepted")
        val KEY_GROUP_TERMS = intPreferencesKey("group_terms_version")

        // One more after an important change to web/terms/index.html, and every rider is asked again.
        const val GROUP_TERMS_VERSION = 1
        val KEY_THEME_MODE = stringPreferencesKey("app_theme_mode")
        val KEY_DARK = booleanPreferencesKey("app_dark_theme")
        val KEY_SEED = stringPreferencesKey("app_seed")
        val KEY_HUD = stringPreferencesKey("watch_hud_style")
        val KEY_CAMERA_3D = booleanPreferencesKey("map_camera_3d")
        val KEY_AVOID_HIGHWAYS = booleanPreferencesKey("avoid_highways")
        val KEY_AVOID_TOLLS = booleanPreferencesKey("avoid_tolls")
        val KEY_AVOID_FERRIES = booleanPreferencesKey("avoid_ferries")
        val KEY_OVERLAYS = stringPreferencesKey("map_overlays")
        val KEY_BASE_STYLE = stringPreferencesKey("map_base_style")
        val KEY_PRESET = stringPreferencesKey("map_preset")
        val KEY_MIRROR_HAZARDS = booleanPreferencesKey("mirror_hazards")
        val KEY_MOTION_LOCKOUT = booleanPreferencesKey("motion_lockout")
        val KEY_LOCATION_PROMPTED = booleanPreferencesKey("location_permission_prompted")
        val KEY_NOTIFICATION_PROMPTED = booleanPreferencesKey("notification_permission_prompted")
        val KEY_WIFI_ONLY_DOWNLOADS = booleanPreferencesKey("wifi_only_downloads")
        val KEY_SUGGEST_MAPS = booleanPreferencesKey("suggest_maps")
        val KEY_MAP_PROMPT_SNOOZED_UNTIL = longPreferencesKey("map_prompt_snoozed_until")
        val KEY_WATCH_FREE_ROAM = booleanPreferencesKey("watch_free_roam_map")
        val KEY_KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val KEY_RIDE_ON_LOCK_SCREEN = booleanPreferencesKey("ride_on_lock_screen")
        val KEY_BATTERY_SAVER_DELAY = stringPreferencesKey("battery_saver_delay")
        val KEY_BATTERY_SAVER_LAYOUT = stringPreferencesKey("battery_saver_layout")
        val KEY_BATTERY_SAVER_PROMPTED = booleanPreferencesKey("battery_saver_prompted")
        val KEY_DIM_MAP_MOTION = stringPreferencesKey("dim_map_motion")
        val KEY_POSITION_RATE = stringPreferencesKey("group_position_rate")
        val KEY_RIDER_LOOK = stringPreferencesKey("group_rider_look")
        val KEY_DEV_REPLAY = booleanPreferencesKey("developer_replay_enabled")
        val KEY_STUDIO_HONOR_UNLOCKED = booleanPreferencesKey("studio_honor_unlocked")
        val KEY_SUPPORT_PROMPT_ANSWERED = booleanPreferencesKey("support_prompt_answered")
        val KEY_BASEMAP_SOURCE = stringPreferencesKey("basemap_source_type")
        val KEY_BASEMAP_PMTILES = stringPreferencesKey("basemap_custom_pmtiles")
        val KEY_BASEMAP_TILE_KIND = stringPreferencesKey("basemap_tile_kind")
        val KEY_BASEMAP_TILE_URL = stringPreferencesKey("basemap_tile_url")
        val KEY_BASEMAP_TILE_LABEL = stringPreferencesKey("basemap_tile_label")
        val KEY_BASEMAP_TILE_ATTRIBUTION = stringPreferencesKey("basemap_tile_attribution")
    }
}
