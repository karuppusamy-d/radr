package net.techbuz.ridehud.map

import net.techbuz.ridehud.map.RideHudMapLayers.BACKGROUND
import net.techbuz.ridehud.map.RideHudMapLayers.BIKE_LANES
import net.techbuz.ridehud.map.RideHudMapLayers.BUILDINGS_3D
import net.techbuz.ridehud.map.RideHudMapLayers.BUILDINGS_FLAT
import net.techbuz.ridehud.map.RideHudMapLayers.DESTINATION_PIN
import net.techbuz.ridehud.map.RideHudMapLayers.EARTH
import net.techbuz.ridehud.map.RideHudMapLayers.HAZARDS
import net.techbuz.ridehud.map.RideHudMapLayers.LABELS_PLACES
import net.techbuz.ridehud.map.RideHudMapLayers.LABELS_ROADS
import net.techbuz.ridehud.map.RideHudMapLayers.LANDUSE
import net.techbuz.ridehud.map.RideHudMapLayers.PLACE_NAMES
import net.techbuz.ridehud.map.RideHudMapLayers.PMTILES_BOUNDS
import net.techbuz.ridehud.map.RideHudMapLayers.POI_NAMES
import net.techbuz.ridehud.map.RideHudMapLayers.RESULT_PINS
import net.techbuz.ridehud.map.RideHudMapLayers.RIDER
import net.techbuz.ridehud.map.RideHudMapLayers.RIDER_HALO
import net.techbuz.ridehud.map.RideHudMapLayers.ROADS_MAJOR
import net.techbuz.ridehud.map.RideHudMapLayers.ROADS_MEDIUM
import net.techbuz.ridehud.map.RideHudMapLayers.ROADS_MINOR
import net.techbuz.ridehud.map.RideHudMapLayers.ROUTE_CORE
import net.techbuz.ridehud.map.RideHudMapLayers.ROUTE_GLOW
import net.techbuz.ridehud.map.RideHudMapLayers.ROUTE_OVER_PINS
import net.techbuz.ridehud.map.RideHudMapLayers.SAVED_PINS
import net.techbuz.ridehud.map.RideHudMapLayers.STOP_PINS
import net.techbuz.ridehud.map.RideHudMapLayers.WATER
import net.techbuz.ridehud.map.RideHudMapLayers.WATER_LINES
import net.techbuz.ridehud.core.protocol.LayerStyleToken
import net.techbuz.ridehud.core.protocol.SidecarColors
import net.techbuz.ridehud.core.protocol.ThemeTokens
import kotlin.math.roundToInt

// strokeColor is the text halo, fill outline or circle stroke depending on the layer type; width is null where unused.
data class LayerPaint(
    val color: String,
    val width: Float? = null,
    val opacity: Float = 1f,
    val blur: Float? = null,
    val strokeColor: String? = null,
)

// Pure token-to-paint mapping shared by the style JSON and the runtime setters, so both always agree.
object MapTokenPaint {
    // The glow is a wide, faint, blurred line under the core, like the watch HUD route glow.
    const val ROUTE_GLOW_WIDTH_FACTOR = 2.2f
    const val ROUTE_GLOW_OPACITY_FACTOR = 0.45f
    const val ROUTE_GLOW_BLUR_FACTOR = 0.9f
    // Seen through a pin, but too faint to strike out its initial.
    const val ROUTE_OVER_PINS_OPACITY_FACTOR = 0.3f
    const val LANDUSE_OPACITY_FACTOR = 0.55f
    const val BUILDING_OUTLINE_ALPHA = 0.22f
    const val EXTRUSION_LIGHTEN = 26
    const val BOUNDS_WIDTH = 1.5f
    const val BOUNDS_OPACITY = 0.6f
    const val WATER_LINE_WIDTH = 2.0f
    const val RIDER_HALO_OPACITY = 0.22f
    const val MARKER_STROKE = "#05070A"
    const val POI_FILL = "#0F172A"
    const val POI_DEFAULT_COLOR = "#94A3B8"
    private const val FOOD_COLOR = "#FB923C"
    private const val LODGING_COLOR = "#A3E635"
    private const val MONEY_COLOR = "#D4A373"
    private const val TRANSPORT_COLOR = "#2563EB"

    // Token widths are design widths at zoom 14; the multipliers keep lines legible from city to street zoom.
    val WIDTH_ZOOM_STOPS: List<Pair<Float, Float>> = listOf(10f to 0.45f, 14f to 1f, 17f to 1.8f, 20f to 3f)

    val ZOOM_SCALED_LAYERS: Set<String> = setOf(WATER_LINES, ROADS_MINOR, ROADS_MEDIUM, ROADS_MAJOR, BIKE_LANES, ROUTE_GLOW, ROUTE_CORE)

    // Fixed per-kind stroke colours from the approved prototype (fuel amber, EV cyan, water green), not theme tokens.
    val POI_KIND_COLORS: Map<String, String> = linkedMapOf(
        "fuel" to "#FACC15",
        "charging_station" to "#38BDF8",
        "drinking_water" to "#34D399",
        "motorcycle_repair" to "#C084FC",
        "bicycle" to "#C084FC",
        "bicycle_repair_station" to "#C084FC",
        "parking" to POI_DEFAULT_COLOR,
        "motorcycle_parking" to POI_DEFAULT_COLOR,
        "bicycle_parking" to POI_DEFAULT_COLOR,
        "hospital" to "#F87171",
        "clinic" to "#FDA4AF",
        "pharmacy" to "#F472B6",
        "police" to "#818CF8",
        "toilets" to "#E2E8F0",
        "restaurant" to FOOD_COLOR,
        "fast_food" to FOOD_COLOR,
        "cafe" to FOOD_COLOR,
        "food_court" to FOOD_COLOR,
        "hotel" to LODGING_COLOR,
        "motel" to LODGING_COLOR,
        "guest_house" to LODGING_COLOR,
        "hostel" to LODGING_COLOR,
        "atm" to MONEY_COLOR,
        "bank" to MONEY_COLOR,
        "station" to TRANSPORT_COLOR,
        "bus_station" to TRANSPORT_COLOR,
        "aerodrome" to TRANSPORT_COLOR,
    )

    // Takes the id of any layer in a style, so a look that is drawn from several sources has one paint.
    fun paintFor(layerId: String, tokens: ThemeTokens): LayerPaint? = when (layerId) {
        ROUTE_OVER_PINS -> tokens.routeCore.asLine().run { copy(opacity = round2(opacity * ROUTE_OVER_PINS_OPACITY_FACTOR)) }
        else -> paintOf(RideHudMapLayers.baseId(layerId), tokens)
    }

    private fun paintOf(baseId: String, tokens: ThemeTokens): LayerPaint? = when (baseId) {
        BACKGROUND, EARTH -> LayerPaint(tokens.background)
        LANDUSE -> when (tokens.id) {
            "ATLAS_DAY" -> LayerPaint("#D7ECD6", opacity = 0.92f)
            "ATLAS_NIGHT" -> LayerPaint("#1A2B25", opacity = 0.85f)
            else -> LayerPaint(tokens.buildings.color, opacity = round2(tokens.buildings.opacity * LANDUSE_OPACITY_FACTOR))
        }
        WATER -> LayerPaint(tokens.water.color, opacity = tokens.water.opacity)
        WATER_LINES -> LayerPaint(tokens.water.color, width = WATER_LINE_WIDTH, opacity = tokens.water.opacity)
        ROADS_MINOR -> tokens.minorRoads.asLine()
        ROADS_MEDIUM -> tokens.mediumRoads.asLine()
        ROADS_MAJOR -> tokens.majorRoads.asLine()
        BIKE_LANES -> tokens.bikeLanes.asLine()
        PMTILES_BOUNDS -> LayerPaint(tokens.majorRoads.color, BOUNDS_WIDTH, BOUNDS_OPACITY)
        ROUTE_GLOW -> with(tokens.routeGlow) {
            LayerPaint(
                color = color,
                width = round2(width * ROUTE_GLOW_WIDTH_FACTOR),
                opacity = round2(opacity * ROUTE_GLOW_OPACITY_FACTOR),
                blur = round2(width * ROUTE_GLOW_BLUR_FACTOR),
            )
        }
        ROUTE_CORE -> tokens.routeCore.asLine()
        BUILDINGS_FLAT -> LayerPaint(
            color = tokens.buildings.color,
            opacity = tokens.buildings.opacity,
            strokeColor = rgba(tokens.hudAccent, BUILDING_OUTLINE_ALPHA),
        )
        // Theme building colours sit a few steps above black, so walls are lifted to stay visible when tilted.
        BUILDINGS_3D -> LayerPaint(
            color = if (tokens.id == "ATLAS_DAY") "#D8D3C6" else lighten(tokens.buildings.color, EXTRUSION_LIGHTEN),
            opacity = tokens.buildings.opacity,
        )
        HAZARDS -> LayerPaint(tokens.hazards.color, opacity = tokens.hazards.opacity, strokeColor = MARKER_STROKE)
        LABELS_ROADS, LABELS_PLACES, POI_NAMES, PLACE_NAMES -> LayerPaint(tokens.labels.color, opacity = tokens.labels.opacity, strokeColor = tokens.background)
        SAVED_PINS, DESTINATION_PIN, RESULT_PINS -> LayerPaint(tokens.hudAccent, strokeColor = MARKER_STROKE)
        STOP_PINS -> LayerPaint(MARKER_STROKE, strokeColor = tokens.hudAccent)
        RIDER_HALO -> LayerPaint(tokens.hudAccent, opacity = RIDER_HALO_OPACITY)
        RIDER -> LayerPaint(tokens.hudAccent)
        else -> null
    }

    fun scaledWidthStops(width: Float): List<Pair<Float, Float>> =
        WIDTH_ZOOM_STOPS.map { (zoom, factor) -> zoom to round2(width * factor) }

    fun rgba(hex: String, alpha: Float): String {
        val rgb = channels(hex)
        return "rgba(${rgb[0]}, ${rgb[1]}, ${rgb[2]}, ${round2(alpha.coerceIn(0f, 1f))})"
    }

    fun lighten(hex: String, amount: Int): String =
        channels(hex).joinToString(separator = "", prefix = "#") {
            (it + amount).coerceIn(0, 255).toString(16).padStart(2, '0').uppercase()
        }

    private fun channels(hex: String): IntArray {
        val rgb = SidecarColors.normalize(hex, "#FFFFFF").substring(1).toInt(16)
        return intArrayOf((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
    }

    private fun LayerStyleToken.asLine(): LayerPaint = LayerPaint(color, width, opacity)

    private fun round2(value: Float): Float = (value * 100f).roundToInt() / 100f
}
