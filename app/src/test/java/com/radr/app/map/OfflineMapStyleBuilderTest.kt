package com.radr.app.map

import com.radr.app.data.navigation.NearbyPlace
import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.CustomBasemapConfig
import com.radr.app.data.settings.MapBaseStyle
import com.radr.app.data.settings.MapOverlay
import com.radr.app.data.settings.MapRenderSpec
import com.radr.app.data.settings.OVERLAYS_WITHOUT_OFFLINE_DATA
import com.radr.app.data.settings.TileServerKind
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OfflineMapStyleBuilderTest {

    private val pmtiles = File("/data/user/0/com.radr.app/files/maps/chennai.pmtiles")
    private val synthwave = ThemeCatalog.forThemeId(ThemeId.SYNTHWAVE)

    private fun spec(
        overlays: Set<MapOverlay> = MapOverlay.entries.toSet(),
        baseStyle: MapBaseStyle = MapBaseStyle.OLED_STEALTH,
        camera3d: Boolean = false,
    ) = MapRenderSpec(synthwave, overlays, baseStyle, camera3d)

    private fun style(spec: MapRenderSpec, file: File? = pmtiles, glyphs: String? = OfflineMapStyleBuilder.BUNDLED_GLYPHS_URL) =
        Json.parseToJsonElement(OfflineMapStyleBuilder.buildStyleJson(file, spec, glyphs)).jsonObject

    private fun JsonObject.layers(): List<JsonObject> = getValue("layers").jsonArray.map { it.jsonObject }

    private fun JsonObject.layerIds(): List<String> = layers().map { it.string("id") }

    private fun JsonObject.layer(id: String): JsonObject = layers().first { it.string("id") == id }

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private fun JsonObject.paint(key: String): JsonElement = getValue("paint").jsonObject.getValue(key)

    private fun JsonObject.layout(key: String): JsonElement = getValue("layout").jsonObject.getValue(key)

    private fun JsonObject.visibility(): String = layout("visibility").jsonPrimitive.content

    private fun arr(vararg items: Any): JsonArray = JsonArray(
        items.map {
            when (it) {
                is JsonElement -> it
                is String -> JsonPrimitive(it)
                is Number -> JsonPrimitive(it)
                else -> throw IllegalArgumentException("$it")
            }
        },
    )

    @Test
    fun styleHasStableLayerIdsInDrawOrder() {
        val ids = style(spec()).layerIds()

        assertEquals(
            listOf(
                RadrMapLayers.BACKGROUND, RadrMapLayers.EARTH, RadrMapLayers.LANDUSE, RadrMapLayers.WATER, RadrMapLayers.WATER_LINES,
                RadrMapLayers.ROADS_MINOR, RadrMapLayers.ROADS_MEDIUM, RadrMapLayers.ROADS_MAJOR,
                RadrMapLayers.BIKE_LANES, RadrMapLayers.PMTILES_BOUNDS, RadrMapLayers.ROUTE_GLOW, RadrMapLayers.ROUTE_CORE,
                RadrMapLayers.BUILDINGS_FLAT, RadrMapLayers.POIS, RadrMapLayers.HAZARDS,
                RadrMapLayers.LABELS_ROADS, RadrMapLayers.LABELS_PLACES, RadrMapLayers.SAVED_PINS,
                RadrMapLayers.DESTINATION_PIN, RadrMapLayers.RIDER_HALO, RadrMapLayers.RIDER,
            ),
            ids,
        )
    }

    @Test
    fun paintColoursComeFromThemeTokens() {
        val json = style(spec())

        assertEquals(synthwave.background, json.layer(RadrMapLayers.BACKGROUND).paint("background-color").jsonPrimitive.content)
        assertEquals(synthwave.water.color, json.layer(RadrMapLayers.WATER).paint("fill-color").jsonPrimitive.content)
        assertEquals(synthwave.majorRoads.color, json.layer(RadrMapLayers.ROADS_MAJOR).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.mediumRoads.color, json.layer(RadrMapLayers.ROADS_MEDIUM).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.minorRoads.color, json.layer(RadrMapLayers.ROADS_MINOR).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.bikeLanes.color, json.layer(RadrMapLayers.BIKE_LANES).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.routeGlow.color, json.layer(RadrMapLayers.ROUTE_GLOW).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.routeCore.color, json.layer(RadrMapLayers.ROUTE_CORE).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.buildings.color, json.layer(RadrMapLayers.BUILDINGS_FLAT).paint("fill-color").jsonPrimitive.content)
        assertEquals(synthwave.hazards.color, json.layer(RadrMapLayers.HAZARDS).paint("circle-color").jsonPrimitive.content)
        assertEquals(synthwave.labels.color, json.layer(RadrMapLayers.LABELS_PLACES).paint("text-color").jsonPrimitive.content)
        assertEquals(synthwave.hudAccent, json.layer(RadrMapLayers.DESTINATION_PIN).paint("circle-color").jsonPrimitive.content)
        assertEquals(
            synthwave.labels.opacity,
            json.layer(RadrMapLayers.LABELS_ROADS).paint("text-opacity").jsonPrimitive.content.toFloat(),
        )
    }

    @Test
    fun tokenWidthIsTheZoom14StopOfTheScaledLineWidth() {
        val width = style(spec()).layer(RadrMapLayers.ROADS_MAJOR).paint("line-width").jsonArray

        assertEquals(arr("interpolate", arr("linear"), arr("zoom")), JsonArray(width.take(3)))
        val zoom14 = width.indexOfFirst { it is JsonPrimitive && it.content == "14.0" }
        assertTrue("zoom 14 stop missing in $width", zoom14 > 0)
        assertEquals(synthwave.majorRoads.width, width[zoom14 + 1].jsonPrimitive.content.toFloat())
    }

    @Test
    fun disabledOverlaysAreHiddenNotRemoved() {
        val json = style(spec(overlays = setOf(MapOverlay.LABELS)))

        listOf(
            RadrMapLayers.HAZARDS, RadrMapLayers.POIS, RadrMapLayers.BIKE_LANES,
            RadrMapLayers.PMTILES_BOUNDS, RadrMapLayers.BUILDINGS_FLAT,
        ).forEach { assertEquals("$it should be hidden", "none", json.layer(it).visibility()) }
        listOf(
            RadrMapLayers.LABELS_ROADS, RadrMapLayers.LABELS_PLACES, RadrMapLayers.ROADS_MAJOR,
            RadrMapLayers.ROUTE_CORE, RadrMapLayers.RIDER,
        ).forEach { assertEquals("$it should be visible", "visible", json.layer(it).visibility()) }
    }

    @Test
    fun fillExtrusionOnlyIn3d() {
        val flat = style(spec(camera3d = false))
        assertTrue(flat.layers().none { it.string("type") == "fill-extrusion" })
        assertTrue(RadrMapLayers.BUILDINGS_FLAT in flat.layerIds())
        assertFalse(RadrMapLayers.BUILDINGS_3D in flat.layerIds())

        val tilted = style(spec(camera3d = true))
        val extruded = tilted.layer(RadrMapLayers.BUILDINGS_3D)
        assertEquals("fill-extrusion", extruded.string("type"))
        assertFalse(RadrMapLayers.BUILDINGS_FLAT in tilted.layerIds())
        assertEquals(arr("coalesce", arr("get", "height"), 8), extruded.paint("fill-extrusion-height"))
        assertEquals(arr("coalesce", arr("get", "min_height"), 0), extruded.paint("fill-extrusion-base"))
    }

    @Test
    fun trafficAndTerrainCreateNoLayersEvenWhenEnabled() {
        val ids = style(spec(overlays = MapOverlay.entries.toSet())).layerIds()

        assertTrue(ids.none { "traffic" in it || "terrain" in it || "contour" in it })
        OVERLAYS_WITHOUT_OFFLINE_DATA.forEach { assertTrue(RadrMapLayers.layersFor(it).isEmpty()) }
    }

    @Test
    fun everyOfflineOverlayHasALayerToToggle() {
        val ids2d = style(spec(camera3d = false)).layerIds()
        val ids3d = style(spec(camera3d = true)).layerIds()

        (MapOverlay.entries - OVERLAYS_WITHOUT_OFFLINE_DATA).forEach { overlay ->
            val layers = RadrMapLayers.layersFor(overlay)
            assertTrue("$overlay has no layer", layers.isNotEmpty())
            assertTrue("$overlay missing in 2D", layers.any { it in ids2d })
            assertTrue("$overlay missing in 3D", layers.any { it in ids3d })
        }
    }

    @Test
    fun styleUsesOnlyLocalUrlsAndKeepsOsmAttribution() {
        val raw = OfflineMapStyleBuilder.buildStyleJson(pmtiles, spec(camera3d = true))
        val json = Json.parseToJsonElement(raw).jsonObject
        val source = json.getValue("sources").jsonObject.getValue(RadrMapLayers.SOURCE_PROTOMAPS).jsonObject

        assertFalse(raw.contains("http://"))
        assertFalse(raw.contains("https://"))
        assertEquals("asset://glyphs/{fontstack}/{range}.pbf", json.string("glyphs"))
        assertEquals("pmtiles://file://${pmtiles.absolutePath}", source.string("url"))
        assertEquals(OfflineMapStyleBuilder.OSM_ATTRIBUTION, source.string("attribution"))
    }

    @Test
    fun labelsUseEnglishNameFallbackAndBundledFontStacks() {
        val json = style(spec())
        val localized = arr("coalesce", arr("get", "name:en"), arr("get", "name"))

        assertEquals(localized, json.layer(RadrMapLayers.LABELS_ROADS).layout("text-field"))
        assertEquals(localized, json.layer(RadrMapLayers.LABELS_PLACES).layout("text-field"))
        assertEquals(arr(RadrMapLayers.FONT_REGULAR), json.layer(RadrMapLayers.LABELS_ROADS).layout("text-font"))
        assertEquals(arr(RadrMapLayers.FONT_MEDIUM), json.layer(RadrMapLayers.LABELS_PLACES).layout("text-font"))
    }

    @Test
    fun withoutGlyphsNoTextLayersAreEmitted() {
        val json = style(spec(), glyphs = null)

        assertNull(json["glyphs"])
        assertTrue(json.layers().none { it.getValue("layout").jsonObject.containsKey("text-field") })
    }

    @Test
    fun bundledGlyphRangesExistForEveryFontStack() {
        val glyphRoot = listOf(File("src/main/assets/glyphs"), File("app/src/main/assets/glyphs")).first { it.isDirectory }

        listOf(RadrMapLayers.FONT_REGULAR, RadrMapLayers.FONT_MEDIUM).forEach { stack ->
            listOf("0-255", "256-511", "8192-8447").forEach { range ->
                val pbf = File(glyphRoot, "$stack/$range.pbf")
                assertTrue("$pbf missing", pbf.isFile && pbf.length() > 1024)
                // Glyph protobufs start with field 1 (fontstack), wire type 2.
                assertEquals(0x0A, pbf.inputStream().use { it.read() })
            }
        }
    }

    @Test
    fun dayContrastBaseStyleChangesBackground() {
        val oled = style(spec(baseStyle = MapBaseStyle.OLED_STEALTH)).layer(RadrMapLayers.BACKGROUND)
        val day = style(spec(baseStyle = MapBaseStyle.DAY_CONTRAST)).layer(RadrMapLayers.BACKGROUND)

        assertEquals("#EEF2F6", day.paint("background-color").jsonPrimitive.content)
        assertNotEquals(oled.paint("background-color"), day.paint("background-color"))
    }

    @Test
    fun missingArchiveLeavesOnlyBackgroundAndAppOverlays() {
        val json = style(spec(), file = null)

        assertNull(json.getValue("sources").jsonObject[RadrMapLayers.SOURCE_PROTOMAPS])
        assertTrue(json.layers().none { it["source"]?.jsonPrimitive?.content == RadrMapLayers.SOURCE_PROTOMAPS })
        assertEquals(
            listOf(
                RadrMapLayers.BACKGROUND, RadrMapLayers.ROUTE_GLOW, RadrMapLayers.ROUTE_CORE, RadrMapLayers.SAVED_PINS,
                RadrMapLayers.DESTINATION_PIN, RadrMapLayers.RIDER_HALO, RadrMapLayers.RIDER,
            ),
            json.layerIds(),
        )
    }

    @Test
    fun filtersTargetKindsPresentInProtomapsV4() {
        val json = style(spec())
        val hazards = json.layer(RadrMapLayers.HAZARDS).getValue("filter").toString()
        val pois = json.layer(RadrMapLayers.POIS).getValue("filter").toString()
        val bike = json.layer(RadrMapLayers.BIKE_LANES).getValue("filter").toString()
        val medium = json.layer(RadrMapLayers.ROADS_MEDIUM).getValue("filter").toString()

        assertTrue(hazards.contains("\"traffic_signals\"") && hazards.contains("\"speed_camera\""))
        (listOf("drinking_water", "motorcycle_repair", "parking", "clinic", "pharmacy", "station", "bus_station", "aerodrome") + NearbyPlace.entries.map { it.kind }).forEach {
            assertTrue("$it missing from POI filter", pois.contains("\"$it\""))
        }
        assertTrue(bike.contains("\"path\"") && bike.contains("\"cycleway\""))
        assertTrue(medium.contains("\"tertiary\"") && medium.contains("\"major_road\""))
    }

    @Test
    fun foodLodgingAndMoneyWaitForStreetZoom() {
        val streetKinds = OfflineMapStyleBuilder.STREET_ZOOM_POI_KINDS
        val layer = style(spec()).layer(RadrMapLayers.POIS)
        val filter = layer.getValue("filter").jsonArray

        assertTrue(OfflineMapStyleBuilder.RIDER_POI_KINDS.containsAll(streetKinds))
        assertTrue(streetKinds.none { kind -> kind in NearbyPlace.entries.map { it.kind } })
        val listed = streetKinds.joinToString(",") { "\"$it\"" }
        assertEquals("""["any",[">=",["zoom"],15],["!",["match",["get","kind"],[$listed],true,false]]]""", filter[2].toString())
        // The higher key is drawn on top, so fuel and hospitals stay visible.
        val sortKey = layer.getValue("layout").jsonObject.getValue("circle-sort-key").toString()
        assertEquals("""["case",["match",["get","kind"],[$listed],true,false],0,1]""", sortKey)
    }

    @Test
    fun riderIconRotatesWithHeadingOnTheMapPlane() {
        val rider = style(spec()).layer(RadrMapLayers.RIDER)

        assertEquals("map", rider.layout("icon-rotation-alignment").jsonPrimitive.content)
        assertEquals(arr("coalesce", arr("get", RadrMapLayers.PROP_HEADING), 0), rider.layout("icon-rotate"))
        assertNotNull(rider.layout("icon-image"))
    }

    @Test
    fun legacyThemeIdOverloadKeepsItsContract() {
        val json = OfflineMapStyleBuilder.buildStyleJson(pmtilesFile = pmtiles, themeId = ThemeId.WIREFRAME)

        assertTrue(json.contains("pmtiles://file://${pmtiles.absolutePath}"))
        assertTrue(json.contains("#000000"))
        assertTrue(json.contains("#00F0FF"))
        assertTrue(json.contains(OfflineMapStyleBuilder.OSM_ATTRIBUTION))
        assertFalse(json.contains("http://"))
        assertFalse(json.contains("https://"))
        val major = Json.parseToJsonElement(json).jsonObject.layer(RadrMapLayers.ROADS_MAJOR)
        assertEquals("#00F0FF", major.paint("line-color").jsonPrimitive.content)
    }

    @Test
    fun customPmtilesAndTileServersBuildValidMapLibreStyles() {
        val customPmtilesSpec = spec().copy(
            basemap = CustomBasemapConfig(
                sourceType = BasemapSourceType.CUSTOM_PMTILES,
                customPmtilesPath = "https://cdn.example.com/custom.pmtiles",
            ),
        )
        val pmtilesJson = style(customPmtilesSpec, file = null)
        val pmtilesSource = pmtilesJson.getValue("sources").jsonObject.getValue(RadrMapLayers.SOURCE_PROTOMAPS).jsonObject
        assertEquals("pmtiles://https://cdn.example.com/custom.pmtiles", pmtilesSource.string("url"))

        val rasterSpec = spec().copy(
            basemap = CustomBasemapConfig(
                sourceType = BasemapSourceType.TILE_SERVER,
                tileServerKind = TileServerKind.RASTER,
                tileServerUrl = "https://tile.openstreetmap.org/{z}/{x}/{y}.png",
                tileServerAttribution = "(c) OpenStreetMap contributors",
            ),
        )
        val rasterJson = style(rasterSpec, file = null)
        val rasterSource = rasterJson.getValue("sources").jsonObject.getValue(RadrMapLayers.SOURCE_RASTER).jsonObject
        assertEquals("raster", rasterSource.string("type"))
        assertTrue(RadrMapLayers.RASTER_BASEMAP in rasterJson.layerIds())
        assertTrue(RadrMapLayers.ROUTE_CORE in rasterJson.layerIds())

        val vectorTileSpec = spec().copy(
            basemap = CustomBasemapConfig(
                sourceType = BasemapSourceType.TILE_SERVER,
                tileServerKind = TileServerKind.VECTOR,
                tileServerUrl = "https://tiles.example.com/{z}/{x}/{y}.pbf",
            ),
        )
        val vectorJson = style(vectorTileSpec, file = null)
        val vectorSource = vectorJson.getValue("sources").jsonObject.getValue(RadrMapLayers.SOURCE_PROTOMAPS).jsonObject
        assertEquals("vector", vectorSource.string("type"))
        assertEquals("https://tiles.example.com/{z}/{x}/{y}.pbf", vectorSource.getValue("tiles").jsonArray.first().jsonPrimitive.content)

        val atlasDayJson = style(MapRenderSpec(ThemeCatalog.forThemeId(ThemeId.ATLAS_DAY), MapOverlay.entries.toSet(), MapBaseStyle.OLED_STEALTH, false))
        assertEquals("#D7ECD6", atlasDayJson.layer(RadrMapLayers.LANDUSE).paint("fill-color").jsonPrimitive.content)

        val tileJsonBasemap = CustomBasemapConfig(
            sourceType = BasemapSourceType.TILE_SERVER,
            tileServerKind = TileServerKind.TILEJSON,
            tileServerUrl = "https://tiles.example.com/tiles.json",
            tileServerAttribution = "Example Tiles",
        )
        assertFalse(tileJsonBasemap.isExternalStyleJson)
        assertEquals("https://tiles.example.com/tiles.json", tileJsonBasemap.tileJsonVectorUrl)
        val tileJsonStyle = style(spec().copy(basemap = tileJsonBasemap), file = null)
        val tileJsonSource = tileJsonStyle.getValue("sources").jsonObject.getValue(RadrMapLayers.SOURCE_PROTOMAPS).jsonObject
        assertEquals("vector", tileJsonSource.string("type"))
        assertEquals("https://tiles.example.com/tiles.json", tileJsonSource.string("url"))
        assertTrue(RadrMapLayers.ROADS_MAJOR in tileJsonStyle.layerIds())
    }

    @Test
    fun waterFillFiltersPolygonsAndWaterLinesRendersLinearWaterways() {
        val json = style(spec())
        val polygonFilter = arr("==", arr("geometry-type"), "Polygon")
        val lineFilter = arr("==", arr("geometry-type"), "LineString")

        assertEquals(polygonFilter, json.layer(RadrMapLayers.EARTH).getValue("filter"))
        assertEquals(polygonFilter, json.layer(RadrMapLayers.WATER).getValue("filter"))
        assertEquals("fill", json.layer(RadrMapLayers.WATER).string("type"))

        val waterLines = json.layer(RadrMapLayers.WATER_LINES)
        assertEquals("line", waterLines.string("type"))
        assertEquals("water", waterLines.string("source-layer"))
        assertEquals(lineFilter, waterLines.getValue("filter"))
        assertEquals(synthwave.water.color, waterLines.paint("line-color").jsonPrimitive.content)

        val landuseFilter = json.layer(RadrMapLayers.LANDUSE).getValue("filter").toString()
        assertTrue(landuseFilter.contains("\"geometry-type\"") && landuseFilter.contains("\"Polygon\""))
    }

    @Test
    fun shouldAutoFitRouteSuppressesAutoFitDuringActiveNavigation() {
        assertTrue(shouldAutoFitRoute(routePointCount = 5, following = false, navigating = false, alreadyFitted = false))
        assertFalse(shouldAutoFitRoute(routePointCount = 5, following = false, navigating = true, alreadyFitted = false))
        assertFalse(shouldAutoFitRoute(routePointCount = 5, following = true, navigating = false, alreadyFitted = false))
        assertFalse(shouldAutoFitRoute(routePointCount = 5, following = false, navigating = false, alreadyFitted = true))
        assertFalse(shouldAutoFitRoute(routePointCount = 1, following = false, navigating = false, alreadyFitted = false))
    }
}
