package com.radr.app.data.map

import com.radr.app.data.map.pmtiles.TileCoord
import com.radr.app.domain.navigation.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.floor

class OfflineMapCoverageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val tile = TileCoord(14, floor(WebMercator.tileX(78.0, 14)).toInt(), floor(WebMercator.tileY(12.7, 14)).toInt())

    private fun point(fx: Double, fy: Double) =
        GeoPoint(latitude = WebMercator.lat(tile.y + fy, tile.z), longitude = WebMercator.lon(tile.x + fx, tile.z))

    private fun box(x0: Int, x1: Int) = listOf(x0 to -64, x1 to -64, x1 to 4160, x0 to 4160)

    // Both files claim the whole tile in their header, as neighbouring state packs do.
    private fun archive(name: String, vararg layers: MvtTestLayer): File = tempFolder.newFile(name).also { file ->
        PmtilesTestWriter.write(
            file,
            listOf(PmtilesTestWriter.Run(tile, mvtTile(*layers))),
            minZoom = 14,
            maxZoom = 14,
            bounds = PmtilesTestWriter.tileBounds(tile),
        )
    }

    private fun land(x0: Int, x1: Int, layer: String = "earth") = MvtTestLayer(layer).apply { polygon(emptyMap(), box(x0, x1)) }

    @Test
    fun followsThePolygonsNotTheHeaderBox() {
        val west = archive("west.pmtiles", land(-64, 2048))
        val coverage = OfflineMapCoverage { listOf(west) }
        assertTrue(coverage.covers(point(0.25, 0.5)))
        assertFalse(coverage.covers(point(0.75, 0.5)))
        assertFalse(coverage.coversTile(14, tile.x, tile.y))
        coverage.close()
    }

    @Test
    fun neighbouringRegionsTogetherCoverATile() {
        val west = archive("west.pmtiles", land(-64, 2300))
        val east = archive("east.pmtiles", land(2000, 4160))
        val coverage = OfflineMapCoverage { listOf(west, east) }
        assertTrue(coverage.coversTile(14, tile.x, tile.y))
        assertEquals(listOf(west, east), coverage.filesCovering(point(0.52, 0.5)))
        coverage.close()
    }

    @Test
    fun zoomedOutTilesStayOnlineForTheirHighways() {
        val far = TileCoord(5, 22, 14)
        val near = TileCoord(6, 45, 29)
        val file = tempFolder.newFile("wide.pmtiles")
        PmtilesTestWriter.write(
            file,
            listOf(far, near).map { PmtilesTestWriter.Run(it, mvtTile(land(-64, 4160))) },
            minZoom = 5,
            maxZoom = 6,
            bounds = PmtilesTestWriter.tileBounds(far),
        )
        val coverage = OfflineMapCoverage { listOf(file) }
        assertFalse(coverage.coversTile(far.z, far.x, far.y))
        assertTrue(coverage.coversTile(near.z, near.x, near.y))
        coverage.close()
    }

    @Test
    fun seaCountsAsCoveredAndHairlineCoastGapsAreIgnored() {
        val coast = archive("coast.pmtiles", land(-64, 2046), land(2050, 4160, layer = "water"))
        val coverage = OfflineMapCoverage { listOf(coast) }
        assertTrue(coverage.coversTile(14, tile.x, tile.y))
        coverage.close()
    }

    @Test
    fun aNarrowUncoveredEdgeKeepsTheTileOnline() {
        val almost = archive("almost.pmtiles", land(-64, 3900))
        val coverage = OfflineMapCoverage { listOf(almost) }
        assertFalse(coverage.coversTile(14, tile.x, tile.y))
        coverage.close()
    }

    @Test
    fun viewportCoverageNamesTheRegionsInView() {
        val west = archive("west.pmtiles", land(-64, 2048))
        val b = PmtilesTestWriter.tileBounds(tile)
        val whole = MapBounds(south = b[1], west = b[0], north = b[3], east = b[2])
        val middle = (b[0] + b[2]) / 2
        val coverage = OfflineMapCoverage { listOf(west) }
        assertEquals(MapCoverage(CoverageLevel.PARTIAL, listOf(west)), coverage.coverageOf(whole, 14.0))
        assertEquals(CoverageLevel.FULL, coverage.coverageOf(whole.copy(east = middle), 16.5).level)
        assertEquals(CoverageLevel.NONE, coverage.coverageOf(whole.copy(west = middle + 0.001), 14.0).level)
        coverage.close()
    }

    @Test
    fun corridorPicksTheRegionHoldingMostOfTheSquare() {
        val west = archive("west.pmtiles", land(-64, 2300))
        val east = archive("east.pmtiles", land(2000, 4160))
        val coverage = OfflineMapCoverage { listOf(west, east) }
        assertEquals(west, coverage.bestFileFor(point(0.45, 0.5), radiusMeters = 600.0))
        assertEquals(east, coverage.bestFileFor(point(0.6, 0.5), radiusMeters = 600.0))
        assertNull(coverage.bestFileFor(GeoPoint(20.0, 70.0)))
        coverage.close()
    }

    @Test
    fun archivesWithoutALandLayerCountWhereTheyHaveTiles() {
        val roadsOnly = archive("roads.pmtiles", MvtTestLayer("roads").apply { line(emptyMap(), 0 to 0, 10 to 10) })
        val coverage = OfflineMapCoverage { listOf(roadsOnly) }
        assertTrue(coverage.covers(point(0.5, 0.5)))
        coverage.close()
    }

    @Test
    fun aDeletedRegionStopsCovering() {
        val file = archive("gone.pmtiles", land(-64, 4160))
        val coverage = OfflineMapCoverage { listOf(file) }
        assertTrue(coverage.covers(point(0.5, 0.5)))
        assertTrue(file.delete())
        assertFalse(coverage.covers(point(0.5, 0.5)))
        coverage.close()
    }
}
