package net.techbuz.ridehud.data.group

import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.LocationProvider
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.joinLegs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Random
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class RoutePackageTest {
    private val meetingPoint = RouteStop(GeoPoint(13.0, 80.2), "Hill Cafe")

    // A winding road with about 28 points per km, as Valhalla draws hill roads, and a turn every 1.5 km.
    private fun windingLeg(from: GeoPoint, bearing: Double, km: Int, label: String): NavigationRoute {
        val points = arrayListOf(from)
        val turns = arrayListOf(RouteManeuver("v-1", ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Road 0", from, 0))
        var ridden = 0.0
        for (i in 1..km * 28) {
            val course = bearing + 0.9 * sin(i / 9.0) + 0.4 * sin(i * 1.7)
            val last = points.last()
            points += GeoPoint(last.latitude + 0.00032 * cos(course), last.longitude + 0.00032 * sin(course))
            ridden += ReplayNavigationEngine.haversineMeters(last, points.last())
            if (i % 42 == 0 && i < km * 28 - 5) {
                val left = i % 84 == 0
                turns += RouteManeuver(
                    "v-${turns.size + 1}", if (left) ManeuverType.TURN_LEFT else ManeuverType.TURN_RIGHT, if (left) ManeuverModifier.LEFT else ManeuverModifier.RIGHT,
                    if (i % 5 == 0) "" else "Road $i", points.last(), ridden.toInt(),
                )
            }
        }
        turns += RouteManeuver("v-${turns.size + 1}", ManeuverType.ARRIVE, ManeuverModifier.NONE, label, points.last(), ridden.toInt())
        return NavigationRoute("original", label, RiderProfile.MOTORCYCLE, ridden.toInt(), points, turns, source = RouteSource.PHONE)
    }

    private fun windingRoute(km: Int, stops: Int): NavigationRoute {
        val legs = ArrayList<NavigationRoute>()
        for (i in 0..stops) legs += windingLeg(legs.lastOrNull()?.geometry?.last() ?: meetingPoint.point, i * 0.5, km / (stops + 1), "Place $i")
        return joinLegs(legs, legs.dropLast(1).map { RouteStop(it.geometry.last(), it.destinationLabel) })
    }

    // Out along a road, a stop at its end, back over the same points, then around a block that crosses the way out.
    private fun outAndBack(): NavigationRoute {
        val out = List(60) { GeoPoint(13.0 + it * 0.0003, 80.2) }
        val back = out.reversed()
        val loop = listOf(back.last(), GeoPoint(13.0, 80.21), GeoPoint(13.009, 80.21), GeoPoint(13.009, 80.19))
        fun leg(points: List<GeoPoint>, label: String, vararg turns: Pair<Int, ManeuverType>): NavigationRoute {
            val along = points.runningFoldIndexed(0.0) { i, sum, point -> if (i == 0) 0.0 else sum + ReplayNavigationEngine.haversineMeters(points[i - 1], point) }.drop(1)
            val maneuvers = (listOf(0 to ManeuverType.DEPART) + turns + (points.lastIndex to ManeuverType.ARRIVE)).mapIndexed { i, (at, type) ->
                RouteManeuver("m$i", type, ManeuverModifier.LEFT, if (type == ManeuverType.ARRIVE) label else "$label road $i", points[at], along[at].toInt())
            }
            return NavigationRoute("original", label, RiderProfile.MOTORCYCLE, along.last().toInt(), points, maneuvers, source = RouteSource.PHONE_BASIC)
        }
        val legs = listOf(
            leg(out, "Viewpoint", 30 to ManeuverType.FORK),
            leg(back, "Temple", 20 to ManeuverType.TURN_LEFT),
            leg(loop, "Hotel", 1 to ManeuverType.TURN_LEFT, 2 to ManeuverType.TURN_LEFT),
        )
        return joinLegs(legs, listOf(RouteStop(out.last(), "Viewpoint"), RouteStop(out.first(), "Temple")))
    }

    private fun pack(route: NavigationRoute, meetingPoint: RouteStop = this.meetingPoint, revision: Int = 0) =
        RoutePackage.encode(SharedRoutePlan.Planned(route, meetingPoint), revision)

    private fun ready(route: NavigationRoute) = pack(route) as PackedRoute.Ready

    // Runs on this thread, so the engine has answered each fix before the next one.
    private fun ride(route: NavigationRoute, fixes: List<LocationFix>): List<NavigationProgress> {
        val seen = ArrayList<NavigationProgress>()
        lateinit var engine: ReplayNavigationEngine
        val gps = object : LocationProvider {
            override suspend fun lastKnownLocation(): LocationFix? = null

            override fun locationUpdates(intervalMs: Long): Flow<LocationFix> = flow {
                for (fix in fixes) {
                    emit(fix)
                    seen += engine.progress.value
                }
            }
        }
        engine = ReplayNavigationEngine(gps, CoroutineScope(Dispatchers.Unconfined), epochSecondsProvider = { 0L })
        engine.startNavigation(route)
        return seen
    }

    @Test
    fun aDecodedRouteGivesTheSameTurnsAsTheOriginal() {
        for (original in listOf(windingRoute(40, 3), outAndBack())) {
            val shared = ready(original).shared
            assertEquals(original.maneuvers.map { it.maneuverType to it.roadName }, shared.route.maneuvers.map { it.maneuverType to it.roadName })
            // Beside the line, and off it for a while in the middle.
            val fixes = ReplayNavigationEngine.fixesAlongRoute(original).mapIndexed { i, fix ->
                fix.copy(point = GeoPoint(fix.point.latitude, fix.point.longitude + if (i in 100..110) 0.002 else 0.00005))
            }
            val before = ride(original, fixes)
            val after = ride(shared.route, fixes)
            assertEquals(fixes.size, after.size)
            assertTrue(before.any { it.isOffRoute } && before.map { it.maneuverId }.distinct().size >= original.maneuvers.size - 1)
            val turnOf = { route: NavigationRoute, progress: NavigationProgress -> route.maneuvers.indexOfFirst { it.maneuverId == progress.maneuverId } }
            for ((a, b) in before.zip(after)) {
                assertEquals(turnOf(original, a), turnOf(shared.route, b))
                assertEquals(listOf(a.state, a.maneuverType, a.maneuverModifier, a.roadName), listOf(b.state, b.maneuverType, b.maneuverModifier, b.roadName))
                assertEquals(a.remainingStops.map { it.label }, b.remainingStops.map { it.label })
                assertEquals(a.distanceToManeuverMeters!!.toDouble(), b.distanceToManeuverMeters!!.toDouble(), 2.0)
                assertEquals(a.remainingDistanceMeters!!.toDouble(), b.remainingDistanceMeters!!.toDouble(), 5.0)
            }
        }
    }

    @Test
    fun aLongRideWithStopsFitsEasily() {
        val route = windingRoute(300, 5)
        val packed = ready(route)
        assertTrue(route.totalDistanceMeters > 280_000)
        assertTrue(packed.bytes.size < RideServerLimits.ROUTE_BYTES / 8)
        val rideId = RideId.random()
        val sealed = checkNotNull(SealedRoute.seal(rideId, packed.bytes))
        assertArrayEquals(packed.bytes, SealedRoute.open(rideId, sealed.key, sealed.bytes))

        val shared = (RoutePackage.decode(packed.bytes) as OpenedRoute.Opened).shared
        assertEquals(packed.shared, shared)
        assertEquals(route.geometry.size, shared.route.geometry.size)
        for ((a, b) in route.geometry.zip(shared.route.geometry)) assertTrue(abs(a.latitude - b.latitude) < 6e-7 && abs(a.longitude - b.longitude) < 6e-7)
        assertEquals(RiderProfile.MOTORCYCLE, shared.route.riderProfile)
        assertEquals("Hill Cafe" to shared.route.geometry.first(), shared.meetingPoint.label to shared.meetingPoint.point)
        assertEquals("Place 5", shared.route.destinationLabel)
        assertEquals(route.stops.map { it.label }, shared.regroupStops.map { it.place.label })
        assertEquals(shared.route.stops, shared.regroupStops.map { it.place })
        val line = RouteLine(shared.route.geometry)
        for (stop in shared.regroupStops) assertTrue(ReplayNavigationEngine.haversineMeters(line.pointAt(stop.alongMeters), stop.place.point) < 0.01)
        assertTrue(shared.regroupStops.zipWithNext().all { (a, b) -> a.alongMeters < b.alongMeters })
    }

    @Test
    fun anotherPhonesRouteIsNotOneToShareAgain() {
        assertEquals(RouteSource.ONLINE, ready(outAndBack()).shared.route.source)
    }

    @Test
    fun onlineRoutesAreNotPacked() {
        assertEquals(PackedRoute.PlannedOnline, pack(outAndBack().copy(source = RouteSource.ONLINE)))
        // Nobody set where the fixture was planned.
        assertEquals(PackedRoute.PlannedOnline, pack(ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)))
    }

    @Test
    fun routesThatAreTooLongAreRefused() {
        val route = outAndBack()
        // Points without any pattern do not pack well. This line is under 10,000 km and 2 MB.
        val random = Random(7)
        var last = GeoPoint(13.0, 80.0)
        val noisy = List(200_000) { last.also { last = GeoPoint(it.latitude + (random.nextInt(800) - 400) / 1e6, it.longitude + (random.nextInt(800) - 400) / 1e6) } }
        assertTrue(RouteLine(noisy).lengthMeters < 9_000_000)
        assertEquals(PackedRoute.TooLong, pack(route.copy(geometry = noisy)))
        assertEquals(PackedRoute.TooLong, pack(route.copy(geometry = List(300_000) { GeoPoint(13.0 + it / 1e6, 80.0) })))
        assertEquals(PackedRoute.TooLong, pack(route.copy(maneuvers = List(2_001) { route.maneuvers[1] } + route.maneuvers)))
        assertEquals(PackedRoute.TooLong, pack(route.copy(geometry = List(600) { GeoPoint(if (it % 2 == 0) 0.0 else 80.0, 0.0) })))
    }

    @Test
    fun routesThatCannotBeNavigatedAreRefused() {
        val route = outAndBack()
        val bad = listOf(Double.NaN, Double.POSITIVE_INFINITY, 90.1).map { GeoPoint(it, 80.0) } + listOf(Double.NaN, Double.NEGATIVE_INFINITY, -180.1).map { GeoPoint(13.0, it) }
        for (point in bad) assertEquals(PackedRoute.Invalid, pack(route.copy(geometry = route.geometry + point)))
        assertEquals(PackedRoute.Invalid, pack(route.copy(geometry = route.geometry.take(1))))
        assertEquals(PackedRoute.Invalid, pack(route.copy(geometry = List(3) { route.geometry[0] })))
        assertEquals(PackedRoute.Invalid, pack(route.copy(maneuvers = emptyList())))
        assertEquals(PackedRoute.Invalid, pack(route.copy(maneuvers = route.maneuvers.dropLast(1))))
        assertEquals(PackedRoute.Invalid, pack(route.copy(stops = route.stops.take(1))))
        assertEquals(PackedRoute.Invalid, pack(route, revision = 0x10000))
        assertEquals(PackedRoute.Invalid, pack(windingRoute(20, 9)))
    }

    @Test
    fun namesAreCleanedAndCutBeforeTheyAreSent() {
        val wide = String(Character.toChars(0x1F3CD))
        val route = outAndBack().copy(destinationLabel = wide.repeat(70), stops = listOf(RouteStop(meetingPoint.point, "a\u202eb\n\u0000c"), RouteStop(meetingPoint.point, "\u200b")))
        val shared = (pack(route, meetingPoint.copy(label = "\ud83c")) as PackedRoute.Ready).shared
        assertEquals(wide.repeat(60), shared.route.destinationLabel)
        assertEquals(listOf("a b c", ""), shared.regroupStops.map { it.place.label })
        assertEquals("", shared.meetingPoint.label)
    }

    // The content of a small valid package, with one part changed.
    private fun content(
        points: List<Pair<Int, Int>> = listOf(13_000_000 to 80_000_000, 13_010_000 to 80_000_000),
        profile: Int = 1,
        count: Int = points.size,
        meetingPoint: ByteArray = "Cafe".toByteArray(),
        turns: List<Triple<Int, Int, Int>> = listOf(Triple(1, 2, 0), Triple(2, 1, 100_000)),
        turnCount: Int = turns.size,
        text: ByteArray = "Hills".toByteArray(),
        breakHash: Boolean = false,
    ): ByteArray {
        val line = ByteBuffer.allocate(points.size * 8)
        var last = 0 to 0
        for (point in points) {
            line.putInt(point.first - last.first).putInt(point.second - last.second)
            last = point
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(line.array())
        if (breakHash) hash[0] = (hash[0] + 1).toByte()
        val end = turns.map { (type, modifier, along) -> ByteBuffer.allocate(7 + text.size).put(type.toByte()).put(modifier.toByte()).putInt(along).put(text.size.toByte()).put(text).array() }
        return ByteBuffer.allocate(line.capacity() + end.sumOf { it.size } + 512).putShort(0).put(profile.toByte()).put(hash).putInt(count).put(line.array()).put(meetingPoint.size.toByte()).put(meetingPoint)
            .putShort(turnCount.toShort()).apply { end.forEach(::put) }.let { it.array().copyOf(it.position()) }
    }

    private fun packed(content: ByteArray, version: Int = 1): ByteArray =
        ByteArrayOutputStream().apply { write(version); DeflaterOutputStream(this).use { it.write(content) } }.toByteArray()

    private fun opens(content: ByteArray) = RoutePackage.decode(packed(content)) is OpenedRoute.Opened

    @Test
    fun aDamagedPackageIsRefused() {
        assertTrue(opens(content()))
        val arrival = Triple(2, 1, 100_000)
        val refused = mapOf(
            "hash" to content(breakHash = true),
            "profile" to content(profile = 3),
            "no points" to content(points = emptyList()),
            "one point" to content(points = listOf(13_000_000 to 80_000_000)),
            "no length" to content(points = List(2) { 13_000_000 to 80_000_000 }, turns = listOf(Triple(2, 1, 0))),
            "more points than bytes" to content(count = Int.MAX_VALUE),
            "negative points" to content(count = -1),
            "latitude" to content(points = listOf(89_999_000 to 80_000_000, 90_000_001 to 80_000_000)),
            "longitude" to content(points = listOf(13_000_000 to -179_999_000, 13_000_000 to -180_000_001)),
            // Would come back into the map if the sums could overflow.
            "overflow" to content(points = listOf(Int.MAX_VALUE to 0, Int.MIN_VALUE to 0, 13_000_000 to 80_000_000)),
            "too long a line" to content(points = List(600) { (if (it % 2 == 0) 0 else 80_000_000) to 0 }),
            "no turns" to content(turns = emptyList()),
            "too many turns" to content(turns = List(2_001) { Triple(3, 1, 0) } + arrival, text = ByteArray(0)),
            "fewer turns than said" to content(turnCount = 3),
            "turn type" to content(turns = listOf(Triple(15, 1, 0), arrival)),
            "turn modifier" to content(turns = listOf(Triple(1, 10, 0), arrival)),
            "no arrival" to content(turns = listOf(Triple(1, 2, 0))),
            "order" to content(turns = listOf(Triple(3, 1, 50_001), Triple(3, 1, 50_000), arrival)),
            "stop off the line" to content(turns = listOf(Triple(2, 1, 111_200), Triple(2, 1, 111_200))),
            "distance above 2^31" to content(turns = listOf(Triple(2, 1, -1))),
            "nine stops" to content(turns = List(10) { Triple(2, 1, it) }),
            "long name" to content(meetingPoint = "x".repeat(61).toByteArray()),
            "control character" to content(text = "a\nb".toByteArray()),
            "direction control" to content(text = "\u202eabc".toByteArray()),
            "invisible name" to content(meetingPoint = "\u200b".toByteArray()),
            "invalid UTF-8" to content(text = byteArrayOf('a'.code.toByte(), 0xC0.toByte(), 0x80.toByte())),
            "bytes after the end" to content() + 0,
        )
        assertEquals(emptySet<String>(), refused.filterValues(::opens).keys)
        val whole = content()
        for (size in whole.indices) assertFalse("cut at $size", opens(whole.copyOf(size)))
        // Eight stops, and turns at the same place, are fine.
        assertTrue(opens(content(turns = List(8) { Triple(2, 1, 5) } + arrival)))
        assertTrue(opens(content(text = ByteArray(0), meetingPoint = ByteArray(0))))
    }

    @Test
    fun theOutsideOfAPackageIsCheckedToo() {
        val good = packed(content())
        assertEquals(OpenedRoute.NewerVersion, RoutePackage.decode(packed(content(), version = 2)))
        assertEquals(OpenedRoute.NewerVersion, RoutePackage.decode(packed(content(), version = 255)))
        val damaged = listOf(ByteArray(0), byteArrayOf(1), packed(content(), version = 0), good + 0, byteArrayOf(1) + content(), ByteArray(RideServerLimits.ROUTE_BYTES + 1) { 1 }) +
            good.indices.drop(1).map { good.copyOf(it) }
        for (bytes in damaged) assertEquals(OpenedRoute.Damaged, RoutePackage.decode(bytes))
        // One changed byte must never throw, whatever it does.
        for (i in good.indices) RoutePackage.decode(good.copyOf().also { it[i] = (it[i] + 1).toByte() })
        val withDictionary = Deflater().run {
            setDictionary("abc".toByteArray())
            setInput(content())
            finish()
            ByteArray(4096).let { it.copyOf(deflate(it)) }.also { end() }
        }
        assertEquals(OpenedRoute.Damaged, RoutePackage.decode(byteArrayOf(1) + withDictionary))
    }

    @Test
    fun aSmallPackageThatUnpacksToAHugeOneIsRefusedEarly() {
        val zeros = ByteArray(1024 * 1024)
        val bomb = ByteArrayOutputStream().apply {
            write(1)
            DeflaterOutputStream(this).use { out ->
                out.write(content())
                repeat(400) { out.write(zeros) }
            }
        }.toByteArray()
        assertTrue(bomb.size < RideServerLimits.ROUTE_BYTES)
        val thread = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().threadId()
        val before = thread.getThreadAllocatedBytes(id)
        assertEquals(OpenedRoute.Damaged, RoutePackage.decode(bomb))
        assertTrue(thread.getThreadAllocatedBytes(id) - before < 32L * 1024 * 1024)
    }

    @Test
    fun nothingIsPrinted() {
        val packed = ready(outAndBack())
        val printed = listOf(packed, packed.shared, packed.shared.regroupStops, OpenedRoute.Opened(packed.shared), SharedRoutePlan.Planned(outAndBack(), meetingPoint)).joinToString()
        for (word in listOf("Temple", "Hotel", "Cafe", "13.", "80.")) assertFalse(printed, printed.contains(word))
    }

    @Test
    fun readsAndWritesTheSameBytesAsAnotherImplementation() {
        val vector = Json.parseToJsonElement(checkNotNull(javaClass.classLoader?.getResource("group-ride-route-package-v1.json")).readText()).jsonObject
        fun text(name: String) = vector.getValue(name).jsonPrimitive.content
        fun number(name: String) = vector.getValue(name).jsonPrimitive.int
        val turns = vector.getValue("turns").jsonArray.map { it.jsonObject }
        val shared = (RoutePackage.decode(checkNotNull(Base64Url.decode(text("package")))) as OpenedRoute.Opened).shared

        assertEquals(number("revision"), shared.revision)
        assertEquals(text("profile"), shared.route.riderProfile.name)
        assertEquals(text("lineHash"), Base64Url.encode(shared.lineHash.toByteArray()))
        assertEquals(text("meetingPoint"), shared.meetingPoint.label)
        assertEquals(vector.getValue("points").jsonArray.map { it.jsonArray }.map { (lat, lon) -> GeoPoint(lat.jsonPrimitive.int / 1e6, lon.jsonPrimitive.int / 1e6) }, shared.route.geometry)
        assertEquals(number("lengthCentimeters") / 100.0, RouteLine(shared.route.geometry).lengthMeters, 0.01)
        assertEquals(
            turns.map { listOf("type", "modifier", "text").map { name -> it.getValue(name).jsonPrimitive.content } },
            shared.route.maneuvers.map { listOf(it.maneuverType.name, it.maneuverModifier.name, it.roadName) },
        )
        val stop = turns.single { it !== turns.last() && it.getValue("type").jsonPrimitive.content == "ARRIVE" }
        assertEquals(stop.getValue("alongCentimeters").jsonPrimitive.int / 100.0, shared.regroupStops.single().alongMeters, 0.0)

        // Compressors differ between phones, so only the content has to be the same.
        val again = pack(shared.route.copy(source = RouteSource.PHONE), shared.meetingPoint, shared.revision) as PackedRoute.Ready
        val content = InflaterInputStream(again.bytes.inputStream(1, again.bytes.size - 1)).readBytes()
        assertArrayEquals(Base64Url.decode(text("content")), content)
    }
}
