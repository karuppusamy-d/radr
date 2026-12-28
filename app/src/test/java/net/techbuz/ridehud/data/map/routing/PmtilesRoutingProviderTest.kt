package net.techbuz.ridehud.data.map.routing

import net.techbuz.ridehud.data.group.PackedRoute
import net.techbuz.ridehud.data.group.RoutePackage
import net.techbuz.ridehud.data.group.SharedRoutePlan
import net.techbuz.ridehud.data.map.MvtTestLayer
import net.techbuz.ridehud.data.map.PmtilesTestWriter
import net.techbuz.ridehud.data.map.WebMercator
import net.techbuz.ridehud.data.map.mvtTile
import net.techbuz.ridehud.data.map.pmtiles.TileCoord
import net.techbuz.ridehud.data.map.search.PmtilesPlaceSearch
import net.techbuz.ridehud.data.navigation.RouteTracker
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs
import kotlin.math.floor

class PmtilesRoutingProviderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val west = TileCoord(15, floor(WebMercator.tileX(80.2000, 15)).toInt(), floor(WebMercator.tileY(13.0000, 15)).toInt())
    private val east = TileCoord(15, west.x + 1, west.y)

    private fun point(tile: TileCoord, px: Int, py: Int) = GeoPoint(
        latitude = WebMercator.lat(tile.y + py / 4096.0, tile.z),
        longitude = WebMercator.lon(tile.x + px / 4096.0, tile.z),
    )

    private val primary = mapOf("kind" to "major_road", "kind_detail" to "primary", "name" to "Long Road")
    private val residential = mapOf("kind" to "minor_road", "kind_detail" to "residential", "name" to "Cross Street")

    private fun archive(): File {
        // Each tile repeats the road into its 64-unit buffer, as planetiler does, so the router must clip and re-join it.
        val westRoads = MvtTestLayer("roads").apply { line(primary, 100 to 2048, 4160 to 2048) }
        val eastRoads = MvtTestLayer("roads").apply {
            line(primary, -64 to 2048, 4000 to 2048)
            line(residential, 2000 to 100, 2000 to 4000)
            line(mapOf("kind" to "rail", "kind_detail" to "rail"), 0 to 1000, 4096 to 1000)
        }
        val bounds = PmtilesTestWriter.tileBounds(west).let { w ->
            val e = PmtilesTestWriter.tileBounds(east)
            doubleArrayOf(w[0], w[1], e[2], e[3])
        }
        val file = tempFolder.newFile("roads.pmtiles")
        PmtilesTestWriter.write(
            file,
            listOf(PmtilesTestWriter.Run(west, mvtTile(westRoads)), PmtilesTestWriter.Run(east, mvtTile(eastRoads))),
            minZoom = 15,
            maxZoom = 15,
            bounds = bounds,
        )
        return file
    }

    @Test
    fun routesAcrossTheTileSeamAndTurnsAtAnUnnodedCrossing() = runBlocking {
        val file = archive()
        val provider = PmtilesRoutingProvider(regionFiles = { listOf(file) })
        val route = provider.computeRoute(point(west, 500, 2048), point(east, 2000, 500), "Goal", RiderProfile.MOTORCYCLE).getOrThrow()
        assertEquals(
            listOf(ManeuverType.DEPART, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE),
            route.maneuvers.map { it.maneuverType },
        )
        assertEquals("Cross Street", route.maneuvers[1].roadName)
        assertEquals("Long Road", route.maneuvers[0].roadName)
        // (4096 - 500) + 2000 east, then 1548 north, in z15 tile units of about 0.29 m.
        val expected = (3596 + 2000 + 1548) * WorldUnits.metersPerUnit(WorldUnits.y(13.0))
        assertEquals(expected, route.totalDistanceMeters.toDouble(), expected * 0.01)
        provider.close()
    }

    @Test
    fun onlyAMotorcycleLeavesTheHighwayBecauseABicycleHasNoSwitchForIt() = runBlocking {
        val roads = MvtTestLayer("roads").apply {
            line(mapOf("kind" to "major_road", "kind_detail" to "trunk", "name" to "Highway"), 100 to 2048, 4000 to 2048)
            line(primary, 100 to 2048, 100 to 1500, 4000 to 1500, 4000 to 2048)
        }
        val file = tempFolder.newFile("highway.pmtiles")
        PmtilesTestWriter.write(file, listOf(PmtilesTestWriter.Run(west, mvtTile(roads))), minZoom = 15, maxZoom = 15, bounds = PmtilesTestWriter.tileBounds(west))
        PmtilesRoutingProvider(regionFiles = { listOf(file) }).use { provider ->
            suspend fun meters(profile: RiderProfile, avoid: RouteAvoid) =
                provider.computeRoute(point(west, 150, 2048), point(west, 3950, 2048), "Goal", profile, avoid = avoid).getOrThrow().totalDistanceMeters
            val avoid = RouteAvoid(highways = true)
            assertTrue(meters(RiderProfile.MOTORCYCLE, avoid) > meters(RiderProfile.MOTORCYCLE, RouteAvoid()))
            assertEquals(meters(RiderProfile.BICYCLE, RouteAvoid()), meters(RiderProfile.BICYCLE, avoid))
        }
    }

    @Test
    fun aRouteFromTheTilesKeepsItsTurnsAsAGroupRoute() = runBlocking {
        val file = archive()
        val start = RouteStop(point(west, 500, 2048), "Gate")
        val stop = RouteStop(point(east, 2000, 500), "Tea Stall")
        val route = PmtilesRoutingProvider(regionFiles = { listOf(file) }).use {
            it.computeRoute(start.point, point(west, 1500, 2048), "Goal", RiderProfile.MOTORCYCLE, stops = listOf(stop)).getOrThrow()
        }
        val shared = (RoutePackage.encode(SharedRoutePlan.Planned(route, start)) as PackedRoute.Ready).shared
        fun places(from: NavigationRoute) = RouteTracker(from.geometry, 45.0).maneuverPositions(from.maneuvers)
        assertEquals(route.maneuvers.map { listOf(it.maneuverType, it.maneuverModifier, it.roadName) }, shared.route.maneuvers.map { listOf(it.maneuverType, it.maneuverModifier, it.roadName) })
        places(route).zip(places(shared.route)).forEach { (planned, packed) -> assertEquals(planned, packed, 0.5) }
        assertEquals("Tea Stall", shared.regroupStops.single().place.label)
    }

    @Test
    fun aStopSplitsTheTripIntoLegs() = runBlocking {
        val stop = RouteStop(point(east, 2000, 500), "Tea Stall")
        val file = archive()
        val route = PmtilesRoutingProvider(regionFiles = { listOf(file) }).use {
            it.computeRoute(point(west, 500, 2048), point(west, 1500, 2048), "Goal", RiderProfile.MOTORCYCLE, stops = listOf(stop)).getOrThrow()
        }
        assertEquals(listOf("Tea Stall", "Goal"), route.maneuvers.filter { it.maneuverType == ManeuverType.ARRIVE }.map { it.roadName })
        assertEquals(1, route.maneuvers.count { it.maneuverType == ManeuverType.DEPART })
        // The lock screen hides the last place only, so a stop's name must not stand in for a road without one.
        assertEquals(1, route.maneuvers.count { it.roadName == "Tea Stall" })
        assertEquals(listOf(stop), route.stops)
        assertEquals(RouteSource.PHONE_BASIC, route.source)
        // Out to the stop and back past the crossing: (3596 + 2000 + 1548) + (1548 + 2000 + 2596) tile units.
        val expected = (7144 + 6144) * WorldUnits.metersPerUnit(WorldUnits.y(13.0))
        assertEquals(expected, route.totalDistanceMeters.toDouble(), expected * 0.01)
    }

    private fun land() = MvtTestLayer("earth").apply {
        polygon(emptyMap(), listOf(-64 to -64, 4160 to -64, 4160 to 4160, -64 to 4160))
    }

    private fun region(name: String, vararg runs: PmtilesTestWriter.Run): File = tempFolder.newFile(name).also { file ->
        val boxes = runs.map { PmtilesTestWriter.tileBounds(it.coord) }
        PmtilesTestWriter.write(
            file,
            runs.toList(),
            minZoom = 14,
            maxZoom = 15,
            bounds = doubleArrayOf(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] }),
        )
    }

    // The z14 parent carries the land shape, as real packs do at every zoom.
    private fun parent(tile: TileCoord, vararg halves: List<Pair<Int, Int>>) =
        PmtilesTestWriter.Run(TileCoord(14, tile.x shr 1, tile.y shr 1), mvtTile(MvtTestLayer("earth").apply { halves.forEach { polygon(emptyMap(), it) } }))

    @Test
    fun aTripBetweenTwoRegionsUsesBothRoadMaps() = runBlocking {
        val start = if (west.x % 2 == 0) west else TileCoord(15, west.x + 1, west.y)
        val end = TileCoord(15, start.x + 1, start.y)
        val leftHalf = listOf(-64 to -64, 2048 to -64, 2048 to 4160, -64 to 4160)
        val rightHalf = listOf(2048 to -64, 4160 to -64, 4160 to 4160, 2048 to 4160)
        val first = region(
            "first.pmtiles",
            parent(start, leftHalf),
            PmtilesTestWriter.Run(start, mvtTile(land(), MvtTestLayer("roads").apply { line(primary, 100 to 2048, 4160 to 2048) })),
        )
        val second = region(
            "second.pmtiles",
            parent(end, rightHalf),
            PmtilesTestWriter.Run(
                end,
                mvtTile(
                    land(),
                    MvtTestLayer("roads").apply {
                        line(primary, -64 to 2048, 4000 to 2048)
                        line(residential, 2000 to 100, 2000 to 4000)
                    },
                ),
            ),
        )
        val provider = PmtilesRoutingProvider(regionFiles = { listOf(first, second) })
        val route = provider.computeRoute(point(start, 500, 2048), point(end, 2000, 500), "Goal", RiderProfile.MOTORCYCLE).getOrThrow()
        assertEquals(listOf("Long Road", "Cross Street"), route.maneuvers.take(2).map { it.roadName })
        val expected = (3596 + 2000 + 1548) * WorldUnits.metersPerUnit(WorldUnits.y(13.0))
        assertEquals(expected, route.totalDistanceMeters.toDouble(), expected * 0.01)
        provider.close()
        val alone = PmtilesRoutingProvider(regionFiles = { listOf(first) })
        assertTrue(alone.computeRoute(point(start, 500, 2048), point(end, 2000, 500), "Goal", RiderProfile.MOTORCYCLE).isFailure)
        alone.close()
    }

    // A 36 km main road over 15 tiles; the middle tile is drawn by the caller.
    private fun longRoad(middle: MvtTestLayer): Pair<File, List<TileCoord>> {
        val tiles = List(15) { TileCoord(14, west.x / 2 + it, west.y / 2) }
        val runs = tiles.mapIndexed { i, tile ->
            PmtilesTestWriter.Run(tile, mvtTile(if (i == 7) middle else MvtTestLayer("roads").apply { line(primary, -64 to 2048, 4160 to 2048) }))
        }
        val file = tempFolder.newFile()
        val first = PmtilesTestWriter.tileBounds(tiles.first())
        val last = PmtilesTestWriter.tileBounds(tiles.last())
        PmtilesTestWriter.write(file, runs, minZoom = 14, maxZoom = 14, bounds = doubleArrayOf(first[0], first[1], last[2], last[3]))
        return file to tiles
    }

    private fun passes(file: File, tiles: List<TileCoord>, from: Int, to: Int, y: Int): Boolean = runBlocking {
        val route = PmtilesRoutingProvider(regionFiles = { listOf(file) }).use {
            it.computeRoute(point(tiles[from], 1000, 2048), point(tiles[to], 3000, 2048), "Goal", RiderProfile.MOTORCYCLE).getOrThrow()
        }
        val latitude = point(tiles[7], 0, y).latitude
        route.geometry.any { abs(it.latitude - latitude) < 1e-5 }
    }

    @Test
    fun aLongTripReadsOnlyThroughRoadsAwayFromItsEnds() {
        val (file, tiles) = longRoad(
            MvtTestLayer("roads").apply {
                line(primary, -64 to 2048, 500 to 2048, 500 to 100, 3500 to 100, 3500 to 2048, 4160 to 2048)
                line(residential, 500 to 2048, 3500 to 2048)
            },
        )
        assertTrue(passes(file, tiles, 0, 14, y = 100))
        assertFalse("a short trip still knows the shortcut", passes(file, tiles, 5, 9, y = 100))
    }

    @Test
    fun aLongTripFallsBackToSmallRoadsWhenNothingElseConnects() {
        val (file, tiles) = longRoad(
            MvtTestLayer("roads").apply {
                line(primary, -64 to 2048, 500 to 2048)
                line(residential, 500 to 2048, 500 to 1000, 3500 to 1000, 3500 to 2048)
                line(primary, 3500 to 2048, 4160 to 2048)
            },
        )
        assertTrue(passes(file, tiles, 0, 14, y = 1000))
    }

    @Test
    fun turnBansAreReadFromTheMap() {
        val ring = MvtTestLayer("roads").apply {
            line(primary, 0 to 2048, 4096 to 2048)
            line(residential, 2048 to 100, 2048 to 2048)
            line(residential, 2048 to 100, 4000 to 100, 4000 to 2048)
        }
        val bans = MvtTestLayer("restrictions").apply {
            point(mapOf("kind" to "no", "from_bearing" to 90L, "to_bearing" to 0L), 2048, 2048)
        }
        fun meters(vararg layers: MvtTestLayer): Int = runBlocking {
            val file = tempFolder.newFile()
            PmtilesTestWriter.write(file, listOf(PmtilesTestWriter.Run(west, mvtTile(*layers))), minZoom = 15, maxZoom = 15, bounds = PmtilesTestWriter.tileBounds(west))
            PmtilesRoutingProvider(regionFiles = { listOf(file) }).use {
                it.computeRoute(point(west, 500, 2048), point(west, 2048, 1500), "Goal", RiderProfile.MOTORCYCLE).getOrThrow().totalDistanceMeters
            }
        }
        assertTrue(meters(ring, bans) > meters(ring) + 1000)
    }

    @Test
    fun pointsOutsideEveryRegionFailWithAReason() = runBlocking {
        val file = archive()
        val provider = PmtilesRoutingProvider(regionFiles = { listOf(file) })
        val result = provider.computeRoute(point(west, 500, 2048), GeoPoint(12.0, 79.0), "Far", RiderProfile.MOTORCYCLE)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("outside"))
        provider.close()
    }

    @Test
    fun placeSearchFindsSuburbsAndPoisOffline() = runBlocking {
        val z12 = TileCoord(12, west.x shr 3, west.y shr 3)
        val focus = point(west, 2048, 2048)
        val z14 = TileCoord(14, west.x shr 1, west.y shr 1)
        val places = MvtTestLayer("places").apply {
            point(mapOf("kind" to "neighbourhood", "kind_detail" to "suburb", "name" to "Guindy"), 1000, 1000)
            point(mapOf("kind" to "locality", "kind_detail" to "city", "name" to "Tambaram"), 3000, 3000)
            // Buffer copies of a neighbour's label must not show up twice.
            point(mapOf("kind" to "neighbourhood", "name" to "Guindy"), -20, 1000)
        }
        val pois = MvtTestLayer("pois").apply {
            point(mapOf("kind" to "industrial", "name" to "Guindy Industrial Estate"), 2000, 2000)
        }
        val file = tempFolder.newFile("places.pmtiles")
        val b12 = PmtilesTestWriter.tileBounds(z12)
        PmtilesTestWriter.write(
            file,
            listOf(PmtilesTestWriter.Run(z12, mvtTile(places)), PmtilesTestWriter.Run(z14, mvtTile(pois))),
            minZoom = 12,
            maxZoom = 14,
            bounds = b12,
        )
        val search = PmtilesPlaceSearch(regionFiles = { listOf(file) })
        val guindy = search.search("guin", focus).getOrThrow()
        assertEquals(listOf("Guindy", "Guindy Industrial Estate"), guindy.map { it.title })
        assertTrue(guindy[0].subtitle.startsWith("Suburb"))
        assertEquals("Tambaram", search.search("Tamb", focus).getOrThrow().single().title)
        assertTrue(search.search("Velachery", focus).getOrThrow().isEmpty())
        search.close()
    }
}
