package net.techbuz.ridehud.data.map

import net.techbuz.ridehud.data.map.corridor.PmtilesCorridorExtractor
import net.techbuz.ridehud.data.map.pmtiles.MvtDecoder
import net.techbuz.ridehud.data.map.pmtiles.MvtGeomType
import net.techbuz.ridehud.data.map.pmtiles.PmtilesArchive
import net.techbuz.ridehud.data.map.pmtiles.PmtilesHeader
import net.techbuz.ridehud.data.map.pmtiles.TileCoord
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.core.protocol.CorridorDefaults
import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import net.techbuz.ridehud.core.protocol.SidecarConstants
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.SidecarPolyline
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

class PmtilesCorridorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val baseTile = TileCoord(
        15,
        floor(WebMercator.tileX(80.2540, 15)).toInt(),
        floor(WebMercator.tileY(13.0604, 15)).toInt(),
    )

    private val tileCenter = GeoPoint(
        latitude = WebMercator.lat(baseTile.y + 0.5, baseTile.z),
        longitude = WebMercator.lon(baseTile.x + 0.5, baseTile.z),
    )

    @Test
    fun hilbertTileIdsMatchSpecVectors() {
        assertEquals(0L, PmtilesArchive.zxyToTileId(0, 0, 0))
        assertEquals(1L, PmtilesArchive.zxyToTileId(1, 0, 0))
        assertEquals(2L, PmtilesArchive.zxyToTileId(1, 0, 1))
        assertEquals(3L, PmtilesArchive.zxyToTileId(1, 1, 1))
        assertEquals(4L, PmtilesArchive.zxyToTileId(1, 1, 0))
        assertEquals(5L, PmtilesArchive.zxyToTileId(2, 0, 0))
        assertEquals(TileCoord(1, 1, 0), PmtilesArchive.tileIdToZxy(4))
        assertEquals(TileCoord(2, 0, 0), PmtilesArchive.tileIdToZxy(5))
    }

    @Test
    fun hilbertTileIdRoundTripsAtZoom12() {
        val seen = HashSet<Long>()
        for (x in listOf(0, 1, 7, 1000, 2047, 2048, 2913, 4095)) {
            for (y in listOf(0, 3, 1024, 1890, 4094, 4095)) {
                val id = PmtilesArchive.zxyToTileId(12, x, y)
                assertTrue("ids are unique", seen.add(id))
                assertEquals(TileCoord(12, x, y), PmtilesArchive.tileIdToZxy(id))
            }
        }
        val firstAtZ12 = (0 until 12).sumOf { 1L shl (2 * it) }
        assertTrue(seen.all { it >= firstAtZ12 && it < firstAtZ12 + (1L shl 24) })
    }

    @Test
    fun mvtGeometryDecodesSpecCommandStreams() {
        // Command streams from the Mapbox Vector Tile 2.1 specification examples.
        val line = MvtDecoder.decodeGeometry(intArrayOf(9, 4, 4, 18, 0, 16, 16, 0))
        assertEquals(1, line.size)
        assertArrayEquals(intArrayOf(2, 2, 2, 10, 10, 10), line[0])

        val multiLine = MvtDecoder.decodeGeometry(intArrayOf(9, 4, 4, 18, 0, 16, 16, 0, 9, 17, 17, 10, 4, 8))
        assertEquals(2, multiLine.size)
        assertArrayEquals(intArrayOf(1, 1, 3, 5), multiLine[1])

        val polygon = MvtDecoder.decodeGeometry(intArrayOf(9, 6, 12, 18, 10, 12, 24, 44, 15))
        assertEquals(1, polygon.size)
        assertArrayEquals(intArrayOf(3, 6, 8, 12, 20, 34), polygon[0])

        val built = MvtDecoder.decodeGeometry(MvtGeometry.polygon(listOf(0 to 0, 10 to 0, 10 to 10), listOf(2 to 2, 2 to 4, 4 to 4)))
        assertEquals(2, built.size)
        assertArrayEquals(intArrayOf(2, 2, 2, 4, 4, 4), built[1])
    }

    @Test
    fun mvtDecoderReadsLayersPropertiesAndFiltersByName() {
        val roads = MvtTestLayer("roads", extent = 8192)
        roads.line(mapOf("kind" to "major_road", "is_link" to false, "lanes" to 4L, "width" to 7.5f), 0 to 0, 100 to 50, 200 to 50)
        val buildings = MvtTestLayer("buildings")
        buildings.polygon(mapOf("height" to 30.0), listOf(0 to 0, 10 to 0, 10 to 10, 0 to 10))
        val bytes = mvtTile(roads, buildings)

        val tile = MvtDecoder.decode(bytes)
        assertEquals(listOf("roads", "buildings"), tile.layers.map { it.name })
        val roadLayer = tile.layer("roads")!!
        assertEquals(8192, roadLayer.extent)
        val road = roadLayer.features.single()
        assertEquals(MvtGeomType.LINESTRING, road.type)
        assertEquals("major_road", roadLayer.property(road, "kind"))
        assertEquals(false, roadLayer.property(road, "is_link"))
        assertEquals(4L, roadLayer.property(road, "lanes"))
        assertEquals(7.5f, roadLayer.property(road, "width"))
        assertArrayEquals(intArrayOf(0, 0, 100, 50, 200, 50), road.parts.single())
        val building = tile.layer("buildings")!!.features.single()
        assertEquals(MvtGeomType.POLYGON, building.type)
        assertEquals(30.0, tile.layer("buildings")!!.property(building, "height"))
        assertEquals(4096, tile.layer("buildings")!!.extent)

        val filtered = MvtDecoder.decode(bytes, setOf("buildings"))
        assertEquals(listOf("buildings"), filtered.layers.map { it.name })
    }

    @Test
    fun mvtDecoderSurvivesTruncatedAndGarbageInput() {
        val roads = MvtTestLayer("roads")
        repeat(20) { i -> roads.line(mapOf("kind" to "minor_road"), 0 to i, 4096 to i) }
        val water = MvtTestLayer("water")
        water.polygon(mapOf("kind" to "lake"), listOf(0 to 0, 10 to 0, 10 to 10))
        val bytes = mvtTile(roads, water)

        for (cut in listOf(1, 3, bytes.size / 3, bytes.size / 2, bytes.size - 1)) {
            val tile = MvtDecoder.decode(bytes.copyOf(cut))
            assertTrue(tile.layers.size <= 2)
            tile.layers.forEach { layer -> layer.features.forEach { it.parts } }
        }
        val garbage = ByteArray(4096) { ((it * 7919) xor (it shr 3)).toByte() }
        MvtDecoder.decode(garbage).layers.forEach { layer -> layer.features.forEach { it.parts } }
        assertTrue(MvtDecoder.decodeGeometry(intArrayOf(9, 4)).isEmpty())
        assertTrue(MvtDecoder.decodeGeometry(intArrayOf(-1, 5, 5)).isEmpty())
        assertTrue(MvtDecoder.decode(ByteArray(0)).layers.isEmpty())
    }

    @Test
    fun archiveReadsTilesFromRootLeafAndRunLengthEntries() {
        val baseBytes = "base-tile".encodeToByteArray()
        val runBytes = "ocean-run".encodeToByteArray()
        for (useLeaf in listOf(false, true)) {
            val file = tempFolder.newFile("runs-$useLeaf.pmtiles")
            PmtilesTestWriter.write(
                file,
                runs = listOf(
                    PmtilesTestWriter.Run(TileCoord(2, 0, 0), runBytes, runLength = 3),
                    PmtilesTestWriter.Run(baseTile, baseBytes),
                ),
                minZoom = 0,
                maxZoom = 15,
                bounds = PmtilesTestWriter.tileBounds(baseTile),
                useLeafDirectory = useLeaf,
            )
            PmtilesArchive(file).use { archive ->
                assertEquals(0, archive.header.minZoom)
                assertEquals(15, archive.header.maxZoom)
                assertEquals(PmtilesHeader.TILE_TYPE_MVT, archive.header.tileType)
                assertEquals(PmtilesHeader.COMPRESSION_GZIP, archive.header.tileCompression)
                assertEquals(PmtilesTestWriter.tileBounds(baseTile)[0], archive.header.minLongitude, 1e-6)
                assertArrayEquals(baseBytes, archive.readTile(baseTile.z, baseTile.x, baseTile.y))
                for (id in 5L..7L) {
                    val c = PmtilesArchive.tileIdToZxy(id)
                    assertArrayEquals("run covers id $id", runBytes, archive.readTile(c.z, c.x, c.y))
                }
                val past = PmtilesArchive.tileIdToZxy(8)
                assertNull(archive.readTile(past.z, past.x, past.y))
                assertNull(archive.readTile(baseTile.z, baseTile.x + 1, baseTile.y))
                assertNull(archive.readTile(16, 0, 0))
                assertNull(archive.readTile(15, -1, 0))
            }
        }
    }

    @Test
    fun archiveRejectsBadMagicAndFailsOpenOnUnsupportedCompression() {
        val bogus = tempFolder.newFile("bogus.pmtiles")
        bogus.writeBytes(ByteArray(512) { 7 })
        assertThrows(IOException::class.java) { PmtilesArchive(bogus) }

        val brotli = tempFolder.newFile("brotli.pmtiles")
        PmtilesTestWriter.write(
            brotli,
            runs = listOf(PmtilesTestWriter.Run(baseTile, syntheticTile())),
            minZoom = 0,
            maxZoom = 15,
            bounds = PmtilesTestWriter.tileBounds(baseTile),
            tileCompression = PmtilesHeader.COMPRESSION_BROTLI,
        )
        PmtilesArchive(brotli).use { assertNull(it.readTile(baseTile.z, baseTile.x, baseTile.y)) }
        assertNull(PmtilesCorridorExtractor { brotli }.corridorAround("s", 1, tileCenter, 0L))
    }

    @Test
    fun extractorBuildsClippedCorridorFromSyntheticArchive() {
        val file = tempFolder.newFile("synthetic.pmtiles")
        PmtilesTestWriter.write(
            file,
            runs = listOf(PmtilesTestWriter.Run(baseTile, syntheticTile())),
            minZoom = 0,
            maxZoom = 15,
            bounds = PmtilesTestWriter.tileBounds(baseTile),
        )
        val extractor = PmtilesCorridorExtractor { file }
        val r = 400
        val payload = extractor.corridorAround("s-1", 9L, tileCenter, nowEpochMs = 1234L, radiusMeters = r)
        assertNotNull(payload)
        payload!!
        assertEquals("s-1", payload.sessionId)
        assertEquals(9L, payload.corridorSequence)
        assertEquals(1234L, payload.timestampMs)
        assertEquals(r, payload.radiusMeters)
        assertEquals(tileCenter.latitude, payload.originLatitude, 1e-6)

        assertEquals(setOf(CorridorRoadClass.MAJOR, CorridorRoadClass.MINOR), payload.roads.map { it.roadClass }.toSet())
        assertEquals(2, payload.roads.size)
        assertEveryPointWithin(payload, r)

        val major = decode(payload.roads.single { it.roadClass == CorridorRoadClass.MAJOR }.points)
        assertTrue("major road runs east-west through the origin", major.ys.all { it == 0 })
        assertEquals(-r, major.xs.min())
        assertEquals(r, major.xs.max())
        val minor = decode(payload.roads.single { it.roadClass == CorridorRoadClass.MINOR }.points)
        assertTrue(minor.xs.all { it == 0 })
        assertEquals(listOf(-r, r), listOf(minor.ys.min(), minor.ys.max()))

        assertEquals(1, payload.water.size)
        val lake = decode(payload.water.single())
        assertEquals(4, lake.xs.size)
        assertTrue("lake sits south-east of the origin", lake.xs.all { it > 0 } && lake.ys.all { it < 0 })

        assertEquals(listOf(CorridorDefaults.BUILDING_HEIGHT_M, 30), payload.buildings.map { it.heightMeters }.sorted())
        val tall = decode(payload.buildings.single { it.heightMeters == 30 }.ring)
        assertTrue("tall building sits north-east of the origin", tall.xs.all { it > 0 } && tall.ys.all { it > 0 })

        val hazards = decode(payload.hazards!!)
        assertEquals(1, hazards.xs.size)
        assertTrue(hazards.xs[0] > 0 && hazards.ys[0] < 0)

        assertTrue(SidecarJson.encodeToBytes(payload).size <= SidecarConstants.MAX_CORRIDOR_PAYLOAD_BYTES)

        val wide = extractor.corridorAround("s-1", 10L, tileCenter, 0L)
        assertNotNull(wide)
        assertEveryPointWithin(wide!!, SidecarConstants.CORRIDOR_RADIUS_M)
        assertTrue(wide.roads.isNotEmpty())

        assertNull(extractor.corridorAround("s-1", 11L, GeoPoint(51.5, -0.12), 0L))
        extractor.close()
    }

    @Test
    fun extractorReturnsNullWithoutUsableArchive() {
        assertNull(PmtilesCorridorExtractor { null }.corridorAround("s", 1, tileCenter, 0L))
        val missing = File(tempFolder.root, "missing.pmtiles")
        assertNull(PmtilesCorridorExtractor { missing }.corridorAround("s", 1, tileCenter, 0L))
        val bogus = tempFolder.newFile("bogus.pmtiles")
        bogus.writeBytes("not a pmtiles archive at all".encodeToByteArray())
        assertNull(PmtilesCorridorExtractor { bogus }.corridorAround("s", 1, tileCenter, 0L))
        assertNull(PmtilesCorridorExtractor { throw IllegalStateException("boom") }.corridorAround("s", 1, tileCenter, 0L))
    }

    @Test
    fun extractorReopensWhenTheActiveFileChanges() {
        val withRoads = tempFolder.newFile("a.pmtiles")
        PmtilesTestWriter.write(withRoads, listOf(PmtilesTestWriter.Run(baseTile, syntheticTile())), 0, 15, PmtilesTestWriter.tileBounds(baseTile))
        val empty = tempFolder.newFile("b.pmtiles")
        PmtilesTestWriter.write(empty, listOf(PmtilesTestWriter.Run(baseTile, mvtTile(MvtTestLayer("earth")))), 0, 15, PmtilesTestWriter.tileBounds(baseTile))
        var active = withRoads
        val extractor = PmtilesCorridorExtractor { active }
        assertTrue(extractor.corridorAround("s", 1, tileCenter, 0L)!!.roads.isNotEmpty())
        active = empty
        val second = extractor.corridorAround("s", 2, tileCenter, 0L)!!
        assertTrue(second.roads.isEmpty() && second.buildings.isEmpty() && second.hazards == null)
        extractor.close()
    }

    @Test
    fun budgetTrimmingKeepsRoadsUnderPayloadLimit() {
        val roads = MvtTestLayer("roads")
        roads.line(mapOf("kind" to "major_road"), -64 to 2048, 4160 to 2048)
        roads.line(mapOf("kind" to "medium_road"), 2048 to -64, 2048 to 4160)
        repeat(12) { i -> roads.line(mapOf("kind" to "path"), 100 + i * 300 to 100, 200 + i * 300 to 3900) }
        val buildings = MvtTestLayer("buildings")
        var generated = 0
        for (gx in 0 until 50) {
            for (gy in 0 until 50) {
                val cx = 40 + gx * 81
                val cy = 40 + gy * 81
                buildings.polygon(mapOf("kind" to "building", "height" to (10 + gx).toLong()), star(cx, cy))
                generated += 1
            }
        }
        assertTrue(generated >= 2_000)
        val file = tempFolder.newFile("dense.pmtiles")
        PmtilesTestWriter.write(file, listOf(PmtilesTestWriter.Run(baseTile, mvtTile(roads, buildings))), 0, 15, PmtilesTestWriter.tileBounds(baseTile))

        val payload = PmtilesCorridorExtractor { file }.corridorAround("s", 1, tileCenter, 0L)
        assertNotNull(payload)
        payload!!
        val bytes = SidecarJson.encodeToBytes(payload).size
        assertTrue("payload $bytes bytes exceeds budget", bytes <= SidecarConstants.MAX_CORRIDOR_PAYLOAD_BYTES)
        assertTrue(payload.roads.any { it.roadClass == CorridorRoadClass.MAJOR })
        assertTrue(payload.roads.any { it.roadClass == CorridorRoadClass.MEDIUM })
        assertTrue("budget trimmed ${payload.buildings.size} buildings", payload.buildings.size in 1 until PmtilesCorridorExtractor.MAX_BUILDINGS)
        assertEveryPointWithin(payload, SidecarConstants.CORRIDOR_RADIUS_M)
    }

    @Test
    fun chennaiArchiveSmokeTest() {
        val archive = repoRoot()?.let { File(it, ".tmp/m0-verify/chennai.pmtiles") }
        assumeTrue("chennai.pmtiles not present", archive != null && archive.isFile)
        val extractor = PmtilesCorridorExtractor { archive }
        val started = System.nanoTime()
        val payload = extractor.corridorAround("smoke", 1, GeoPoint(13.0604, 80.2540), System.currentTimeMillis())
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertNotNull(payload)
        payload!!
        val bytes = SidecarJson.encodeToBytes(payload).size
        val byClass = payload.roads.groupingBy { it.roadClass }.eachCount()
        println(
            "Chennai corridor: roads=${payload.roads.size} $byClass water=${payload.water.size} " +
                "buildings=${payload.buildings.size} hazards=${payload.hazards?.let { decode(it).xs.size } ?: 0} " +
                "bytes=$bytes elapsedMs=$elapsedMs",
        )
        assertTrue(payload.roads.any { it.roadClass == CorridorRoadClass.MAJOR })
        assertTrue(payload.buildings.isNotEmpty())
        assertTrue(bytes <= SidecarConstants.MAX_CORRIDOR_PAYLOAD_BYTES)
        assertEveryPointWithin(payload, SidecarConstants.CORRIDOR_RADIUS_M)
        extractor.close()
    }

    private fun syntheticTile(): ByteArray {
        val earth = MvtTestLayer("earth")
        earth.polygon(mapOf("kind" to "earth"), listOf(0 to 0, 4096 to 0, 4096 to 4096, 0 to 4096))
        val roads = MvtTestLayer("roads")
        roads.line(mapOf("kind" to "major_road", "kind_detail" to "primary"), -64 to 2048, 2048 to 2048, 4160 to 2048)
        roads.line(mapOf("kind" to "minor_road"), 2048 to -64, 2048 to 4160)
        roads.line(mapOf("kind" to "rail"), 0 to 0, 4096 to 4096)
        val water = MvtTestLayer("water")
        water.polygon(
            mapOf("kind" to "lake"),
            listOf(2400 to 2400, 2800 to 2400, 2800 to 2800, 2400 to 2800),
            listOf(2500 to 2500, 2500 to 2700, 2700 to 2700, 2700 to 2500),
        )
        val buildings = MvtTestLayer("buildings")
        buildings.polygon(mapOf("kind" to "building", "height" to 30.0), listOf(2100 to 1900, 2200 to 1900, 2200 to 2000, 2100 to 2000))
        buildings.polygon(mapOf("kind" to "building"), listOf(1800 to 2100, 1900 to 2100, 1900 to 2200, 1800 to 2200))
        val pois = MvtTestLayer("pois")
        pois.point(mapOf("kind" to "speed_camera"), 2100, 2100)
        pois.point(mapOf("kind" to "restaurant"), 2000, 2000)
        return mvtTile(earth, roads, water, buildings, pois)
    }

    // Clockwise in tile space (y down), so the decoder sees a positive-area exterior ring; every vertex survives simplification.
    private fun star(cx: Int, cy: Int): List<Pair<Int, Int>> = (0 until 80).map { k ->
        val angle = 2 * PI * k / 80
        val radius = if (k % 2 == 0) 120.0 else 40.0
        (cx + radius * cos(angle)).roundToInt() to (cy + radius * sin(angle)).roundToInt()
    }

    private class Points(val xs: IntArray, val ys: IntArray)

    private fun decode(encoded: String): Points {
        val flat = SidecarPolyline.decodePairs(encoded)
        assertTrue("encoded geometry decodes", flat.isNotEmpty())
        return Points(IntArray(flat.size / 2) { flat[it * 2] }, IntArray(flat.size / 2) { flat[it * 2 + 1] })
    }

    private fun assertEveryPointWithin(payload: CorridorPayload, r: Int) {
        val all = payload.roads.map { it.points } + payload.water + payload.buildings.map { it.ring } + listOfNotNull(payload.hazards)
        for (encoded in all) {
            val p = decode(encoded)
            assertTrue("x outside +/-$r", p.xs.all { abs(it) <= r })
            assertTrue("y outside +/-$r", p.ys.all { abs(it) <= r })
        }
    }

    private fun repoRoot(): File? {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile
        }
        return null
    }

    @Test
    fun roadClassesMatchThePhoneMapIncludingSecondaryAsMedium() {
        assertEquals(CorridorRoadClass.MAJOR, PmtilesCorridorExtractor.roadClassFor("major_road", "primary"))
        assertEquals(CorridorRoadClass.MEDIUM, PmtilesCorridorExtractor.roadClassFor("major_road", "secondary"))
        assertEquals(CorridorRoadClass.MEDIUM, PmtilesCorridorExtractor.roadClassFor("major_road", "tertiary_link"))
        assertEquals(CorridorRoadClass.MAJOR, PmtilesCorridorExtractor.roadClassFor("highway", "secondary"))
        assertEquals(CorridorRoadClass.MINOR, PmtilesCorridorExtractor.roadClassFor("minor_road"))
        assertNull(PmtilesCorridorExtractor.roadClassFor("ferry"))
    }
}
