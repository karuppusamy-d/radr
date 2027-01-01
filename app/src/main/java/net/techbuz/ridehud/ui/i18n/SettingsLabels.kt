package net.techbuz.ridehud.ui.i18n

import android.content.Context
import androidx.annotation.StringRes
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.account.AccountSyncBadge
import net.techbuz.ridehud.data.account.SyncScope
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.settings.AppSeed
import net.techbuz.ridehud.data.settings.AppThemeMode
import net.techbuz.ridehud.data.settings.BasemapSourceType
import net.techbuz.ridehud.data.settings.BatterySaverDelay
import net.techbuz.ridehud.data.settings.BatterySaverLayout
import net.techbuz.ridehud.data.settings.DimMapMotion
import net.techbuz.ridehud.data.settings.PositionRate
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapLayerPreset
import net.techbuz.ridehud.data.settings.MapOverlay
import net.techbuz.ridehud.data.settings.ThemeTarget
import net.techbuz.ridehud.data.settings.TileServerKind
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.ThemeTokens

@StringRes
fun MapOverlay.titleRes(): Int = when (this) {
    MapOverlay.HAZARDS -> R.string.map_overlay_hazards_title
    MapOverlay.BUILDINGS -> R.string.map_overlay_buildings_title
    MapOverlay.LABELS -> R.string.map_overlay_labels_title
    MapOverlay.BIKE_LANES -> R.string.map_overlay_bike_lanes_title
    MapOverlay.POIS -> R.string.map_overlay_pois_title
    MapOverlay.PMTILES_BOUNDS -> R.string.map_overlay_pmtiles_bounds_title
}

@StringRes
fun MapOverlay.descriptionRes(): Int = when (this) {
    MapOverlay.HAZARDS -> R.string.map_overlay_hazards_desc
    MapOverlay.BUILDINGS -> R.string.map_overlay_buildings_desc
    MapOverlay.LABELS -> R.string.map_overlay_labels_desc
    MapOverlay.BIKE_LANES -> R.string.map_overlay_bike_lanes_desc
    MapOverlay.POIS -> R.string.map_overlay_pois_desc
    MapOverlay.PMTILES_BOUNDS -> R.string.map_overlay_pmtiles_bounds_desc
}

@StringRes
fun MapBaseStyle.titleRes(): Int = when (this) {
    MapBaseStyle.OLED_STEALTH -> R.string.map_base_style_oled_stealth_title
    MapBaseStyle.SLATE_NIGHT -> R.string.map_base_style_slate_night_title
    MapBaseStyle.DAY_CONTRAST -> R.string.map_base_style_day_contrast_title
}

@StringRes
fun MapBaseStyle.descriptionRes(): Int = when (this) {
    MapBaseStyle.OLED_STEALTH -> R.string.map_base_style_oled_stealth_desc
    MapBaseStyle.SLATE_NIGHT -> R.string.map_base_style_slate_night_desc
    MapBaseStyle.DAY_CONTRAST -> R.string.map_base_style_day_contrast_desc
}

@StringRes
fun MapLayerPreset.titleRes(): Int = when (this) {
    MapLayerPreset.STEALTH_HUD -> R.string.map_layer_preset_stealth_hud
    MapLayerPreset.MOTO_TOURING -> R.string.map_layer_preset_moto_touring
    MapLayerPreset.URBAN_BIKE -> R.string.map_layer_preset_urban_bike
    MapLayerPreset.DAYLIGHT -> R.string.map_layer_preset_daylight
}

@StringRes
fun AppThemeMode.titleRes(): Int = when (this) {
    AppThemeMode.AUTO -> R.string.app_theme_mode_auto
    AppThemeMode.LIGHT -> R.string.app_theme_mode_light
    AppThemeMode.DARK -> R.string.app_theme_mode_dark
}

@StringRes
fun AppSeed.titleRes(): Int = when (this) {
    AppSeed.EMERALD -> R.string.app_seed_emerald
    AppSeed.CYAN -> R.string.app_seed_cyan
    AppSeed.AMBER -> R.string.app_seed_amber
    AppSeed.VIOLET -> R.string.app_seed_violet
}

@StringRes
fun BasemapSourceType.titleRes(): Int = when (this) {
    BasemapSourceType.AUTOMATIC -> R.string.basemap_source_automatic_title
    BasemapSourceType.CUSTOM_PMTILES -> R.string.basemap_source_custom_pmtiles_title
    BasemapSourceType.TILE_SERVER -> R.string.basemap_source_tile_server_title
}

@StringRes
fun BasemapSourceType.descriptionRes(): Int = when (this) {
    BasemapSourceType.AUTOMATIC -> R.string.basemap_source_automatic_desc
    BasemapSourceType.CUSTOM_PMTILES -> R.string.basemap_source_custom_pmtiles_desc
    BasemapSourceType.TILE_SERVER -> R.string.basemap_source_tile_server_desc
}

@StringRes
fun TileServerKind.titleRes(): Int = when (this) {
    TileServerKind.VECTOR -> R.string.tile_server_kind_vector_title
    TileServerKind.TILEJSON -> R.string.tile_server_kind_tilejson_title
    TileServerKind.RASTER -> R.string.tile_server_kind_raster_title
}

@StringRes
fun TileServerKind.descriptionRes(): Int = when (this) {
    TileServerKind.VECTOR -> R.string.tile_server_kind_vector_desc
    TileServerKind.TILEJSON -> R.string.tile_server_kind_tilejson_desc
    TileServerKind.RASTER -> R.string.tile_server_kind_raster_desc
}

@StringRes
fun BatterySaverDelay.labelRes(): Int = when (this) {
    BatterySaverDelay.OFF -> R.string.battery_saver_delay_off
    BatterySaverDelay.SECONDS_15 -> R.string.battery_saver_delay_15s
    BatterySaverDelay.SECONDS_30 -> R.string.battery_saver_delay_30s
    BatterySaverDelay.SECONDS_60 -> R.string.battery_saver_delay_60s
}

@StringRes
fun BatterySaverLayout.titleRes(): Int = when (this) {
    BatterySaverLayout.WIREFRAME_MAP -> R.string.battery_saver_layout_wireframe_title
    BatterySaverLayout.TURN_ONLY -> R.string.battery_saver_layout_turn_only_title
    BatterySaverLayout.CORRIDOR_STRIP -> R.string.battery_saver_layout_corridor_title
}

@StringRes
fun BatterySaverLayout.shortLabelRes(): Int = when (this) {
    BatterySaverLayout.WIREFRAME_MAP -> R.string.battery_saver_layout_wireframe_short
    BatterySaverLayout.TURN_ONLY -> R.string.battery_saver_layout_turn_only_short
    BatterySaverLayout.CORRIDOR_STRIP -> R.string.battery_saver_layout_corridor_short
}

@StringRes
fun DimMapMotion.labelRes(): Int = when (this) {
    DimMapMotion.SMOOTH -> R.string.dim_map_motion_smooth
    DimMapMotion.TEN_PER_SECOND -> R.string.dim_map_motion_10ps
    DimMapMotion.ONCE_PER_SECOND -> R.string.dim_map_motion_1ps
}

@StringRes
fun PositionRate.labelRes(): Int = when (this) {
    PositionRate.EVERY_2_SECONDS -> R.string.position_rate_2s
    PositionRate.EVERY_5_SECONDS -> R.string.position_rate_5s
    PositionRate.EVERY_10_SECONDS -> R.string.position_rate_10s
}

@StringRes
fun RiderLook.labelRes(): Int = when (this) {
    RiderLook.ON_ROAD -> R.string.rider_look_on_road
    RiderLook.PIN -> R.string.rider_look_pin
    RiderLook.DIRECTION -> R.string.rider_look_direction
    RiderLook.COLORS -> R.string.rider_look_colors
    RiderLook.DOT -> R.string.rider_look_dot
}

@StringRes
fun SyncScope.titleRes(): Int = when (this) {
    SyncScope.SAVED_PINS_ROUTES -> R.string.sync_scope_saved_pins_routes
    SyncScope.THEMES_LAYERS -> R.string.sync_scope_themes_layers
    SyncScope.RIDER_WATCH_PREFS -> R.string.sync_scope_rider_watch_prefs
    SyncScope.RIDE_HISTORY -> R.string.sync_scope_ride_history
}

@StringRes
fun AccountSyncBadge.labelRes(): Int = when (this) {
    AccountSyncBadge.SIGN_IN_AGAIN -> R.string.account_badge_sign_in_again
    AccountSyncBadge.SYNCED -> R.string.account_badge_synced
    AccountSyncBadge.SIGNED_IN -> R.string.account_badge_signed_in
    AccountSyncBadge.GUEST -> R.string.account_badge_guest
    AccountSyncBadge.LOCAL_ONLY -> R.string.account_badge_local_only
}

@StringRes
fun ThemeTarget.labelRes(): Int = when (this) {
    ThemeTarget.PHONE -> R.string.theme_target_phone
    ThemeTarget.WATCH -> R.string.theme_target_watch
}

@StringRes
fun RideHudTier.planNameRes(): Int = when (this) {
    RideHudTier.FREE -> R.string.tier_name_free
    RideHudTier.PRO_LIFETIME -> R.string.tier_name_lifetime
    RideHudTier.PRO_SUBSCRIPTION -> R.string.tier_name_subscription
}

// Built-in theme proper names stay unlocalized; only their descriptive taglines are translated.
@StringRes
fun themeInspirationRes(themeId: String): Int? = when (themeId) {
    ThemeId.ATLAS_DAY.name -> R.string.theme_inspiration_atlas_day
    ThemeId.ATLAS_NIGHT.name -> R.string.theme_inspiration_atlas_night
    ThemeId.DUSK_SLATE.name -> R.string.theme_inspiration_dusk_slate
    ThemeId.PHOSPHOR.name -> R.string.theme_inspiration_phosphor
    ThemeId.VOLTAGE.name -> R.string.theme_inspiration_voltage
    ThemeId.SYNTHWAVE.name -> R.string.theme_inspiration_synthwave
    ThemeId.WIREFRAME.name -> R.string.theme_inspiration_wireframe
    ThemeId.PIT_LANE.name -> R.string.theme_inspiration_pit_lane
    ThemeId.LAPIS.name -> R.string.theme_inspiration_lapis
    ThemeId.DEEP_SWEEP.name -> R.string.theme_inspiration_deep_sweep
    ThemeId.WET_ASPHALT.name -> R.string.theme_inspiration_wet_asphalt
    ThemeId.MOONLESS.name -> R.string.theme_inspiration_moonless
    else -> if (themeId.startsWith(ThemeTokens.CUSTOM_PREFIX)) R.string.studio_saved_by_you else null
}

fun ThemeTokens.localizedInspiration(context: Context): String {
    themeInspirationRes(id)?.let { return context.getString(it) }
    if (inspiration.isBlank() || inspiration == LEGACY_CUSTOM_INSPIRATION) {
        return context.getString(R.string.studio_saved_by_you)
    }
    return inspiration
}

private const val LEGACY_CUSTOM_INSPIRATION = "Saved by you"
