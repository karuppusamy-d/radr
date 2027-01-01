package net.techbuz.ridehud.map

import net.techbuz.ridehud.data.settings.MapOverlay

// Runtime setters find layers by these ids, so the style JSON and live Theme Studio updates must share them.
object RideHudMapLayers {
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
    const val POI_NAMES = "poi-names"
    const val PLACE_NAMES = "place-names"
    const val HAZARDS = "hazards"
    const val LABELS_ROADS = "labels-roads"
    const val LABELS_PLACES = "labels-places"
    // The other riders of a group ride, below every other marker.
    const val RIDER_PINS = "rider-pins"
    const val RIDER_HEADINGS = "rider-headings"
    const val SAVED_PINS = "saved-pins"
    const val STOP_PINS = "stop-pins"
    const val STOP_LETTERS = "stop-letters"
    const val DESTINATION_PIN = "destination-pin"
    const val RESULT_PINS = "result-pins"
    const val SELECTED_PIN = "selected-pin"
    const val RIDER_HALO = "rider-halo"
    const val RIDER = "rider"

    const val SOURCE_PROTOMAPS = "protomaps"
    const val SOURCE_OPENFREEMAP = "openfreemap"
    const val SOURCE_RASTER = "ridehud-raster"
    const val SOURCE_ROUTE = "ridehud-route"
    const val SOURCE_SAVED_PINS = "ridehud-saved-pins"
    const val SOURCE_STOPS = "ridehud-stops"
    const val SOURCE_DESTINATION = "ridehud-destination"
    const val SOURCE_RESULTS = "ridehud-results"
    const val SOURCE_SELECTED = "ridehud-selected"
    const val SOURCE_RIDER = "ridehud-rider"
    const val SOURCE_RIDER_PINS = "ridehud-rider-pins"
    const val SOURCE_PMTILES_BOUNDS = "ridehud-pmtiles-bounds"

    const val IMAGE_RIDER_ARROW = "ridehud-rider-arrow"
    const val IMAGE_RIDER_DOT = "ridehud-rider-dot"
    const val IMAGE_PLACE_DOT = "ridehud-place-dot"
    const val IMAGE_SELECTED = "ridehud-selected-pin"
    const val IMAGE_STOP_LETTER_PREFIX = "ridehud-stop-"
    const val IMAGE_RIDER_HEADING = "ridehud-rider-heading"
    const val IMAGE_RIDER_PIN_PREFIX = "ridehud-rider-pin-"
    const val PROP_LETTER = "letter"
    const val PROP_IMAGE = "image"
    const val PROP_HEADING = "heading"
    const val PROP_HAS_HEADING = "hasHeading"

    // Folder names double as font-stack names; no spaces because asset:// percent-decoding is not guaranteed.
    const val FONT_REGULAR = "NotoSansRegular"
    const val FONT_MEDIUM = "NotoSansMedium"

    private const val SOURCE_SEPARATOR = '@'

    // One look can be drawn from several tile sources; the part before the separator names the look.
    fun idFor(baseId: String, sourceTag: String?): String = if (sourceTag == null) baseId else "$baseId$SOURCE_SEPARATOR$sourceTag"

    // The route once more above the pins of the riders, faintly, so none of them hides it and every initial can be read. Drawn only while there are pins.
    val ROUTE_OVER_PINS: String = idFor(ROUTE_CORE, "pins")

    fun baseId(layerId: String): String = layerId.substringBefore(SOURCE_SEPARATOR)

    // Every layer whose paint comes from ThemeTokens, in draw order.
    val TOKEN_LAYERS: List<String> = listOf(
        BACKGROUND, EARTH, LANDUSE, WATER, WATER_LINES, ROADS_MINOR, ROADS_MEDIUM, ROADS_MAJOR, BIKE_LANES, PMTILES_BOUNDS,
        ROUTE_GLOW, ROUTE_CORE, BUILDINGS_FLAT, BUILDINGS_3D, HAZARDS, LABELS_ROADS, POI_NAMES, PLACE_NAMES, LABELS_PLACES,
        SAVED_PINS, STOP_PINS, DESTINATION_PIN, RESULT_PINS, RIDER_HALO,
    )

    fun layersFor(overlay: MapOverlay): List<String> = when (overlay) {
        MapOverlay.HAZARDS -> listOf(HAZARDS)
        MapOverlay.BUILDINGS -> listOf(BUILDINGS_FLAT, BUILDINGS_3D)
        MapOverlay.LABELS -> listOf(LABELS_ROADS, LABELS_PLACES, PLACE_NAMES, POI_NAMES)
        MapOverlay.BIKE_LANES -> listOf(BIKE_LANES)
        MapOverlay.POIS -> listOf(POIS, POI_NAMES)
        MapOverlay.PMTILES_BOUNDS -> listOf(PMTILES_BOUNDS)
    }

    // A layer can need two overlays: the name of a fuel station needs both rider stops and names. Null when no switch controls it.
    fun isShown(layerId: String, overlays: Set<MapOverlay>): Boolean? =
        MapOverlay.entries.filter { baseId(layerId) in layersFor(it) }.takeIf { it.isNotEmpty() }?.all { it in overlays }

    // Everything a rider can tap to open. Order breaks ties: what the rider placed there wins over what the map drew.
    val TAP_LAYERS: List<String> = listOf(STOP_PINS, DESTINATION_PIN, RESULT_PINS, SAVED_PINS, POIS, POI_NAMES, PLACE_NAMES, LABELS_PLACES)

    fun imageForStop(letter: String): String = IMAGE_STOP_LETTER_PREFIX + letter
}
