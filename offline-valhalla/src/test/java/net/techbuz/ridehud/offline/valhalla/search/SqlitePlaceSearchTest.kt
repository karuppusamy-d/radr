package net.techbuz.ridehud.offline.valhalla.search

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import net.techbuz.ridehud.offline.valhalla.LatLon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class SqlitePlaceSearchTest {

    @get:Rule
    val temp = TemporaryFolder()

    private data class Place(
        val id: Long,
        val name: String,
        val category: String,
        val kind: String,
        val lat: Double,
        val lon: Double,
        val importance: Double,
        val nameEn: String? = null,
        val altNames: String? = null,
        val context: String? = null,
        val isGenericName: Boolean = false,
        val osmType: String = "n",
        val osmId: Long = id,
    )

    private val chennaiFocus = LatLon(13.0827, 80.2707)

    private val categories = listOf(
        Triple("settlement", "Place", "city town suburb village"),
        Triple("street", "Street", "street road salai highway"),
        Triple("fuel", "Fuel station", "fuel petrol diesel gas bunk pump cng filling"),
        Triple("charging", "EV charging", "charging charger ev electric"),
        Triple("vehicle_service", "Vehicle service", "mechanic repair service workshop puncture tyre bike"),
        Triple("food", "Food", "food restaurant cafe coffee tea hotel eat dhaba"),
        Triple("lodging", "Lodging", "hotel lodge motel stay hostel guest camp resort"),
        Triple("toilets", "Toilets", "toilet toilets restroom wc"),
        Triple("landmark", "Landmark", "temple church mosque kovil attraction beach"),
    )

    private val places = listOf(
        Place(1, "Chennai", "settlement", "city", 13.0827, 80.2707, 0.95, altNames = "Madras;$CHENNAI_TA"),
        Place(2, "Chennai Central", "transport", "station", 13.0829, 80.2750, 0.60, context = "Park Town, Chennai"),
        Place(3, "Chengalpattu", "settlement", "town", 12.6921, 79.9766, 0.62, context = "Tamil Nadu"),
        Place(4, "Udhagamandalam", "settlement", "town", 11.4064, 76.6932, 0.68, nameEn = "Udhagamandalam", altNames = "Ooty;Ootacamund"),
        Place(5, "Gudallur-Ooty Road", "street", "primary", 11.4500, 76.5500, 0.36, context = "Nilgiris"),
        Place(6, "Ooty Main Road", "street", "secondary", 11.4100, 76.7000, 0.32, context = "Ooty"),
        Place(7, "Anna Salai", "street", "primary", 13.0604, 80.2580, 0.40, context = "Chennai"),
        Place(8, "Anna Salai", "street", "primary", 13.0100, 80.2200, 0.38, context = "Guindy, Chennai"),
        Place(9, "Anna Salai", "street", "service", 13.0200, 80.2250, 0.14, context = "Guindy, Chennai"),
        Place(10, "Bharat Petroleum Adyar", "fuel", "fuel", 13.0012, 80.2565, 0.30, context = "Adyar, Chennai"),
        Place(11, "Fuel station", "fuel", "fuel", 13.0800, 80.2700, 0.30, context = "Park Town, Chennai", isGenericName = true),
        Place(12, "Indian Oil Vellore", "fuel", "fuel", 12.9165, 79.1325, 0.30, context = "Vellore"),
        Place(13, "Zeon Fast Charger", "charging", "charging_station", 13.0500, 80.2500, 0.28, context = "T. Nagar, Chennai"),
        Place(14, "Royal Enfield Service Centre", "vehicle_service", "motorcycle_repair", 13.0300, 80.2100, 0.22, context = "Guindy, Chennai"),
        Place(15, "Saravana Coffee House", "food", "cafe", 13.0400, 80.2300, 0.16, context = "T. Nagar, Chennai"),
        Place(16, "Caf\u00e9 Coffee Day", "food", "cafe", 13.0600, 80.2500, 0.16, context = "Nungambakkam, Chennai"),
        Place(17, "H\u00f4tel Pondich\u00e9ry", "lodging", "hotel", 11.9416, 79.8083, 0.22, context = "Puducherry"),
        Place(18, "Public Toilets", "toilets", "toilets", 13.0700, 80.2600, 0.12, context = "Egmore, Chennai", isGenericName = true),
        Place(19, "$MEENAKSHI $AMMAN $KOVIL", "landmark", "place_of_worship", 9.9195, 78.1193, 0.70, context = "Madurai"),
        Place(20, "Marina Beach", "landmark", "beach", 13.0500, 80.2824, 0.30, context = "Chennai"),
        Place(21, "Marina Beach", "landmark", "beach", 13.0510, 80.2830, 0.40, context = "Chennai"),
        Place(22, "Marina Beach", "landmark", "beach", 15.0000, 74.0000, 0.10, context = "Goa"),
        Place(23, "Madras Lighthouse", "landmark", "attraction", 13.0398, 80.2794, 0.32, nameEn = "Chennai Lighthouse", context = "Mylapore, Chennai"),
    )

    private val meta = mapOf(
        "schema_version" to "1",
        "region_id" to "in-tn",
        "build_id" to "20261220T000000Z",
        "osm_timestamp" to "2026-12-19T00:00:00Z",
        "generator" to "ridehud-region-builder 0.1",
        "tokenizer" to "unicode61 remove_diacritics 2 categories 'L* N* Co M*'",
        "sqlite_version" to "3.49.0",
        "row_count" to places.size.toString(),
        "bbox" to "74.0,9.9,80.3,15.0",
        "name_languages" to "ta",
        "categories_version" to "1",
    )

    private fun schemaSql(): String {
        val candidates = listOf(File("schema/places-v1.sql"), File("offline-valhalla/schema/places-v1.sql"))
        val file = candidates.firstOrNull { it.isFile } ?: error("places-v1.sql not found from ${File("").absolutePath}")
        return file.readText()
    }

    private fun schemaStatements(): List<String> = schemaSql().lineSequence()
        .filterNot { it.trimStart().startsWith("--") }
        .joinToString("\n")
        .split(';')
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    private fun buildDatabase(
        file: File,
        rows: List<Place> = places,
        metaRows: Map<String, String> = meta,
        applicationId: Long = PlacesSchema.APPLICATION_ID,
        userVersion: Int = PlacesSchema.SCHEMA_VERSION,
        withFts: Boolean = true,
        withRtree: Boolean = true,
        withCategories: Boolean = true,
    ): File {
        file.parentFile?.mkdirs()
        val connection = BundledSQLiteDriver().open(file.absolutePath)
        try {
            for (statement in schemaStatements()) {
                if (!withFts && statement.contains("places_fts")) continue
                if (!withRtree && statement.contains("places_rtree")) continue
                if (!withCategories && statement.contains("TABLE categories")) continue
                connection.execSQL(statement)
            }
            connection.execSQL("PRAGMA application_id = $applicationId")
            connection.execSQL("PRAGMA user_version = $userVersion")
            if (withCategories) {
                connection.prepare("INSERT INTO categories (category, label, keywords) VALUES (?, ?, ?)").use { statement ->
                    for ((category, label, keywords) in categories) {
                        statement.bindText(1, category)
                        statement.bindText(2, label)
                        statement.bindText(3, keywords)
                        statement.step()
                        statement.reset()
                        statement.clearBindings()
                    }
                }
            }
            connection.prepare("INSERT INTO meta (key, value) VALUES (?, ?)").use { statement ->
                for ((key, value) in metaRows) {
                    statement.bindText(1, key)
                    statement.bindText(2, value)
                    statement.step()
                    statement.reset()
                    statement.clearBindings()
                }
            }
            connection.prepare(
                "INSERT INTO places (id, name, name_en, alt_names, category, kind, lat, lon, importance, context, is_generic_name, osm_type, osm_id) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            ).use { statement ->
                for (place in rows) {
                    statement.bindLong(1, place.id)
                    statement.bindText(2, place.name)
                    if (place.nameEn != null) statement.bindText(3, place.nameEn) else statement.bindNull(3)
                    if (place.altNames != null) statement.bindText(4, place.altNames) else statement.bindNull(4)
                    statement.bindText(5, place.category)
                    statement.bindText(6, place.kind)
                    statement.bindDouble(7, place.lat)
                    statement.bindDouble(8, place.lon)
                    statement.bindDouble(9, place.importance)
                    if (place.context != null) statement.bindText(10, place.context) else statement.bindNull(10)
                    statement.bindLong(11, if (place.isGenericName) 1L else 0L)
                    statement.bindText(12, place.osmType)
                    statement.bindLong(13, place.osmId)
                    statement.step()
                    statement.reset()
                    statement.clearBindings()
                }
            }
            if (withRtree) {
                connection.execSQL("INSERT INTO places_rtree (id, min_lat, max_lat, min_lon, max_lon) SELECT id, lat, lat, lon, lon FROM places")
            }
            if (withFts) {
                connection.execSQL("INSERT INTO places_fts(places_fts) VALUES ('rebuild')")
                connection.execSQL("INSERT INTO places_fts(places_fts) VALUES ('optimize')")
            }
        } finally {
            connection.close()
        }
        return file
    }

    private fun search(file: File?, useRtree: Boolean = true): SqlitePlaceSearch =
        SqlitePlaceSearch(databaseFile = { file }, dispatcher = Dispatchers.IO, useRtree = useRtree)

    @Test
    fun nearbyAppliesRadiusAndLimitToGreatCircleDistances() = runBlocking {
        val focus = LatLon(13.0, 80.0)
        val rows = listOf(
            Place(1, "North", "fuel", "fuel", 13.088, 80.0, 0.5),
            Place(2, "Northeast", "fuel", "fuel", 13.080, 80.034, 0.5),
        )
        val db = buildDatabase(File(temp.root, "near.sqlite"), rows)
        for (useRtree in listOf(true, false)) {
            search(db, useRtree).use { searcher ->
                val nearest = searcher.nearby(focus, radiusKm = 10.0, limit = 1).getOrThrow()
                assertEquals(listOf(2L), nearest.map { it.id })
                val within = searcher.nearby(focus, radiusKm = 9.7).getOrThrow()
                assertEquals(listOf(2L), within.map { it.id })
            }
        }
    }

    @Test
    fun nearestReturnsOnlyTheExactKindNearestFirst() = runBlocking {
        val focus = LatLon(13.0, 80.0)
        val rows = listOf(
            Place(1, "Clinic next door", "health", "clinic", 13.001, 80.0, 0.9),
            Place(2, "Pharmacy next door", "health", "pharmacy", 13.001, 80.001, 0.9),
            Place(3, "Hospital in the next town", "health", "hospital", 13.4, 80.0, 0.9),
            Place(4, "Hospital across town", "health", "hospital", 13.05, 80.0, 0.1),
            Place(5, "Hospital four hours away", "health", "hospital", 15.0, 80.0, 0.9),
            Place(6, "Hospital out of reach", "health", "hospital", 16.0, 80.0, 0.9),
            Place(7, "Old hospital ruins", "sight", "hospital", 13.002, 80.0, 0.9),
        )
        val db = buildDatabase(File(temp.root, "nearest.sqlite"), rows)
        for (useRtree in listOf(true, false)) {
            search(db, useRtree).use { searcher ->
                assertEquals(listOf(4L, 3L, 5L), searcher.nearest(focus, "health", "hospital").getOrThrow().map { it.id })
                assertEquals(listOf(4L), searcher.nearest(focus, "health", "hospital", limit = 1).getOrThrow().map { it.id })
                assertEquals(emptyList<Long>(), searcher.nearest(focus, "toilets", "toilets").getOrThrow().map { it.id })
            }
        }
    }

    @Test
    fun nearbyWrapsLongitudeAndBreaksDistanceTiesById() = runBlocking {
        val rows = listOf(
            Place(1, "First", "fuel", "fuel", 0.0, -179.99, 0.5),
            Place(2, "Second", "fuel", "fuel", 0.0, -179.99, 0.5),
            Place(3, "Third", "fuel", "fuel", 0.0, -179.99, 0.5),
        )
        val db = buildDatabase(File(temp.root, "wrap.sqlite"), rows)
        for (useRtree in listOf(true, false)) {
            search(db, useRtree).use { searcher ->
                val focus = LatLon(0.0, 179.99)
                for (limit in 1..3) {
                    val results = searcher.nearby(focus, radiusKm = 3.0, limit = limit).getOrThrow()
                    assertEquals(listOf(1L, 2L, 3L).take(limit), results.map { it.id })
                }
            }
        }
    }

    @Test
    fun closeDuringQueryDefersDisposalUntilTheQueryReturns() = runBlocking {
        val db = buildDatabase(File(temp.root, "places.sqlite"))
        val closes = AtomicInteger()
        lateinit var searcher: SqlitePlaceSearch
        val driver = object : SQLiteDriver {
            override fun open(fileName: String): SQLiteConnection {
                val delegate = BundledSQLiteDriver().open(fileName)
                return object : SQLiteConnection by delegate {
                    override fun prepare(sql: String): SQLiteStatement {
                        if (sql.contains("FROM meta")) {
                            searcher.close()
                            assertEquals(0, closes.get())
                        }
                        return delegate.prepare(sql)
                    }

                    override fun close() {
                        closes.incrementAndGet()
                        delegate.close()
                    }
                }
            }
        }
        searcher = SqlitePlaceSearch(databaseFile = { db }, driver = driver)
        searcher.use {
            assertEquals(meta, it.metadata().getOrThrow())
            assertEquals(1, closes.get())
            assertTrue(it.search("Chennai").getOrThrow().isNotEmpty())
        }
        assertEquals(2, closes.get())
    }

    @Test
    fun ootyAltNameRanksTownAboveRoadsNamedAfterIt() = runBlocking {
        val db = buildDatabase(File(temp.root, "places.sqlite"))
        search(db).use { searcher ->
            val results = searcher.search("ooty", focus = chennaiFocus).getOrThrow()
            assertEquals("Udhagamandalam", results.first().name)
            assertEquals("settlement", results.first().category)
            assertEquals("town", results.first().kind)
            assertTrue(results.any { it.name == "Gudallur-Ooty Road" })
        }
    }

    @Test
    fun matchesNameEnAndAltNames() = runBlocking {
        val db = buildDatabase(File(temp.root, "places.sqlite"))
        search(db).use { searcher ->
            val byNameEn = searcher.search("Chennai Lighthouse", focus = chennaiFocus).getOrThrow()
            assertEquals("Madras Lighthouse", byNameEn.first().name)
            assertEquals("Chennai Lighthouse", byNameEn.first().nameEn)
            val byOldName = searcher.search("madras", focus = chennaiFocus).getOrThrow()
            assertEquals("Chennai", byOldName.first().name)
        }
    }

    @Test
    fun collapsesSplitStreetSegmentsByNormalizedNameAndKind() = runBlocking {
        val db = buildDatabase(File(temp.root, "places.sqlite"))
        search(db).use { searcher ->
            val results = searcher.search("anna salai", focus = chennaiFocus, limit = 10).getOrThrow()
            val primaryAnna = results.filter { it.name == "Anna Salai" && it.kind == "primary" }
            val serviceAnna = results.filter { it.name == "Anna Salai" && it.kind == "service" }
            assertEquals(1, primaryAnna.size)
            assertEquals(7L, primaryAnna.single().id)
            assertEquals(1, serviceAnna.size)
        }
    }

    @Test
    fun categoryKeywordsFindNearbyPoisIncludingGenericRows() = runBlocking {
        val db = buildDatabase(File(temp.root, "places.sqlite"))
        search(db).use { searcher ->
            val petrol = searcher.search("petrol", focus = chennaiFocus).getOrThrow()
            assertTrue(petrol.isNotEmpty())
            assertTrue(petrol.all { it.category == "fuel" })
            assertEquals("Fuel station", petrol.first().name)
            assertTrue(petrol.first().isGenericName)
            assertEquals("Park Town, Chennai", petrol.first().context)
            assertTrue(petrol.indexOfFirst { it.id == 10L } < petrol.indexOfFirst { it.id == 12L })

            assertEquals("fuel", searcher.search("bunk", focus = chennaiFocus).getOrThrow().first().category)
            assertEquals("charging", searcher.search("ev", focus = chennaiFocus).getOrThrow().first().category)
            assertEquals("charging", searcher.search("ev charging", focus = chennaiFocus).getOrThrow().first().category)
            assertEquals("vehicle_service", searcher.search("mechanic", focus = chennaiFocus).getOrThrow().first().category)
            assertEquals("vehicle_service", searcher.search("garage", focus = chennaiFocus).getOrThrow().first().category)
            assertEquals("food", searcher.search("chai", focus = chennaiFocus).getOrThrow().first().category)
            assertEquals("lodging", searcher.search("lodge", focus = chennaiFocus).getOrThrow().first().category)
            assertEquals("toilets", searcher.search("restroom", focus = chennaiFocus).getOrThrow().first().category)
        }
    }

    @Test
    fun fallbackKeywordsWorkWhenCategoriesTableIsMissing() = runBlocking {
        val db = buildDatabase(File(temp.root, "places.sqlite"), withCategories = false)
        search(db).use { searcher ->
            val fuel = searcher.search("petrol", focus = chennaiFocus).getOrThrow()
            assertTrue(fuel.isNotEmpty())
            assertEquals("fuel", fuel.first().category)
        }
    }

    @Test
    fun nearbyAndCategorySearchMatchWithRtreeAndLatLonFallback() = runBlocking {
        val dbWithRtree = buildDatabase(File(temp.root, "rtree.sqlite"), withRtree = true)
        val dbWithoutRtree = buildDatabase(File(temp.root, "no-rtree.sqlite"), withRtree = false)

        search(dbWithRtree, useRtree = true).use { rtreeSearch ->
            search(dbWithRtree, useRtree = false).use { indexSearch ->
                search(dbWithoutRtree, useRtree = true).use { missingRtreeSearch ->
                    val rtreeNearby = rtreeSearch.nearby(chennaiFocus, radiusKm = 15.0, category = "fuel").getOrThrow()
                    val indexNearby = indexSearch.nearby(chennaiFocus, radiusKm = 15.0, category = "fuel").getOrThrow()
                    val missingNearby = missingRtreeSearch.nearby(chennaiFocus, radiusKm = 15.0, category = "fuel").getOrThrow()
                    assertEquals(listOf(11L, 10L), rtreeNearby.map { it.id })
                    assertEquals(rtreeNearby.map { it.id }, indexNearby.map { it.id })
                    assertEquals(rtreeNearby.map { it.id }, missingNearby.map { it.id })

                    val rtreeCategory = rtreeSearch.search("fuel", focus = chennaiFocus).getOrThrow()
                    val missingCategory = missingRtreeSearch.search("fuel", focus = chennaiFocus).getOrThrow()
                    assertEquals(rtreeCategory.map { it.id }, missingCategory.map { it.id })
                }
            }
        }
    }

    @Test
    fun foldsLatinDiacriticsAndPreservesTamilVowelSigns() = runBlocking {
        val db = buildDatabase(File(temp.root, "places.sqlite"))
        search(db).use { searcher ->
            val cafes = searcher.search("cafe", focus = chennaiFocus).getOrThrow()
            assertTrue(cafes.any { it.id == 16L })

            val hotels = searcher.search("hotel pondichery").getOrThrow()
            assertEquals("H\u00f4tel Pondich\u00e9ry", hotels.first().name)

            val tamil = searcher.search("$CHENNAI_TA_PREFIX").getOrThrow()
            assertEquals("Chennai", tamil.first().name)

            val meenakshi = searcher.search("$MEENAKSHI").getOrThrow()
            assertEquals(19L, meenakshi.single().id)
            assertTrue(searcher.search("\u0bae\u0bc0\u0ba9\u0bbe").getOrThrow().any { it.id == 19L })
            assertTrue(searcher.search("\u0bae\u0bbf\u0ba9").getOrThrow().isEmpty())
        }
    }

    @Test
    fun multiWordPrefixAndDuplicateNonStreetPoiCollapse() = runBlocking {
        val db = buildDatabase(File(temp.root, "places.sqlite"))
        search(db).use { searcher ->
            val multiWord = searcher.search("bharat ady", focus = chennaiFocus).getOrThrow()
            assertEquals(listOf(10L), multiWord.map { it.id })

            val beaches = searcher.search("marina beach", focus = chennaiFocus).getOrThrow()
            assertEquals(2, beaches.size)
            assertEquals(21L, beaches[0].id)
            assertEquals(22L, beaches[1].id)
        }
    }

    @Test
    fun blankAndSymbolQueriesReturnEmptyWithoutOpening() = runBlocking {
        val missing = File(temp.root, "missing.sqlite")
        search(missing).use { searcher ->
            assertTrue(searcher.search("   ").getOrThrow().isEmpty())
            assertTrue(searcher.search("!!! ---").getOrThrow().isEmpty())
            assertTrue(searcher.search("chennai", limit = 0).getOrThrow().isEmpty())
        }
    }

    @Test
    fun returnsNullDistanceWhenFocusIsOmitted() = runBlocking {
        val db = buildDatabase(File(temp.root, "places.sqlite"))
        search(db).use { searcher ->
            val results = searcher.search("chennai").getOrThrow()
            assertTrue(results.isNotEmpty())
            assertNull(results.first().distanceMeters)
        }
    }

    @Test
    fun metadataAndIsReadyWork() = runBlocking {
        val db = buildDatabase(File(temp.root, "places.sqlite"))
        assertFalse(search(null).isReady())
        assertFalse(search(File(temp.root, "missing.sqlite")).isReady())
        assertTrue(search(db).isReady())
        search(db).use { searcher ->
            assertEquals(meta, searcher.metadata().getOrThrow())
        }
    }

    @Test
    fun rejectsWrongApplicationIdAsInvalidDatabase() = runBlocking {
        val foreign = buildDatabase(File(temp.root, "foreign.sqlite"), applicationId = 12345L)
        search(foreign).use { searcher ->
            val error = searcher.search("chennai").exceptionOrNull()
            assertTrue(error is PlaceSearchException.InvalidDatabase)
        }
    }

    @Test
    fun rejectsUnsupportedUserVersionAfterCheckingApplicationId() = runBlocking {
        val future = buildDatabase(File(temp.root, "v2.sqlite"), userVersion = 2)
        search(future).use { searcher ->
            val error = searcher.search("chennai").exceptionOrNull()
            assertTrue(error is PlaceSearchException.UnsupportedSchema)
            assertEquals(2L, (error as PlaceSearchException.UnsupportedSchema).found)
        }
    }

    @Test
    fun handlesNotInstalledAndCorruptOrMissingFtsDatabases() = runBlocking {
        assertTrue(search(null).search("chennai").exceptionOrNull() is PlaceSearchException.NotInstalled)
        val missing = File(temp.root, "absent.sqlite")
        assertTrue(search(missing).search("chennai").exceptionOrNull() is PlaceSearchException.NotInstalled)

        val empty = temp.newFile("empty.sqlite")
        assertTrue(search(empty).search("chennai").exceptionOrNull() is PlaceSearchException.NotInstalled)

        val garbage = temp.newFile("garbage.sqlite").apply { writeBytes("not a sqlite database at all".encodeToByteArray()) }
        assertTrue(search(garbage).search("chennai").exceptionOrNull() is PlaceSearchException.InvalidDatabase)

        val noFts = buildDatabase(File(temp.root, "no-fts.sqlite"), withFts = false)
        assertTrue(search(noFts).search("chennai").exceptionOrNull() is PlaceSearchException.InvalidDatabase)
    }

    @Test
    fun reloadsWhenDatabaseFileIsReplaced() = runBlocking {
        val db = File(temp.root, "places.sqlite")
        val firstRows = listOf(Place(1, "Alpha Town", "settlement", "town", 13.0, 80.0, 0.6))
        val secondRows = listOf(Place(1, "Beta Town", "settlement", "town", 13.0, 80.0, 0.6)) +
            listOf(Place(2, "Gamma Village", "settlement", "village", 13.1, 80.1, 0.4))
        buildDatabase(db, rows = firstRows)
        assertTrue(db.setLastModified(1_700_000_000_000L))
        val openCount = AtomicInteger()
        val baseDriver = BundledSQLiteDriver()
        val countingDriver = object : SQLiteDriver {
            override fun open(fileName: String): SQLiteConnection {
                openCount.incrementAndGet()
                return baseDriver.open(fileName)
            }
        }
        SqlitePlaceSearch(databaseFile = { db }, driver = countingDriver, dispatcher = Dispatchers.IO).use { searcher ->
            assertEquals("Alpha Town", searcher.search("alpha").getOrThrow().single().name)
            // Build into a fresh file and atomically replace so the open connection is not mutated in place.
            val replacement = buildDatabase(File(temp.root, "places-next.sqlite"), rows = secondRows)
            assertTrue(replacement.renameTo(db))
            assertTrue(searcher.search("alpha").getOrThrow().isEmpty())
            assertEquals("Beta Town", searcher.search("beta").getOrThrow().single().name)
            assertEquals(2, openCount.get())
        }
    }

    @Test
    fun closeLeavesSearchUsableForNextCall() = runBlocking {
        val db = buildDatabase(File(temp.root, "places.sqlite"))
        val searcher = search(db)
        assertNotNull(searcher.search("chennai").getOrThrow().firstOrNull())
        searcher.close()
        assertNotNull(searcher.search("chennai").getOrThrow().firstOrNull())
        searcher.close()
    }

    companion object {
        private const val CHENNAI_TA = "\u0b9a\u0bc6\u0ba9\u0bcd\u0ba9\u0bc8"
        private const val CHENNAI_TA_PREFIX = "\u0b9a\u0bc6\u0ba9"
        private const val MEENAKSHI = "\u0bae\u0bc0\u0ba9\u0bbe\u0b9f\u0bcd\u0b9a\u0bbf"
        private const val AMMAN = "\u0b85\u0bae\u0bcd\u0bae\u0ba9\u0bcd"
        private const val KOVIL = "\u0b95\u0bcb\u0bb5\u0bbf\u0bb2\u0bcd"
    }
}
