package com.radr.app.data.settings

import com.radr.core.protocol.LayerStyleToken
import com.radr.core.protocol.ThemeTokens

enum class MapOverlay(val title: String, val description: String) {
    TRAFFIC("Live Traffic Flow", "Congestion colouring on major roads"),
    HAZARDS("Speed Cameras & Hazards", "Hazard blips on the map and the watch radar"),
    BUILDINGS("3D Building Footprints", "Extruded footprints in the 3D camera"),
    LABELS("Street & Area Labels", "Road and place names"),
    BIKE_LANES("Bike Lanes & Scenic Loops", "Cycleways and paths"),
    POIS("Fuel, Emergency & Rider Stops", "Fuel, hospitals, police, toilets, stations, airports, food, hotels and ATMs"),
    TERRAIN("Terrain Contours", "Elevation contour lines"),
    PMTILES_BOUNDS("Offline PMTiles Boundary", "Outline of your downloaded regions"),
}

// Overlays whose data is not in the offline Protomaps basemap; the UI says so instead of pretending they render.
val OVERLAYS_WITHOUT_OFFLINE_DATA: Set<MapOverlay> = setOf(MapOverlay.TRAFFIC, MapOverlay.TERRAIN)

val DEFAULT_MAP_OVERLAYS: Set<MapOverlay> = setOf(MapOverlay.TRAFFIC, MapOverlay.HAZARDS, MapOverlay.BUILDINGS, MapOverlay.LABELS, MapOverlay.POIS)

// Phone-map base looks; the watch keeps the theme's OLED tokens regardless of this choice.
enum class MapBaseStyle(val title: String, val description: String) {
    OLED_STEALTH("OLED Stealth", "Theme colours on true black"),
    SLATE_NIGHT("Slate Night", "Blue-grey night palette"),
    DAY_CONTRAST("Day Contrast", "Light map for bright sun"),
    ;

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

enum class MapLayerPreset(val title: String, val overlays: Set<MapOverlay>, val baseStyle: MapBaseStyle) {
    STEALTH_HUD("Stealth HUD", setOf(MapOverlay.HAZARDS), MapBaseStyle.OLED_STEALTH),
    MOTO_TOURING(
        "Moto Touring",
        setOf(MapOverlay.TRAFFIC, MapOverlay.HAZARDS, MapOverlay.BUILDINGS, MapOverlay.LABELS, MapOverlay.POIS),
        MapBaseStyle.OLED_STEALTH,
    ),
    URBAN_BIKE(
        "Urban Bike",
        setOf(MapOverlay.BUILDINGS, MapOverlay.LABELS, MapOverlay.BIKE_LANES, MapOverlay.POIS, MapOverlay.TERRAIN),
        MapBaseStyle.SLATE_NIGHT,
    ),
    DAYLIGHT(
        "Daylight",
        setOf(MapOverlay.TRAFFIC, MapOverlay.HAZARDS, MapOverlay.BUILDINGS, MapOverlay.LABELS),
        MapBaseStyle.DAY_CONTRAST,
    ),
}

enum class AppThemeMode(val title: String) {
    AUTO("Auto"),
    LIGHT("Light"),
    DARK("Dark"),
    ;

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        AUTO -> systemDark
        LIGHT -> false
        DARK -> true
    }
}

enum class AppSeed(val title: String, val swatchHex: Long) {
    EMERALD("Emerald", 0xFF6EE79C),
    CYAN("Cyan", 0xFF5CE1F6),
    AMBER("Amber", 0xFFFFB77C),
    VIOLET("Violet", 0xFFD0BCFF),
}

enum class BasemapSourceType(val title: String, val description: String) {
    AUTOMATIC("Automatic", "Your downloaded regions, and OpenFreeMap online everywhere else"),
    CUSTOM_PMTILES("Custom .pmtiles", "Local or remote Protomaps .pmtiles archive"),
    TILE_SERVER("Custom Tile Server", "Vector style JSON, TileJSON, or XYZ raster tile URL"),
}

enum class TileServerKind(val title: String, val description: String) {
    VECTOR("Style JSON / XYZ", "Complete MapLibre style JSON URL or vector {z}/{x}/{y} tiles"),
    TILEJSON("Vector TileJSON", "TileJSON URL for a Protomaps v4 vector tile source"),
    RASTER("XYZ Raster", "PNG/WebP {z}/{x}/{y} tiles (Theme Studio layer recoloring off)"),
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
