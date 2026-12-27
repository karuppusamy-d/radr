package net.techbuz.ridehud.offline.valhalla

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ValhallaConfigAndRequestTest {

    private val tarFile = File("/data/user/0/net.techbuz.ridehud/files/regions/tn/valhalla_tiles.tar")
    private val origin = LatLon(13.0827, 80.2707)
    private val destination = LatLon(12.9716, 77.5946)

    private fun JsonObject.at(vararg path: String): JsonPrimitive {
        var node: JsonObject = this
        for (key in path.dropLast(1)) node = node.getValue(key).jsonObject
        return node.getValue(path.last()).jsonPrimitive
    }

    @Test
    fun configStartsFromBundledDefaults() {
        val defaults = ValhallaConfig.defaults
        val config = ValhallaConfig(ValhallaTileSource.extract(tarFile)).toJsonObject()
        // Every top-level section Valhalla ships survives the overrides.
        assertEquals(defaults.keys, config.keys)
        assertEquals(defaults.at("loki", "service_defaults", "radius"), config.at("loki", "service_defaults", "radius"))
    }

    @Test
    fun configPointsAtTileExtractAndBlanksServerPaths() {
        val config = ValhallaConfig(ValhallaTileSource.extract(tarFile)).toJsonObject()
        assertEquals(tarFile.absolutePath, config.at("mjolnir", "tile_extract").content)
        assertEquals("", config.at("mjolnir", "tile_dir").content)
        for (key in listOf("traffic_extract", "admin", "landmarks", "timezone", "transit_dir", "transit_feeds_dir")) {
            assertEquals(key, "", config.at("mjolnir", key).content)
        }
        assertEquals("", config.at("additional_data", "elevation").content)
    }

    @Test
    fun configPointsAtTileDirectory() {
        val dir = File("/data/tiles")
        val config = ValhallaConfig(ValhallaTileSource.directory(dir)).toJsonObject()
        assertEquals(dir.absolutePath, config.at("mjolnir", "tile_dir").content)
        assertEquals("", config.at("mjolnir", "tile_extract").content)
    }

    @Test
    fun configAppliesMemoryOverrides() {
        val config = ValhallaConfig(ValhallaTileSource.extract(tarFile), tileCacheBytes = 32L * 1024 * 1024, reservedLabels = 50_000).toJsonObject()
        assertEquals(32L * 1024 * 1024, config.at("mjolnir", "max_cache_size").long)
        assertEquals(100_000, config.at("thor", "max_reserved_labels_count_astar").int)
        assertEquals(50_000, config.at("thor", "max_reserved_labels_count_bidir_astar").int)
        assertEquals(200_000, config.at("thor", "max_reserved_labels_count_dijkstras").int)
        assertEquals(100_000, config.at("thor", "max_reserved_labels_count_bidir_dijkstras").int)
        assertTrue(config.at("thor", "clear_reserved_memory").boolean)
    }

    @Test
    fun configDefaultsKeepPhoneSizedCache() {
        val config = ValhallaConfig(ValhallaTileSource.extract(tarFile)).toJsonObject()
        assertEquals(64L * 1024 * 1024, config.at("mjolnir", "max_cache_size").long)
        assertEquals(100_000, config.at("thor", "max_reserved_labels_count_bidir_astar").int)
    }

    @Test
    fun configOverridesMaxDistanceOnlyWhenSet() {
        val defaults = ValhallaConfig.defaults
        val untouched = ValhallaConfig(ValhallaTileSource.extract(tarFile)).toJsonObject()
        assertEquals(defaults.at("service_limits", "motorcycle", "max_distance"), untouched.at("service_limits", "motorcycle", "max_distance"))

        val limited = ValhallaConfig(ValhallaTileSource.extract(tarFile), maxRouteDistanceMeters = 1_200_000.0).toJsonObject()
        for (costing in listOf("motorcycle", "bicycle")) {
            assertEquals(1_200_000.0, limited.at("service_limits", costing, "max_distance").double, 0.0)
            // Sibling limits keep Valhalla's values.
            assertEquals(defaults.at("service_limits", costing, "max_locations"), limited.at("service_limits", costing, "max_locations"))
        }
        assertEquals(defaults.at("service_limits", "auto", "max_distance"), limited.at("service_limits", "auto", "max_distance"))
    }

    @Test
    fun configToJsonParsesBack() {
        val config = ValhallaConfig(ValhallaTileSource.extract(tarFile))
        assertEquals(config.toJsonObject(), Json.parseToJsonElement(config.toJson()).jsonObject)
    }

    @Test
    fun configRejectsNonPositiveSizes() {
        val tiles = ValhallaTileSource.extract(tarFile)
        assertThrows(IllegalArgumentException::class.java) { ValhallaConfig(tiles, tileCacheBytes = 0) }
        assertThrows(IllegalArgumentException::class.java) { ValhallaConfig(tiles, reservedLabels = -1) }
        assertThrows(IllegalArgumentException::class.java) { ValhallaConfig(tiles, reservedLabels = Int.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) { ValhallaConfig(tiles, maxRouteDistanceMeters = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { ValhallaConfig(tiles, maxRouteDistanceMeters = Double.POSITIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { ValhallaConfig(tiles, maxRouteDistanceMeters = Double.NaN) }
    }

    @Test
    fun requestMatchesHostedWireFormat() {
        val json = ValhallaRouteRequest(origin, destination, ValhallaCosting.MOTORCYCLE).toJsonObject()
        // Same shape as ValhallaRouteCodec.buildRequestJson in :app with no heading.
        val expected = Json.parseToJsonElement(
            """{"locations":[{"lat":13.0827,"lon":80.2707},{"lat":12.9716,"lon":77.5946}],"costing":"motorcycle","directions_options":{"units":"kilometers"}}""",
        )
        assertEquals(expected, json)
        assertFalse("costing_options" in json)
        assertEquals(expected, Json.parseToJsonElement(ValhallaRouteRequest(origin, destination, ValhallaCosting.MOTORCYCLE).toJson()))
    }

    @Test
    fun requestNormalisesHeadingOnOriginOnly() {
        val json = ValhallaRouteRequest(origin, destination, ValhallaCosting.MOTORCYCLE, originHeadingDegrees = -90.4).toJsonObject()
        val locations = json.getValue("locations").jsonArray
        assertEquals(270, locations[0].jsonObject.at("heading").int)
        assertFalse("heading_tolerance" in locations[0].jsonObject)
        assertFalse("heading" in locations[1].jsonObject)

        val north = ValhallaRouteRequest(origin, destination, ValhallaCosting.MOTORCYCLE, originHeadingDegrees = 360.0).toJsonObject()
        assertEquals(0, north.getValue("locations").jsonArray[0].jsonObject.at("heading").int)
        assertEquals(0, ValhallaRouteRequest.normalizeHeading(720.0))
        assertEquals(359, ValhallaRouteRequest.normalizeHeading(-1.0))
    }

    @Test
    fun requestEmitsHeadingToleranceAndChecksRange() {
        val json = ValhallaRouteRequest(origin, destination, ValhallaCosting.BICYCLE, originHeadingDegrees = 45.0, headingToleranceDegrees = 30).toJsonObject()
        val first = json.getValue("locations").jsonArray[0].jsonObject
        assertEquals(45, first.at("heading").int)
        assertEquals(30, first.at("heading_tolerance").int)
        assertFalse("heading_tolerance" in json.getValue("locations").jsonArray[1].jsonObject)

        ValhallaRouteRequest(origin, destination, ValhallaCosting.BICYCLE, headingToleranceDegrees = 0)
        ValhallaRouteRequest(origin, destination, ValhallaCosting.BICYCLE, headingToleranceDegrees = 180)
        assertThrows(IllegalArgumentException::class.java) {
            ValhallaRouteRequest(origin, destination, ValhallaCosting.BICYCLE, headingToleranceDegrees = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ValhallaRouteRequest(origin, destination, ValhallaCosting.BICYCLE, headingToleranceDegrees = 181)
        }
    }

    @Test
    fun requestCarriesUnitsAndLanguage() {
        val json = ValhallaRouteRequest(origin, destination, ValhallaCosting.MOTORCYCLE, units = "miles", language = "ta-IN").toJsonObject()
        assertEquals("miles", json.at("directions_options", "units").content)
        assertEquals("ta-IN", json.at("directions_options", "language").content)
        assertThrows(IllegalArgumentException::class.java) {
            ValhallaRouteRequest(origin, destination, ValhallaCosting.MOTORCYCLE, units = "furlongs")
        }
    }

    @Test
    fun motorcycleOptionsSerialiseUnderCosting() {
        val options = MotorcycleCostingOptions(
            useHighways = 0.2,
            useTolls = 0.1,
            useTrails = 0.4,
            useTracks = 0.6,
            excludeUnpaved = true,
            topSpeedKmh = 110,
        )
        val json = ValhallaRouteRequest(origin, destination, ValhallaCosting.MOTORCYCLE, costingOptions = options).toJsonObject()
        val moto = json.getValue("costing_options").jsonObject.getValue("motorcycle").jsonObject
        assertEquals(0.2, moto.at("use_highways").double, 0.0)
        assertEquals(0.1, moto.at("use_tolls").double, 0.0)
        assertEquals(0.4, moto.at("use_trails").double, 0.0)
        assertEquals(0.6, moto.at("use_tracks").double, 0.0)
        assertTrue(moto.at("exclude_unpaved").boolean)
        assertEquals(110, moto.at("top_speed").int)
        assertEquals(setOf("use_highways", "use_tolls", "use_trails", "use_tracks", "exclude_unpaved", "top_speed"), moto.keys)
    }

    @Test
    fun emptyOptionsAreLeftOut() {
        val json = ValhallaRouteRequest(origin, destination, ValhallaCosting.MOTORCYCLE, costingOptions = MotorcycleCostingOptions()).toJsonObject()
        assertFalse("costing_options" in json)
    }

    @Test
    fun rideStylesMapToMotorcyclePreferences() {
        val fastest = MotorcycleCostingOptions.forStyle(RideStyle.FASTEST).toJson()
        assertEquals(1.0, fastest.at("use_highways").double, 0.0)
        assertEquals(1.0, fastest.at("use_tolls").double, 0.0)

        assertTrue(MotorcycleCostingOptions.forStyle(RideStyle.BALANCED).toJson().isEmpty())

        val curvy = MotorcycleCostingOptions.forStyle(RideStyle.CURVY).toJson()
        assertEquals(0.0, curvy.at("use_highways").double, 0.0)
        assertEquals(0.2, curvy.at("use_tolls").double, 0.0)
        assertEquals(0.3, curvy.at("use_trails").double, 0.0)
        assertTrue(curvy.at("exclude_unpaved").boolean)
    }

    @Test
    fun bicycleOptionsSerialiseUnderCosting() {
        val options = BicycleCostingOptions(
            bicycleType = BicycleType.MOUNTAIN,
            cyclingSpeedKmh = 18.5,
            useRoads = 0.3,
            useHills = 0.7,
            avoidBadSurfaces = 0.9,
            useFerry = 0.0,
            useLivingStreets = 0.5,
            shortest = false,
        )
        val json = ValhallaRouteRequest(origin, destination, ValhallaCosting.BICYCLE, costingOptions = options).toJsonObject()
        assertEquals("bicycle", json.at("costing").content)
        val bike = json.getValue("costing_options").jsonObject.getValue("bicycle").jsonObject
        assertEquals("mountain", bike.at("bicycle_type").content)
        assertEquals(18.5, bike.at("cycling_speed").double, 0.0)
        assertEquals(0.3, bike.at("use_roads").double, 0.0)
        assertEquals(0.7, bike.at("use_hills").double, 0.0)
        assertEquals(0.9, bike.at("avoid_bad_surfaces").double, 0.0)
        assertEquals(0.0, bike.at("use_ferry").double, 0.0)
        assertEquals(0.5, bike.at("use_living_streets").double, 0.0)
        assertFalse(bike.at("shortest").boolean)
        assertNull(json["costing_options"]!!.jsonObject["motorcycle"])
    }

    @Test
    fun requestRejectsOptionsForAnotherCosting() {
        assertThrows(IllegalArgumentException::class.java) {
            ValhallaRouteRequest(origin, destination, ValhallaCosting.BICYCLE, costingOptions = MotorcycleCostingOptions(useHighways = 0.5))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ValhallaRouteRequest(origin, destination, ValhallaCosting.MOTORCYCLE, costingOptions = BicycleCostingOptions(useHills = 0.5))
        }
    }

    @Test
    fun optionsRejectOutOfRangeValues() {
        assertThrows(IllegalArgumentException::class.java) { MotorcycleCostingOptions(useHighways = 1.1) }
        assertThrows(IllegalArgumentException::class.java) { MotorcycleCostingOptions(useTolls = -0.1) }
        assertThrows(IllegalArgumentException::class.java) { MotorcycleCostingOptions(useTrails = 2.0) }
        assertThrows(IllegalArgumentException::class.java) { MotorcycleCostingOptions(useTracks = -1.0) }
        assertThrows(IllegalArgumentException::class.java) { MotorcycleCostingOptions(topSpeedKmh = 9) }
        assertThrows(IllegalArgumentException::class.java) { MotorcycleCostingOptions(topSpeedKmh = 253) }
        assertThrows(IllegalArgumentException::class.java) { BicycleCostingOptions(useRoads = 1.5) }
        assertThrows(IllegalArgumentException::class.java) { BicycleCostingOptions(useHills = -0.5) }
        assertThrows(IllegalArgumentException::class.java) { BicycleCostingOptions(avoidBadSurfaces = 1.01) }
        assertThrows(IllegalArgumentException::class.java) { BicycleCostingOptions(cyclingSpeedKmh = 4.9) }
        assertThrows(IllegalArgumentException::class.java) { BicycleCostingOptions(cyclingSpeedKmh = 60.1) }
        assertThrows(IllegalArgumentException::class.java) { LatLon(91.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { LatLon(0.0, -181.0) }
    }
}
