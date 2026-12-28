package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.data.settings.defaultUnitSystemForLocale
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.joinLegs
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.navigation.resumedAt
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

class ValhallaAndPersistenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun buildsMotorcycleAndBicycleValhallaRequests() {
        val origin = GeoPoint(13.0580, 80.2540)
        val dest = GeoPoint(13.0604, 80.2580)

        val motoJson = ValhallaRouteCodec.buildRequestJson(origin, dest, RiderProfile.MOTORCYCLE)
        val bikeJson = ValhallaRouteCodec.buildRequestJson(origin, dest, RiderProfile.BICYCLE)

        assertTrue(motoJson.contains("\"costing\":\"motorcycle\""))
        assertTrue(bikeJson.contains("\"costing\":\"bicycle\""))
        assertTrue(motoJson.contains("13.058"))
        assertTrue(motoJson.contains("80.258"))
        assertTrue(!motoJson.contains("heading"))
        // Only the origin carries the rider's course, normalised to Valhalla's 0-359 range.
        val headed = ValhallaRouteCodec.buildRequestJson(origin, dest, RiderProfile.MOTORCYCLE, originHeadingDegrees = -90.4)
        assertEquals(1, Regex("\"heading\":270\\b").findAll(headed).count())
    }

    @Test
    fun decodesPolyline6AndParsesValhallaResponse() {
        val encoded = encodePolyline6(
            listOf(
                GeoPoint(13.058000, 80.254000),
                GeoPoint(13.060400, 80.254000),
                GeoPoint(13.060400, 80.258000),
            )
        )
        val decoded = ValhallaRouteCodec.decodePolyline6(encoded)
        assertEquals(3, decoded.size)
        assertEquals(13.058, decoded[0].latitude, 1e-5)
        assertEquals(80.258, decoded[2].longitude, 1e-5)

        val escapedShape = encoded.replace("\\", "\\\\")
        val responseJson = """
            {
              "trip": {
                "summary": { "length": 0.72, "time": 95.0 },
                "legs": [
                  {
                    "shape": "$escapedShape",
                    "maneuvers": [
                      { "type": 1, "street_names": ["Anna Salai"], "length": 0.27, "begin_shape_index": 0 },
                      { "type": 10, "street_names": ["Kamarajar Salai"], "length": 0.40, "begin_shape_index": 1 },
                      { "type": 16, "instruction": "Bear left.", "length": 0.05, "begin_shape_index": 1 },
                      { "type": 4, "instruction": "Arrive at Marina Beach", "length": 0.0, "begin_shape_index": 2 }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val route = ValhallaRouteCodec.parseValhallaResponse(
            rawJson = responseJson,
            destinationLabel = "Marina Beach",
            profile = RiderProfile.MOTORCYCLE,
            routeId = "r-chennai",
        )
        assertEquals(720, route.totalDistanceMeters)
        assertEquals(4, route.maneuvers.size)
        assertEquals(ManeuverType.DEPART, route.maneuvers[0].maneuverType)
        assertEquals(ManeuverType.TURN_RIGHT, route.maneuvers[1].maneuverType)
        assertEquals("Kamarajar Salai", route.maneuvers[1].roadName)
        // An unnamed road must not borrow the server's sentence, which read as "Bear left onto Bear left".
        assertEquals("", route.maneuvers[2].roadName)
        assertEquals(ManeuverType.ARRIVE, route.maneuvers[3].maneuverType)
        assertEquals("Marina Beach", route.maneuvers[3].roadName)
    }

    @Test
    fun aTripWithAStopIsAskedForAndReadAsTwoLegs() {
        val stop = RouteStop(GeoPoint(13.0604, 80.2540), "Tea Stall")
        val request = ValhallaRouteCodec.buildRequestJson(
            GeoPoint(13.0580, 80.2540), GeoPoint(13.0604, 80.2580), RiderProfile.BICYCLE, stops = listOf(stop),
        )
        val latitudes = Json.parseToJsonElement(request).jsonObject.getValue("locations").jsonArray.map { it.jsonObject.getValue("lat").jsonPrimitive.double }
        assertEquals(listOf(13.0580, 13.0604, 13.0604), latitudes)

        fun leg(shape: String, road: String, km: Double) = """
            { "shape": ${JsonPrimitive(shape)}, "maneuvers": [
              { "type": 1, "street_names": ["$road"], "length": $km, "begin_shape_index": 0 },
              { "type": 4, "length": 0.0, "begin_shape_index": 1 } ] }
        """
        val north = encodePolyline6(listOf(GeoPoint(13.0580, 80.2540), stop.point))
        val east = encodePolyline6(listOf(stop.point, GeoPoint(13.0604, 80.2580)))
        val answer = """{ "trip": { "summary": { "length": 0.7, "time": 90 }, "legs": [${leg(north, "Anna Salai", 0.27)}, ${leg(east, "Beach Road", 0.43)}] } }"""
        val route = ValhallaRouteCodec.parseValhallaResponse(answer, "Marina Beach", RiderProfile.BICYCLE, stops = listOf(stop))
        assertEquals(3, route.geometry.size)
        assertEquals(700, route.totalDistanceMeters)
        assertEquals(listOf("Anna Salai" to 0, "Tea Stall" to 270, "Marina Beach" to 700), route.maneuvers.map { it.roadName to it.distanceFromStartMeters })
        assertEquals(listOf(stop), route.stops)
        assertThrows(IllegalArgumentException::class.java) { ValhallaRouteCodec.parseValhallaResponse(answer, "Marina Beach", RiderProfile.BICYCLE) }

        val file = File(tempFolder.root, "active_route.json")
        val store = ActiveRouteStore(file)
        store.save(PersistedActiveRoute.from("ride", 1, route))
        assertEquals(listOf(stop), store.load()!!.toNavigationRoute().stops)
        // Rides saved by an older RideHud have no stops.
        file.writeText(file.readText().replace(Regex(",\"stops\":\\[.*?\\]"), ""))
        assertEquals(emptyList<RouteStop>(), store.load()!!.toNavigationRoute().stops)
    }

    @Test
    fun mergesKeepTheirSide() {
        assertEquals(ManeuverType.MERGE to ManeuverModifier.STRAIGHT, ValhallaRouteCodec.mapValhallaManeuverType(25))
        assertEquals(ManeuverType.MERGE to ManeuverModifier.SLIGHT_RIGHT, ValhallaRouteCodec.mapValhallaManeuverType(37))
        assertEquals(ManeuverType.MERGE to ManeuverModifier.SLIGHT_LEFT, ValhallaRouteCodec.mapValhallaManeuverType(38))
    }

    @Test
    fun recoveredRoutesRetainPresetAndLegacySnapshotsUseBalanced() {
        val file = File(tempFolder.root, "active_route.json")
        val store = ActiveRouteStore(file)
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE).copy(rideStyle = RideStyle.SCENIC)
        store.save(PersistedActiveRoute.from("ride", 1, route))
        assertEquals(RideStyle.SCENIC, store.load()!!.toNavigationRoute().rideStyle)
        file.writeText(file.readText().replace(",\"rideStyle\":\"SCENIC\"", ""))
        assertEquals(RideStyle.BALANCED, store.load()!!.toNavigationRoute().rideStyle)
    }

    @Test
    fun aSavedRouteKeepsWhereItWasPlannedAndAnOldOneCountsAsOnline() {
        val file = File(tempFolder.root, "active_route.json")
        val store = ActiveRouteStore(file)
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        assertEquals("nobody said where this one is from", RouteSource.ONLINE, route.source)
        for (source in RouteSource.entries) {
            store.save(PersistedActiveRoute.from("ride", 1, route.copy(source = source)))
            assertEquals(source, store.load()!!.toNavigationRoute().source)
        }
        val saved = file.readText()
        for (other in listOf("", ",\"source\":\"SATELLITE\"")) {
            file.writeText(saved.replace(",\"source\":\"PHONE\"", other))
            assertTrue(file.readText() != saved)
            assertEquals(RouteSource.ONLINE, store.load()!!.toNavigationRoute().source)
        }
    }

    @Test
    fun aTripIsFromThePhoneOnlyWhenEveryLegIs() {
        val leg = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        val stop = RouteStop(leg.geometry.last(), "Tea Stall")
        fun joined(vararg sources: RouteSource) = joinLegs(sources.map { leg.copy(source = it) }, List(sources.size - 1) { stop }).source
        assertEquals(RouteSource.PHONE, joined(RouteSource.PHONE, RouteSource.PHONE))
        assertEquals(RouteSource.PHONE_BASIC, joined(RouteSource.PHONE, RouteSource.PHONE_BASIC, RouteSource.PHONE))
        assertEquals(RouteSource.ONLINE, joined(RouteSource.ONLINE, RouteSource.PHONE, RouteSource.PHONE))
        assertEquals(RouteSource.ONLINE, joined(RouteSource.PHONE, RouteSource.PHONE_BASIC, RouteSource.ONLINE))
        assertEquals(RouteSource.PHONE, joined(RouteSource.PHONE))
    }

    @Test
    fun activeRouteStorePersistsRestoresAndClears() {
        val store = ActiveRouteStore(File(tempFolder.root, "active_route.json"))
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.BICYCLE)

        store.save(PersistedActiveRoute.from("sid-1", routeRevision = 2, route = route, savedAtEpochMs = 1_000L))
        val restored = store.load()!!
        assertEquals("sid-1", restored.sessionId)
        assertEquals(2, restored.routeRevision)
        assertEquals(RiderProfile.BICYCLE, restored.riderProfile)
        assertEquals(route.maneuvers.size, restored.toNavigationRoute().maneuvers.size)

        store.clear()
        assertNull(store.load())
    }

    @Test
    fun theWayOfAGroupRideIsReplacedOnlyByAWholeOne() {
        val store = ActiveRouteStore(File(tempFolder.root, "active_route.json"))
        val part = File(tempFolder.root, "active_route.json.group.part")
        val way = SavedGroupWay("group-1", alongMeters = 1_000.0, passed = setOf(7), hasRiddenHalf = true)
        store.saveGroupWay(way)
        assertEquals(way, store.loadGroupWay("group-1"))
        assertFalse(part.exists())
        // As if the app had been stopped while it was writing.
        assertTrue(part.mkdir())
        store.saveGroupWay(way.copy(alongMeters = 2_000.0))
        assertEquals("the old one is still whole", way, store.loadGroupWay("group-1"))
        part.delete()
        part.writeText("{\"groupRo")
        store.clear()
        assertEquals("nothing is left", emptyList<String>(), tempFolder.root.list().orEmpty().toList())
    }

    // The app can be stopped at any moment, and then the old route must still be there.
    @Test
    fun theGoodRouteIsNeverDeletedForTheNextOne() {
        val file = object : File(tempFolder.root, "active_route.json") {
            override fun delete(): Boolean = throw AssertionError("the only whole file")
        }
        val store = ActiveRouteStore(file)
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.BICYCLE)
        for (revision in 1..2) {
            store.save(PersistedActiveRoute.from("s", revision, route))
            assertEquals(revision, store.load()?.routeRevision)
        }
        assertEquals(listOf("active_route.json"), tempFolder.root.list().orEmpty().toList())
    }

    @Test
    fun anOddFileOfAGroupRideIsNoFile() {
        val store = ActiveRouteStore(File(tempFolder.root, "active_route.json"))
        val file = File(tempFolder.root, "active_route.json.group")
        for (text in listOf("", "{\"groupRouteId\":\"group-1\",\"along", "[]")) {
            file.writeText(text)
            assertNull(text, store.loadGroupWay("group-1"))
        }
        file.writeText("{\"groupRouteId\":\"group-1\"}")
        assertEquals(SavedGroupWay("group-1"), store.loadGroupWay("group-1"))
    }

    // As it was written before there were regroup stops.
    @Test
    fun aRouteSavedBeforeRegroupStopsLoads() {
        val file = File(tempFolder.root, "active_route.json")
        file.writeText(
            """{"sessionId":"s","routeRevision":3,"routeId":"group-1","destinationLabel":"End","riderProfile":"BICYCLE","totalDistanceMeters":100,
            "geometry":[{"lat":13.0,"lon":80.0},{"lat":13.001,"lon":80.0}],"maneuvers":[{"maneuverId":"m","maneuverType":"ARRIVE","maneuverModifier":"NONE","roadName":"End","location":{"lat":13.001,"lon":80.0},"distanceFromStartMeters":100}],
            "savedAtEpochMs":1,"rideStyle":"BALANCED","fallbackFrom":null,"useLiveGps":true,"stops":[],"avoidHighways":false,"avoidTolls":false,"avoidFerries":false,"source":"PHONE","groupRouteId":"group-1"}""",
        )
        val route = checkNotNull(ActiveRouteStore(file).load()).toNavigationRoute()
        assertEquals("group-1", route.groupRouteId)
        assertEquals(listOf(null, emptyList<Int>(), null, null), listOf(route.noArrivalBeforeMeters, route.holdsAtStops, route.leftLineAtMeters, route.resumesAtMeters))
        assertEquals("and it has no way of a group beside it", route, route.resumedAt(ActiveRouteStore(file).loadGroupWay("group-1")))
    }

    @Test
    fun endingARideKeepsTheRouteOfTheRideThatReplacedIt() {
        val store = ActiveRouteStore(File(tempFolder.root, "active_route.json"))
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.BICYCLE)
        store.save(PersistedActiveRoute.from("new-ride", 1, route))
        store.clearSession("old-ride")
        assertEquals("new-ride", store.load()?.sessionId)
        store.clearSession("new-ride")
        assertNull(store.load())
        store.save(PersistedActiveRoute.from("any", 1, route))
        store.clearSession(null)
        assertNull(store.load())
    }

    @Test
    fun resumeRemembersWhetherTheRideUsedLiveGps() {
        val file = File(tempFolder.root, "active_route.json")
        val store = ActiveRouteStore(file)
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.BICYCLE)
        for (live in listOf(true, false)) {
            store.save(PersistedActiveRoute.from("sid-1", 1, route, useLiveGps = live))
            assertEquals(live, store.load()!!.useLiveGps)
        }
        // Snapshots from older versions lack the field and were most likely real rides.
        file.writeText(file.readText().replace(Regex(",\"useLiveGps\":false"), ""))
        assertTrue(store.load()!!.useLiveGps)
    }

    @Test
    fun unitSystemDefaultsFromLocale() {
        assertEquals(UnitSystem.IMPERIAL, defaultUnitSystemForLocale(Locale.US))
        assertEquals(UnitSystem.METRIC, defaultUnitSystemForLocale(Locale.GERMANY))
        assertEquals(UnitSystem.METRIC, defaultUnitSystemForLocale(Locale.Builder().setLanguage("en").setRegion("IN").build()))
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

    @Test
    fun roadsToAvoidReachTheServerAndSurviveARestart() {
        fun ask(profile: RiderProfile, avoid: RouteAvoid) =
            ValhallaRouteCodec.buildRequestJson(GeoPoint(13.0, 80.2), GeoPoint(13.1, 80.3), profile, avoid = avoid)
        val all = RouteAvoid(highways = true, tolls = true, ferries = true)
        val motorcycle = ask(RiderProfile.MOTORCYCLE, all)
        for (option in listOf("use_highways", "use_tolls", "use_ferry")) assertTrue(motorcycle, motorcycle.contains("\"$option\":0.0"))
        val bicycle = ask(RiderProfile.BICYCLE, all)
        assertTrue(bicycle, bicycle.contains("\"use_ferry\":0.0") && !bicycle.contains("use_tolls"))
        assertEquals(ValhallaRouteCodec.buildRequestJson(GeoPoint(13.0, 80.2), GeoPoint(13.1, 80.3), RiderProfile.MOTORCYCLE), ask(RiderProfile.MOTORCYCLE, RouteAvoid()))

        val store = ActiveRouteStore(File(tempFolder.root, "avoid.json"))
        store.save(PersistedActiveRoute.from("ride", 1, ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE).copy(avoid = all)))
        assertEquals(all, store.load()!!.toNavigationRoute().avoid)
    }
}
