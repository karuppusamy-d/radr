package net.techbuz.ridehud.data.map.routing

import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Synthetic road networks in world units (about 0.29 m each near Chennai); y grows southwards, as in tiles.
class OfflineRouterTest {

    private val baseX = WorldUnits.x(80.2)
    private val baseY = WorldUnits.y(13.0)

    private fun road(
        vararg points: Pair<Double, Double>,
        name: String? = null,
        roadClass: RoadClass = RoadClass.RESIDENTIAL,
        oneway: Int = 0,
        layered: Boolean = false,
    ) = RoadLine(
        xs = DoubleArray(points.size) { baseX + points[it].first },
        ys = DoubleArray(points.size) { baseY + points[it].second },
        roadClass = roadClass,
        name = name,
        oneway = oneway,
        layered = layered,
    )

    private fun route(
        lines: List<RoadLine>,
        from: Pair<Double, Double>,
        to: Pair<Double, Double>,
        profile: RiderProfile = RiderProfile.MOTORCYCLE,
        heading: Double? = null,
        restrictions: List<TurnRestriction> = emptyList(),
    ) =
        OfflineRouter(RoadGraphBuilder(lines).build(), restrictions).let { router ->
            router.route(baseX + from.first, baseY + from.second, baseX + to.first, baseY + to.second, profile, heading)
                ?.let { router.toNavigationRoute(it, "Goal", profile) }
        }

    @Test
    fun crossingWithoutSharedVertexBecomesATurn() {
        // Protomaps drops the collinear junction vertex, so neither road has a point at the crossing.
        val lines = listOf(
            road(0.0 to 0.0, 2000.0 to 0.0, name = "Alpha Road"),
            road(1000.0 to -1000.0, 1000.0 to 1000.0, name = "Beta Street"),
        )
        val route = route(lines, 100.0 to 0.0, 1000.0 to -900.0)
        assertNotNull(route)
        val types = route!!.maneuvers.map { it.maneuverType }
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE), types)
        val turn = route.maneuvers[1]
        assertEquals("Beta Street", turn.roadName)
        assertEquals(ManeuverModifier.LEFT, turn.maneuverModifier)
        // 900 units east then 900 north, at roughly 0.29 m per unit.
        assertEquals(1800 * WorldUnits.metersPerUnit(baseY), route.totalDistanceMeters.toDouble(), 5.0)
        assertTrue(route.maneuvers.zipWithNext().all { (a, b) -> a.distanceFromStartMeters <= b.distanceFromStartMeters })
    }

    private fun ban(x: Double, y: Double, from: Double, to: Double, only: Boolean = false, bicycle: Boolean = true) =
        TurnRestriction(baseX + x, baseY + y, only, from, to, bicycle = bicycle)

    // Blocks around a crossroads at (1000, 0), so a banned turn still has a way round.
    private val blocks = listOf(
        road(0.0 to 0.0, 2000.0 to 0.0, name = "Main"),
        road(1000.0 to 1000.0, 1000.0 to -1000.0, name = "Cross"),
        road(2000.0 to 0.0, 2000.0 to -1000.0, name = "East"),
        road(1000.0 to -1000.0, 2000.0 to -1000.0, name = "North"),
    )

    @Test
    fun aBannedTurnIsAvoided() {
        fun meters(profile: RiderProfile = RiderProfile.MOTORCYCLE, vararg bans: TurnRestriction) =
            route(blocks, 100.0 to 0.0, 1000.0 to -500.0, profile, restrictions = bans.toList())!!.totalDistanceMeters
        val direct = meters()
        // The map's point is a few metres off, and its bearings a few degrees.
        val noLeft = ban(1010.0, 5.0, from = 92.0, to = 4.0)
        assertTrue(meters(bans = arrayOf(noLeft)) > direct + 500)
        assertEquals("another turn at the same junction", direct, meters(bans = arrayOf(ban(1000.0, 0.0, from = 270.0, to = 0.0))))
        assertEquals("another junction", direct, meters(bans = arrayOf(ban(1200.0, 0.0, from = 90.0, to = 0.0))))
        val motorcyclesOnly = ban(1000.0, 0.0, from = 90.0, to = 0.0, bicycle = false)
        assertTrue(meters(bans = arrayOf(motorcyclesOnly)) > direct + 500)
        assertEquals(direct, meters(RiderProfile.BICYCLE, motorcyclesOnly))
    }

    @Test
    fun aFootpathBesideTheRoadDoesNotTakeItsBan() {
        // Footpaths leave the crossroads closer to the ban's bearings than the roads do.
        val lines = blocks + listOf(
            road(1000.0 to 0.0, 1100.0 to -900.0, name = "Exit Path", roadClass = RoadClass.PEDESTRIAN),
            road(100.0 to 100.0, 1000.0 to 0.0, name = "Entry Path", roadClass = RoadClass.PEDESTRIAN),
        )
        fun meters(from: Pair<Double, Double>, to: Pair<Double, Double>, vararg bans: TurnRestriction) =
            route(lines, from, to, restrictions = bans.toList())!!.totalDistanceMeters
        val west = 100.0 to 0.0
        val north = 1000.0 to -500.0
        assertTrue(meters(west, north, ban(1000.0, 0.0, from = 84.0, to = 6.0)) > meters(west, north) + 500)
        val onlyLeft = ban(1000.0, 0.0, from = 84.0, to = 6.0, only = true)
        assertEquals(meters(west, north), meters(west, north, onlyLeft))
    }

    @Test
    fun onlyStraightOnBansEveryOtherTurn() {
        val only = listOf(ban(1000.0, 0.0, from = 90.0, to = 90.0, only = true))
        assertTrue(route(blocks, 100.0 to 0.0, 1000.0 to -500.0, restrictions = only)!!.totalDistanceMeters > 700)
        // From the other side the junction is unrestricted.
        assertTrue(route(blocks, 1900.0 to 0.0, 1000.0 to -500.0, restrictions = only)!!.totalDistanceMeters < 500)
    }

    @Test
    fun aBanAppliesToTheLastTurnBeforeTheDestinationToo() {
        val lines = listOf(road(0.0 to 0.0, 2000.0 to 0.0, name = "Main"), road(1000.0 to 0.0, 1000.0 to -1000.0, name = "Dead End"))
        // The only legal way in is to pass, turn round and come back.
        val route = route(lines, 900.0 to 0.0, 1000.0 to -200.0, restrictions = listOf(ban(1000.0, 0.0, from = 90.0, to = 0.0)))!!
        assertTrue("took ${route.totalDistanceMeters} m", route.totalDistanceMeters > 500)
    }

    @Test
    fun headingStartsTheRouteTheWayTheRiderIsMoving() {
        val ring = listOf(
            road(0.0 to 0.0, 2000.0 to 0.0, name = "South"),
            road(0.0 to -1000.0, 2000.0 to -1000.0, name = "North"),
            road(0.0 to 0.0, 0.0 to -1000.0, name = "West"),
            road(2000.0 to 0.0, 2000.0 to -1000.0, name = "East"),
        )
        fun startsEast(heading: Double?): Boolean {
            val geometry = route(ring, 1000.0 to 0.0, 900.0 to -1000.0, heading = heading)!!.geometry
            return geometry[1].longitude > geometry[0].longitude
        }
        // The goal is slightly west, so only an eastbound rider should be sent east instead of being told to turn around.
        assertTrue(!startsEast(null))
        assertTrue(!startsEast(270.0))
        assertTrue(startsEast(90.0))
        assertTrue(startsEast(80.0))
    }

    @Test
    fun turningRoundThroughAMedianGapCostsAsMuchAsAUTurn() {
        // A dual carriageway with a 17 m median gap and a proper turnaround loop 300 m further on.
        val lines = listOf(
            road(0.0 to 0.0, 0.0 to -2000.0, name = "Up", roadClass = RoadClass.TRUNK, oneway = 1),
            road(60.0 to -2000.0, 60.0 to 0.0, name = "Down", roadClass = RoadClass.TRUNK, oneway = 1),
            road(0.0 to -1000.0, 60.0 to -1000.0, name = "Gap"),
            road(0.0 to -2000.0, 30.0 to -2100.0, 60.0 to -2000.0, name = "Turnaround", roadClass = RoadClass.TRUNK_LINK),
        )
        val route = route(lines, 0.0 to -900.0, 60.0 to -100.0, heading = 0.0)!!
        // Through the gap is about 310 m with a U-turn; the loop is about 930 m with gentle bends only.
        assertTrue("took ${route.totalDistanceMeters} m", route.totalDistanceMeters > 700)
        assertTrue(route.maneuvers.none { it.maneuverType == ManeuverType.UTURN })
    }

    @Test
    fun flyoverCrossingIsNotAJunction() {
        val lines = listOf(
            road(0.0 to 0.0, 2000.0 to 0.0, name = "Alpha Road"),
            road(1000.0 to -1000.0, 1000.0 to 1000.0, name = "Beta Flyover", layered = true),
        )
        assertNull(route(lines, 100.0 to 0.0, 1000.0 to -900.0))
    }

    @Test
    fun onewayForcesTheTwoWayDetour() {
        val lines = listOf(
            road(0.0 to 0.0, 2000.0 to 0.0, name = "One Way", oneway = 1),
            road(0.0 to 300.0, 2000.0 to 300.0, name = "Back Lane"),
            road(0.0 to 0.0, 0.0 to 300.0),
            road(2000.0 to 0.0, 2000.0 to 300.0),
        )
        val eastbound = route(lines, 100.0 to 0.0, 1900.0 to 0.0)!!
        val westbound = route(lines, 1900.0 to 0.0, 100.0 to 0.0)!!
        assertTrue(eastbound.totalDistanceMeters < westbound.totalDistanceMeters)
        // Westbound riders must use the back lane 300 units south of the one-way road.
        assertTrue(westbound.geometry.any { WorldUnits.y(it.latitude) - baseY > 250.0 })
        assertTrue(eastbound.geometry.all { WorldUnits.y(it.latitude) - baseY < 1.0 })
    }

    @Test
    fun danglingEndAndTileSeamAreJoined() {
        val lines = listOf(
            // The main road arrives as two tile pieces whose cut points differ by a fraction of a unit.
            road(0.0 to 0.0, 1000.0 to 0.0, name = "Seam Road"),
            road(1000.0 to 0.6, 2000.0 to 0.6, name = "Seam Road"),
            // A side street that stops 1.5 m short of the main road.
            road(1500.0 to 1000.0, 1500.0 to 5.0, name = "Stub Street"),
        )
        val route = route(lines, 1500.0 to 900.0, 100.0 to 0.0)
        assertNotNull(route)
        assertEquals(ManeuverType.TURN_LEFT, route!!.maneuvers[1].maneuverType)
        assertEquals("Seam Road", route.maneuvers[1].roadName)
    }

    @Test
    fun profilesPickTheirOwnRoads() {
        val lines = listOf(road(0.0 to 0.0, 2000.0 to 0.0, roadClass = RoadClass.PEDESTRIAN))
        assertNull(route(lines, 100.0 to 0.0, 1900.0 to 0.0, RiderProfile.MOTORCYCLE))
        assertNotNull(route(lines, 100.0 to 0.0, 1900.0 to 0.0, RiderProfile.BICYCLE))
    }

    @Test
    fun slipRoadsOnlyPromptWhenTaken() {
        val lines = listOf(
            road(0.0 to 0.0, 1500.0 to 0.0, 3000.0 to 0.0, name = "Main Road", roadClass = RoadClass.TRUNK),
            road(1500.0 to 0.0, 2500.0 to 270.0, name = "Service Lane", roadClass = RoadClass.TRUNK_LINK),
        )
        val stay = route(lines, 100.0 to 0.0, 2900.0 to 0.0)!!
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), stay.maneuvers.map { it.maneuverType })

        val exit = route(lines, 100.0 to 0.0, 2400.0 to 243.0)!!
        val fork = exit.maneuvers[1]
        assertEquals(ManeuverType.FORK, fork.maneuverType)
        assertEquals(ManeuverModifier.SLIGHT_RIGHT, fork.maneuverModifier)
        assertEquals("Service Lane", fork.roadName)
    }

    @Test
    fun clipKeepsOnlyTheTileSquare() {
        val pieces = ArrayList<Pair<DoubleArray, DoubleArray>>()
        // In from the west buffer, out through the east edge, back in, then along the inside.
        PmtilesRoadReader.clip(intArrayOf(-64, 100, 4160, 100, 4160, 200, 4000, 200), 4096.0) { xs, ys -> pieces.add(xs to ys) }
        assertEquals(2, pieces.size)
        assertEquals(listOf(0.0, 4096.0), pieces[0].first.toList())
        assertEquals(listOf(4096.0, 4000.0), pieces[1].first.toList())
        assertEquals(listOf(200.0, 200.0), pieces[1].second.toList())
    }

    @Test
    fun highwaysAreLeftOutOnlyWhenThereIsAnotherWay() {
        val highway = road(0.0 to 0.0, 4000.0 to 0.0, name = "NH", roadClass = RoadClass.MOTORWAY)
        val around = road(0.0 to 0.0, 0.0 to 400.0, 4000.0 to 400.0, 4000.0 to 0.0, name = "Old Road", roadClass = RoadClass.SECONDARY)
        fun names(lines: List<RoadLine>, avoid: Boolean) = OfflineRouter(RoadGraphBuilder(lines).build()).let { router ->
            val found = router.route(baseX, baseY, baseX + 4000, baseY, RiderProfile.MOTORCYCLE, null, avoidHighways = avoid)!!
            router.toNavigationRoute(found, "Goal", RiderProfile.MOTORCYCLE).maneuvers.mapNotNull { it.roadName }
        }
        assertTrue("NH" in names(listOf(highway, around), avoid = false))
        assertTrue("NH" !in names(listOf(highway, around), avoid = true))
        assertTrue("NH" in names(listOf(highway), avoid = true))
    }
}
