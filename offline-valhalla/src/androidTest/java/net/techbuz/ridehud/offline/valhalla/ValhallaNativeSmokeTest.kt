package net.techbuz.ridehud.offline.valhalla

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.techbuz.ridehud.offline.valhalla.archive.ZstdDecompressor
import net.techbuz.ridehud.offline.valhalla.search.SqlitePlaceSearch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ValhallaNativeSmokeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val cache = TemporaryFolder(instrumentation.targetContext.cacheDir)

    private suspend fun tiles(): ValhallaTileSource {
        val tarFile = File(cache.root, "valhalla_tiles.tar")
        val extracted = instrumentation.context.assets.open("smoke/valhalla_tiles.tar.zst").use { input ->
            ZstdDecompressor.decompressStream(
                input = input,
                destination = tarFile,
                expectedOutputSha256Hex = "e2d40eba6139421216cf59cd84684383436afa760a25be75a14e8494f5831e9b",
                validate = ZstdDecompressor::requireValidTarHeader,
            ).getOrThrow()
        }
        return ValhallaTileSource.extract(extracted)
    }

    @Test
    fun directoryWithoutGraphTilesIsUnreadable() = runBlocking {
        OfflineValhallaRouter(tileSource = { ValhallaTileSource.directory(cache.root) }).use { router ->
            val error = router.status().exceptionOrNull()
            assertTrue(error.toString(), error is OfflineRoutingException.TilesUnreadable)
        }
    }

    @Test
    fun extractWithoutGraphTilesIsUnreadable() = runBlocking {
        val emptyTar = cache.newFile("empty.tar").apply { writeBytes(ByteArray(1024)) }
        OfflineValhallaRouter(tileSource = { ValhallaTileSource.extract(emptyTar) }).use { router ->
            val error = router.status().exceptionOrNull()
            assertTrue(error.toString(), error is OfflineRoutingException.TilesUnreadable)
        }
    }

    @Test
    fun nativeVersionAndVerboseTileStatus() = runBlocking {
        assertTrue(ValhallaNativeEngine.unavailableReason.toString(), ValhallaNativeEngine.isAvailable)
        assertTrue(ValhallaNativeEngine.valhallaVersion().orEmpty().contains("3.9.3"))
        val source = tiles()
        OfflineValhallaRouter(
            tileSource = { source },
            engineFactory = { config ->
                // Valhalla gates the expensive tile scan separately from the request's verbose flag.
                val json = JSONObject(config.toJson())
                json.getJSONObject("service_limits").getJSONObject("status").put("allow_verbose", true)
                ValhallaNativeEngine.open(json.toString())
            },
        ).use { router ->
            val status = JSONObject(router.status("""{"verbose":true}""").getOrThrow())
            assertTrue(status.getBoolean("has_tiles"))
            assertTrue(status.getJSONObject("bbox").getJSONArray("features").length() > 0)
        }
    }

    @Test
    fun highwayPreferenceChangesTheCorridor() = withRouter {
        val origin = LatLon(13.051, 80.253)
        val destination = LatLon(13.050, 80.277)
        val fast = leg(origin, destination, 2.714, MotorcycleCostingOptions(useHighways = 1.0))
        val local = leg(origin, destination, 2.902, MotorcycleCostingOptions(useHighways = 0.0))
        assertTrue("Coast Expressway" in fast.streets)
        assertTrue("Garden Road" in local.streets)
        assertTrue("Coast Expressway" !in local.streets)
    }

    @Test
    fun forbiddenLeftTurnRequiresMarketLoop() = withRouter {
        val detour = leg(LatLon(13.050, 80.277), LatLon(13.056, 80.279), 1.752)
        assertEquals(listOf("East Road", "Market Loop", "Temple Street"), detour.streets)
    }

    @Test
    fun oppositeHeadingsLeaveMarketRoadInOppositeDirections() = withRouter {
        val origin = LatLon(13.050, 80.281)
        val destination = LatLon(13.056, 80.279)
        val east = leg(origin, destination, 1.318, heading = 90.0)
        val west = leg(origin, destination, 0.884, heading = 270.0)
        assertEquals(90, east.first.getInt("bearing_after"))
        assertEquals(270, west.first.getInt("bearing_after"))
        assertTrue("Market Loop" in east.streets && "Market Loop" !in west.streets)
    }

    @Test
    fun motorcycleAndBicycleCanUseTheUnpavedTrack() = withRouter {
        val origin = LatLon(13.058, 80.280)
        val destination = LatLon(13.058, 80.286)
        val ride = leg(origin, destination, 0.650, MotorcycleCostingOptions(useTracks = 1.0))
        val bike = leg(origin, destination, 0.650, BicycleCostingOptions())
        assertEquals(listOf("Orchard Track"), ride.streets)
        assertEquals(ride.streets, bike.streets)
        assertEquals("motorcycle", ride.first.getString("travel_type"))
        assertEquals("bicycle", bike.first.getString("travel_mode"))
    }

    @Test
    fun locationsOutsideTheExtractReportNoRoad() = withRouter {
        // Keep the points close to each other so distance limits cannot mask the missing edges.
        val request = ValhallaRouteRequest(LatLon(0.0, 0.0), LatLon(0.0, 0.001), ValhallaCosting.MOTORCYCLE)
        val error = route(request).exceptionOrNull()
        assertTrue(error.toString(), error is OfflineRoutingException.NoRoadNearLocation)
        assertEquals(171, (error as OfflineRoutingException.NoRoadNearLocation).valhallaCode)
    }

    private fun withRouter(test: suspend OfflineValhallaRouter.() -> Unit) = runBlocking {
        val source = tiles()
        OfflineValhallaRouter(tileSource = { source }).use { it.test() }
    }

    private data class Leg(val streets: List<String>, val first: JSONObject)

    private suspend fun OfflineValhallaRouter.leg(
        origin: LatLon,
        destination: LatLon,
        expectedKm: Double,
        options: CostingOptions = MotorcycleCostingOptions(),
        heading: Double? = null,
    ): Leg {
        val request = ValhallaRouteRequest(
            origin, destination, options.costing,
            originHeadingDegrees = heading,
            headingToleranceDegrees = heading?.let { 30 },
            costingOptions = options,
        )
        val leg = JSONObject(route(request).getOrThrow()).getJSONObject("trip").getJSONArray("legs").getJSONObject(0)
        assertTrue(leg.getString("shape").isNotBlank())
        assertEquals(expectedKm, leg.getJSONObject("summary").getDouble("length"), 0.02)
        val maneuvers = leg.getJSONArray("maneuvers")
        assertTrue(maneuvers.length() >= 2)
        val streets = (0 until maneuvers.length()).mapNotNull { i ->
            maneuvers.getJSONObject(i).optJSONArray("street_names")?.getString(0)
        }
        return Leg(streets, maneuvers.getJSONObject(0))
    }

    @Test
    fun bundledSqliteSearchPreservesTamilVowelSignsAndExpandsFuelSynonyms() = runBlocking {
        val file = File(cache.root, "places.sqlite")
        val chennai = "\u0b9a\u0bc6\u0ba9\u0bcd\u0ba9\u0bc8"
        BundledSQLiteDriver().open(file.absolutePath).use { db ->
            // Mirror tools/region-builder/schemas/places.sql because instrumentation cannot read the host filesystem.
            db.execSQL("PRAGMA user_version = 1")
            db.execSQL("PRAGMA application_id = 1380009042")
            db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL) WITHOUT ROWID")
            db.execSQL("CREATE TABLE categories (category TEXT PRIMARY KEY NOT NULL, label TEXT NOT NULL, keywords TEXT NOT NULL) WITHOUT ROWID")
            db.execSQL(
                """
                CREATE TABLE places (
                    id INTEGER PRIMARY KEY, name TEXT NOT NULL, name_en TEXT, alt_names TEXT,
                    category TEXT NOT NULL, kind TEXT NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL,
                    importance REAL NOT NULL, context TEXT, is_generic_name INTEGER NOT NULL DEFAULT 0,
                    osm_type TEXT NOT NULL CHECK (osm_type IN ('n', 'w', 'r')), osm_id INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX places_lat_lon ON places (lat, lon)")
            db.execSQL(
                """
                CREATE VIRTUAL TABLE places_fts USING fts5 (
                    name, name_en, alt_names, content = 'places', content_rowid = 'id',
                    tokenize = "unicode61 remove_diacritics 2 categories 'L* N* Co M*'", prefix = '2 3'
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE VIRTUAL TABLE places_rtree USING rtree (id, min_lat, max_lat, min_lon, max_lon)")
            db.execSQL("INSERT INTO meta VALUES ('region_id', 'smoke'), ('schema_version', '1')")
            db.execSQL("INSERT INTO categories VALUES ('fuel', 'Fuel station', 'fuel petrol diesel bunk')")
            db.execSQL(
                "INSERT INTO places (id, name, category, kind, lat, lon, importance, context, is_generic_name, osm_type, osm_id) VALUES " +
                    "(1, 'Coast Station', 'fuel', 'fuel', 13.05, 80.25, 0.30, 'Chennai', 0, 'n', 1), " +
                    "(2, '$chennai', 'settlement', 'city', 13.06, 80.26, 0.80, 'Tamil Nadu', 0, 'n', 2)",
            )
            db.execSQL("INSERT INTO places_rtree (id, min_lat, max_lat, min_lon, max_lon) SELECT id, lat, lat, lon, lon FROM places")
            db.execSQL("INSERT INTO places_fts(places_fts) VALUES ('rebuild')")
        }
        SqlitePlaceSearch(databaseFile = { file }).use { search ->
            assertEquals("Coast Station", search.search("coa").getOrThrow().single().name)
            assertEquals("fuel", search.search("petrol", focus = LatLon(13.05, 80.25)).getOrThrow().single().category)
            assertEquals(chennai, search.search("\u0b9a\u0bc6\u0ba9").getOrThrow().single().name)
            assertTrue(search.search("\u0b9a\u0bbe\u0ba9").getOrThrow().isEmpty())
            assertEquals(mapOf("region_id" to "smoke", "schema_version" to "1"), search.metadata().getOrThrow())
        }
    }
}
