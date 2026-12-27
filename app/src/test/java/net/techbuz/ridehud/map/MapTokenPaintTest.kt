package net.techbuz.ridehud.map

import net.techbuz.ridehud.data.map.pmtiles.PmtilesHeader
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapTokenPaintTest {

    private val wireframe = ThemeCatalog.forThemeId(ThemeId.WIREFRAME)

    @Test
    fun roadAndBikeLayersReturnTheirTokenValuesUnchanged() {
        val cases = mapOf(
            RideHudMapLayers.ROADS_MAJOR to wireframe.majorRoads,
            RideHudMapLayers.ROADS_MEDIUM to wireframe.mediumRoads,
            RideHudMapLayers.ROADS_MINOR to wireframe.minorRoads,
            RideHudMapLayers.BIKE_LANES to wireframe.bikeLanes,
            RideHudMapLayers.ROUTE_CORE to wireframe.routeCore,
        )
        cases.forEach { (layerId, token) ->
            assertEquals(layerId, LayerPaint(token.color, token.width, token.opacity), MapTokenPaint.paintFor(layerId, wireframe))
        }
    }

    @Test
    fun surfaceLayersUseBackgroundWaterAndBuildingTokens() {
        assertEquals(wireframe.background, MapTokenPaint.paintFor(RideHudMapLayers.BACKGROUND, wireframe)?.color)
        assertEquals(wireframe.background, MapTokenPaint.paintFor(RideHudMapLayers.EARTH, wireframe)?.color)
        assertEquals(wireframe.water.color, MapTokenPaint.paintFor(RideHudMapLayers.WATER, wireframe)?.color)
        assertEquals(wireframe.water.opacity, MapTokenPaint.paintFor(RideHudMapLayers.WATER, wireframe)?.opacity)
        val flat = MapTokenPaint.paintFor(RideHudMapLayers.BUILDINGS_FLAT, wireframe)
        assertEquals(wireframe.buildings.color, flat?.color)
        assertEquals(MapTokenPaint.rgba(wireframe.hudAccent, MapTokenPaint.BUILDING_OUTLINE_ALPHA), flat?.strokeColor)
    }

    @Test
    fun routeGlowIsAWiderFainterBlurredRouteGlowToken() {
        val glow = MapTokenPaint.paintFor(RideHudMapLayers.ROUTE_GLOW, wireframe)!!
        val token = wireframe.routeGlow

        assertEquals(token.color, glow.color)
        assertEquals(token.width * MapTokenPaint.ROUTE_GLOW_WIDTH_FACTOR, glow.width!!, 0.01f)
        assertEquals(token.opacity * MapTokenPaint.ROUTE_GLOW_OPACITY_FACTOR, glow.opacity, 0.01f)
        assertTrue(glow.blur!! > 0f)
    }

    @Test
    fun labelsAndMarkersFollowLabelAndAccentTokens() {
        val labels = MapTokenPaint.paintFor(RideHudMapLayers.LABELS_ROADS, wireframe)!!
        assertEquals(wireframe.labels.color, labels.color)
        assertEquals(wireframe.labels.opacity, labels.opacity)
        assertEquals(wireframe.background, labels.strokeColor)

        listOf(RideHudMapLayers.DESTINATION_PIN, RideHudMapLayers.SAVED_PINS, RideHudMapLayers.RIDER_HALO, RideHudMapLayers.RIDER).forEach {
            assertEquals(it, wireframe.hudAccent, MapTokenPaint.paintFor(it, wireframe)?.color)
        }
        assertEquals(wireframe.hazards.color, MapTokenPaint.paintFor(RideHudMapLayers.HAZARDS, wireframe)?.color)
    }

    @Test
    fun everyTokenLayerHasPaintAndUntokenedLayersHaveNone() {
        RideHudMapLayers.TOKEN_LAYERS.forEach { assertTrue(it, MapTokenPaint.paintFor(it, wireframe) != null) }
        assertNull(MapTokenPaint.paintFor(RideHudMapLayers.POIS, wireframe))
        assertNull(MapTokenPaint.paintFor("traffic", wireframe))
    }

    @Test
    fun scaledWidthStopsKeepTheTokenWidthAtZoom14() {
        val stops = MapTokenPaint.scaledWidthStops(4.5f)

        assertEquals(4.5f, stops.first { it.first == 14f }.second)
        assertTrue(stops.zipWithNext().all { (a, b) -> a.first < b.first && a.second <= b.second })
    }

    @Test
    fun colourHelpersProduceMapLibreColourStrings() {
        assertEquals("#1A2939", MapTokenPaint.lighten("#000F1F", 26))
        assertEquals("#FFFFFF", MapTokenPaint.lighten("#F0F0F0", 26))
        assertEquals("rgba(0, 240, 255, 0.22)", MapTokenPaint.rgba("#00F0FF", 0.22f))
    }

    @Test
    fun regionOutlineIsAClosedRingAroundHeaderBounds() {
        val region = PmtilesRegion.fromHeader(header(80.2, 13.02, 80.3, 13.11))!!

        assertEquals(5, region.outline.size)
        assertEquals(region.outline.first(), region.outline.last())
        assertTrue(region.contains(GeoPoint(13.0604, 80.2580)))
        assertFalse(region.contains(GeoPoint(12.97, 77.59)))
        assertEquals(13.065, region.center.latitude, 1e-9)
        assertNull(PmtilesRegion.fromHeader(header(0.0, 0.0, 0.0, 0.0)))
    }

    private fun header(minLon: Double, minLat: Double, maxLon: Double, maxLat: Double) = PmtilesHeader(
        specVersion = 3,
        rootDirectoryOffset = 127,
        rootDirectoryLength = 0,
        metadataOffset = 0,
        metadataLength = 0,
        leafDirectoryOffset = 0,
        leafDirectoryLength = 0,
        tileDataOffset = 0,
        tileDataLength = 0,
        addressedTilesCount = 0,
        tileEntriesCount = 0,
        tileContentsCount = 0,
        clustered = true,
        internalCompression = PmtilesHeader.COMPRESSION_GZIP,
        tileCompression = PmtilesHeader.COMPRESSION_GZIP,
        tileType = PmtilesHeader.TILE_TYPE_MVT,
        minZoom = 0,
        maxZoom = 15,
        minLongitude = minLon,
        minLatitude = minLat,
        maxLongitude = maxLon,
        maxLatitude = maxLat,
        centerZoom = 0,
        centerLongitude = (minLon + maxLon) / 2,
        centerLatitude = (minLat + maxLat) / 2,
    )
}
