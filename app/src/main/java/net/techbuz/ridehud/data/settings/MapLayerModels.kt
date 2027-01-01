package net.techbuz.ridehud.data.settings

import android.content.Context
import androidx.annotation.StringRes
import net.techbuz.ridehud.R
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.core.protocol.LayerStyleToken
import net.techbuz.ridehud.core.protocol.ThemeTokens

enum class MapOverlay(
    val title: String,
    val description: String,
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
) {
    // Names are saved with the settings; one that no longer exists, such as TRAFFIC, is skipped when they are read.
    HAZARDS("Speed Cameras & Hazards", "Hazard blips on the map and the watch radar", R.string.map_overlay_hazards_title, R.string.map_overlay_hazards_desc),
    BUILDINGS("3D Building Footprints", "Extruded footprints in the 3D camera", R.string.map_overlay_buildings_title, R.string.map_overlay_buildings_desc),
    LABELS("Street & Area Labels", "Road and place names", R.string.map_overlay_labels_title, R.string.map_overlay_labels_desc),
    BIKE_LANES("Bike Lanes & Scenic Loops", "Cycleways and paths", R.string.map_overlay_bike_lanes_title, R.string.map_overlay_bike_lanes_desc),
    POIS("Fuel, Emergency & Rider Stops", "Fuel, hospitals, police, toilets, stations, airports, food, hotels and ATMs", R.string.map_overlay_pois_title, R.string.map_overlay_pois_desc),
    PMTILES_BOUNDS("Offline PMTiles Boundary", "Outline of your downloaded regions", R.string.map_overlay_pmtiles_bounds_title, R.string.map_overlay_pmtiles_bounds_desc),
    ;

    fun displayTitle(context: Context): String = AppLocales.localizedContext(context).getString(titleRes)

    fun displayDescription(context: Context): String = AppLocales.localizedContext(context).getString(descriptionRes)
}

val DEFAULT_MAP_OVERLAYS: Set<MapOverlay> = setOf(MapOverlay.HAZARDS, MapOverlay.BUILDINGS, MapOverlay.LABELS, MapOverlay.POIS)

// Phone-map base looks; the watch keeps the theme's OLED tokens regardless of this choice.
enum class MapBaseStyle(
    val title: String,
    val description: String,
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
) {
    OLED_STEALTH("OLED Stealth", "Theme colors on true black", R.string.map_base_style_oled_title, R.string.map_base_style_oled_desc),
    SLATE_NIGHT("Slate Night", "Blue-gray night palette", R.string.map_base_style_slate_title, R.string.map_base_style_slate_desc),
    DAY_CONTRAST("Day Contrast", "Light map for bright sun", R.string.map_base_style_day_title, R.string.map_base_style_day_desc),
    ;

    fun displayTitle(context: Context): String = AppLocales.localizedContext(context).getString(titleRes)

    fun displayDescription(context: Context): String = AppLocales.localizedContext(context).getString(descriptionRes)

    fun applyTo(tokens: ThemeTokens): ThemeTokens = when (this) {
        OLED_STEALTH -> tokens
        SLATE_NIGHT -> tokens.copy(
            background = "#0B1118",
            water = tokens.water.copy(color = "#071B2D"),
            buildings = tokens.buildings.copy(color = "#121B26"),
            minorRoads = tokens.minorRoads.copy(color = "#1D2B3B"),
            mediumRoads = tokens.mediumRoads.copy(color = "#334A63"),
            majorRoads = tokens.majorRoads.copy(color = "#60A5FA"),
            labels = tokens.labels.copy(color = "#CBD5E1"),
        )
        DAY_CONTRAST -> tokens.copy(
            background = "#EEF2F6",
            water = tokens.water.copy(color = "#CBE2F5"),
            buildings = tokens.buildings.copy(color = "#DDE4EC"),
            minorRoads = tokens.minorRoads.copy(color = "#CBD5E1"),
            mediumRoads = tokens.mediumRoads.copy(color = "#94A3B8"),
            majorRoads = tokens.majorRoads.copy(color = "#1E293B"),
            labels = tokens.labels.copy(color = "#0F172A"),
        )
    }
}

enum class MapLayerPreset(
    val title: String,
    val overlays: Set<MapOverlay>,
    val baseStyle: MapBaseStyle,
    @StringRes val titleRes: Int,
) {
    STEALTH_HUD("Stealth HUD", setOf(MapOverlay.HAZARDS), MapBaseStyle.OLED_STEALTH, R.string.map_preset_stealth_hud),
    MOTO_TOURING(
        "Moto Touring",
        setOf(MapOverlay.HAZARDS, MapOverlay.BUILDINGS, MapOverlay.LABELS, MapOverlay.POIS),
        MapBaseStyle.OLED_STEALTH,
        R.string.map_preset_moto_touring,
    ),
    URBAN_BIKE(
        "Urban Bike",
        setOf(MapOverlay.BUILDINGS, MapOverlay.LABELS, MapOverlay.BIKE_LANES, MapOverlay.POIS),
        MapBaseStyle.SLATE_NIGHT,
        R.string.map_preset_urban_bike,
    ),
    DAYLIGHT(
        "Daylight",
        setOf(MapOverlay.HAZARDS, MapOverlay.BUILDINGS, MapOverlay.LABELS),
        MapBaseStyle.DAY_CONTRAST,
        R.string.map_preset_daylight,
    ),
    ;

    fun displayTitle(context: Context): String = AppLocales.localizedContext(context).getString(titleRes)
}

enum class AppThemeMode(val title: String, @StringRes val titleRes: Int) {
    AUTO("Auto", R.string.app_theme_mode_auto),
    LIGHT("Light", R.string.app_theme_mode_light),
    DARK("Dark", R.string.app_theme_mode_dark),
    ;

    fun displayTitle(context: Context): String = AppLocales.localizedContext(context).getString(titleRes)

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        AUTO -> systemDark
        LIGHT -> false
        DARK -> true
    }
}

enum class AppSeed(val title: String, val swatchHex: Long, @StringRes val titleRes: Int) {
    EMERALD("Emerald", 0xFF6EE79C, R.string.app_seed_emerald),
    CYAN("Cyan", 0xFF5CE1F6, R.string.app_seed_cyan),
    AMBER("Amber", 0xFFFFB77C, R.string.app_seed_amber),
    VIOLET("Violet", 0xFFD0BCFF, R.string.app_seed_violet),
    ;

    fun displayTitle(context: Context): String = AppLocales.localizedContext(context).getString(titleRes)
}

enum class BasemapSourceType(
    val title: String,
    val description: String,
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
) {
    AUTOMATIC("Automatic", "Your downloaded regions, and OpenFreeMap online everywhere else", R.string.basemap_source_automatic_title, R.string.basemap_source_automatic_desc),
    CUSTOM_PMTILES("Custom .pmtiles", "Local or remote Protomaps .pmtiles archive", R.string.basemap_source_custom_pmtiles_title, R.string.basemap_source_custom_pmtiles_desc),
    TILE_SERVER("Custom Tile Server", "Vector style JSON, TileJSON, or XYZ raster tile URL", R.string.basemap_source_tile_server_title, R.string.basemap_source_tile_server_desc),
    ;

    fun displayTitle(context: Context): String = AppLocales.localizedContext(context).getString(titleRes)

    fun displayDescription(context: Context): String = AppLocales.localizedContext(context).getString(descriptionRes)
}

enum class TileServerKind(
    val title: String,
    val description: String,
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
) {
    VECTOR("Style JSON / XYZ", "Complete MapLibre style JSON URL or vector {z}/{x}/{y} tiles", R.string.tile_server_kind_vector_title, R.string.tile_server_kind_vector_desc),
    TILEJSON("Vector TileJSON", "TileJSON URL for a Protomaps v4 vector tile source", R.string.tile_server_kind_tilejson_title, R.string.tile_server_kind_tilejson_desc),
    RASTER("XYZ Raster", "PNG/WebP {z}/{x}/{y} tiles (Theme Studio layer recoloring off)", R.string.tile_server_kind_raster_title, R.string.tile_server_kind_raster_desc),
    ;

    fun displayTitle(context: Context): String = AppLocales.localizedContext(context).getString(titleRes)

    fun displayDescription(context: Context): String = AppLocales.localizedContext(context).getString(descriptionRes)
}

data class TileServerPreset(
    val id: String,
    val label: String,
    val kind: TileServerKind,
    val url: String,
    val attribution: String,
)

// The credit OpenFreeMap asks for, in full: https://openfreemap.org/quick_start/
const val OPENFREEMAP_ATTRIBUTION: String = "OpenFreeMap (c) OpenMapTiles Data from OpenStreetMap"

val CURATED_TILE_SERVER_PRESETS: List<TileServerPreset> = listOf(
    TileServerPreset(
        id = "openfreemap_liberty",
        label = "OpenFreeMap Liberty",
        kind = TileServerKind.VECTOR,
        url = "https://tiles.openfreemap.org/styles/liberty",
        attribution = OPENFREEMAP_ATTRIBUTION,
    ),
    TileServerPreset(
        id = "osm_standard",
        label = "OpenStreetMap Standard",
        kind = TileServerKind.RASTER,
        url = "https://tile.openstreetmap.org/{z}/{x}/{y}.png",
        attribution = "(c) OpenStreetMap contributors",
    ),
    TileServerPreset(
        id = "opentopomap",
        label = "OpenTopoMap",
        kind = TileServerKind.RASTER,
        url = "https://tile.opentopomap.org/{z}/{x}/{y}.png",
        attribution = "OpenTopoMap (CC-BY-SA) | (c) OpenStreetMap",
    ),
)

data class CustomBasemapConfig(
    val sourceType: BasemapSourceType = BasemapSourceType.AUTOMATIC,
    val customPmtilesPath: String = "",
    val tileServerKind: TileServerKind = TileServerKind.VECTOR,
    val tileServerUrl: String = CURATED_TILE_SERVER_PRESETS.first().url,
    val tileServerLabel: String = CURATED_TILE_SERVER_PRESETS.first().label,
    val tileServerAttribution: String = CURATED_TILE_SERVER_PRESETS.first().attribution,
) {
    val isRasterTileServer: Boolean
        get() = sourceType == BasemapSourceType.TILE_SERVER && tileServerKind == TileServerKind.RASTER

    val isExternalStyleJson: Boolean
        get() = sourceType == BasemapSourceType.TILE_SERVER &&
            tileServerKind == TileServerKind.VECTOR &&
            tileServerUrl.isNotBlank() &&
            !tileServerUrl.contains("{z}")

    val tileJsonVectorUrl: String?
        get() = if (sourceType == BasemapSourceType.TILE_SERVER &&
            tileServerKind == TileServerKind.TILEJSON &&
            tileServerUrl.isNotBlank()
        ) {
            tileServerUrl.trim()
        } else {
            null
        }

    fun normalizedPmtilesUrl(): String? {
        val raw = customPmtilesPath.trim()
        if (raw.isEmpty()) return null
        return when {
            raw.startsWith("pmtiles://", ignoreCase = true) -> raw
            raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true) -> "pmtiles://$raw"
            raw.startsWith("file://", ignoreCase = true) -> "pmtiles://$raw"
            raw.startsWith("/") -> "pmtiles://file://$raw"
            else -> "pmtiles://file:///$raw"
        }
    }

    // onlyOfflineRegions is non-empty when downloaded regions fill the whole view, so no OpenFreeMap tile is on screen.
    fun attributionLabel(onlyOfflineRegions: List<String>): String = when (sourceType) {
        BasemapSourceType.AUTOMATIC ->
            if (onlyOfflineRegions.isEmpty()) OPENFREEMAP_ATTRIBUTION else "${onlyOfflineRegions.joinToString(" + ")} | (c) OpenStreetMap"
        BasemapSourceType.CUSTOM_PMTILES -> {
            val name = customPmtilesPath.substringAfterLast('/').ifBlank { "Custom PMTiles" }
            "$name | (c) OpenStreetMap"
        }
        BasemapSourceType.TILE_SERVER -> tileServerAttribution.ifBlank { tileServerLabel.ifBlank { "Custom Tile Server" } }
    }

    fun attributionLabel(context: Context, onlyOfflineRegions: List<String>): String {
        val localized = AppLocales.localizedContext(context)
        return when (sourceType) {
            BasemapSourceType.AUTOMATIC ->
                if (onlyOfflineRegions.isEmpty()) OPENFREEMAP_ATTRIBUTION else "${onlyOfflineRegions.joinToString(" + ")} | (c) OpenStreetMap"
            BasemapSourceType.CUSTOM_PMTILES -> {
                val name = customPmtilesPath.substringAfterLast('/').ifBlank { localized.getString(R.string.basemap_custom_pmtiles_fallback) }
                "$name | (c) OpenStreetMap"
            }
            BasemapSourceType.TILE_SERVER ->
                tileServerAttribution.ifBlank { tileServerLabel.ifBlank { localized.getString(R.string.basemap_custom_tile_server_fallback) } }
        }
    }
}

// Everything the phone map renderer needs, resolved from settings and the active theme in one value.
data class MapRenderSpec(
    val tokens: ThemeTokens,
    val overlays: Set<MapOverlay>,
    val baseStyle: MapBaseStyle,
    val camera3d: Boolean,
    val basemap: CustomBasemapConfig = CustomBasemapConfig(),
) {
    val effectiveTokens: ThemeTokens get() = baseStyle.applyTo(tokens)

    fun shows(overlay: MapOverlay): Boolean = overlay in overlays
}

fun LayerStyleToken.withColor(hex: String): LayerStyleToken = copy(color = hex)
