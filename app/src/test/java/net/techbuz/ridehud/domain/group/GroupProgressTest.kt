package net.techbuz.ridehud.domain.group

import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.navigation.at
import net.techbuz.ridehud.navigation.between
import net.techbuz.ridehud.navigation.fixes
import net.techbuz.ridehud.navigation.road
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupProgressTest {
    // Out for 5 km and home on the same road.
    private val outAndBack = road(0 to 0, 0 to 5_000, 0 to 0)

    // A cloverleaf: north, a loop to the right that crosses the road again at 1,000 m, then east.
    private val cloverleaf = road(0 to 0, 0 to 1_300, 300 to 1_300, 300 to 1_000, -2_000 to 1_000)

    private fun GroupProgress.ride(points: List<GeoPoint>) = points.fixes().map { locate(it) }.last()

    private fun assertAt(meters: Int, progress: GroupProgress) = assertEquals(meters.toDouble(), progress.alongMeters ?: -1.0, 25.0)

    @Test
    fun itFollowsTheLineToItsEnd() {
        for ((line, length) in listOf(outAndBack to 10_000, cloverleaf to 4_200)) {
            val progress = GroupProgress(RouteLine(line))
            progress.ride(line)
            assertAt(length, progress)
        }
    }

    @Test
    fun aRiderWhoTurnsAroundOnTheWayOutIsNotOnTheWayBack() {
        val progress = GroupProgress(RouteLine(outAndBack))
        progress.ride(road(0 to 0, 0 to 3_000))
        val back = progress.ride(road(0 to 3_000, 0 to 1_000))
        assertAt(1_000, progress)
        assertFalse(back!!.isForward)
    }

    @Test
    fun turningShortlyBeforeTheEndOfALegIsTheWayBack() {
        for (short in listOf(0, 20, 40)) {
            val progress = GroupProgress(RouteLine(outAndBack))
            val top = 5_000 - short
            progress.ride(road(0 to 0, 0 to top))
            assertTrue("$short", progress.ride(road(0 to top, 0 to 4_000))!!.isForward)
            assertAt(6_000, progress)
        }
    }

    @Test
    fun aCrossingDoesNotMakeItJump() {
        val progress = GroupProgress(RouteLine(cloverleaf))
        progress.ride(cloverleaf.between(0, 1_000))
        assertAt(1_000, progress)
        progress.ride(cloverleaf.between(1_000, 2_200))
        assertAt(2_200, progress)
    }

    @Test
    fun aLateRiderStartsWhereTheyAre() {
        val progress = GroupProgress(RouteLine(outAndBack))
        assertNull("nobody knows yet which way they go", progress.locate(at(0, 2_000)))
        progress.ride(road(0 to 2_000, 0 to 2_300))
        assertAt(2_300, progress)
        val home = GroupProgress(RouteLine(outAndBack))
        home.ride(road(0 to 2_000, 0 to 1_700))
        assertAt(8_300, home)
    }

    @Test
    fun aRestartGoesOnFromTheSavedPlace() {
        // Twice around the same block, so only the saved distance tells the rounds apart.
        val rounds = road(0 to 0, 0 to 1_000, 1_000 to 1_000, 1_000 to 0, 0 to 0, 0 to 1_000, 1_000 to 1_000, 1_000 to 0, 0 to 0)
        val fresh = GroupProgress(RouteLine(rounds))
        fresh.ride(road(0 to 400, 0 to 700))
        assertAt(700, fresh)
        val second = GroupProgress(RouteLine(rounds), startMeters = 4_100.0)
        second.ride(road(0 to 400, 0 to 700))
        assertAt(4_700, second)
    }

    @Test
    fun aPlaceBeyondTheLimitDoesNotCount() {
        val progress = GroupProgress(RouteLine(outAndBack), startMeters = 4_000.0)
        assertNull(progress.locate(at(500, 4_000), upToMeters = 5_050.0))
        for (point in road(500 to 4_000, 500 to 1_000, 0 to 1_000).fixes()) progress.locate(point, upToMeters = 5_050.0)
        val home = road(0 to 1_000, 0 to 500).fixes().map { progress.locate(it, upToMeters = 5_050.0) }.last()
        assertFalse("this is the way home, but the rider has not been at the end", home!!.isForward)
        assertAt(500, progress)
    }
}
