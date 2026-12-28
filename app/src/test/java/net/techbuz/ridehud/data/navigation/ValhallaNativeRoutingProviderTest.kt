package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.BicycleCostingOptions
import net.techbuz.ridehud.offline.valhalla.BicycleType
import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.MotorcycleCostingOptions
import net.techbuz.ridehud.offline.valhalla.OfflineRoutingException
import net.techbuz.ridehud.offline.valhalla.OfflineValhallaRouter
import net.techbuz.ridehud.offline.valhalla.RideStyle
import net.techbuz.ridehud.offline.valhalla.ValhallaEngine
import net.techbuz.ridehud.offline.valhalla.ValhallaNativeException
import net.techbuz.ridehud.offline.valhalla.ValhallaTileSource
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchException
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ValhallaNativeRoutingProviderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeValhallaEngine(
        private val onRoute: (String) -> String,
    ) : ValhallaEngine {
        var lastRequestJson: String? = null

        override fun route(requestJson: String): String {
            lastRequestJson = requestJson
            return onRoute(requestJson)
        }

        override fun status(requestJson: String): String = "{}"

        override fun interrupt() = Unit

        override fun close() = Unit
    }

    private fun createTempTileFile(): File = tempFolder.newFile("valhalla_tiles.tar").apply {
        writeBytes(byteArrayOf(1))
    }

    private fun sampleValhallaResponseJson(): String {
        val encoded = encodePolyline6(
            listOf(
                GeoPoint(13.058000, 80.254000),
                GeoPoint(13.060400, 80.254000),
                GeoPoint(13.060400, 80.258000),
            ),
        )
        val escapedShape = encoded.replace("\\", "\\\\")
        return """
            {
              "trip": {
                "summary": { "length": 0.72, "time": 95.0 },
                "legs": [
                  {
                    "shape": "$escapedShape",
                    "maneuvers": [
                      { "type": 1, "street_names": ["Anna Salai"], "length": 0.27, "begin_shape_index": 0 },
                      { "type": 10, "street_names": ["Kamarajar Salai"], "length": 0.45, "begin_shape_index": 1 },
                      { "type": 4, "instruction": "Arrive at Marina Beach", "length": 0.0, "begin_shape_index": 2 }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
    }

    @Test
    fun routesOnlyOnRegionsHoldingBothEndsAndTriesEachInTurn() = runTest {
        val first = tempFolder.newFile("first.tar").apply { writeBytes(byteArrayOf(1)) }
        val second = tempFolder.newFile("second.tar").apply { writeBytes(byteArrayOf(1)) }
        val opened = ArrayList<String>()
        val router = OfflineValhallaRouter(
            tileSource = { null },
            engineFactory = { config ->
                val path = config.tiles.path
                opened += File(path).name
                FakeValhallaEngine { if (path.endsWith("first.tar")) throw IllegalStateException("no path") else sampleValhallaResponseJson() }
            },
            engineAvailable = { true },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        var sources = listOf(first, second)
        val provider = ValhallaNativeRoutingProvider(router = router, tileSourcesFor = { _ -> sources.map(ValhallaTileSource::extract) })
        val origin = GeoPoint(13.0580, 80.2540)
        val destination = GeoPoint(13.0604, 80.2580)

        assertEquals(RouteSource.PHONE, provider.computeRoute(origin, destination, "Marina Beach", RiderProfile.MOTORCYCLE).getOrThrow().source)
        assertEquals(listOf("first.tar", "second.tar"), opened)

        sources = emptyList()
        val outside = provider.computeRoute(origin, destination, "Marina Beach", RiderProfile.MOTORCYCLE)
        assertTrue(outside.exceptionOrNull()!!.message!!.contains("outside"))
        assertEquals(2, opened.size)
    }

    @Test
    fun abandonedRouteIsInterruptedAndLeavesTheEngineToTheNextRequest() = runBlocking {
        val tiles = createTempTileFile()
        val computing = CompletableDeferred<Unit>()
        val interrupted = CountDownLatch(1)
        val engine = object : ValhallaEngine {
            override fun route(requestJson: String): String {
                if (computing.complete(Unit)) {
                    check(interrupted.await(20, TimeUnit.SECONDS)) { "never interrupted" }
                    throw ValhallaNativeException(ValhallaNativeException.CODE_INTERRUPTED, 499, "interrupted")
                }
                return sampleValhallaResponseJson()
            }

            override fun status(requestJson: String): String = "{}"

            override fun interrupt() = interrupted.countDown()

            override fun close() = Unit
        }
        val provider = ValhallaNativeRoutingProvider(
            OfflineValhallaRouter(tileSource = { ValhallaTileSource.extract(tiles) }, engineFactory = { engine }, engineAvailable = { true }),
        )
        val origin = GeoPoint(13.0580, 80.2540)
        val destination = GeoPoint(13.0604, 80.2580)
        val abandoned = launch { provider.computeRoute(origin, destination, "Marina Beach", RiderProfile.MOTORCYCLE) }
        withTimeout(5_000) {
            computing.await()
            abandoned.cancel()
            assertTrue(provider.computeRoute(origin, destination, "Marina Beach", RiderProfile.MOTORCYCLE).isSuccess)
        }
    }

    @Test
    fun buildsMotorcycleCurvyAndBicycleRequestsWithCostingOptions() = runTest {
        val tileFile = createTempTileFile()
        val responseJson = sampleValhallaResponseJson()
        val engine = FakeValhallaEngine { responseJson }
        val router = OfflineValhallaRouter(
            tileSource = { ValhallaTileSource.extract(tileFile) },
            engineFactory = { engine },
            engineAvailable = { true },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        val curvyWithTracks = MotorcycleCostingOptions.forStyle(RideStyle.CURVY).copy(useTracks = 0.75)
        val bikePrefs = BicycleCostingOptions(
            bicycleType = BicycleType.ROAD,
            cyclingSpeedKmh = 24.0,
            useRoads = 0.2,
            useHills = 0.3,
            avoidBadSurfaces = 0.8,
        )
        val provider = ValhallaNativeRoutingProvider(
            router = router,
            motorcycleOptions = { curvyWithTracks },
            bicycleOptions = { bikePrefs },
            routeIdFactory = { "offline-valhalla-1" },
        )

        val origin = GeoPoint(13.0580, 80.2540)
        val destination = GeoPoint(13.0604, 80.2580)

        val motoResult = provider.computeRoute(origin, destination, "Marina Beach", RiderProfile.MOTORCYCLE)
        assertTrue(motoResult.isSuccess)
        val motoRequest = Json.parseToJsonElement(engine.lastRequestJson!!).jsonObject
        assertEquals("motorcycle", motoRequest["costing"]?.jsonPrimitive?.content)
        val motoOptions = motoRequest["costing_options"]!!.jsonObject["motorcycle"]!!.jsonObject
        assertEquals(0.0, motoOptions["use_highways"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(0.2, motoOptions["use_tolls"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(0.3, motoOptions["use_trails"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(true, motoOptions["exclude_unpaved"]!!.jsonPrimitive.boolean)
        assertEquals(0.75, motoOptions["use_tracks"]!!.jsonPrimitive.double, 1e-6)

        val bikeResult = provider.computeRoute(origin, destination, "Marina Beach", RiderProfile.BICYCLE)
        assertTrue(bikeResult.isSuccess)
        val bikeRequest = Json.parseToJsonElement(engine.lastRequestJson!!).jsonObject
        assertEquals("bicycle", bikeRequest["costing"]?.jsonPrimitive?.content)
        val bikeOptions = bikeRequest["costing_options"]!!.jsonObject["bicycle"]!!.jsonObject
        assertEquals("road", bikeOptions["bicycle_type"]!!.jsonPrimitive.content)
        assertEquals(24.0, bikeOptions["cycling_speed"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(0.2, bikeOptions["use_roads"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(0.3, bikeOptions["use_hills"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(0.8, bikeOptions["avoid_bad_surfaces"]!!.jsonPrimitive.double, 1e-6)
    }

    @Test
    fun rideStylesMatchHostedOptionsAndNeverLeakIntoBicycleRequests() = runTest {
        val tile = createTempTileFile()
        val engine = FakeValhallaEngine { sampleValhallaResponseJson() }
        val provider = ValhallaNativeRoutingProvider(
            OfflineValhallaRouter(
                tileSource = { ValhallaTileSource.extract(tile) },
                engineFactory = { engine },
                engineAvailable = { true },
                dispatcher = StandardTestDispatcher(testScheduler),
            ),
        )
        val origin = GeoPoint(13.058, 80.254)
        val destination = GeoPoint(13.0604, 80.258)
        for (profile in RiderProfile.entries) {
            for (style in RideStyle.entries) {
                val route = provider.computeRoute(origin, destination, "Beach", profile, -90.0, style).getOrThrow()
                val hosted = ValhallaRouteCodec.buildRequestJson(origin, destination, profile, -90.0, style, language = "en")
                assertEquals(hosted, engine.lastRequestJson)
                val options = Json.parseToJsonElement(hosted).jsonObject["costing_options"]
                if (profile != RiderProfile.MOTORCYCLE || style == RideStyle.BALANCED) {
                    assertNull(options)
                    assertEquals(RideStyle.BALANCED, route.rideStyle)
                } else {
                    assertEquals(style, route.rideStyle)
                    val motorcycle = options!!.jsonObject["motorcycle"]!!.jsonObject
                    assertEquals(MotorcycleCostingOptions.forStyle(style).toJson(), motorcycle)
                    if (style == RideStyle.SCENIC) {
                        assertEquals(0.15, motorcycle["use_highways"]!!.jsonPrimitive.double, 1e-6)
                        assertEquals(0.0, motorcycle["use_tolls"]!!.jsonPrimitive.double, 1e-6)
                        assertTrue(motorcycle["exclude_unpaved"]!!.jsonPrimitive.boolean)
                    }
                }
            }
        }
    }

    @Test
    fun normalizesOriginHeadingOnly() = runTest {
        val tileFile = createTempTileFile()
        val responseJson = sampleValhallaResponseJson()
        val engine = FakeValhallaEngine { responseJson }
        val router = OfflineValhallaRouter(
            tileSource = { ValhallaTileSource.extract(tileFile) },
            engineFactory = { engine },
            engineAvailable = { true },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        val provider = ValhallaNativeRoutingProvider(router = router)

        val result = provider.computeRoute(
            origin = GeoPoint(13.0580, 80.2540),
            destination = GeoPoint(13.0604, 80.2580),
            destinationLabel = "Marina Beach",
            profile = RiderProfile.MOTORCYCLE,
            originHeadingDegrees = -90.4,
        )

        assertTrue(result.isSuccess)
        val locations = Json.parseToJsonElement(engine.lastRequestJson!!).jsonObject["locations"]!!.jsonArray
        assertEquals(2, locations.size)
        assertEquals(270, locations[0].jsonObject["heading"]?.jsonPrimitive?.int)
        assertNull(locations[1].jsonObject["heading"])
    }

    @Test
    fun parsesNavigationRouteIdenticallyToValhallaRouteCodec() = runTest {
        val tileFile = createTempTileFile()
        val responseJson = sampleValhallaResponseJson()
        val engine = FakeValhallaEngine { responseJson }
        val router = OfflineValhallaRouter(
            tileSource = { ValhallaTileSource.extract(tileFile) },
            engineFactory = { engine },
            engineAvailable = { true },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        val routeId = "offline-valhalla-chennai"
        val provider = ValhallaNativeRoutingProvider(
            router = router,
            routeIdFactory = { routeId },
        )

        val expected = ValhallaRouteCodec.parseValhallaResponse(
            rawJson = responseJson,
            destinationLabel = "Marina Beach",
            profile = RiderProfile.MOTORCYCLE,
            routeId = routeId,
        ).copy(source = RouteSource.PHONE)
        val actual = provider.computeRoute(
            origin = GeoPoint(13.0580, 80.2540),
            destination = GeoPoint(13.0604, 80.2580),
            destinationLabel = "Marina Beach",
            profile = RiderProfile.MOTORCYCLE,
        ).getOrThrow()

        assertEquals(expected, actual)
        assertEquals(routeId, actual.routeId)
        assertEquals("Marina Beach", actual.destinationLabel)
        assertEquals(RiderProfile.MOTORCYCLE, actual.riderProfile)
        assertEquals(720, actual.totalDistanceMeters)
        assertEquals(3, actual.geometry.size)
        assertEquals(3, actual.maneuvers.size)
        assertEquals(ManeuverType.TURN_RIGHT, actual.maneuvers[1].maneuverType)
    }

    @Test
    fun propagatesTilesNotInstalledNoRouteNoRoadNearLocationAndMalformedJson() = runTest {
        val origin = GeoPoint(13.0580, 80.2540)
        val destination = GeoPoint(13.0604, 80.2580)
        val dispatcher = StandardTestDispatcher(testScheduler)

        val missingTilesRouter = OfflineValhallaRouter(
            tileSource = { null },
            engineAvailable = { true },
            dispatcher = dispatcher,
        )
        val missingResult = ValhallaNativeRoutingProvider(missingTilesRouter)
            .computeRoute(origin, destination, "Marina Beach", RiderProfile.MOTORCYCLE)
        assertTrue(missingResult.exceptionOrNull() is OfflineRoutingException.TilesNotInstalled)

        val tileFile = createTempTileFile()

        val noRouteRouter = OfflineValhallaRouter(
            tileSource = { ValhallaTileSource.extract(tileFile) },
            engineFactory = { FakeValhallaEngine { throw ValhallaNativeException(442, 400, "No path could be found for input") } },
            engineAvailable = { true },
            dispatcher = dispatcher,
        )
        val noRouteError = ValhallaNativeRoutingProvider(noRouteRouter)
            .computeRoute(origin, destination, "Marina Beach", RiderProfile.MOTORCYCLE)
            .exceptionOrNull()
        assertTrue(noRouteError is OfflineRoutingException.NoRoute)
        assertEquals(442, (noRouteError as OfflineRoutingException.NoRoute).valhallaCode)

        val noRoadRouter = OfflineValhallaRouter(
            tileSource = { ValhallaTileSource.extract(tileFile) },
            engineFactory = { FakeValhallaEngine { throw ValhallaNativeException(171, 400, "No suitable edges near location") } },
            engineAvailable = { true },
            dispatcher = dispatcher,
        )
        val noRoadError = ValhallaNativeRoutingProvider(noRoadRouter)
            .computeRoute(origin, destination, "Marina Beach", RiderProfile.MOTORCYCLE)
            .exceptionOrNull()
        assertTrue(noRoadError is OfflineRoutingException.NoRoadNearLocation)
        assertEquals(171, (noRoadError as OfflineRoutingException.NoRoadNearLocation).valhallaCode)

        val badJsonRouter = OfflineValhallaRouter(
            tileSource = { ValhallaTileSource.extract(tileFile) },
            engineFactory = { FakeValhallaEngine { "{not valid json" } },
            engineAvailable = { true },
            dispatcher = dispatcher,
        )
        val badJsonResult = ValhallaNativeRoutingProvider(badJsonRouter)
            .computeRoute(origin, destination, "Marina Beach", RiderProfile.MOTORCYCLE)
        assertTrue(badJsonResult.isFailure)

        val invalidCoordResult = ValhallaNativeRoutingProvider(noRouteRouter)
            .computeRoute(GeoPoint(95.0, 80.2540), destination, "Marina Beach", RiderProfile.MOTORCYCLE)
        assertTrue(invalidCoordResult.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun mapsUnknownProfileToMotorcycleCosting() = runTest {
        val tileFile = createTempTileFile()
        val responseJson = sampleValhallaResponseJson()
        val engine = FakeValhallaEngine { responseJson }
        val router = OfflineValhallaRouter(
            tileSource = { ValhallaTileSource.extract(tileFile) },
            engineFactory = { engine },
            engineAvailable = { true },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        val provider = ValhallaNativeRoutingProvider(
            router = router,
            motorcycleOptions = { MotorcycleCostingOptions.forStyle(RideStyle.FASTEST) },
        )

        val result = provider.computeRoute(
            origin = GeoPoint(13.0580, 80.2540),
            destination = GeoPoint(13.0604, 80.2580),
            destinationLabel = "Marina Beach",
            profile = RiderProfile.UNKNOWN,
        )

        assertTrue(result.isSuccess)
        val request = Json.parseToJsonElement(engine.lastRequestJson!!).jsonObject
        assertEquals("motorcycle", request["costing"]?.jsonPrimitive?.content)
        val options = request["costing_options"]!!.jsonObject["motorcycle"]!!.jsonObject
        assertEquals(1.0, options["use_highways"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(RiderProfile.UNKNOWN, result.getOrThrow().riderProfile)
    }

    @Test
    fun sqliteGeocoderSkipsShortQueriesWithoutCallingBackend() = runTest {
        var invocations = 0
        val geocoder = SqliteGeocoder(
            searchPlaces = { _, _, _ ->
                invocations += 1
                Result.success(emptyList())
            },
        )

        for (query in listOf("", "   ", "a", " a ")) {
            val result = geocoder.search(query, GeoPoint(13.0580, 80.2540))
            assertTrue(result.isSuccess)
            assertTrue(result.getOrThrow().isEmpty())
        }
        assertEquals(0, invocations)
    }

    @Test
    fun sqliteGeocoderFormatsSubtitlesAndMapsResults() = runTest {
        var capturedQuery: String? = null
        var capturedFocus: LatLon? = null
        var capturedLimit: Int? = null
        val backendResults = listOf(
            PlaceSearchResult(
                id = 101L,
                name = "IndianOil Guindy",
                nameEn = null,
                category = "fuel",
                kind = "fuel",
                location = LatLon(13.0067, 80.2206),
                context = null,
                isGenericName = false,
                importance = 0.4,
                distanceMeters = 1_200.0,
                score = 0.8,
            ),
            PlaceSearchResult(
                id = 202L,
                name = "Chennai",
                nameEn = null,
                category = "settlement",
                kind = "city",
                location = LatLon(13.0827, 80.2707),
                context = "Tamil Nadu",
                isGenericName = false,
                importance = 0.9,
                distanceMeters = 12_300.0,
                score = 0.9,
            ),
            PlaceSearchResult(
                id = 303L,
                name = "Filter Coffee House",
                nameEn = null,
                category = "food",
                kind = "cafe",
                location = LatLon(13.0418, 80.2341),
                context = null,
                isGenericName = false,
                importance = 0.2,
                distanceMeters = null,
                score = 0.5,
            ),
            PlaceSearchResult(
                id = 404L,
                name = "Apex Moto Works",
                nameEn = null,
                category = "vehicle_service",
                kind = "motorcycle_repair",
                location = LatLon(13.0102, 80.2150),
                context = "Guindy, Chennai",
                isGenericName = false,
                importance = 0.3,
                distanceMeters = 450.0,
                score = 0.6,
            ),
            PlaceSearchResult(
                id = 505L,
                name = "Fuel station",
                nameEn = null,
                category = "fuel",
                kind = "fuel",
                location = LatLon(13.0590, 80.2550),
                context = "Anna Nagar, Chennai",
                isGenericName = true,
                importance = 0.3,
                distanceMeters = 200.0,
                score = 0.7,
            ),
            PlaceSearchResult(
                id = 606L,
                name = "Anna Salai",
                nameEn = null,
                category = "street",
                kind = "primary",
                location = LatLon(13.0604, 80.2580),
                context = "Chennai",
                isGenericName = false,
                importance = 0.4,
                distanceMeters = 800.0,
                score = 0.65,
            ),
        )
        val geocoder = SqliteGeocoder(
            searchPlaces = { query, focus, limit ->
                capturedQuery = query
                capturedFocus = focus
                capturedLimit = limit
                Result.success(backendResults)
            },
            limit = 6,
        )

        val focus = GeoPoint(13.0580, 80.2540)
        val results = geocoder.search("  fuel  ", focus).getOrThrow()

        assertEquals("fuel", capturedQuery)
        assertEquals(LatLon(13.0580, 80.2540), capturedFocus)
        assertEquals(6, capturedLimit)
        assertEquals(6, results.size)

        assertEquals("sqlite:101", results[0].id)
        assertEquals("IndianOil Guindy", results[0].title)
        assertEquals("Fuel - 1.2 km (offline)", results[0].subtitle)
        assertEquals(GeoPoint(13.0067, 80.2206), results[0].point)

        assertEquals("sqlite:202", results[1].id)
        assertEquals("City, Tamil Nadu - 12 km (offline)", results[1].subtitle)

        assertEquals("sqlite:303", results[2].id)
        assertEquals("Cafe (offline)", results[2].subtitle)

        assertEquals("sqlite:404", results[3].id)
        assertEquals("Motorcycle repair, Guindy, Chennai - 0.5 km (offline)", results[3].subtitle)

        assertEquals("sqlite:505", results[4].id)
        assertEquals("Anna Nagar, Chennai - 0.2 km (offline)", results[4].subtitle)

        assertEquals("sqlite:606", results[5].id)
        assertEquals("Street, Chennai - 0.8 km (offline)", results[5].subtitle)
    }

    @Test
    fun sqliteGeocoderPropagatesMissingDatabaseFailure() = runTest {
        val expected = PlaceSearchException.NotInstalled("/data/regions/places.sqlite")
        val geocoder = SqliteGeocoder(
            searchPlaces = { _, _, _ -> Result.failure(expected) },
        )

        val result = geocoder.search("petrol", GeoPoint(13.0580, 80.2540))

        assertTrue(result.isFailure)
        assertEquals(expected, result.exceptionOrNull())
    }

    private fun encodePolyline6(points: List<GeoPoint>): String {
        val sb = StringBuilder()
        var lastLat = 0
        var lastLon = 0
        for (p in points) {
            val lat = (p.latitude * 1e6).toInt()
            val lon = (p.longitude * 1e6).toInt()
            encodeDelta(lat - lastLat, sb)
            encodeDelta(lon - lastLon, sb)
            lastLat = lat
            lastLon = lon
        }
        return sb.toString()
    }

    private fun encodeDelta(delta: Int, sb: StringBuilder) {
        var v = if (delta < 0) (delta shl 1).inv() else (delta shl 1)
        while (v >= 0x20) {
            sb.append((((0x20 or (v and 0x1f)) + 63).toChar()))
            v = v ushr 5
        }
        sb.append((v + 63).toChar())
    }
}
