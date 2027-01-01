package net.techbuz.ridehud.navigation

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.first
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRouteState
import net.techbuz.ridehud.data.group.RideEnding
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RideParty
import net.techbuz.ridehud.data.group.isDone
import net.techbuz.ridehud.data.group.positionAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GroupDirectionsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val RideParty.TestPhone.routeId get() = (inRide.route as GroupRouteState.Ready).shared.route.routeId

    private fun RideParty.TestPhone.stateOf(name: String) = inRide.riders.single { it.name == name }.state

    @Test
    fun `starting and arriving are told to the group`() = runTest {
        val party = RideParty(this, folder.root)
        val nila = party.phone("Nila").apply { lead() }
        val joel = party.phone("Joel")
        nila.letIn(joel).rides.start().isDone()
        party.settle()
        val directions = GroupRideDirections(joel.rides, backgroundScope)

        directions.onStarted(joel.routeId)
        party.later(1_000)
        assertEquals(RideMemberState.STARTED, nila.stateOf("Joel"))
        directions.onArrived(joel.routeId)
        party.later(1_000)
        assertEquals(RideMemberState.ARRIVED, nila.stateOf("Joel"))
        assertTrue(joel.state is GroupRideState.InRide)
    }

    // The directions start again after a restart and after another trip.
    @Test
    fun `what the group already knows is not reported again`() = runTest {
        val party = RideParty(this, folder.root)
        val nila = party.phone("Nila").apply { lead() }
        nila.letIn(party.phone("Joel")).rides.start().isDone()
        party.settle()
        val directions = GroupRideDirections(nila.rides, backgroundScope)
        fun reports() = party.server.received.count { it.command == "POST /me" }

        repeat(2) {
            directions.onStarted(nila.routeId)
            party.later(1_000)
        }
        assertEquals(1, reports())
        repeat(2) {
            directions.onArrived(nila.routeId)
            party.later(1_000)
        }
        directions.onStarted(nila.routeId)
        party.later(1_000)
        assertEquals(2, reports())
        assertEquals(RideMemberState.ARRIVED, nila.stateOf("Nila"))
    }

    @Test
    fun `End ride leaves the group, and the sweep leads after a leader`() = runTest {
        val party = RideParty(this, folder.root)
        val nila = party.phone("Nila").apply { lead() }
        val joel = party.phone("Joel")
        nila.letIn(joel).rides.start().isDone()
        party.settle()

        GroupRideDirections(nila.rides, backgroundScope).onEnded(nila.routeId)
        party.settle()
        assertEquals(RideEnding.LEFT, nila.ending)
        assertTrue(joel.inRide.isLeader)
    }

    @Test
    fun `directions on another route change nothing`() = runTest {
        val party = RideParty(this, folder.root)
        val nila = party.phone("Nila").apply { lead() }
        val directions = GroupRideDirections(nila.rides, backgroundScope)

        directions.onStarted("group-9-other")
        directions.onEnded("group-9-other")
        party.later(1_000)
        assertEquals(RideMemberState.JOINED, nila.stateOf("Nila"))
    }

    // After a restart of the app the directions can resume before the ride has been read.
    @Test
    fun `a report waits until the ride has been read`() = runTest {
        val party = RideParty(this, folder.root)
        val nila = party.phone("Nila").apply { lead() }
        nila.rides.start().isDone()
        party.settle()
        val routeId = nila.routeId
        nila.kill()
        nila.disk.isHolding = true
        nila.start()
        GroupRideDirections(nila.rides, backgroundScope).onStarted(routeId)
        party.settle()
        assertEquals(GroupRideState.Loading, nila.state)
        nila.disk.release()
        party.later(1_000)
        assertEquals(RideMemberState.STARTED, nila.stateOf("Nila"))
    }

    @Test
    fun `the plan has the stops where this rider still has to go`() = runTest {
        val party = RideParty(this, folder.root)
        val nila = party.phone("Nila").apply { lead() }
        val joel = party.phone("Joel")
        nila.letIn(joel)
        val directions = GroupRideDirections(joel.rides, backgroundScope)
        val routeId = joel.routeId
        fun stops() = directions.plan(routeId)?.stops?.map { it.place.label }
        assertFalse(directions.plan(routeId)!!.isRiding)
        assertEquals("before the start the meeting point counts", emptyList<String>(), stops())
        nila.rides.start().isDone()
        party.settle()
        assertTrue(directions.plan(routeId)!!.isRiding)
        assertEquals(listOf("Hill Cafe"), stops())
        joel.rides.checkIn(joel.inRide.regroup!!.active!!).isDone()
        party.settle()
        assertEquals("the others still wait, but this rider has been there", emptyList<String>(), stops())
        assertEquals("Hill Cafe", nila.inRide.regroup?.active?.place?.label)
        assertNull(directions.plan("group-9-other"))
        joel.rides.leave()
        party.settle()
        assertNull(directions.plan(routeId))
    }

    @Test
    fun `the others are those of this ride`() = runTest {
        val party = RideParty(this, folder.root)
        val nila = party.phone("Nila").apply { agreesToPositions = true }
        val joel = party.phone("Joel").apply { agreesToPositions = true }
        nila.lead()
        nila.letIn(joel)
        nila.rides.start().isDone()
        party.settle()
        val routeId = joel.routeId
        nila.rides.positions.begin(routeId)
        nila.rides.reportStarted()
        party.later(2_000)
        assertTrue(nila.rides.positions.send(positionAt(500)))
        party.settle()
        val directions = GroupRideDirections(joel.rides, backgroundScope)
        assertEquals(listOf("N"), directions.riders(routeId).first { it.isNotEmpty() }.map { it.mark })
        assertEquals(emptyList<String>(), directions.riders("group-9-other").first().map { it.mark })
        joel.rides.leave()
        party.settle()
        assertEquals(emptyList<String>(), directions.riders(routeId).first().map { it.mark })
    }
}
