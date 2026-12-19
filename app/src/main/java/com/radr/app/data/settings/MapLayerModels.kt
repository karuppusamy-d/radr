package com.radr.app.data.settings

import com.radr.core.protocol.LayerStyleToken
import com.radr.core.protocol.ThemeTokens

enum class MapOverlay(val title: String, val description: String) {
    TRAFFIC("Live Traffic Flow", "Congestion colouring on major roads"),
    HAZARDS("Speed Cameras & Hazards", "Hazard blips on the map and the watch radar"),
    BUILDINGS("3D Building Footprints", "Extruded footprints in the 3D camera"),
    LABELS("Street & Area Labels", "Road and place names"),
    BIKE_LANES("Bike Lanes & Scenic Loops", "Cycleways and paths"),
    POIS("Fuel, EV & Water Stops", "Rider stops from the offline map"),
    TERRAIN("Terrain Contours", "Elevation contour lines"),
    PMTILES_BOUNDS("Offline PMTiles Boundary", "Outline of the active offline region"),
}

// Overlays whose data is not in the offline Protomaps basemap; the UI says so instead of pretending they render.
val OVERLAYS_WITHOUT_OFFLINE_DATA: Set<MapOverlay> = setOf(MapOverlay.TRAFFIC, MapOverlay.TERRAIN)

val DEFAULT_MAP_OVERLAYS: Set<MapOverlay> = setOf(MapOverlay.TRAFFIC, MapOverlay.HAZARDS, MapOverlay.BUILDINGS, MapOverlay.LABELS)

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

enum class AppSeed(val title: String, val swatchHex: Long) {
    EMERALD("Emerald", 0xFF6EE79C),
    CYAN("Cyan", 0xFF5CE1F6),
    AMBER("Amber", 0xFFFFB77C),
    VIOLET("Violet", 0xFFD0BCFF),
}

// Everything the phone map renderer needs, resolved from settings and the active theme in one value.
data class MapRenderSpec(
    val tokens: ThemeTokens,
    val overlays: Set<MapOverlay>,
    val baseStyle: MapBaseStyle,
    val camera3d: Boolean,
) {
    val effectiveTokens: ThemeTokens get() = baseStyle.applyTo(tokens)

    fun shows(overlay: MapOverlay): Boolean = overlay in overlays
}

fun LayerStyleToken.withColor(hex: String): LayerStyleToken = copy(color = hex)
