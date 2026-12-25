package com.radr.app.map

import com.radr.app.data.settings.MapOverlay

// Runtime setters find layers by these ids, so the style JSON and live Theme Studio updates must share them.
object RadrMapLayers {
    const val BACKGROUND = "background"
    const val RASTER_BASEMAP = "raster-basemap"
    const val EARTH = "earth"
    const val LANDUSE = "landuse"
    const val WATER = "water"
    const val WATER_LINES = "water-lines"
    const val ROADS_MINOR = "roads-minor"
    const val ROADS_MEDIUM = "roads-medium"
    const val ROADS_MAJOR = "roads-major"
    const val BIKE_LANES = "bike-lanes"
    const val PMTILES_BOUNDS = "pmtiles-bounds"
    const val ROUTE_GLOW = "route-glow"
    const val ROUTE_CORE = "route-core"
    const val BUILDINGS_FLAT = "buildings-flat"
    const val BUILDINGS_3D = "buildings-3d"
    const val POIS = "pois"
    const val HAZARDS = "hazards"
    const val LABELS_ROADS = "labels-roads"
    const val LABELS_PLACES = "labels-places"
    const val SAVED_PINS = "saved-pins"
    const val STOP_PINS = "stop-pins"
    const val DESTINATION_PIN = "destination-pin"
    const val RIDER_HALO = "rider-halo"
    const val RIDER = "rider"

    const val SOURCE_PROTOMAPS = "protomaps"
    const val SOURCE_OPENFREEMAP = "openfreemap"
    const val SOURCE_RASTER = "radr-raster"
    const val SOURCE_ROUTE = "radr-route"
    const val SOURCE_SAVED_PINS = "radr-saved-pins"
    const val SOURCE_STOPS = "radr-stops"
    const val SOURCE_DESTINATION = "radr-destination"
    const val SOURCE_RIDER = "radr-rider"
    const val SOURCE_PMTILES_BOUNDS = "radr-pmtiles-bounds"

    const val IMAGE_RIDER_ARROW = "radr-rider-arrow"
    const val IMAGE_RIDER_DOT = "radr-rider-dot"
    const val PROP_HEADING = "heading"
    const val PROP_HAS_HEADING = "hasHeading"

    // Folder names double as font-stack names; no spaces because asset:// percent-decoding is not guaranteed.
    const val FONT_REGULAR = "NotoSansRegular"
    const val FONT_MEDIUM = "NotoSansMedium"

    private const val SOURCE_SEPARATOR = '@'

    // One look can be drawn from several tile sources; the part before the separator names the look.
    fun idFor(baseId: String, sourceTag: String?): String = if (sourceTag == null) baseId else "$baseId$SOURCE_SEPARATOR$sourceTag"

    fun baseId(layerId: String): String = layerId.substringBefore(SOURCE_SEPARATOR)

    // Every layer whose paint comes from ThemeTokens, in draw order.
    val TOKEN_LAYERS: List<String> = listOf(
        BACKGROUND, EARTH, LANDUSE, WATER, WATER_LINES, ROADS_MINOR, ROADS_MEDIUM, ROADS_MAJOR, BIKE_LANES, PMTILES_BOUNDS,
        ROUTE_GLOW, ROUTE_CORE, BUILDINGS_FLAT, BUILDINGS_3D, HAZARDS, LABELS_ROADS, LABELS_PLACES,
        SAVED_PINS, STOP_PINS, DESTINATION_PIN, RIDER_HALO,
    )

    // TRAFFIC and TERRAIN have no offline source, so they map to no layer rather than to invented data.
    fun layersFor(overlay: MapOverlay): List<String> = when (overlay) {
        MapOverlay.HAZARDS -> listOf(HAZARDS)
        MapOverlay.BUILDINGS -> listOf(BUILDINGS_FLAT, BUILDINGS_3D)
        MapOverlay.LABELS -> listOf(LABELS_ROADS, LABELS_PLACES)
        MapOverlay.BIKE_LANES -> listOf(BIKE_LANES)
        MapOverlay.POIS -> listOf(POIS)
        MapOverlay.PMTILES_BOUNDS -> listOf(PMTILES_BOUNDS)
        MapOverlay.TRAFFIC, MapOverlay.TERRAIN -> emptyList()
    }

    fun overlayFor(layerId: String): MapOverlay? = MapOverlay.entries.firstOrNull { baseId(layerId) in layersFor(it) }
}
