package net.techbuz.ridehud.navigation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.SharedRide
import net.techbuz.ridehud.data.group.StraightRouter
import net.techbuz.ridehud.data.navigation.SavedGroupWay
import net.techbuz.ridehud.domain.group.NoGap
import net.techbuz.ridehud.domain.group.RiderGap
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.LocationProvider
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GroupPositionSenderTest {
    // One phone on a straight road of 30 km. Time passes only with the positions it gets.
    private inner class Phone(val test: TestScope, starts: Boolean = true) {
        val group = SharedRide(sharedRoute(road(0 to 0, 0 to 30_000))) { test.currentTime }
        private val fixes = MutableSharedFlow<LocationFix>(extraBufferCapacity = 1)
        val requests = mutableListOf<Long>()
        private val gps = object : LocationProvider {
            override suspend fun lastKnownLocation(): LocationFix? = null
            override fun locationUpdates(intervalMs: Long): Flow<LocationFix> = fixes.also { requests += intervalMs }
        }
        var mayLocate = true
        var everyMs = 2_000L
        private val plan = GroupPlan(group.route, isRiding = true, stops = emptyList())
        private val way = GroupWay(StraightRouter, { plan }, group.route.route, SavedGroupWay(group.route.route.routeId)) {}
        val sender = GroupPositionSender(group.positions, group.route.route.routeId, { plan }, { test.currentTime }, { mayLocate }, { everyMs }).also { it.way = way }
        val out get() = group.out
        val positions get() = out.map { it.position }

        init {
            group.know()
            group.connect()
            test.backgroundScope.launch { sender.listenTo(gps).locationUpdates(1_000).collect {} }
            if (starts) follow()
            test.runCurrent()
        }

        fun follow() = test.backgroundScope.launch { sender.follow() }

        fun fix(point: GeoPoint, kmh: Int, accuracy: Double = 5.0, takenMs: Long? = null) {
            fixes.tryEmit(LocationFix(point, accuracy, kmh / 3.6, 0.0, 0, takenMs))
            // The directions do nothing with a bad one.
            if (accuracy <= 50) way.backOnLine(NavigationProgress(SessionState.NAVIGATING, riderLocation = point, routeId = group.route.route.routeId), group.route.route, test.currentTime)
        }

        fun later(seconds: Int) = laterMs(seconds * 1_000L)

        fun laterMs(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        // A position every second. The answer is where the ride ended.
        fun ride(seconds: Int, kmh: Int, from: Double, east: Int = 0, accuracy: Double = 5.0): Double {
            var meters = from
            repeat(seconds) {
                meters += kmh / 3.6
                fix(at(east, meters.toInt()), kmh, accuracy)
                later(1)
            }
            return meters
        }

        // Seconds between the records that went out.
        fun rhythm() = out.zipWithNext { a, b -> ((b.atMs - a.atMs) / 1_000).toInt() }
    }

    private fun phoneTest(starts: Boolean = true, body: Phone.() -> Unit) = runTest { Phone(this, starts).body() }

    @Test
    fun `a moving rider sends as often as they chose, also when they change it on the way`() = phoneTest {
        var here = 0.0
        for (seconds in listOf(2, 5, 10, 2)) {
            everyMs = seconds * 1_000L
            here = ride(12, 60, from = here)
            out.clear()
            here = ride(60, 60, from = here)
            assertTrue("$seconds: ${rhythm()}", rhythm().all { it == seconds } && out.size in 60 / seconds..60 / seconds + 1)
        }
    }

    @Test
    fun `a fix that comes a little early does not wait for the next one`() = phoneTest {
        repeat(20) {
            fix(at(0, it * 17), 60)
            laterMs(if (it % 2 == 0) 1_100 else 850)
        }
        assertEquals(10, out.size)
    }

    // A record from the last look could be a second old, which is 17 metres at this speed.
    @Test
    fun `what goes out is the newest fix, at the moment it comes`() = phoneTest {
        laterMs(400)
        repeat(11) {
            fix(at(0, it * 17), 60)
            test.runCurrent()
            if (it % 2 == 0) assertEquals(it * 17.0, positions.last().alongMeters.toDouble(), 1.0)
            laterMs(1_000)
        }
        assertEquals(6, out.size)
    }

    @Test
    fun `a standing rider sends every 30 seconds`() = phoneTest {
        val here = ride(60, 60, from = 0.0)
        assertTrue(positions.none { it.isStanding || it.hasNoGps || it.hasArrived })
        assertTrue(positions.all { it.isOnRoute && it.speedKmh == 60 })
        assertEquals(positions.last().alongMeters.toDouble(), here, 200.0)
        // A red light. The first record after stopping still comes in time, and the ones after it have more.
        out.clear()
        ride(130, 0, from = here)
        val braking = out.takeWhile { !it.position.isStanding }
        assertTrue("${positions.map { it.isStanding }}", braking.size <= 3)
        assertTrue("${rhythm()}", rhythm().drop(braking.size).let { it.size >= 3 && it.all { seconds -> seconds in 30..31 } })
        // Green, and stopping again: the group knows at once, also from a rider who sends rarely.
        everyMs = 10_000
        out.clear()
        ride(2, 50, from = here)
        assertFalse(positions.last().isStanding)
        out.clear()
        ride(7, 0, from = here + 28)
        assertTrue(positions.last().isStanding)
    }

    @Test
    fun `pushing the bike and slow traffic are not standing`() = phoneTest {
        ride(120, 4, from = 100.0)
        assertTrue(positions.none { it.isStanding })
        out.clear()
        // A phone that reports no speed still has moved.
        repeat(60) {
            fix(at(0, 200 + it * 8), 0)
            later(1)
        }
        assertTrue(positions.none { it.isStanding })
    }

    @Test
    fun `without GPS the last position goes out every 30 seconds with its age`() = phoneTest {
        val here = ride(20, 60, from = 0.0)
        out.clear()
        // Indoors: only positions that are too rough.
        ride(100, 60, from = here, accuracy = 51.0)
        val lost = positions.filter { it.hasNoGps }
        assertTrue("${out.size}", lost.size in 3..4)
        assertTrue(lost.all { it.alongMeters == lost[0].alongMeters && it.point == lost[0].point })
        assertTrue("${lost.map { it.fixAgeSeconds }}", lost.zipWithNext { a, b -> b.fixAgeSeconds - a.fixAgeSeconds }.all { it in 30..32 })
        assertTrue("${lost[0].fixAgeSeconds}", lost[0].fixAgeSeconds in 10..12)
        // And with nothing at all.
        out.clear()
        later(65)
        assertTrue(positions.isNotEmpty() && positions.all { it.hasNoGps })
        out.clear()
        ride(12, 60, from = here + 2_000)
        assertFalse(positions.last().hasNoGps)
    }

    @Test
    fun `a position of exactly 50 m accuracy is good`() = phoneTest {
        ride(3, 60, from = 0.0, accuracy = 50.0)
        assertTrue(positions.isNotEmpty() && positions.none { it.hasNoGps })
    }

    @Test
    fun `without any position nothing goes out`() = phoneTest {
        later(120)
        assertEquals(0, out.size)
        ride(30, 0, from = 0.0, accuracy = 80.0)
        assertEquals(0, out.size)
    }

    @Test
    fun `an old position that Android hands out again is not taken for a new one`() = phoneTest {
        later(300)
        fix(at(0, 100), 0, takenMs = 60_000)
        later(1)
        assertTrue(positions.single().hasNoGps)
        assertTrue(positions.single().fixAgeSeconds in 240..241)
    }

    @Test
    fun `away from the line the last place on it stays, and coming back counts again`() = phoneTest {
        val left = ride(40, 60, from = 1_000.0)
        out.clear()
        ride(40, 60, from = left, east = 400)
        assertTrue(positions.all { !it.isOnRoute && it.offLineMeters in 380..420 })
        assertEquals(1, positions.map { it.alongMeters }.distinct().size)
        assertEquals(left, positions[0].alongMeters.toDouble(), 30.0)
        out.clear()
        ride(20, 60, from = left + 700)
        assertTrue(positions.last().isOnRoute)
        assertEquals(left + 700 + 20 * 60 / 3.6, positions.last().alongMeters.toDouble(), 200.0)
    }

    @Test
    fun `after a dead zone exactly one new record goes out at once`() = phoneTest {
        val here = ride(20, 60, from = 0.0)
        group.disconnect()
        out.clear()
        val far = ride(300, 60, from = here)
        assertEquals(0, out.size)
        group.connect()
        ride(1, 60, from = far)
        assertEquals("the newest, and no older one", far, positions.single().alongMeters.toDouble(), 40.0)
    }

    @Test
    fun `a record that the connection does not take is replaced by a newer one`() = phoneTest {
        group.takesRecords = false
        val here = ride(20, 60, from = 0.0)
        group.takesRecords = true
        ride(1, 60, from = here)
        assertEquals(here, positions.single().alongMeters.toDouble(), 40.0)
    }

    @Test
    fun `nothing goes out before Start riding, and nothing after leaving`() = phoneTest(starts = false) {
        val here = ride(60, 60, from = 0.0)
        assertEquals(0, out.size)
        assertNull(group.positions.sharing.value)
        follow()
        ride(1, 60, from = here)
        assertEquals(1, out.size)
        sender.stop()
        ride(60, 60, from = here)
        sender.arrive()
        assertEquals(1, out.size)
    }

    @Test
    fun `before the server knows of the start nothing goes out`() = phoneTest {
        group.knowOwn(RideMemberState.JOINED)
        val here = ride(30, 60, from = 0.0)
        assertEquals(0, out.size)
        group.know()
        ride(1, 60, from = here)
        assertEquals(1, out.size)
    }

    @Test
    fun `at the destination there is one last record`() = phoneTest {
        ride(12, 60, from = 0.0)
        out.clear()
        sender.arrive()
        assertTrue(positions.single().hasArrived)
        ride(60, 0, from = 200.0)
        assertEquals(1, out.size)
        assertNull(group.positions.sharing.value)
    }

    @Test
    fun `without precise location it stops, and says so`() = phoneTest {
        val here = ride(12, 60, from = 0.0)
        out.clear()
        mayLocate = false
        ride(40, 60, from = here)
        assertEquals(0, out.size)
        assertNull(group.positions.sharing.value)
        // Also at the end.
        sender.arrive()
        assertEquals(0, out.size)
    }

    @Test
    fun `alone in the ride nothing goes out until somebody else is there`() = phoneTest {
        group.knowOthers(0)
        val here = ride(30, 60, from = 0.0)
        assertEquals(0, out.size)
        group.knowOthers(1)
        ride(1, 60, from = here)
        assertEquals(1, out.size)
    }

    @Test
    fun `the gaps to the others start with the own positions, sent or not`() = phoneTest {
        group.disconnect()
        assertEquals(RiderGap.None(NoGap.NO_POSITION), group.positions.look()?.riders?.first()?.gap)
        ride(10, 60, from = 0.0)
        assertEquals(listOf(0), group.positions.look()?.order)
    }

    @Test
    fun `it asks for no positions of its own`() = phoneTest {
        ride(120, 60, from = 0.0)
        assertEquals(listOf(1_000L), requests)
    }

    @Test
    fun `a rider without live positions costs nothing`() = phoneTest {
        out.clear()
        group.know(group.ride.copy(agreesToPositions = false))
        ride(60, 60, from = 0.0)
        assertEquals(0, out.size)
        assertNull(group.positions.sharing.value)
        assertNull(group.positions.look())
    }
}
