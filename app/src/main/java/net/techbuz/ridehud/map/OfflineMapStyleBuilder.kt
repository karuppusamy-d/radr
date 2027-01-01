package net.techbuz.ridehud.map

import net.techbuz.ridehud.data.map.OfflineMapCoverage.Companion.TRUNK_ROADS_MIN_ZOOM
import net.techbuz.ridehud.data.map.online.OpenFreeMapTiles
import net.techbuz.ridehud.data.settings.BasemapSourceType
import net.techbuz.ridehud.data.settings.CustomBasemapConfig
import net.techbuz.ridehud.data.settings.DEFAULT_MAP_OVERLAYS
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.data.settings.OPENFREEMAP_ATTRIBUTION
import net.techbuz.ridehud.data.settings.TileServerKind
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
import net.techbuz.ridehud.map.RideHudMapLayers.PMTILES_BOUNDS
import net.techbuz.ridehud.map.RideHudMapLayers.PLACE_NAMES
import net.techbuz.ridehud.map.RideHudMapLayers.POIS
import net.techbuz.ridehud.map.RideHudMapLayers.POI_NAMES
import net.techbuz.ridehud.map.RideHudMapLayers.RASTER_BASEMAP
import net.techbuz.ridehud.map.RideHudMapLayers.RESULT_PINS
import net.techbuz.ridehud.map.RideHudMapLayers.RIDER
import net.techbuz.ridehud.map.RideHudMapLayers.RIDER_HALO
import net.techbuz.ridehud.map.RideHudMapLayers.RIDER_PINS
import net.techbuz.ridehud.map.RideHudMapLayers.ROADS_MAJOR
import net.techbuz.ridehud.map.RideHudMapLayers.ROADS_MEDIUM
import net.techbuz.ridehud.map.RideHudMapLayers.ROADS_MINOR
import net.techbuz.ridehud.map.RideHudMapLayers.ROUTE_CORE
import net.techbuz.ridehud.map.RideHudMapLayers.ROUTE_GLOW
import net.techbuz.ridehud.map.RideHudMapLayers.ROUTE_OVER_PINS
import net.techbuz.ridehud.map.RideHudMapLayers.SAVED_PINS
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_DESTINATION
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_OPENFREEMAP
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_PMTILES_BOUNDS
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_PROTOMAPS
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_RASTER
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_RESULTS
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_RIDER
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_RIDER_PINS
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_ROUTE
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_SAVED_PINS
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_SELECTED
import net.techbuz.ridehud.map.RideHudMapLayers.SOURCE_STOPS
import net.techbuz.ridehud.map.RideHudMapLayers.SELECTED_PIN
import net.techbuz.ridehud.map.RideHudMapLayers.STOP_LETTERS
import net.techbuz.ridehud.map.RideHudMapLayers.STOP_PINS
import net.techbuz.ridehud.map.RideHudMapLayers.WATER
import net.techbuz.ridehud.map.RideHudMapLayers.WATER_LINES
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.ThemeTokens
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
import java.util.Locale

object OfflineMapStyleBuilder {

    const val OSM_ATTRIBUTION: String = "OpenStreetMap contributors"

    const val BUNDLED_GLYPHS_URL: String = "asset://glyphs/{fontstack}/{range}.pbf"
    internal const val FONT_DEVANAGARI_REGULAR: String = "asset://fonts/NotoSansDevanagari-Regular.ttf"
    internal const val FONT_DEVANAGARI_MEDIUM: String = "asset://fonts/NotoSansDevanagari-Medium.ttf"
    internal const val FONT_TAMIL_REGULAR: String = "asset://fonts/NotoSansTamil-Regular.ttf"
    internal const val FONT_TAMIL_MEDIUM: String = "asset://fonts/NotoSansTamil-Medium.ttf"

    // Rider stops that exist as Protomaps v4 `pois.kind` values.
    val RIDER_POI_KINDS: List<String> = MapTokenPaint.POI_KIND_COLORS.keys.toList()

    // City streets are full of these, so they wait for street zoom and never cover fuel or a hospital.
    val STREET_ZOOM_POI_KINDS: List<String> = listOf(
        "restaurant", "fast_food", "cafe", "food_court", "hotel", "motel", "guest_house", "hostel", "atm", "bank",
    )
    const val STREET_POI_MIN_ZOOM: Int = 15
    const val POI_NAME_MIN_ZOOM: Int = 15

    // Named now and then, but nobody rides to them, and they would crowd out shops and landmarks.
    val UNNAMED_POI_KINDS: List<String> = listOf(
        "bench", "waste_basket", "recycling", "post_box", "bollard", "gate", "lift_gate", "traffic_signals", "crossing", "speed_camera",
        "level_crossing", "railway_crossing", "street_lamp", "power_tower", "power_pole", "telephone", "bus_stop",
    )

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
    internal const val TAG_OPENFREEMAP = "ofm"

    fun pmtilesSourceUrl(file: File): String = "pmtiles://file://${file.absolutePath}"

    // Legacy entry point kept for existing callers; resolves the theme to its built-in tokens and the default overlays.
    fun buildStyleJson(pmtilesFile: File?, themeId: ThemeId, languageCode: String = "en"): String = buildStyleJson(
        regionFiles = listOfNotNull(pmtilesFile),
        spec = MapRenderSpec(
            tokens = ThemeCatalog.forThemeId(themeId),
            overlays = DEFAULT_MAP_OVERLAYS,
            baseStyle = MapBaseStyle.OLED_STEALTH,
            camera3d = false,
        ),
        languageCode = languageCode,
    )

    // MapLibre style v8. Automatic draws every downloaded region over OpenFreeMap; custom .pmtiles and tile servers stand alone.
    fun buildStyleJson(
        regionFiles: List<File>,
        spec: MapRenderSpec,
        glyphsUrl: String? = BUNDLED_GLYPHS_URL,
        languageCode: String = "en",
    ): String {
        val tokens = spec.effectiveTokens
        val basemap = spec.basemap
        val rasterUrl = basemap.tileServerUrl.trim().takeIf { basemap.isRasterTileServer && it.isNotEmpty() }
        val vectorSources = vectorSources(regionFiles, basemap)
        val lang = languageCode.trim().lowercase(Locale.ROOT).ifEmpty { "en" }
        val style = buildJsonObject {
            put("version", 8)
            put("name", "ridehud-hud-${tokens.id.lowercase(Locale.ROOT)}")
            glyphsUrl?.let { put("glyphs", it) }
            if (glyphsUrl == BUNDLED_GLYPHS_URL) {
                put("font-faces", bundledFontFaces())
            }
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
                }
                vectorSources.forEach { put(it.sourceId, it.json) }
                if (vectorSources.isNotEmpty()) put(SOURCE_PMTILES_BOUNDS, emptyGeoJsonSource())
                listOf(SOURCE_ROUTE, SOURCE_SAVED_PINS, SOURCE_STOPS, SOURCE_DESTINATION, SOURCE_RESULTS, SOURCE_SELECTED, SOURCE_RIDER, SOURCE_RIDER_PINS).forEach {
                    put(it, emptyGeoJsonSource())
                }
            }
            put("layers", JsonArray(layers(vectorSources, rasterUrl != null, glyphsUrl != null, spec, tokens, lang)))
        }
        return style.toString()
    }

    fun findActivePmtilesFile(mapsDir: File): File? {
        if (!mapsDir.isDirectory) return null
        return mapsDir.listFiles { file -> file.isFile && file.name.endsWith(".pmtiles", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?.firstOrNull()
    }

    private class VectorSource(val sourceId: String, val tag: String?, val openMapTiles: Boolean, val json: JsonObject)

    // The first Protomaps source keeps the plain layer ids; the rest are tagged so ids stay unique.
    private fun vectorSources(regionFiles: List<File>, basemap: CustomBasemapConfig): List<VectorSource> {
        fun protomaps(index: Int = 0, attribution: String = OSM_ATTRIBUTION, location: JsonObjectBuilder.() -> Unit): VectorSource {
            val tag = if (index == 0) null else index.toString()
            return VectorSource(RideHudMapLayers.idFor(SOURCE_PROTOMAPS, tag), tag, openMapTiles = false, vectorSource(attribution, location))
        }
        val serverAttribution = basemap.tileServerAttribution.ifBlank { OSM_ATTRIBUTION }
        return when (basemap.sourceType) {
            BasemapSourceType.AUTOMATIC -> buildList {
                add(
                    VectorSource(
                        SOURCE_OPENFREEMAP,
                        TAG_OPENFREEMAP,
                        openMapTiles = true,
                        vectorSource(OPENFREEMAP_ATTRIBUTION) {
                            put("tiles", expr(OpenFreeMapTiles.TEMPLATE))
                            put("minzoom", 0)
                            put("maxzoom", OpenFreeMapTiles.MAX_ZOOM)
                        },
                    ),
                )
                regionFiles.forEachIndexed { index, file -> add(protomaps(index) { put("url", pmtilesSourceUrl(file)) }) }
            }
            BasemapSourceType.CUSTOM_PMTILES -> listOfNotNull(basemap.normalizedPmtilesUrl()?.let { url -> protomaps { put("url", url) } })
            BasemapSourceType.TILE_SERVER -> {
                val tileJson = basemap.tileJsonVectorUrl
                val template = basemap.tileServerUrl.trim()
                when {
                    tileJson != null -> listOf(protomaps(attribution = serverAttribution) { put("url", tileJson) })
                    basemap.tileServerKind == TileServerKind.VECTOR && "{z}" in template ->
                        listOf(protomaps(attribution = serverAttribution) { put("tiles", expr(template)) })
                    else -> emptyList()
                }
            }
        }
    }

    private fun vectorSource(attribution: String, location: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        put("type", "vector")
        location()
        put("attribution", attribution)
    }

    // Filter fill layers to polygons so linear rivers and streams are never closed into wedges over land.
    private val polygonOnly = expr("==", expr("geometry-type"), "Polygon")
    private val lineOnly = expr("==", expr("geometry-type"), "LineString")

    private class LayerLook(val spec: MapRenderSpec, val tokens: ThemeTokens) {
        fun paint(id: String) = requireNotNull(MapTokenPaint.paintFor(id, tokens)) { "No token paint for $id" }
        fun visible(id: String) = RideHudMapLayers.isShown(id, spec.overlays) ?: true
    }

    private fun layers(
        sources: List<VectorSource>,
        hasRaster: Boolean,
        hasGlyphs: Boolean,
        spec: MapRenderSpec,
        tokens: ThemeTokens,
        languageCode: String,
    ): List<JsonObject> {
        val look = LayerLook(spec, tokens)
        val online = sources.filter { it.openMapTiles }
        val regions = sources.filterNot { it.openMapTiles }
        val out = mutableListOf<JsonObject>()

        out += layer(BACKGROUND, "background", visible = true) { put("background-color", look.paint(BACKGROUND).color) }
        if (hasRaster) {
            out += layer(RASTER_BASEMAP, "raster", visible = true, source = SOURCE_RASTER) { put("raster-opacity", 1.0) }
        }

        // Each region's opaque land hides whatever lies below it, so overlaps never show a road or building twice.
        online.forEach { out += openMapTilesGround(it, look) }
        regions.forEach { out += protomapsGround(it, look) }
        // Zoomed out, the regions lack most national highways, so the online ones go on top of them.
        online.forEach { out += openMapTilesMainRoads(it, look, far = true) }
        if (sources.isNotEmpty()) {
            out += layer(
                PMTILES_BOUNDS, "line", look.visible(PMTILES_BOUNDS), SOURCE_PMTILES_BOUNDS,
                layout = { put("line-join", "miter") },
            ) {
                line(PMTILES_BOUNDS, look.paint(PMTILES_BOUNDS))
                put("line-dasharray", expr(4, 3))
            }
        }

        out += routeLayer(ROUTE_GLOW, look.paint(ROUTE_GLOW))
        out += routeLayer(ROUTE_CORE, look.paint(ROUTE_CORE))

        regions.forEach { out += protomapsDetails(it, look) }
        if (hasGlyphs) {
            // Later symbol layers win label collisions, so a downloaded region's names beat the online ones.
            online.forEach { out += openMapTilesLabels(it, look, languageCode) }
            regions.forEach { out += protomapsLabels(it, look, languageCode) }
        }
        out += markerLayers(look)
        return out
    }

    private fun protomapsGround(source: VectorSource, look: LayerLook): List<JsonObject> {
        fun id(base: String) = RideHudMapLayers.idFor(base, source.tag)
        val roadKind = get("kind")
        val detail = expr("coalesce", get("kind_detail"), "")
        return listOf(
            layer(id(EARTH), "fill", true, source.sourceId, "earth", filter = polygonOnly) { put("fill-color", look.paint(EARTH).color) },
            layer(id(LANDUSE), "fill", true, source.sourceId, "landuse", filter = expr("all", polygonOnly, kindIn(GREEN_LANDUSE_KINDS))) {
                fill(look.paint(LANDUSE))
            },
            layer(id(WATER), "fill", true, source.sourceId, "water", filter = polygonOnly) { fill(look.paint(WATER)) },
            roundLine(id(WATER_LINES), source, "water", null, lineOnly, look),
            roundLine(id(ROADS_MINOR), source, "roads", 11, kindIn(listOf("minor_road", "other")), look),
            roundLine(
                id(ROADS_MEDIUM), source, "roads", null,
                expr(
                    "any",
                    expr("==", roadKind, "medium_road"),
                    expr("all", expr("==", roadKind, "major_road"), expr("match", detail, MEDIUM_ROAD_DETAILS, true, false)),
                ),
                look,
            ),
            roundLine(
                id(ROADS_MAJOR), source, "roads", null,
                expr(
                    "any",
                    expr("==", roadKind, "highway"),
                    expr("all", expr("==", roadKind, "major_road"), expr("match", detail, MEDIUM_ROAD_DETAILS, false, true)),
                ),
                look,
            ),
            bikeLayer(
                source, "roads",
                expr(
                    "all",
                    expr("==", roadKind, "path"),
                    expr("match", expr("coalesce", get("kind_detail"), "path"), BIKE_PATH_DETAILS, true, false),
                ),
                look,
            ),
        )
    }

    private fun protomapsDetails(source: VectorSource, look: LayerLook): List<JsonObject> {
        fun id(base: String) = RideHudMapLayers.idFor(base, source.tag)
        return listOf(
            buildingsLayer(source, "buildings", "height", "min_height", null, look),
            poiLayer(source, "pois", "kind", look),
            layer(id(HAZARDS), "circle", look.visible(HAZARDS), source.sourceId, "pois", 13, kindIn(HAZARD_POI_KINDS)) {
                val hazard = look.paint(HAZARDS)
                put("circle-radius", zoomInterpolate(13 to 3.5, 17 to 6.5))
                put("circle-color", hazard.color)
                put("circle-opacity", hazard.opacity)
                put("circle-stroke-color", hazard.strokeColor)
                put("circle-stroke-width", 1.5)
                put("circle-pitch-alignment", "map")
            },
        )
    }

    private fun labelName(languageCode: String, openMapTiles: Boolean): JsonArray {
        // Coalesce accepts empty translations, hiding the fallback name a tap would show.
        val branches = nameKeysFor(languageCode, openMapTiles).flatMap { key ->
            val value = get(key)
            listOf(expr("!=", expr("string", value, ""), ""), value)
        }
        return expr("case", *branches.toTypedArray(), "")
    }

    private fun protomapsLabels(source: VectorSource, look: LayerLook, languageCode: String): List<JsonObject> {
        val name = labelName(languageCode, source.openMapTiles)
        return listOf(
            roadLabels(
                source, "roads",
                expr("all", expr("has", "name"), kindIn(listOf("highway", "major_road", "medium_road", "minor_road"))),
                name, look,
            ),
            placeNames(source, "pois", "kind", expr("coalesce", get("min_zoom"), 16), name, look),
            poiNames(source, "pois", "kind", expr("coalesce", get("min_zoom"), 16), name, look),
            placeLabels(
                source, "places",
                expr("<=", expr("coalesce", get("min_zoom"), 0), expr("zoom")),
                name, expr("match", get("kind"), "locality", 14, 12), look,
            ),
        )
    }

    // OpenFreeMap uses the OpenMapTiles schema: no land layer, roads by `class`, and no hazard points at all.
    private fun openMapTilesGround(source: VectorSource, look: LayerLook): List<JsonObject> {
        fun id(base: String, part: String = "") = RideHudMapLayers.idFor(base, source.tag + part)
        fun green(part: String, sourceLayer: String, filter: JsonArray) =
            layer(id(LANDUSE, part), "fill", true, source.sourceId, sourceLayer, filter = filter) { fill(look.paint(LANDUSE)) }
        fun roads(base: String, minZoom: Int?, classes: List<String>) =
            roundLine(id(base), source, "transportation", minZoom, expr("all", lineOnly, classIn(classes)), look)
        return listOf(
            green("-landcover", "landcover", classIn(listOf("grass", "wood", "wetland"))),
            green("-landuse", "landuse", classIn(listOf("cemetery", "pitch", "playground"))),
            green("-park", "park", polygonOnly),
            layer(id(WATER), "fill", true, source.sourceId, "water", filter = polygonOnly) { fill(look.paint(WATER)) },
            roundLine(id(WATER_LINES), source, "waterway", null, expr("all", lineOnly, expr("!=", get("brunnel"), "tunnel")), look),
            roads(ROADS_MINOR, 11, listOf("minor", "service")),
            roads(ROADS_MEDIUM, null, listOf("secondary", "tertiary")),
            openMapTilesMainRoads(source, look, far = false),
            bikeLayer(
                source, "transportation",
                expr(
                    "all",
                    lineOnly,
                    expr(
                        "any",
                        expr("==", get("class"), "track"),
                        expr(
                            "all",
                            expr("==", get("class"), "path"),
                            expr("match", expr("coalesce", get("subclass"), "path"), BIKE_PATH_DETAILS, true, false),
                        ),
                    ),
                ),
                look,
            ),
            buildingsLayer(source, "building", "render_height", "render_min_height", expr("!=", get("hide_3d"), true), look),
            poiLayer(source, "poi", "subclass", look),
        )
    }

    private fun openMapTilesMainRoads(source: VectorSource, look: LayerLook, far: Boolean): JsonObject = roundLine(
        RideHudMapLayers.idFor(ROADS_MAJOR, source.tag + if (far) "-far" else ""), source, "transportation",
        minZoom = if (far) null else TRUNK_ROADS_MIN_ZOOM,
        filter = expr("all", lineOnly, classIn(listOf("motorway", "trunk", "primary"))),
        look = look,
        maxZoom = if (far) TRUNK_ROADS_MIN_ZOOM else null,
    )

    private fun openMapTilesLabels(source: VectorSource, look: LayerLook, languageCode: String): List<JsonObject> {
        val name = labelName(languageCode, source.openMapTiles)
        val placeClass = get("class")
        return listOf(
            roadLabels(
                source, "transportation_name",
                expr("all", expr("has", "name"), classIn(listOf("motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service"))),
                name, look,
            ),
            placeNames(source, "poi", "subclass", expr("coalesce", get("rank"), 99), name, look),
            poiNames(source, "poi", "subclass", expr("coalesce", get("rank"), 99), name, look),
            // These tiles carry no per-place zoom, so smaller places wait for closer views as they do in the regions.
            placeLabels(
                source, "place",
                expr(
                    "match", placeClass,
                    listOf("country", "state"), expr("<", expr("zoom"), 8),
                    "city", true,
                    "town", expr(">=", expr("zoom"), 8),
                    "village", expr(">=", expr("zoom"), 11),
                    "continent", false,
                    expr(">=", expr("zoom"), 13),
                ),
                name, expr("match", placeClass, listOf("city", "town", "village"), 14, 12), look,
            ),
        )
    }

    private fun roundLine(
        id: String,
        source: VectorSource,
        sourceLayer: String,
        minZoom: Int?,
        filter: JsonElement,
        look: LayerLook,
        maxZoom: Int? = null,
    ): JsonObject =
        layer(
            id, "line", true, source.sourceId, sourceLayer, minZoom, filter, maxZoom = maxZoom,
            layout = {
                put("line-cap", "round")
                put("line-join", "round")
            },
        ) { line(id, look.paint(id)) }

    private fun bikeLayer(source: VectorSource, sourceLayer: String, filter: JsonElement, look: LayerLook): JsonObject {
        val id = RideHudMapLayers.idFor(BIKE_LANES, source.tag)
        return layer(
            id, "line", look.visible(id), source.sourceId, sourceLayer, minZoom = 13, filter = filter,
            layout = { put("line-join", "round") },
        ) {
            line(id, look.paint(id))
            put("line-dasharray", expr(2, 1.5))
        }
    }

    private fun poiLayer(source: VectorSource, sourceLayer: String, kindKey: String, look: LayerLook): JsonObject {
        val id = RideHudMapLayers.idFor(POIS, source.tag)
        val kind = get(kindKey)
        fun kindIsOneOf(kinds: List<String>) = expr("match", kind, kinds, true, false)
        return layer(
            id, "circle", look.visible(id), source.sourceId, sourceLayer, 13,
            filter = expr(
                "all",
                kindIsOneOf(RIDER_POI_KINDS),
                expr("any", expr(">=", expr("zoom"), STREET_POI_MIN_ZOOM), expr("!", kindIsOneOf(STREET_ZOOM_POI_KINDS))),
            ),
            layout = { put("circle-sort-key", expr("case", kindIsOneOf(STREET_ZOOM_POI_KINDS), 0, 1)) },
        ) {
            put("circle-radius", zoomInterpolate(13 to 4, 17 to 7))
            put("circle-color", MapTokenPaint.POI_FILL)
            put(
                "circle-stroke-color",
                JsonArray(
                    listOf(JsonPrimitive("match"), kind) +
                        MapTokenPaint.POI_KIND_COLORS.flatMap { (value, color) -> listOf(JsonPrimitive(value), JsonPrimitive(color)) } +
                        JsonPrimitive(MapTokenPaint.POI_DEFAULT_COLOR),
                ),
            )
            put("circle-stroke-width", 2)
            put("circle-pitch-alignment", "map")
        }
    }

    private fun roadLabels(source: VectorSource, sourceLayer: String, filter: JsonElement, name: JsonElement, look: LayerLook): JsonObject {
        val id = RideHudMapLayers.idFor(LABELS_ROADS, source.tag)
        return layer(
            id, "symbol", look.visible(id), source.sourceId, sourceLayer, 13, filter,
            layout = {
                put("symbol-placement", "line")
                put("text-field", name)
                put("text-font", expr(RideHudMapLayers.FONT_REGULAR))
                put("text-size", zoomInterpolate(13 to 10, 17 to 13))
                put("text-max-angle", 30)
            },
        ) { text(look.paint(id), haloWidth = 1.4) }
    }

    // Fuel, food and other rider stops already have a dot, so only their name is added below it.
    private fun poiNames(source: VectorSource, sourceLayer: String, kindKey: String, order: JsonElement, name: JsonElement, look: LayerLook): JsonObject {
        val id = RideHudMapLayers.idFor(POI_NAMES, source.tag)
        val filter = expr("all", expr("has", "name"), expr("match", get(kindKey), RIDER_POI_KINDS, true, false))
        return layer(id, "symbol", look.visible(id), source.sourceId, sourceLayer, POI_NAME_MIN_ZOOM, filter, layout = { nameBelowDot(name, order) }) {
            text(look.paint(id), haloWidth = 1.4)
        }
    }

    // Shops, landmarks and everything else with a name. The dot belongs to the label, so a name that does not fit leaves no dot behind.
    private fun placeNames(source: VectorSource, sourceLayer: String, kindKey: String, order: JsonElement, name: JsonElement, look: LayerLook): JsonObject {
        val id = RideHudMapLayers.idFor(PLACE_NAMES, source.tag)
        val filter = expr("all", expr("has", "name"), expr("match", get(kindKey), RIDER_POI_KINDS + UNNAMED_POI_KINDS, false, true))
        return layer(
            id, "symbol", look.visible(id), source.sourceId, sourceLayer, POI_NAME_MIN_ZOOM, filter,
            layout = {
                put("icon-image", RideHudMapLayers.IMAGE_PLACE_DOT)
                nameBelowDot(name, order)
            },
        ) { text(look.paint(id), haloWidth = 1.4) }
    }

    private fun JsonObjectBuilder.nameBelowDot(name: JsonElement, order: JsonElement) {
        put("text-field", name)
        put("text-font", expr(RideHudMapLayers.FONT_REGULAR))
        put("text-size", 11)
        put("text-max-width", 8)
        put("text-anchor", "top")
        put("text-offset", expr(0, 0.7))
        put("symbol-sort-key", order)
    }

    private fun placeLabels(
        source: VectorSource,
        sourceLayer: String,
        filter: JsonElement,
        name: JsonElement,
        size: JsonElement,
        look: LayerLook,
    ): JsonObject {
        val id = RideHudMapLayers.idFor(LABELS_PLACES, source.tag)
        return layer(
            id, "symbol", look.visible(id), source.sourceId, sourceLayer, filter = filter,
            layout = {
                put("text-field", name)
                put("text-font", expr(RideHudMapLayers.FONT_MEDIUM))
                put("text-size", size)
                put("text-max-width", 8)
                put("text-padding", 4)
            },
        ) { text(look.paint(id), haloWidth = 1.6) }
    }

    private fun markerLayers(look: LayerLook): List<JsonObject> = listOf(
        layer(
            RideHudMapLayers.RIDER_HEADINGS, "symbol", true, SOURCE_RIDER_PINS, filter = expr("has", RideHudMapLayers.PROP_HEADING),
            layout = {
                put("icon-image", RideHudMapLayers.IMAGE_RIDER_HEADING)
                put("icon-rotate", get(RideHudMapLayers.PROP_HEADING))
                put("icon-rotation-alignment", "map")
                // Upright like the disc it belongs to, or a tilted map would hide it behind the disc.
                put("icon-pitch-alignment", "viewport")
                put("icon-allow-overlap", true)
                put("icon-ignore-placement", true)
            },
        ) {},
        iconLayer(RIDER_PINS, SOURCE_RIDER_PINS, get(RideHudMapLayers.PROP_IMAGE), anchor = "bottom-left", offset = expr(-RiderPinBitmaps.PLACE_DP, RiderPinBitmaps.PLACE_DP)),
        routeLayer(ROUTE_OVER_PINS, look.paint(ROUTE_OVER_PINS), visible = false),
        layer(SAVED_PINS, "circle", true, SOURCE_SAVED_PINS) { marker(look.paint(SAVED_PINS), radius = 5.5, strokeWidth = 1.5) },
        layer(STOP_PINS, "circle", true, SOURCE_STOPS) { marker(look.paint(STOP_PINS), radius = 10, strokeWidth = 2.5) },
        iconLayer(STOP_LETTERS, SOURCE_STOPS, expr("concat", RideHudMapLayers.IMAGE_STOP_LETTER_PREFIX, get(RideHudMapLayers.PROP_LETTER)), anchor = "center"),
        layer(DESTINATION_PIN, "circle", true, SOURCE_DESTINATION) { marker(look.paint(DESTINATION_PIN), radius = 8, strokeWidth = 2.5) },
        layer(RESULT_PINS, "circle", true, SOURCE_RESULTS) { marker(look.paint(RESULT_PINS), radius = 8, strokeWidth = 2.5) },
        iconLayer(SELECTED_PIN, SOURCE_SELECTED, JsonPrimitive(RideHudMapLayers.IMAGE_SELECTED), anchor = "bottom"),
        layer(RIDER_HALO, "circle", true, SOURCE_RIDER) {
            val halo = look.paint(RIDER_HALO)
            put("circle-radius", 15)
            put("circle-color", halo.color)
            put("circle-opacity", halo.opacity)
            put("circle-pitch-alignment", "map")
        },
        layer(
            RIDER, "symbol", true, SOURCE_RIDER,
            layout = {
                put(
                    "icon-image",
                    expr(
                        "case",
                        expr("==", get(RideHudMapLayers.PROP_HAS_HEADING), true),
                        RideHudMapLayers.IMAGE_RIDER_ARROW,
                        RideHudMapLayers.IMAGE_RIDER_DOT,
                    ),
                )
                put("icon-rotate", expr("coalesce", get(RideHudMapLayers.PROP_HEADING), 0))
                put("icon-rotation-alignment", "map")
                put("icon-pitch-alignment", "map")
                put("icon-allow-overlap", true)
                put("icon-ignore-placement", true)
            },
        ) {},
    )

    private fun iconLayer(id: String, source: String, image: JsonElement, anchor: String, offset: JsonArray? = null): JsonObject =
        layer(
            id, "symbol", true, source,
            layout = {
                put("icon-image", image)
                put("icon-anchor", anchor)
                if (offset != null) put("icon-offset", offset)
                put("icon-allow-overlap", true)
                put("icon-ignore-placement", true)
            },
        ) {}

    private fun buildingsLayer(
        source: VectorSource,
        sourceLayer: String,
        heightKey: String,
        baseKey: String,
        extrudedFilter: JsonElement?,
        look: LayerLook,
    ): JsonObject {
        if (!look.spec.camera3d) {
            val id = RideHudMapLayers.idFor(BUILDINGS_FLAT, source.tag)
            val flat = look.paint(id)
            return layer(id, "fill", look.visible(id), source.sourceId, sourceLayer, 13) {
                fill(flat)
                put("fill-outline-color", flat.strokeColor)
            }
        }
        val id = RideHudMapLayers.idFor(BUILDINGS_3D, source.tag)
        val extruded = look.paint(id)
        return layer(id, "fill-extrusion", look.visible(id), source.sourceId, sourceLayer, 13, extrudedFilter) {
            put("fill-extrusion-color", extruded.color)
            put("fill-extrusion-opacity", extruded.opacity)
            put("fill-extrusion-height", expr("coalesce", get(heightKey), BUILDING_FALLBACK_HEIGHT_M))
            put("fill-extrusion-base", expr("coalesce", get(baseKey), 0))
            put("fill-extrusion-vertical-gradient", true)
        }
    }

    private fun routeLayer(id: String, paint: LayerPaint, visible: Boolean = true): JsonObject =
        layer(
            id, "line", visible, SOURCE_ROUTE,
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
        maxZoom: Int? = null,
        layout: JsonObjectBuilder.() -> Unit = {},
        paint: JsonObjectBuilder.() -> Unit,
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("type", type)
        source?.let { put("source", it) }
        sourceLayer?.let { put("source-layer", it) }
        minZoom?.let { put("minzoom", it) }
        maxZoom?.let { put("maxzoom", it) }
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
        if (RideHudMapLayers.baseId(id) in MapTokenPaint.ZOOM_SCALED_LAYERS) {
            zoomInterpolate(*MapTokenPaint.scaledWidthStops(value).toTypedArray())
        } else {
            JsonPrimitive(value)
        }

    private fun zoomInterpolate(vararg stops: Pair<Number, Number>): JsonArray =
        expr("interpolate", expr("linear"), expr("zoom"), *stops.flatMap { listOf(it.first, it.second) }.toTypedArray())

    private fun kindIn(kinds: List<String>): JsonArray = expr("match", get("kind"), kinds, true, false)

    private fun classIn(classes: List<String>): JsonArray = expr("match", get("class"), classes, true, false)

    private fun get(key: String): JsonArray = expr("get", key)

    private fun bundledFontFaces(): JsonObject = buildJsonObject {
        put(
            RideHudMapLayers.FONT_REGULAR,
            JsonArray(
                listOf(
                    fontFaceEntry(FONT_DEVANAGARI_REGULAR, listOf("U+0900-097F", "U+A8E0-A8FF")),
                    fontFaceEntry(FONT_TAMIL_REGULAR, listOf("U+0B80-0BFF")),
                ),
            ),
        )
        put(
            RideHudMapLayers.FONT_MEDIUM,
            JsonArray(
                listOf(
                    fontFaceEntry(FONT_DEVANAGARI_MEDIUM, listOf("U+0900-097F", "U+A8E0-A8FF")),
                    fontFaceEntry(FONT_TAMIL_MEDIUM, listOf("U+0B80-0BFF")),
                ),
            ),
        )
    }

    private fun fontFaceEntry(url: String, unicodeRanges: List<String>): JsonObject = buildJsonObject {
        put("url", url)
        put("unicode-range", JsonArray(unicodeRanges.map(::JsonPrimitive)))
    }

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
