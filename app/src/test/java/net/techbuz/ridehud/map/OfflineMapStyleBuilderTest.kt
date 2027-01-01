package net.techbuz.ridehud.map

import net.techbuz.ridehud.data.map.online.OpenFreeMapTiles
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.settings.BasemapSourceType
import net.techbuz.ridehud.data.settings.CustomBasemapConfig
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapOverlay
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.data.settings.TileServerKind
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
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

    private val pmtiles = File("/data/user/0/net.techbuz.ridehud/files/maps/chennai.pmtiles")
    private val synthwave = ThemeCatalog.forThemeId(ThemeId.SYNTHWAVE)

    private fun spec(
        overlays: Set<MapOverlay> = MapOverlay.entries.toSet(),
        baseStyle: MapBaseStyle = MapBaseStyle.OLED_STEALTH,
        camera3d: Boolean = false,
    ) = MapRenderSpec(synthwave, overlays, baseStyle, camera3d)

    private fun style(spec: MapRenderSpec, file: File? = pmtiles, glyphs: String? = OfflineMapStyleBuilder.BUNDLED_GLYPHS_URL) =
        Json.parseToJsonElement(OfflineMapStyleBuilder.buildStyleJson(listOfNotNull(file), spec, glyphs)).jsonObject

    // The gate's .invalid address is rewritten in the app and never resolves on a network.
    private fun String.withoutTileGate() = replace("https://tiles.ridehud.invalid/", "")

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
        val ids = style(spec()).layerIds().filterNot { "@" in it }

        assertEquals(
            listOf(
                RideHudMapLayers.BACKGROUND, RideHudMapLayers.EARTH, RideHudMapLayers.LANDUSE, RideHudMapLayers.WATER, RideHudMapLayers.WATER_LINES,
                RideHudMapLayers.ROADS_MINOR, RideHudMapLayers.ROADS_MEDIUM, RideHudMapLayers.ROADS_MAJOR,
                RideHudMapLayers.BIKE_LANES, RideHudMapLayers.PMTILES_BOUNDS, RideHudMapLayers.ROUTE_GLOW, RideHudMapLayers.ROUTE_CORE,
                RideHudMapLayers.BUILDINGS_FLAT, RideHudMapLayers.POIS, RideHudMapLayers.HAZARDS,
                RideHudMapLayers.LABELS_ROADS, RideHudMapLayers.PLACE_NAMES, RideHudMapLayers.POI_NAMES, RideHudMapLayers.LABELS_PLACES,
                RideHudMapLayers.RIDER_HEADINGS, RideHudMapLayers.RIDER_PINS, RideHudMapLayers.SAVED_PINS,
                RideHudMapLayers.STOP_PINS, RideHudMapLayers.STOP_LETTERS, RideHudMapLayers.DESTINATION_PIN, RideHudMapLayers.RESULT_PINS, RideHudMapLayers.SELECTED_PIN,
                RideHudMapLayers.RIDER_HALO, RideHudMapLayers.RIDER,
            ),
            ids,
        )
    }

    @Test
    fun paintColoursComeFromThemeTokens() {
        val json = style(spec())

        assertEquals(synthwave.background, json.layer(RideHudMapLayers.BACKGROUND).paint("background-color").jsonPrimitive.content)
        assertEquals(synthwave.water.color, json.layer(RideHudMapLayers.WATER).paint("fill-color").jsonPrimitive.content)
        assertEquals(synthwave.majorRoads.color, json.layer(RideHudMapLayers.ROADS_MAJOR).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.mediumRoads.color, json.layer(RideHudMapLayers.ROADS_MEDIUM).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.minorRoads.color, json.layer(RideHudMapLayers.ROADS_MINOR).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.bikeLanes.color, json.layer(RideHudMapLayers.BIKE_LANES).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.routeGlow.color, json.layer(RideHudMapLayers.ROUTE_GLOW).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.routeCore.color, json.layer(RideHudMapLayers.ROUTE_CORE).paint("line-color").jsonPrimitive.content)
        assertEquals(synthwave.buildings.color, json.layer(RideHudMapLayers.BUILDINGS_FLAT).paint("fill-color").jsonPrimitive.content)
        assertEquals(synthwave.hazards.color, json.layer(RideHudMapLayers.HAZARDS).paint("circle-color").jsonPrimitive.content)
        assertEquals(synthwave.labels.color, json.layer(RideHudMapLayers.LABELS_PLACES).paint("text-color").jsonPrimitive.content)
        assertEquals(synthwave.hudAccent, json.layer(RideHudMapLayers.DESTINATION_PIN).paint("circle-color").jsonPrimitive.content)
        assertEquals(
            synthwave.labels.opacity,
            json.layer(RideHudMapLayers.LABELS_ROADS).paint("text-opacity").jsonPrimitive.content.toFloat(),
        )
    }

    @Test
    fun tokenWidthIsTheZoom14StopOfTheScaledLineWidth() {
        val width = style(spec()).layer(RideHudMapLayers.ROADS_MAJOR).paint("line-width").jsonArray

        assertEquals(arr("interpolate", arr("linear"), arr("zoom")), JsonArray(width.take(3)))
        val zoom14 = width.indexOfFirst { it is JsonPrimitive && it.content == "14.0" }
        assertTrue("zoom 14 stop missing in $width", zoom14 > 0)
        assertEquals(synthwave.majorRoads.width, width[zoom14 + 1].jsonPrimitive.content.toFloat())
    }

    @Test
    fun disabledOverlaysAreHiddenNotRemoved() {
        val json = style(spec(overlays = setOf(MapOverlay.LABELS)))

        listOf(
            RideHudMapLayers.HAZARDS, RideHudMapLayers.POIS, RideHudMapLayers.BIKE_LANES,
            RideHudMapLayers.PMTILES_BOUNDS, RideHudMapLayers.BUILDINGS_FLAT,
        ).forEach { assertEquals("$it should be hidden", "none", json.layer(it).visibility()) }
        listOf(
            RideHudMapLayers.LABELS_ROADS, RideHudMapLayers.LABELS_PLACES, RideHudMapLayers.ROADS_MAJOR,
            RideHudMapLayers.ROUTE_CORE, RideHudMapLayers.RIDER,
        ).forEach { assertEquals("$it should be visible", "visible", json.layer(it).visibility()) }
    }

    @Test
    fun fillExtrusionOnlyIn3d() {
        val flat = style(spec(camera3d = false))
        assertTrue(flat.layers().none { it.string("type") == "fill-extrusion" })
        assertTrue(RideHudMapLayers.BUILDINGS_FLAT in flat.layerIds())
        assertFalse(RideHudMapLayers.BUILDINGS_3D in flat.layerIds())

        val tilted = style(spec(camera3d = true))
        val extruded = tilted.layer(RideHudMapLayers.BUILDINGS_3D)
        assertEquals("fill-extrusion", extruded.string("type"))
        assertFalse(RideHudMapLayers.BUILDINGS_FLAT in tilted.layerIds())
        assertEquals(arr("coalesce", arr("get", "height"), 8), extruded.paint("fill-extrusion-height"))
        assertEquals(arr("coalesce", arr("get", "min_height"), 0), extruded.paint("fill-extrusion-base"))
    }

    @Test
    fun everyOfflineOverlayHasALayerToToggle() {
        val ids2d = style(spec(camera3d = false)).layerIds()
        val ids3d = style(spec(camera3d = true)).layerIds()

        MapOverlay.entries.forEach { overlay ->
            val layers = RideHudMapLayers.layersFor(overlay)
            assertTrue("$overlay has no layer", layers.isNotEmpty())
            assertTrue("$overlay missing in 2D", layers.any { it in ids2d })
            assertTrue("$overlay missing in 3D", layers.any { it in ids3d })
        }
    }

    @Test
    fun styleUsesOnlyLocalUrlsAndKeepsOsmAttribution() {
        val raw = OfflineMapStyleBuilder.buildStyleJson(listOf(pmtiles), spec(camera3d = true))
        val json = Json.parseToJsonElement(raw).jsonObject
        val source = json.getValue("sources").jsonObject.getValue(RideHudMapLayers.SOURCE_PROTOMAPS).jsonObject

        assertFalse(raw.contains("http://"))
        assertFalse(raw.withoutTileGate().contains("https://"))
        assertEquals("asset://glyphs/{fontstack}/{range}.pbf", json.string("glyphs"))
        assertEquals("pmtiles://file://${pmtiles.absolutePath}", source.string("url"))
        assertEquals(OfflineMapStyleBuilder.OSM_ATTRIBUTION, source.string("attribution"))
    }

    @Test
    fun labelsUseEnglishNameFallbackAndBundledFontStacks() {
        val json = style(spec())
        val english = arr("get", "name:en")
        val local = arr("get", "name")
        val localized = arr(
            "case",
            arr("!=", arr("string", english, ""), ""), english,
            arr("!=", arr("string", local, ""), ""), local,
            "",
        )

        assertEquals(localized, json.layer(RideHudMapLayers.LABELS_ROADS).layout("text-field"))
        assertEquals(localized, json.layer(RideHudMapLayers.LABELS_PLACES).layout("text-field"))
        assertEquals(arr(RideHudMapLayers.FONT_REGULAR), json.layer(RideHudMapLayers.LABELS_ROADS).layout("text-font"))
        assertEquals(arr(RideHudMapLayers.FONT_MEDIUM), json.layer(RideHudMapLayers.LABELS_PLACES).layout("text-font"))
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

        listOf(RideHudMapLayers.FONT_REGULAR, RideHudMapLayers.FONT_MEDIUM).forEach { stack ->
            listOf("0-255", "256-511", "8192-8447").forEach { range ->
                val pbf = File(glyphRoot, "$stack/$range.pbf")
                assertTrue("$pbf missing", pbf.isFile && pbf.length() > 1024)
                // Glyph protobufs start with field 1 (fontstack), wire type 2.
                assertEquals(0x0A, pbf.inputStream().use { it.read() })
            }
        }
    }

    @Test
    fun bundledFontFacesExistForIndicScripts() {
        val json = style(spec())
        val fontFaces = json.getValue("font-faces").jsonObject
        val expectedStacks = mapOf(
            RideHudMapLayers.FONT_REGULAR to listOf(
                OfflineMapStyleBuilder.FONT_DEVANAGARI_REGULAR to arr("U+0900-097F", "U+A8E0-A8FF"),
                OfflineMapStyleBuilder.FONT_TAMIL_REGULAR to arr("U+0B80-0BFF"),
            ),
            RideHudMapLayers.FONT_MEDIUM to listOf(
                OfflineMapStyleBuilder.FONT_DEVANAGARI_MEDIUM to arr("U+0900-097F", "U+A8E0-A8FF"),
                OfflineMapStyleBuilder.FONT_TAMIL_MEDIUM to arr("U+0B80-0BFF"),
            ),
        )
        expectedStacks.forEach { (stack, expectedEntries) ->
            val actual = fontFaces.getValue(stack).jsonArray.map { it.jsonObject }
            assertEquals(expectedEntries.size, actual.size)
            expectedEntries.forEachIndexed { idx, (url, ranges) ->
                assertEquals(url, actual[idx].string("url"))
                assertEquals(ranges, actual[idx].getValue("unicode-range"))
            }
        }

        assertNull(style(spec(), glyphs = null)["font-faces"])
        assertNull(style(spec(), glyphs = "https://example.com/glyphs/{fontstack}/{range}.pbf")["font-faces"])

        val fontsRoot = listOf(File("src/main/assets/fonts"), File("app/src/main/assets/fonts")).first { it.isDirectory }
        listOf(
            "NotoSansDevanagari-Regular.ttf",
            "NotoSansDevanagari-Medium.ttf",
            "NotoSansTamil-Regular.ttf",
            "NotoSansTamil-Medium.ttf",
        ).forEach { name ->
            val ttf = File(fontsRoot, name)
            assertTrue("$ttf missing", ttf.isFile && ttf.length() > 10_000)
            val header = ttf.inputStream().use { input -> ByteArray(4).also { input.read(it) } }
            assertEquals(listOf<Byte>(0x00, 0x01, 0x00, 0x00), header.toList())
        }
    }

    @Test
    fun dayContrastBaseStyleChangesBackground() {
        val oled = style(spec(baseStyle = MapBaseStyle.OLED_STEALTH)).layer(RideHudMapLayers.BACKGROUND)
        val day = style(spec(baseStyle = MapBaseStyle.DAY_CONTRAST)).layer(RideHudMapLayers.BACKGROUND)

        assertEquals("#EEF2F6", day.paint("background-color").jsonPrimitive.content)
        assertNotEquals(oled.paint("background-color"), day.paint("background-color"))
    }

    @Test
    fun withoutRegionsTheOnlineMapFillsInWithTheSameLooks() {
        val json = style(spec(), file = null)
        val sources = json.getValue("sources").jsonObject

        assertNull(sources[RideHudMapLayers.SOURCE_PROTOMAPS])
        val online = sources.getValue(RideHudMapLayers.SOURCE_OPENFREEMAP).jsonObject
        assertEquals(arr(OpenFreeMapTiles.TEMPLATE), online.getValue("tiles"))
        assertEquals("OpenFreeMap (c) OpenMapTiles Data from OpenStreetMap", online.string("attribution"))
        val major = json.layer("roads-major@ofm")
        assertEquals(synthwave.majorRoads.color, major.paint("line-color").jsonPrimitive.content)
        assertEquals("transportation", major.string("source-layer"))
        val bases = json.layerIds().map(RideHudMapLayers::baseId).toSet()
        // Land is the background colour, and OpenFreeMap carries no hazard points to draw.
        assertEquals(
            RideHudMapLayers.TOKEN_LAYERS.toSet() - setOf(RideHudMapLayers.EARTH, RideHudMapLayers.HAZARDS, RideHudMapLayers.BUILDINGS_3D),
            bases - setOf(RideHudMapLayers.POIS, RideHudMapLayers.STOP_LETTERS, RideHudMapLayers.SELECTED_PIN, RideHudMapLayers.RIDER_HEADINGS, RideHudMapLayers.RIDER_PINS, RideHudMapLayers.RIDER),
        )
    }

    @Test
    fun everyRegionIsDrawnOverTheOnlineMap() {
        val second = File("/data/user/0/net.techbuz.ridehud/files/regions/in-kerala/map.pmtiles")
        val json = Json.parseToJsonElement(OfflineMapStyleBuilder.buildStyleJson(listOf(pmtiles, second), spec())).jsonObject
        val ids = json.layerIds()

        assertEquals(ids.size, ids.toSet().size)
        val sources = json.getValue("sources").jsonObject
        assertEquals("pmtiles://file://${second.absolutePath}", sources.getValue("protomaps@1").jsonObject.string("url"))
        assertEquals("protomaps@1", json.layer("roads-major@1").string("source"))
        fun at(id: String) = ids.indexOf(id).also { assertTrue("$id missing", it >= 0) }
        // The land of a region hides the online map and any region below it, so its roads must come after all of that.
        assertTrue(at("buildings-flat@ofm") < at(RideHudMapLayers.EARTH))
        assertTrue(at(RideHudMapLayers.ROADS_MAJOR) < at("earth@1"))
        assertTrue(at("earth@1") < at("roads-major@1"))
        assertTrue(at("bike-lanes@1") < at(RideHudMapLayers.ROUTE_CORE))
        assertTrue(at(RideHudMapLayers.ROUTE_CORE) < at("labels-places@ofm"))
        assertTrue(at("labels-places@ofm") < at("labels-places@1"))
        assertTrue(at("labels-places@1") < at(RideHudMapLayers.RIDER))
    }

    @Test
    fun onlineHighwaysCoverTheRegionsOnlyWhereTheirOwnAreMissing() {
        val json = Json.parseToJsonElement(OfflineMapStyleBuilder.buildStyleJson(listOf(pmtiles, File("/b.pmtiles")), spec())).jsonObject
        val ids = json.layerIds()
        val far = json.layer("roads-major@ofm-far")
        val near = json.layer("roads-major@ofm")

        assertTrue(ids.indexOf("roads-major@ofm-far") > ids.indexOf("roads-major@1"))
        assertTrue(ids.indexOf("roads-major@ofm-far") < ids.indexOf(RideHudMapLayers.ROUTE_GLOW))
        // The two meet at zoom 6, so no highway is drawn twice or skipped.
        assertEquals("6", far.string("maxzoom"))
        assertEquals("6", near.string("minzoom"))
        assertNull(far["minzoom"])
        assertEquals(near.getValue("filter"), far.getValue("filter"))
        assertEquals(near.getValue("paint"), far.getValue("paint"))
    }

    @Test
    fun overlaySwitchesReachEverySource() {
        val json = Json.parseToJsonElement(
            OfflineMapStyleBuilder.buildStyleJson(listOf(pmtiles, File("/b.pmtiles")), spec(overlays = emptySet())),
        ).jsonObject
        listOf("pois@ofm", "pois@1", "labels-roads@ofm", "labels-places@1", "bike-lanes@ofm", "buildings-flat@1").forEach {
            assertEquals("$it should be hidden", "none", json.layer(it).visibility())
        }
        assertEquals("visible", json.layer("roads-major@ofm").visibility())
    }

    @Test
    fun onlineRoadsLeaveOutConstructionAndAreas() {
        val json = style(spec(), file = null)
        listOf("roads-major@ofm", "roads-medium@ofm", "roads-minor@ofm").forEach { id ->
            val filter = json.layer(id).getValue("filter").toString()
            assertTrue(filter.contains("LineString"))
            assertFalse(filter.contains("construction"))
        }
        val tall = style(spec(camera3d = true), file = null).layer("buildings-3d@ofm")
        assertEquals(arr("coalesce", arr("get", "render_height"), 8), tall.paint("fill-extrusion-height"))
    }

    @Test
    fun filtersTargetKindsPresentInProtomapsV4() {
        val json = style(spec())
        val hazards = json.layer(RideHudMapLayers.HAZARDS).getValue("filter").toString()
        val pois = json.layer(RideHudMapLayers.POIS).getValue("filter").toString()
        val bike = json.layer(RideHudMapLayers.BIKE_LANES).getValue("filter").toString()
        val medium = json.layer(RideHudMapLayers.ROADS_MEDIUM).getValue("filter").toString()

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
        val layer = style(spec()).layer(RideHudMapLayers.POIS)
        val filter = layer.getValue("filter").jsonArray

        assertTrue(OfflineMapStyleBuilder.RIDER_POI_KINDS.containsAll(streetKinds))
        assertTrue(streetKinds.none { kind -> kind in NearbyPlace.entries.map { it.kind } })
        val listed = streetKinds.joinToString(",") { "\"$it\"" }
        assertEquals("""["any",[">=",["zoom"],15],["!",["match",["get","kind"],[$listed],true,false]]]""", filter[2].toString())
        // The higher key is drawn on top, so fuel and hospitals stay visible.
        val sortKey = layer.getValue("layout").jsonObject.getValue("circle-sort-key").toString()
        assertEquals("""["case",["match",["get","kind"],[$listed],true,false],0,1]""", sortKey)
        // OpenFreeMap names the same kinds in `subclass`, and its markers must follow the same rule.
        val online = style(spec(), file = null).layer("pois@ofm")
        assertEquals(filter.toString().replace("\"kind\"", "\"subclass\""), online.getValue("filter").toString())
        assertEquals(sortKey.replace("\"kind\"", "\"subclass\""), online.getValue("layout").jsonObject.getValue("circle-sort-key").toString())
    }

    @Test
    fun riderIconRotatesWithHeadingOnTheMapPlane() {
        val rider = style(spec()).layer(RideHudMapLayers.RIDER)

        assertEquals("map", rider.layout("icon-rotation-alignment").jsonPrimitive.content)
        assertEquals(arr("coalesce", arr("get", RideHudMapLayers.PROP_HEADING), 0), rider.layout("icon-rotate"))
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
        assertFalse(json.withoutTileGate().contains("https://"))
        val major = Json.parseToJsonElement(json).jsonObject.layer(RideHudMapLayers.ROADS_MAJOR)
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
        val pmtilesSource = pmtilesJson.getValue("sources").jsonObject.getValue(RideHudMapLayers.SOURCE_PROTOMAPS).jsonObject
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
        val rasterSource = rasterJson.getValue("sources").jsonObject.getValue(RideHudMapLayers.SOURCE_RASTER).jsonObject
        assertEquals("raster", rasterSource.string("type"))
        assertTrue(RideHudMapLayers.RASTER_BASEMAP in rasterJson.layerIds())
        assertTrue(RideHudMapLayers.ROUTE_CORE in rasterJson.layerIds())

        val vectorTileSpec = spec().copy(
            basemap = CustomBasemapConfig(
                sourceType = BasemapSourceType.TILE_SERVER,
                tileServerKind = TileServerKind.VECTOR,
                tileServerUrl = "https://tiles.example.com/{z}/{x}/{y}.pbf",
            ),
        )
        val vectorJson = style(vectorTileSpec, file = null)
        val vectorSource = vectorJson.getValue("sources").jsonObject.getValue(RideHudMapLayers.SOURCE_PROTOMAPS).jsonObject
        assertEquals("vector", vectorSource.string("type"))
        assertEquals("https://tiles.example.com/{z}/{x}/{y}.pbf", vectorSource.getValue("tiles").jsonArray.first().jsonPrimitive.content)

        val atlasDayJson = style(MapRenderSpec(ThemeCatalog.forThemeId(ThemeId.ATLAS_DAY), MapOverlay.entries.toSet(), MapBaseStyle.OLED_STEALTH, false))
        assertEquals("#D7ECD6", atlasDayJson.layer(RideHudMapLayers.LANDUSE).paint("fill-color").jsonPrimitive.content)

        val tileJsonBasemap = CustomBasemapConfig(
            sourceType = BasemapSourceType.TILE_SERVER,
            tileServerKind = TileServerKind.TILEJSON,
            tileServerUrl = "https://tiles.example.com/tiles.json",
            tileServerAttribution = "Example Tiles",
        )
        assertFalse(tileJsonBasemap.isExternalStyleJson)
        assertEquals("https://tiles.example.com/tiles.json", tileJsonBasemap.tileJsonVectorUrl)
        val tileJsonStyle = style(spec().copy(basemap = tileJsonBasemap), file = null)
        val tileJsonSource = tileJsonStyle.getValue("sources").jsonObject.getValue(RideHudMapLayers.SOURCE_PROTOMAPS).jsonObject
        assertEquals("vector", tileJsonSource.string("type"))
        assertEquals("https://tiles.example.com/tiles.json", tileJsonSource.string("url"))
        assertTrue(RideHudMapLayers.ROADS_MAJOR in tileJsonStyle.layerIds())
    }

    @Test
    fun waterFillFiltersPolygonsAndWaterLinesRendersLinearWaterways() {
        val json = style(spec())
        val polygonFilter = arr("==", arr("geometry-type"), "Polygon")
        val lineFilter = arr("==", arr("geometry-type"), "LineString")

        assertEquals(polygonFilter, json.layer(RideHudMapLayers.EARTH).getValue("filter"))
        assertEquals(polygonFilter, json.layer(RideHudMapLayers.WATER).getValue("filter"))
        assertEquals("fill", json.layer(RideHudMapLayers.WATER).string("type"))

        val waterLines = json.layer(RideHudMapLayers.WATER_LINES)
        assertEquals("line", waterLines.string("type"))
        assertEquals("water", waterLines.string("source-layer"))
        assertEquals(lineFilter, waterLines.getValue("filter"))
        assertEquals(synthwave.water.color, waterLines.paint("line-color").jsonPrimitive.content)

        val landuseFilter = json.layer(RideHudMapLayers.LANDUSE).getValue("filter").toString()
        assertTrue(landuseFilter.contains("\"geometry-type\"") && landuseFilter.contains("\"Polygon\""))
    }

    @Test
    fun newMapOpensOnTheRiderAndOnlyThenGlidesAlong() {
        assertFalse(shouldGlideToRider(cameraPlaced = false, placedOnRegionOnly = false))
        assertFalse(shouldGlideToRider(cameraPlaced = true, placedOnRegionOnly = true))
        assertTrue(shouldGlideToRider(cameraPlaced = true, placedOnRegionOnly = false))
    }

    @Test
    fun shouldAutoFitRouteSuppressesAutoFitDuringActiveNavigation() {
        assertTrue(shouldAutoFitRoute(routePointCount = 5, following = false, navigating = false, alreadyFitted = false))
        assertFalse(shouldAutoFitRoute(routePointCount = 5, following = false, navigating = true, alreadyFitted = false))
        assertFalse(shouldAutoFitRoute(routePointCount = 5, following = true, navigating = false, alreadyFitted = false))
        assertFalse(shouldAutoFitRoute(routePointCount = 5, following = false, navigating = false, alreadyFitted = true))
        assertFalse(shouldAutoFitRoute(routePointCount = 1, following = false, navigating = false, alreadyFitted = false))
    }

    @Test
    fun namesFollowBothOfTheirSwitches() {
        fun shown(id: String, vararg on: MapOverlay) = RideHudMapLayers.isShown(id, on.toSet())
        assertEquals(true, shown("poi-names@1", MapOverlay.POIS, MapOverlay.LABELS))
        assertEquals(false, shown("poi-names@1", MapOverlay.POIS))
        assertEquals(false, shown("poi-names@1", MapOverlay.LABELS))
        assertEquals(true, shown("place-names@ofm", MapOverlay.LABELS))
        assertNull("no switch may hide the route", shown(RideHudMapLayers.ROUTE_CORE))
        assertNull(shown(RideHudMapLayers.SELECTED_PIN))
    }

    @Test
    fun ridersOfTheGroupHideNeitherTheRouteNorTheRider() {
        for (json in listOf(style(spec()), style(spec(), file = null), style(spec(camera3d = true)), style(spec(), glyphs = null))) {
            val ids = json.layerIds()
            val pins = ids.indexOf(RideHudMapLayers.RIDER_PINS)
            assertTrue("above the roads and names", ids.indexOf(RideHudMapLayers.ROUTE_CORE) in 0..<pins && ids.indexOf(RideHudMapLayers.LABELS_PLACES) < pins)
            assertEquals("the tips look out from under the discs", pins - 1, ids.indexOf(RideHudMapLayers.RIDER_HEADINGS))
            assertEquals("map", json.layer(RideHudMapLayers.RIDER_HEADINGS).layout("icon-rotation-alignment").jsonPrimitive.content)
            assertEquals("the route is right above them", pins + 1, ids.indexOf(RideHudMapLayers.ROUTE_OVER_PINS))
            for (marker in listOf(RideHudMapLayers.STOP_PINS, RideHudMapLayers.DESTINATION_PIN, RideHudMapLayers.RIDER_HALO, RideHudMapLayers.RIDER)) assertTrue(marker, ids.indexOf(marker) > pins)
            assertTrue(json.getValue("sources").jsonObject.containsKey(RideHudMapLayers.SOURCE_RIDER_PINS))
            val over = json.layer(RideHudMapLayers.ROUTE_OVER_PINS)
            assertEquals("a map without a group is as before", "none", over.visibility())
            for (same in listOf("line-color", "line-width")) assertEquals(json.layer(RideHudMapLayers.ROUTE_CORE).paint(same), over.paint(same))
            assertTrue("faint", over.paint("line-opacity").jsonPrimitive.content.toFloat() in 0.2f..0.4f)
            assertEquals("true", json.layer(RideHudMapLayers.RIDER_PINS).layout("icon-allow-overlap").jsonPrimitive.content)
        }
        assertFalse(RideHudMapLayers.RIDER_PINS in RideHudMapLayers.TAP_LAYERS)
    }

    @Test
    fun everythingARiderCanTapIsOnTheMap() {
        val bases = style(spec()).layerIds().map(RideHudMapLayers::baseId).toSet()
        assertEquals(emptySet<String>(), RideHudMapLayers.TAP_LAYERS.toSet() - bases)
    }
}
