package com.radr.app.map

import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.DEFAULT_MAP_OVERLAYS
import com.radr.app.data.settings.MapBaseStyle
import com.radr.app.data.settings.MapRenderSpec
import com.radr.app.data.settings.TileServerKind
import com.radr.app.map.RadrMapLayers.BACKGROUND
import com.radr.app.map.RadrMapLayers.BIKE_LANES
import com.radr.app.map.RadrMapLayers.BUILDINGS_3D
import com.radr.app.map.RadrMapLayers.BUILDINGS_FLAT
import com.radr.app.map.RadrMapLayers.DESTINATION_PIN
import com.radr.app.map.RadrMapLayers.EARTH
import com.radr.app.map.RadrMapLayers.HAZARDS
import com.radr.app.map.RadrMapLayers.LABELS_PLACES
import com.radr.app.map.RadrMapLayers.LABELS_ROADS
import com.radr.app.map.RadrMapLayers.LANDUSE
import com.radr.app.map.RadrMapLayers.PMTILES_BOUNDS
import com.radr.app.map.RadrMapLayers.POIS
import com.radr.app.map.RadrMapLayers.RASTER_BASEMAP
import com.radr.app.map.RadrMapLayers.RIDER
import com.radr.app.map.RadrMapLayers.RIDER_HALO
import com.radr.app.map.RadrMapLayers.ROADS_MAJOR
import com.radr.app.map.RadrMapLayers.ROADS_MEDIUM
import com.radr.app.map.RadrMapLayers.ROADS_MINOR
import com.radr.app.map.RadrMapLayers.ROUTE_CORE
import com.radr.app.map.RadrMapLayers.ROUTE_GLOW
import com.radr.app.map.RadrMapLayers.SAVED_PINS
import com.radr.app.map.RadrMapLayers.SOURCE_DESTINATION
import com.radr.app.map.RadrMapLayers.SOURCE_PMTILES_BOUNDS
import com.radr.app.map.RadrMapLayers.SOURCE_PROTOMAPS
import com.radr.app.map.RadrMapLayers.SOURCE_RASTER
import com.radr.app.map.RadrMapLayers.SOURCE_RIDER
import com.radr.app.map.RadrMapLayers.SOURCE_ROUTE
import com.radr.app.map.RadrMapLayers.SOURCE_SAVED_PINS
import com.radr.app.map.RadrMapLayers.WATER
import com.radr.app.map.RadrMapLayers.WATER_LINES
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.ThemeTokens
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File

object OfflineMapStyleBuilder {

    const val OSM_ATTRIBUTION: String = "OpenStreetMap contributors"

    const val BUNDLED_GLYPHS_URL: String = "asset://glyphs/{fontstack}/{range}.pbf"

    // Rider stops that exist as Protomaps v4 `pois.kind` values.
    val RIDER_POI_KINDS: List<String> = MapTokenPaint.POI_KIND_COLORS.keys.toList()

    // City streets are full of these, so they wait for street zoom and never cover fuel or a hospital.
    val STREET_ZOOM_POI_KINDS: List<String> = listOf(
        "restaurant", "fast_food", "cafe", "food_court", "hotel", "motel", "guest_house", "hostel", "atm", "bank",
    )
    const val STREET_POI_MIN_ZOOM: Int = 15

    // Real OSM hazard points in the offline data; speed_camera is absent today and is listed only so it renders if an archive carries it.
    val HAZARD_POI_KINDS: List<String> = listOf("speed_camera", "traffic_signals", "level_crossing", "railway_crossing")

    val BIKE_PATH_DETAILS: List<String> = listOf("cycleway", "path", "footway", "track", "bridleway")

    val GREEN_LANDUSE_KINDS: List<String> = listOf(
        "park", "garden", "grass", "forest", "wood", "nature_reserve", "national_park", "protected_area",
        "golf_course", "cemetery", "pitch", "playground", "recreation_ground", "village_green", "meadow",
        "grassland", "scrub", "wetland", "beach",
    )

    // Protomaps v4 has no medium_road; secondary and tertiary arrive as major_road with this kind_detail.
    private val MEDIUM_ROAD_DETAILS = listOf("secondary", "secondary_link", "tertiary", "tertiary_link")

    private const val BUILDING_FALLBACK_HEIGHT_M = 8

    fun pmtilesSourceUrl(file: File): String = "pmtiles://file://${file.absolutePath}"

    // Legacy entry point kept for existing callers; resolves the theme to its built-in tokens and the default overlays.
    fun buildStyleJson(pmtilesFile: File?, themeId: ThemeId): String = buildStyleJson(
        pmtilesFile = pmtilesFile,
        spec = MapRenderSpec(
            tokens = ThemeCatalog.forThemeId(themeId),
            overlays = DEFAULT_MAP_OVERLAYS,
            baseStyle = MapBaseStyle.OLED_STEALTH,
            camera3d = false,
        ),
    )

    // MapLibre style v8 supporting offline Protomaps .pmtiles, custom .pmtiles, XYZ vector tiles, and XYZ raster tile servers.
    fun buildStyleJson(pmtilesFile: File?, spec: MapRenderSpec, glyphsUrl: String? = BUNDLED_GLYPHS_URL): String {
        val tokens = spec.effectiveTokens
        val basemap = spec.basemap
        val rasterUrl = if (basemap.sourceType == BasemapSourceType.TILE_SERVER && basemap.tileServerKind == TileServerKind.RASTER) {
            basemap.tileServerUrl.trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val vectorTileTemplate = if (basemap.sourceType == BasemapSourceType.TILE_SERVER &&
            basemap.tileServerKind == TileServerKind.VECTOR &&
            basemap.tileServerUrl.contains("{z}")
        ) {
            basemap.tileServerUrl.trim()
        } else {
            null
        }
        val vectorSourceUrl = when (basemap.sourceType) {
            BasemapSourceType.OFFLINE_PACK -> pmtilesFile?.let(::pmtilesSourceUrl)
            BasemapSourceType.CUSTOM_PMTILES -> basemap.normalizedPmtilesUrl()
            BasemapSourceType.TILE_SERVER -> basemap.tileJsonVectorUrl
        }
        val vectorAttribution = if (basemap.sourceType == BasemapSourceType.TILE_SERVER) {
            basemap.tileServerAttribution.ifBlank { OSM_ATTRIBUTION }
        } else {
            OSM_ATTRIBUTION
        }
        val hasVectorTiles = vectorSourceUrl != null || vectorTileTemplate != null
        val style = buildJsonObject {
            put("version", 8)
            put("name", "radr-hud-${tokens.id.lowercase()}")
            glyphsUrl?.let { put("glyphs", it) }
            putJsonObject("transition") {
                put("duration", 250)
                put("delay", 0)
            }
            putJsonObject("sources") {
                if (rasterUrl != null) {
                    putJsonObject(SOURCE_RASTER) {
                        put("type", "raster")
                        put("tiles", JsonArray(listOf(JsonPrimitive(rasterUrl))))
                        put("tileSize", 256)
                        put("attribution", basemap.tileServerAttribution.ifBlank { OSM_ATTRIBUTION })
                    }
                } else if (vectorSourceUrl != null) {
                    putJsonObject(SOURCE_PROTOMAPS) {
                        put("type", "vector")
                        put("url", vectorSourceUrl)
                        put("attribution", vectorAttribution)
                    }
                    put(SOURCE_PMTILES_BOUNDS, emptyGeoJsonSource())
                } else if (vectorTileTemplate != null) {
                    putJsonObject(SOURCE_PROTOMAPS) {
                        put("type", "vector")
                        put("tiles", JsonArray(listOf(JsonPrimitive(vectorTileTemplate))))
                        put("attribution", basemap.tileServerAttribution.ifBlank { OSM_ATTRIBUTION })
                    }
                    put(SOURCE_PMTILES_BOUNDS, emptyGeoJsonSource())
                }
                listOf(SOURCE_ROUTE, SOURCE_SAVED_PINS, SOURCE_DESTINATION, SOURCE_RIDER).forEach {
                    put(it, emptyGeoJsonSource())
                }
            }
            put("layers", JsonArray(layers(hasVectorTiles, rasterUrl != null, glyphsUrl != null, spec, tokens)))
        }
        return style.toString()
    }

    fun findActivePmtilesFile(mapsDir: File): File? {
        if (!mapsDir.isDirectory) return null
        return mapsDir.listFiles { file -> file.isFile && file.name.endsWith(".pmtiles", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?.firstOrNull()
    }

    private fun layers(
        hasTiles: Boolean,
        hasRaster: Boolean,
        hasGlyphs: Boolean,
        spec: MapRenderSpec,
        tokens: ThemeTokens,
    ): List<JsonObject> {
        fun paint(id: String) = requireNotNull(MapTokenPaint.paintFor(id, tokens)) { "No token paint for $id" }
        fun visible(id: String) = RadrMapLayers.overlayFor(id)?.let(spec::shows) ?: true
        val out = mutableListOf<JsonObject>()

        out += layer(BACKGROUND, "background", visible = true) { put("background-color", paint(BACKGROUND).color) }

        if (hasRaster) {
            out += layer(RASTER_BASEMAP, "raster", visible = true, source = SOURCE_RASTER) {
                put("raster-opacity", 1.0)
            }
        }

        if (hasTiles) {
            // Filter Protomaps v4 fill layers to polygons so linear rivers/streams in `water` are never closed into wedges over land.
            val polygonOnly = expr("==", expr("geometry-type"), "Polygon")
            val lineOnly = expr("==", expr("geometry-type"), "LineString")
            out += layer(EARTH, "fill", true, SOURCE_PROTOMAPS, "earth", filter = polygonOnly) {
                put("fill-color", paint(EARTH).color)
            }
            out += layer(LANDUSE, "fill", true, SOURCE_PROTOMAPS, "landuse", filter = expr("all", polygonOnly, kindIn(GREEN_LANDUSE_KINDS))) {
                fill(paint(LANDUSE))
            }
            out += layer(WATER, "fill", true, SOURCE_PROTOMAPS, "water", filter = polygonOnly) { fill(paint(WATER)) }
            out += layer(
                WATER_LINES, "line", true, SOURCE_PROTOMAPS, "water", filter = lineOnly,
                layout = {
                    put("line-cap", "round")
                    put("line-join", "round")
                },
            ) { line(WATER_LINES, paint(WATER_LINES)) }

            val roadKind = get("kind")
            val detail = expr("coalesce", get("kind_detail"), "")
            out += roadLayer(ROADS_MINOR, paint(ROADS_MINOR), 11, kindIn(listOf("minor_road", "other")))
            out += roadLayer(
                ROADS_MEDIUM, paint(ROADS_MEDIUM), null,
                expr(
                    "any",
                    expr("==", roadKind, "medium_road"),
                    expr("all", expr("==", roadKind, "major_road"), expr("match", detail, MEDIUM_ROAD_DETAILS, true, false)),
                ),
            )
            out += roadLayer(
                ROADS_MAJOR, paint(ROADS_MAJOR), null,
                expr(
                    "any",
                    expr("==", roadKind, "highway"),
                    expr("all", expr("==", roadKind, "major_road"), expr("match", detail, MEDIUM_ROAD_DETAILS, false, true)),
                ),
            )
            out += layer(
                BIKE_LANES, "line", visible(BIKE_LANES), SOURCE_PROTOMAPS, "roads", minZoom = 13,
                filter = expr(
                    "all",
                    expr("==", roadKind, "path"),
                    expr("match", expr("coalesce", get("kind_detail"), "path"), BIKE_PATH_DETAILS, true, false),
                ),
                layout = { put("line-join", "round") },
            ) {
                line(BIKE_LANES, paint(BIKE_LANES))
                put("line-dasharray", expr(2, 1.5))
            }
            out += layer(
                PMTILES_BOUNDS, "line", visible(PMTILES_BOUNDS), SOURCE_PMTILES_BOUNDS,
                layout = { put("line-join", "miter") },
            ) {
                line(PMTILES_BOUNDS, paint(PMTILES_BOUNDS))
                put("line-dasharray", expr(4, 3))
            }
        }

        out += routeLayer(ROUTE_GLOW, paint(ROUTE_GLOW))
        out += routeLayer(ROUTE_CORE, paint(ROUTE_CORE))

        if (hasTiles) {
            out += buildingsLayer(spec.camera3d, visible(BUILDINGS_FLAT), tokens)
            out += layer(
                POIS, "circle", visible(POIS), SOURCE_PROTOMAPS, "pois", 13,
                filter = expr(
                    "all",
                    kindIn(RIDER_POI_KINDS),
                    expr("any", expr(">=", expr("zoom"), STREET_POI_MIN_ZOOM), expr("!", kindIn(STREET_ZOOM_POI_KINDS))),
                ),
                layout = { put("circle-sort-key", expr("case", kindIn(STREET_ZOOM_POI_KINDS), 0, 1)) },
            ) {
                put("circle-radius", zoomInterpolate(13 to 4, 17 to 7))
                put("circle-color", MapTokenPaint.POI_FILL)
                put(
                    "circle-stroke-color",
                    JsonArray(
                        listOf(JsonPrimitive("match"), get("kind")) +
                            MapTokenPaint.POI_KIND_COLORS.flatMap { (kind, color) -> listOf(JsonPrimitive(kind), JsonPrimitive(color)) } +
                            JsonPrimitive(MapTokenPaint.POI_DEFAULT_COLOR),
                    ),
                )
                put("circle-stroke-width", 2)
                put("circle-pitch-alignment", "map")
            }
            out += layer(HAZARDS, "circle", visible(HAZARDS), SOURCE_PROTOMAPS, "pois", 13, kindIn(HAZARD_POI_KINDS)) {
                val hazard = paint(HAZARDS)
                put("circle-radius", zoomInterpolate(13 to 3.5, 17 to 6.5))
                put("circle-color", hazard.color)
                put("circle-opacity", hazard.opacity)
                put("circle-stroke-color", hazard.strokeColor)
                put("circle-stroke-width", 1.5)
                put("circle-pitch-alignment", "map")
            }
            if (hasGlyphs) {
                out += layer(
                    LABELS_ROADS, "symbol", visible(LABELS_ROADS), SOURCE_PROTOMAPS, "roads", 13,
                    filter = expr("all", expr("has", "name"), kindIn(listOf("highway", "major_road", "medium_road", "minor_road"))),
                    layout = {
                        put("symbol-placement", "line")
                        put("text-field", localizedName())
                        put("text-font", expr(RadrMapLayers.FONT_REGULAR))
                        put("text-size", zoomInterpolate(13 to 10, 17 to 13))
                        put("text-max-angle", 30)
                    },
                ) { text(paint(LABELS_ROADS), haloWidth = 1.4) }
                out += layer(
                    LABELS_PLACES, "symbol", visible(LABELS_PLACES), SOURCE_PROTOMAPS, "places",
                    filter = expr("<=", expr("coalesce", get("min_zoom"), 0), expr("zoom")),
                    layout = {
                        put("text-field", localizedName())
                        put("text-font", expr(RadrMapLayers.FONT_MEDIUM))
                        put("text-size", expr("match", get("kind"), "locality", 14, 12))
                        put("text-max-width", 8)
                        put("text-padding", 4)
                    },
                ) { text(paint(LABELS_PLACES), haloWidth = 1.6) }
            }
        }

        out += layer(SAVED_PINS, "circle", true, SOURCE_SAVED_PINS) { marker(paint(SAVED_PINS), radius = 5.5, strokeWidth = 1.5) }
        out += layer(DESTINATION_PIN, "circle", true, SOURCE_DESTINATION) {
            marker(paint(DESTINATION_PIN), radius = 8, strokeWidth = 2.5)
        }
        out += layer(RIDER_HALO, "circle", true, SOURCE_RIDER) {
            val halo = paint(RIDER_HALO)
            put("circle-radius", 15)
            put("circle-color", halo.color)
            put("circle-opacity", halo.opacity)
            put("circle-pitch-alignment", "map")
        }
        out += layer(
            RIDER, "symbol", true, SOURCE_RIDER,
            layout = {
                put(
                    "icon-image",
                    expr(
                        "case",
                        expr("==", get(RadrMapLayers.PROP_HAS_HEADING), true),
                        RadrMapLayers.IMAGE_RIDER_ARROW,
                        RadrMapLayers.IMAGE_RIDER_DOT,
                    ),
                )
                put("icon-rotate", expr("coalesce", get(RadrMapLayers.PROP_HEADING), 0))
                put("icon-rotation-alignment", "map")
                put("icon-pitch-alignment", "map")
                put("icon-allow-overlap", true)
                put("icon-ignore-placement", true)
            },
        ) {}
        return out
    }

    private fun buildingsLayer(camera3d: Boolean, visible: Boolean, tokens: ThemeTokens): JsonObject {
        if (!camera3d) {
            val flat = requireNotNull(MapTokenPaint.paintFor(BUILDINGS_FLAT, tokens))
            return layer(BUILDINGS_FLAT, "fill", visible, SOURCE_PROTOMAPS, "buildings", 13) {
                fill(flat)
                put("fill-outline-color", flat.strokeColor)
            }
        }
        val extruded = requireNotNull(MapTokenPaint.paintFor(BUILDINGS_3D, tokens))
        return layer(BUILDINGS_3D, "fill-extrusion", visible, SOURCE_PROTOMAPS, "buildings", 13) {
            put("fill-extrusion-color", extruded.color)
            put("fill-extrusion-opacity", extruded.opacity)
            put("fill-extrusion-height", expr("coalesce", get("height"), BUILDING_FALLBACK_HEIGHT_M))
            put("fill-extrusion-base", expr("coalesce", get("min_height"), 0))
            put("fill-extrusion-vertical-gradient", true)
        }
    }

    private fun roadLayer(id: String, paint: LayerPaint, minZoom: Int?, filter: JsonElement): JsonObject =
        layer(
            id, "line", true, SOURCE_PROTOMAPS, "roads", minZoom, filter,
            layout = {
                put("line-cap", "round")
                put("line-join", "round")
            },
        ) { line(id, paint) }

    private fun routeLayer(id: String, paint: LayerPaint): JsonObject =
        layer(
            id, "line", true, SOURCE_ROUTE,
            layout = {
                put("line-cap", "round")
                put("line-join", "round")
            },
        ) { line(id, paint) }

    private fun layer(
        id: String,
        type: String,
        visible: Boolean,
        source: String? = null,
        sourceLayer: String? = null,
        minZoom: Int? = null,
        filter: JsonElement? = null,
        layout: JsonObjectBuilder.() -> Unit = {},
        paint: JsonObjectBuilder.() -> Unit,
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("type", type)
        source?.let { put("source", it) }
        sourceLayer?.let { put("source-layer", it) }
        minZoom?.let { put("minzoom", it) }
        filter?.let { put("filter", it) }
        putJsonObject("layout") {
            layout()
            put("visibility", if (visible) "visible" else "none")
        }
        putJsonObject("paint") { paint() }
    }

    private fun JsonObjectBuilder.fill(paint: LayerPaint) {
        put("fill-color", paint.color)
        put("fill-opacity", paint.opacity)
    }

    private fun JsonObjectBuilder.line(id: String, paint: LayerPaint) {
        put("line-color", paint.color)
        put("line-opacity", paint.opacity)
        paint.width?.let { put("line-width", width(id, it)) }
        paint.blur?.let { put("line-blur", width(id, it)) }
    }

    private fun JsonObjectBuilder.text(paint: LayerPaint, haloWidth: Double) {
        put("text-color", paint.color)
        put("text-opacity", paint.opacity)
        put("text-halo-color", paint.strokeColor)
        put("text-halo-width", haloWidth)
    }

    private fun JsonObjectBuilder.marker(paint: LayerPaint, radius: Number, strokeWidth: Number) {
        put("circle-radius", radius)
        put("circle-color", paint.color)
        put("circle-opacity", paint.opacity)
        put("circle-stroke-color", paint.strokeColor)
        put("circle-stroke-width", strokeWidth)
        put("circle-pitch-alignment", "map")
    }

    private fun width(id: String, value: Float): JsonElement =
        if (id in MapTokenPaint.ZOOM_SCALED_LAYERS) {
            zoomInterpolate(*MapTokenPaint.scaledWidthStops(value).toTypedArray())
        } else {
            JsonPrimitive(value)
        }

    private fun zoomInterpolate(vararg stops: Pair<Number, Number>): JsonArray =
        expr("interpolate", expr("linear"), expr("zoom"), *stops.flatMap { listOf(it.first, it.second) }.toTypedArray())

    private fun localizedName(): JsonArray = expr("coalesce", get("name:en"), get("name"))

    private fun kindIn(kinds: List<String>): JsonArray = expr("match", get("kind"), kinds, true, false)

    private fun get(key: String): JsonArray = expr("get", key)

    private fun emptyGeoJsonSource(): JsonObject = buildJsonObject {
        put("type", "geojson")
        putJsonObject("data") {
            put("type", "FeatureCollection")
            put("features", JsonArray(emptyList()))
        }
    }

    private fun expr(vararg parts: Any?): JsonArray = JsonArray(parts.map { it.toJson() })

    private fun Any?.toJson(): JsonElement = when (this) {
        null -> JsonNull
        is JsonElement -> this
        is String -> JsonPrimitive(this)
        is Number -> JsonPrimitive(this)
        is Boolean -> JsonPrimitive(this)
        is List<*> -> JsonArray(map { it.toJson() })
        else -> throw IllegalArgumentException("Unsupported style value: $this")
    }
}
