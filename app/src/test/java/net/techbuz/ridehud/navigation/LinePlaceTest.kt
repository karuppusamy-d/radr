package net.techbuz.ridehud.navigation

import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.data.group.RegroupStop
import net.techbuz.ridehud.data.group.StraightRouter
import net.techbuz.ridehud.data.navigation.PersistedActiveRoute
import net.techbuz.ridehud.data.navigation.SavedGroupWay
import net.techbuz.ridehud.domain.navigation.RouteStop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.roundToInt

// How far it is to a regroup stop, as the line under the turn card and the pages say it.
class LinePlaceTest {
    private val shared = sharedRoute(road(0 to 0, 0 to 10_000), 3_000 to "Cafe", 7_000 to "Mill")
    private val length = shared.line.lengthMeters.roundToInt()
    private val cafe = shared.regroupStops[0]
    private val mill = shared.regroupStops[1]

    @Test
    fun `on the shared route the distance is along the line`() {
        val place = checkNotNull(shared.placeOf(shared.route, length - 2_000))
        assertEquals(1_000, place.metersTo(cafe))
        assertEquals(5_000, place.metersTo(mill))
        val later = checkNotNull(shared.placeOf(shared.from(2_000.0), length - 4_000))
        assertEquals("behind the rider", -1_000, later.metersTo(cafe))
        assertEquals(3_000, later.metersTo(mill))
        assertNull(shared.placeOf(shared.route, null))
    }

    @Test
    fun `on a way back it is the way really ridden, and unknown for a skipped stop`() = runTest {
        val way = GroupWay(StraightRouter, { GroupPlan(shared, isRiding = true, stops = shared.regroupStops) }, shared.route, SavedGroupWay(shared.route.routeId, 1_000.0)) {}
        val found = way.find(at(2_000, 3_000), null).getOrThrow().route
        val place = checkNotNull(shared.placeOf(found, found.totalDistanceMeters))
        val leg = found.totalDistanceMeters - (length - 3_000)
        assertEquals(leg.toDouble(), checkNotNull(place.metersTo(cafe)).toDouble(), 1.0)
        assertEquals(leg + 4_000.0, checkNotNull(place.metersTo(mill)).toDouble(), 1.0)
        assertEquals("where the rider left the line", 1_000.0, checkNotNull(place.reachedMeters), 0.0)

        val skipped = way.find(at(2_000, 3_000), null, passed = setOf(300_000)).getOrThrow().route
        val after = checkNotNull(shared.placeOf(skipped, skipped.totalDistanceMeters))
        assertNull(after.metersTo(cafe))
        assertNotNull(after.metersTo(mill))
    }

    // The line is right only from where the way comes to it. Before that the rider goes to the pump first.
    @Test
    fun `a stop before an added one has no distance`() = runTest {
        val way = GroupWay(StraightRouter, { GroupPlan(shared, isRiding = true, stops = shared.regroupStops) }, shared.route, SavedGroupWay(shared.route.routeId, 1_000.0)) {}
        val found = way.findWith(RouteStop(at(700, 5_000), "Pump"), at(0, 1_000), null).getOrThrow().route
        assertEquals(listOf("Cafe", "Pump", "Mill"), found.stops.map { it.label })
        val place = checkNotNull(shared.placeOf(found, found.totalDistanceMeters))
        assertNull("the detour to the pump would count too", place.metersTo(cafe))
        assertEquals(found.totalDistanceMeters - 3_000.0, checkNotNull(place.metersTo(mill)).toDouble(), 2.0)
    }

    // For what a leader can still choose, also when the way leads straight to the destination.
    @Test
    fun `what the rider has passed is known on every way back`() = runTest {
        suspend fun reached(stops: List<RegroupStop>, saved: Double?): Double? {
            val way = GroupWay(StraightRouter, { GroupPlan(shared, isRiding = true, stops = stops) }, shared.route, SavedGroupWay(shared.route.routeId, saved)) {}
            val found = way.find(at(2_000, 5_000), null).getOrThrow().route
            val kept = PersistedActiveRoute.from("s", 1, found).toNavigationRoute()
            return shared.placeOf(kept, found.totalDistanceMeters)?.reachedMeters
        }
        assertEquals(4_000.0, checkNotNull(reached(listOf(mill), 4_000.0)), 0.0)
        assertEquals(8_000.0, checkNotNull(reached(emptyList(), 8_000.0)), 0.0)
        assertEquals("never seen on the line, so from where the way comes to it", 7_000.0, checkNotNull(reached(listOf(mill), null)), 1.0)
        assertNull("nothing is known", reached(emptyList(), null))
    }

    @Test
    fun `without directions it needs a place that the line passes once`() {
        assertEquals(1_000, shared.placeOf(at(40, 2_000))?.metersTo(cafe))
        assertNull("too far from the line", shared.placeOf(at(400, 2_000)))
        val outAndBack = sharedRoute(road(0 to 0, 0 to 5_000, 0 to 0), 3_000 to "Cafe")
        assertNull("out or back", outAndBack.placeOf(at(0, 2_000)))
    }
}
