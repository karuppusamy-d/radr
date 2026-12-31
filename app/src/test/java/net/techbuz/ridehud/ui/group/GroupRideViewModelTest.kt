package net.techbuz.ridehud.ui.group

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.CAFE
import net.techbuz.ridehud.data.group.FakeRideServer
import net.techbuz.ridehud.data.group.GroupGuest
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.HILLS
import net.techbuz.ridehud.data.group.LAKE
import net.techbuz.ridehud.data.group.MAX_RIDER_NAME_CHARS
import net.techbuz.ridehud.data.group.RegroupStop
import net.techbuz.ridehud.data.group.RideEnding
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.group.RideId
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RideParty
import net.techbuz.ridehud.data.group.RidePhase
import net.techbuz.ridehud.data.group.RidePlan
import net.techbuz.ridehud.data.group.RideRole
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.group.SharedRoutePlan
import net.techbuz.ridehud.data.group.SharedTrip
import net.techbuz.ridehud.data.group.TOWN
import net.techbuz.ridehud.data.group.json
import net.techbuz.ridehud.data.group.positionAt
import net.techbuz.ridehud.data.group.regroupStopAt
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.map.TapSource
import net.techbuz.ridehud.map.TappedPlace
import net.techbuz.ridehud.navigation.GroupRideDirections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class GroupRideViewModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun ridesTest(body: suspend Scene.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        Scene(this).apply {
            body()
            screens.forEach { it.model.viewModelScope.cancel() }
        }
    }

    private inner class Scene(val test: TestScope) {
        val scope = test.backgroundScope
        val party = RideParty(test, folder.root)
        val screens = mutableListOf<Screens>()
        val nila = Screens("Nila")

        // The app of one phone, with everything around the group pages in the hands of the test.
        inner class Screens(val name: String, val phone: RideParty.TestPhone = party.phone(name), asksForPositions: Boolean = false, mayLocate: Boolean = false, hasTerms: Boolean = true) {
            val invites = MutableStateFlow<String?>(null)
            val mayLead = MutableStateFlow(true)
            val maps = MutableStateFlow(0)
            val searches = mutableListOf<Pair<String, GeoPoint>>()

            // What the maps on this phone answer, and what they were asked for.
            var home: GeoPoint? = null
            var nearby = listOf(PUMP, STALL)
            var saved = listOf(CLUB)
            val asked = mutableListOf<Pair<String, List<GeoPoint>>>()
            val covered = MutableStateFlow(true)

            // What the phone keeps, so it is also there for a second model.
            val terms = MutableStateFlow(hasTerms)
            val model = GroupRideViewModel(
                phone.rides, invites, mayLead, maps, { " $name " },
                object : GroupPlaces {
                    override suspend fun home() = home
                    override suspend fun saved() = saved
                    override suspend fun search(query: String, near: GeoPoint) = listOf(MeetingPlace(RouteStop(GeoPoint(13.05, 80.1), query), "Cafe")).also { searches += query to near }
                    override suspend fun publicPlacesAlong(line: List<GeoPoint>, avoid: List<GeoPoint>) = nearby.also { asked += "along" to avoid }
                    override suspend fun publicPlacesAround(point: GeoPoint, avoid: List<GeoPoint>) = nearby.also { asked += "around ${point.latitude}" to avoid }
                    override fun named(tap: MapTap) = MeetingPlace(RouteStop(tap.place?.point ?: tap.point, tap.place?.name ?: tap.roadName.orEmpty()))
                    override suspend fun withArea(place: MeetingPlace) = place.copy(detail = "Old Town").also { delay(100) }
                    override suspend fun gapAt(point: GeoPoint) = LineMapGaps.atPlaces(listOf(point)) { covered.value }.takeIf { it.gaps.isNotEmpty() }
                    override suspend fun unmapped(points: List<GeoPoint>) = if (covered.value) emptySet() else points.toSet()
                    override suspend fun gapsAlong(line: List<GeoPoint>) = LineMapGaps.along(line) { maps.value > 0 }
                    override suspend fun stopsAlong(shared: SharedRoute, fromMeters: Double) = listOf(shared.regroupStopAt(fromMeters + 500, "Fuel"))
                },
                terms,
                { terms.value = true },
                asksForPositions,
                mayLocate,
                { test.testScheduler.currentTime },
            )
            val messages = mutableListOf<GroupMessage>()
            val created = mutableListOf<SharedTrip>()
            val ui get() = party.settle().let { model.ui.value }
            val screen get() = ui.screen
            val meeting get() = ui.create?.meeting
            val joinFailure get() = (ui.join?.step as? JoinStep.Failed)?.why

            init {
                screens += this
                scope.launch { model.messages.toList(messages) }
                scope.launch { model.created.toList(created) }
                atHome()
                party.settle()
            }

            // The form names no place before the phone has looked up the saved Home.
            fun plan(trip: SharedTrip, name: String? = null, preview: List<GeoPoint> = emptyList()) {
                model.rideTogether(trip, name, preview)
                party.settle()
            }

            fun createRide() {
                model.rideTogether(HILLS, "Sunday hills")
                party.settle()
                model.setAdult(true)
                model.create()
                party.settle()
            }

            fun open(link: String) {
                invites.value = link
                party.settle()
            }

            fun ride(speedKmh: Int?, hasLock: Boolean = true, hasDirections: Boolean = true) {
                model.onMotion(RiderMotion(speedKmh, hasDirections, isLocked = hasLock && (speedKmh ?: 0) >= 8, canLock = hasLock))
                party.settle()
            }

            // Without a position and without directions.
            fun atHome() = model.onMotion(RiderMotion(null, hasDirections = false, isLocked = false, canLock = true))

            fun setOff() = ride(30)

            fun halt() {
                ride(0)
                party.later(RiderHalt.MIN_STILL_MS)
            }

            fun ask() {
                model.setAdult(true)
                model.askToJoin()
                party.settle()
            }
        }

        fun letIn(guest: Screens) {
            guest.open(checkNotNull(nila.phone.inRide.inviteLink))
            guest.ask()
            nila.model.letIn(nila.phone.inRide.guests.single().number)
            party.settle()
        }
    }

    @Test
    fun `with the switch off no page asks for live positions, so no phone sends or gets any`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        letIn(ravi)
        nila.phone.rides.start()
        for (rider in listOf(nila, ravi)) {
            rider.phone.rides.reportStarted()
            rider.phone.rides.positions.begin(checkNotNull(rider.phone.inRide.sharedRouteId))
        }
        party.later(60_000)
        assertFalse(party.server.rooms.values.single().hasLivePositions)
        for (rider in listOf(nila, ravi)) {
            assertEquals(RideMemberState.STARTED, rider.phone.inRide.self?.state)
            assertEquals(false, rider.phone.stored()?.agreesToPositions)
            assertNull(rider.phone.rides.positions.sharing.value)
            assertFalse(rider.phone.rides.positions.send(positionAt(1)))
            assertEquals(0, rider.phone.socket.records.size)
        }
    }

    // What a page shows and what the ride gets, for every pair of a leader and a rider with the switch on or off.
    @Test
    fun `a rider agrees to live positions only on a page that shows them`() {
        for (leaderAsks in listOf(false, true)) for (riderAsks in listOf(false, true)) ridesTest {
            val case = "leader $leaderAsks, rider $riderAsks"
            val asha = Screens("Asha$leaderAsks$riderAsks", asksForPositions = leaderAsks)
            asha.model.rideTogether(HILLS, "Hills")
            assertEquals(case, leaderAsks, asha.ui.create?.showsPositions)
            asha.model.setAdult(true)
            asha.model.create()
            party.settle()
            assertEquals(case, leaderAsks, party.server.rooms.values.single().hasLivePositions)
            assertEquals(case, leaderAsks, asha.phone.stored()?.agreesToPositions)

            val ravi = Screens("Ravi$leaderAsks$riderAsks", asksForPositions = riderAsks)
            ravi.open(checkNotNull(asha.phone.inRide.inviteLink))
            assertEquals(case, leaderAsks && riderAsks, (ravi.ui.join?.step as JoinStep.Ready).showsPositions)
            ravi.ask()
            assertEquals(case, leaderAsks && riderAsks, ravi.phone.stored()?.agreesToPositions)
        }
    }

    // Sharing goes both ways, and the phone can lose the permission at any time.
    @Test
    fun `without the precise location no page gets a position`() = ridesTest {
        val asha = Screens("Asha", asksForPositions = true)
        val ravi = Screens("Ravi", asksForPositions = true)
        asha.createRide()
        ravi.open(checkNotNull(asha.phone.inRide.inviteLink))
        ravi.ask()
        asha.model.letIn(1)
        party.settle()
        asha.phone.rides.start()
        for (rider in listOf(asha, ravi)) {
            rider.phone.rides.reportStarted()
            rider.phone.rides.positions.begin(checkNotNull(rider.phone.inRide.sharedRouteId))
        }
        val seen = mutableListOf<GroupSeen>()
        scope.launch { asha.model.seen.toList(seen) }
        party.later(1_000)
        ravi.phone.rides.positions.send(positionAt(500))
        party.later(1_000)
        assertEquals("before the app has said that it may", listOf(GroupSeen()), seen)
        asha.model.onPreciseLocation(true)
        party.settle()
        assertEquals(positionAt(500).point.latitude, checkNotNull(seen.last().live?.riders?.single()?.place).latitude, 1e-6)
        assertNotNull(seen.last().sharing)
        asha.model.onPreciseLocation(false)
        party.settle()
        assertEquals(GroupSeen(), seen.last())
        assertTrue(asha.phone.inRide.hasPositions)
    }

    // Android can make the activity again above the lock screen, where the full app is not shown and says nothing.
    @Test
    fun `the locked screen knows at once that this phone shares`() = ridesTest {
        val asha = Screens("Asha", asksForPositions = true)
        asha.createRide()
        asha.phone.rides.start()
        asha.phone.rides.reportStarted()
        asha.phone.rides.positions.begin(checkNotNull(asha.phone.inRide.sharedRouteId))
        party.settle()
        val again = Screens("Asha again", asha.phone, mayLocate = true)
        assertNotNull(again.model.seen.first().sharing)
    }

    // Creating

    @Test
    fun `a ride is created from a trip and shows its invite`() = ridesTest {
        nila.model.rideTogether(HILLS, "  Sunday   hills ")
        assertEquals(GroupScreen.CREATE, nila.screen)
        val draft = checkNotNull(nila.ui.create)
        assertEquals(listOf("Sunday hills", "Nila", TOWN), listOf(draft.rideName, draft.riderName, draft.meetingPoint))
        assertTrue(draft.plan is RidePlan.Ready)
        nila.model.create()
        assertEquals("nothing without the consent", GroupRideState.None(), nila.phone.state)
        nila.createRide()
        assertEquals(GroupScreen.INVITE, nila.screen)
        assertNull(nila.ui.create)
        assertEquals(listOf(HILLS), nila.created)
        nila.model.back()
        assertEquals(GroupScreen.RIDE, nila.screen)
        nila.model.back()
        assertEquals(GroupScreen.NONE, nila.screen)
    }

    // The terms

    @Test
    fun `the terms are accepted once, by the first ride that is created`() = ridesTest {
        val asha = Screens("Asha", hasTerms = false)
        asha.plan(HILLS, "Hills")
        asha.model.setAdult(true)
        assertEquals(listOf(Terms.ASKED, false), asha.ui.create?.run { listOf(terms, canCreate) })
        asha.model.create()
        assertEquals("nothing without the terms", GroupRideState.None(), asha.phone.state)
        asha.model.setTerms(true)
        assertEquals(listOf(Terms.TICKED, true), asha.ui.create?.run { listOf(terms, canCreate) })
        assertFalse("a box that is ticked is not an answer yet", asha.terms.value)
        asha.model.create()
        assertTrue(asha.ui.let { asha.terms.value })
        asha.model.endForEveryone()
        party.settle()
        asha.plan(HILLS, "Hills")
        assertEquals("not asked again", Terms.ACCEPTED, asha.ui.create?.terms)
    }

    @Test
    fun `nobody asks to join without the terms`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi", hasTerms = false)
        ravi.open(checkNotNull(nila.phone.inRide.inviteLink))
        ravi.ask()
        assertEquals(GroupRideState.None(), ravi.phone.state)
        ravi.model.setTerms(true)
        ravi.model.setTerms(false)
        ravi.ask()
        assertEquals("the box can be cleared again", listOf(GroupRideState.None(), false), listOf(ravi.phone.state, ravi.terms.value))
        ravi.model.setTerms(true)
        ravi.ask()
        assertTrue(ravi.phone.state is GroupRideState.Asked)
        assertTrue(ravi.terms.value)
    }

    @Test
    fun `terms accepted in one form are accepted in the other`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi", hasTerms = false)
        ravi.plan(HILLS, "Hills")
        ravi.open(checkNotNull(nila.phone.inRide.inviteLink))
        ravi.model.setTerms(true)
        assertEquals("only the form that is on the page", listOf(Terms.TICKED, Terms.ASKED), ravi.ui.run { listOf(join?.terms, create?.terms) })
        ravi.terms.value = true
        assertEquals(listOf(Terms.ACCEPTED, Terms.ACCEPTED), ravi.ui.run { listOf(join?.terms, create?.terms) })
    }

    // Blocking

    @Test
    fun `a leader who blocks a rider also removes them`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        letIn(ravi)
        nila.model.block(1)
        party.settle()
        assertEquals(RideEnding.REMOVED, ravi.phone.ending)
        assertEquals(setOf(1), nila.ui.blocked)
        assertEquals(listOf("Nila" to "Ravi"), party.server.blocks.map { it.own to it.other })
        assertEquals(emptyList<GroupMessage>(), nila.messages)
    }

    @Test
    fun `a leader who blocks a rider at the door also declines them`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        ravi.open(checkNotNull(nila.phone.inRide.inviteLink))
        ravi.ask()
        nila.model.block(1)
        party.settle()
        assertEquals(RideEnding.DECLINED, ravi.phone.ending)
        assertEquals(1, party.server.blocks.size)
        assertEquals(emptyList<GroupGuest>(), nila.phone.inRide.guests)
    }

    @Test
    fun `a rider who blocks another one parts nobody`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        val meera = Screens("Meera")
        letIn(ravi)
        letIn(meera)
        ravi.model.block(2)
        party.settle()
        assertEquals(setOf(2), ravi.ui.blocked)
        assertEquals(listOf("Ravi" to "Meera"), party.server.blocks.map { it.own to it.other })
        assertEquals(3, nila.phone.inRide.riders.count { it.state == RideMemberState.JOINED })
        assertEquals("nobody hears of it", emptyList<GroupMessage>(), meera.messages + nila.messages)
        ravi.model.leave()
        party.settle()
        assertEquals("the numbers belong to the ride", emptySet<Int>(), ravi.ui.blocked)
    }

    @Test
    fun `a rider who is still blocked nowhere stays in the ride`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        letIn(ravi)
        party.server.refuseWith = { request -> FakeRideServer.Refused(409, "BLOCK_LIMIT").takeIf { "\"block\"" in request.text } }
        nila.model.block(1)
        assertEquals(RideFailure.BlockLimit, nila.ui.failure)
        assertEquals(emptySet<Int>(), nila.ui.blocked)
        assertTrue(ravi.phone.state is GroupRideState.InRide)
    }

    // The server removes nobody under an old number, and the old row still has the name.
    @Test
    fun `a rider who has left and come back is parted under the new number`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        letIn(ravi)
        ravi.model.leave()
        party.settle()
        letIn(ravi)
        nila.model.block(1)
        party.settle()
        assertEquals(RideEnding.REMOVED, ravi.phone.ending)
        assertEquals(listOf(setOf(1, 2), null), nila.ui.run { listOf(blocked, failure) })
    }

    @Test
    fun `a rider who is back at the door is declined under the new number`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        letIn(ravi)
        ravi.model.leave()
        party.settle()
        ravi.open(checkNotNull(nila.phone.inRide.inviteLink))
        ravi.ask()
        nila.model.block(1)
        party.settle()
        assertEquals(RideEnding.DECLINED, ravi.phone.ending)
        assertEquals("and the key they had before they left is replaced", 1, party.server.rooms.values.single().key)
        assertEquals(RideMemberState.REMOVED, nila.phone.inRide.riders.single { it.number == 1 }.state)
    }

    @Test
    fun `a guest whom the leader's phone has not heard of yet is declined too`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        letIn(ravi)
        ravi.model.leave()
        party.settle()
        nila.phone.radio.isDeaf = true
        ravi.open(checkNotNull(nila.phone.inRide.inviteLink))
        ravi.ask()
        assertEquals(0, nila.phone.inRide.guests.size)
        nila.model.block(1)
        party.settle()
        assertEquals(RideEnding.DECLINED, ravi.phone.ending)
        assertNull(nila.ui.failure)
    }

    @Test
    fun `a guest who cancels while they are being blocked is no failure`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        ravi.open(checkNotNull(nila.phone.inRide.inviteLink))
        ravi.ask()
        party.server.refuseWith = { request ->
            if ("\"block\"" in request.text) party.server.rooms.values.single().leave("Ravi", json("number" to 1))
            null
        }
        nila.model.block(1)
        assertEquals(listOf(setOf(1), null), nila.ui.run { listOf(blocked, failure) })
        assertEquals(0, nila.phone.inRide.guests.size)
    }

    @Test
    fun `the leader hears when a blocked rider is still in the ride`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        letIn(ravi)
        party.server.refuseWith = { request -> FakeRideServer.Refused(409, "WRONG_MEMBER_STATE", mapOf("state" to "joined")).takeIf { "\"remove\"" in request.text } }
        nila.model.block(1)
        assertEquals(listOf(setOf(1), RideFailure.WrongMemberState(RideMemberState.JOINED)), nila.ui.run { listOf(blocked, failure) })
    }

    @Test
    fun `a guest who has just gone needs no answer`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        ravi.open(checkNotNull(nila.phone.inRide.inviteLink))
        ravi.ask()
        party.server.refuseWith = { request -> FakeRideServer.Refused(409, "WRONG_MEMBER_STATE", mapOf("state" to "left")).takeIf { "\"decline\"" in request.text } }
        nila.model.block(1)
        assertEquals(listOf(setOf(1), null), nila.ui.run { listOf(blocked, failure) })
    }

    @Test
    fun `the rider is removed also when the page is closed before the answer`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        letIn(ravi)
        nila.model.block(1)
        nila.model.viewModelScope.launch { }.invokeOnCompletion { nila.model.viewModelScope.cancel() }
        party.settle()
        assertEquals(1, party.server.blocks.size)
        assertEquals(RideEnding.REMOVED, ravi.phone.ending)
    }

    @Test
    fun `the list of blocked riders is looked up, and a block can be taken back`() = ridesTest {
        nila.createRide()
        letIn(Screens("Ravi"))
        assertNull(nila.model.blockedRiders.value)
        nila.model.block(1)
        party.settle()
        nila.phone.loseSignal()
        nila.model.openBlockedRiders()
        party.settle()
        assertEquals(listOf(null, false, RideFailure.NoSignal), nila.model.blockedRiders.value?.run { listOf(riders, isBusy, failure) })
        nila.phone.findSignal()
        nila.model.openBlockedRiders()
        party.settle()
        val blocked = checkNotNull(nila.model.blockedRiders.value?.riders).single()
        assertEquals("Ravi", blocked.name)
        nila.phone.loseSignal()
        nila.model.unblock(blocked.id)
        assertTrue(checkNotNull(nila.model.blockedRiders.value).isBusy)
        party.settle()
        assertEquals("the list stays", listOf(1, false, RideFailure.NoSignal), nila.model.blockedRiders.value?.run { listOf(riders?.size, isBusy, failure) })
        nila.phone.findSignal()
        nila.model.unblock(blocked.id)
        party.settle()
        assertEquals(listOf(0, false, null), nila.model.blockedRiders.value?.run { listOf(riders?.size, isBusy, failure) })
        assertEquals(0, party.server.blocks.size)
        nila.model.closeBlockedRiders()
        assertNull(nila.model.blockedRiders.value)
    }

    @Test
    fun `an invite to a ride with somebody blocked says so, and works after the block is taken back`() = ridesTest {
        nila.createRide()
        val link = checkNotNull(nila.phone.inRide.inviteLink)
        val ravi = Screens("Ravi")
        party.server.blocks += FakeRideServer.Block("Ravi", "Nila", RideId.random().text, 0)
        ravi.open(link)
        assertEquals(RideFailure.HasBlocked, ravi.joinFailure)
        party.server.blocks.clear()
        ravi.model.lookAtInvite()
        assertTrue(ravi.ui.join?.step is JoinStep.Ready)
        party.server.blocks += FakeRideServer.Block("Ravi", "Nila", RideId.random().text, 0)
        ravi.ask()
        assertEquals("the same page when it was blocked in the meantime", RideFailure.HasBlocked, ravi.joinFailure)
        party.server.blocks.clear()
        party.server.blocks += FakeRideServer.Block("Nila", "Ravi", RideId.random().text, 0)
        ravi.model.lookAtInvite()
        assertEquals("who was blocked learns nothing", RideFailure.Gone, ravi.joinFailure)
    }

    // Two riders who are apart can ask at the same time, before either is in the ride.
    @Test
    fun `the leader hears that a rider cannot be let in`() = ridesTest {
        nila.createRide()
        val ravi = Screens("Ravi")
        letIn(ravi)
        val meera = Screens("Meera")
        meera.open(checkNotNull(nila.phone.inRide.inviteLink))
        meera.ask()
        party.server.blocks += FakeRideServer.Block("Meera", "Ravi", RideId.random().text, 0)
        nila.model.letIn(2)
        assertEquals(RideFailure.RiderBlocked, nila.ui.failure)
        assertEquals("the leader decides", 1, nila.phone.inRide.guests.size)
    }

    @Test
    fun `another meeting point is planned again before anything is sent`() = ridesTest {
        nila.plan(HILLS)
        nila.model.pickMeetingPoint(null)
        assertEquals(listOf(CLUB), nila.meeting?.saved?.map { it.place })
        nila.model.searchMeetingPoint("T")
        nila.model.searchMeetingPoint("Tea stall")
        party.later(300)
        assertEquals("typing on cancels the search before it, and it looks near the start", listOf("Tea stall" to TOWN.point), nila.searches)
        val tea = checkNotNull(nila.meeting?.found).single()
        nila.model.chooseMeetingPlace(tea)
        assertEquals("only looked at", TOWN, nila.ui.create?.meetingPoint)
        assertEquals(listOf(null, tea, tea, listOf(tea.point)), nila.meeting?.run { listOf(query, chosen, added, aim.at) })
        nila.model.meetHere()
        assertEquals(tea.place, nila.ui.create?.meetingPoint)
        assertEquals(tea.place, (nila.ui.create?.plan as RidePlan.Ready).ride.shared.meetingPoint)
        assertNull(nila.meeting)
        assertTrue(party.server.received.isEmpty())
    }

    @Test
    fun `nothing is chosen for the leader, and places near the start are suggested once the phone knows where it is`() = ridesTest {
        nila.plan(HILLS.copy(start = null, stops = emptyList()))
        nila.model.pickMeetingPoint(null)
        assertEquals("nowhere to look from", emptyList<MeetingPlace>(), nila.meeting?.suggested)
        assertEquals(LAKE.point.surroundings(), nila.meeting?.aim?.at)
        nila.model.meetHere()
        assertNotNull("the button does nothing yet", nila.meeting)
        nila.model.meetNear(ME)
        assertEquals("nothing is lost before the maps have answered", listOf(PUMP, STALL), nila.meeting?.suggested)
        assertEquals(listOf("around ${ME.latitude}" to listOf(ME)), nila.asked)
        assertNull(nila.meeting?.chosen)
        assertEquals("the map shows them once", listOf(PUMP.point, STALL.point, ME), nila.meeting?.aim?.at)
        nila.model.meetNear(TOWN.point)
        assertEquals("a later position changes nothing", 1, nila.asked.size)
        assertEquals(ME, nila.meeting?.position)
    }

    @Test
    fun `the previewed route is where the suggestions come from, and it stays on this phone`() = ridesTest {
        nila.plan(HILLS.copy(start = null, stops = emptyList()), preview = listOf(ME, LAKE.point))
        nila.model.pickMeetingPoint(null)
        assertEquals("where the route starts is where the leader was", listOf("along" to listOf(ME)), nila.ui.let { nila.asked })
        nila.model.chooseMeetingPlace(PUMP)
        nila.model.meetHere()
        assertEquals(listOf(PUMP.point, LAKE.point), (nila.ui.create?.plan as RidePlan.Ready).ride.shared.route.geometry)
    }

    // A tap or a drag of the leader wins over everything that comes later.
    @Test
    fun `the map stays where the leader has put it`() = ridesTest {
        val trip = HILLS.copy(start = null, stops = emptyList())
        nila.plan(trip)
        nila.model.pickMeetingPoint(null)
        nila.model.onMeetingMapMoved()
        val aim = nila.meeting?.aim
        nila.model.meetNear(ME)
        assertEquals(listOf(PUMP, STALL), nila.meeting?.suggested)
        assertEquals(aim, nila.meeting?.aim)
        nila.model.chooseMeetingPlace(STALL)
        assertEquals("a row that is tapped is shown", listOf(STALL.point), nila.meeting?.aim?.at)
        val request = nila.meeting?.aim?.request
        nila.model.chooseMeetingPlace(STALL)
        assertEquals("also again, after the map was moved", request?.plus(1), nila.meeting?.aim?.request)
        nila.model.tapMeetingMap(MapTap(GeoPoint(13.01, 80.01)))
        assertEquals("a map that opens again shows the place that was tapped", MapAim(listOf(GeoPoint(13.01, 80.01)), checkNotNull(request) + 1), nila.meeting?.aim)
    }

    @Test
    fun `a tap on the map chooses what is there`() = ridesTest {
        nila.plan(HILLS.copy(start = null, stops = emptyList()))
        nila.model.pickMeetingPoint(ME)
        nila.ui
        nila.model.tapMeetingMap(MapTap(ME, TappedPlace(TapSource.RESULT, GeoPoint(PUMP.point.latitude + 0.0003, PUMP.point.longitude))))
        assertEquals("a suggestion, which has a row already", listOf(PUMP, null), nila.meeting?.run { listOf(chosen, added) })
        nila.model.tapMeetingMap(MapTap(ME, TappedPlace(TapSource.POI, CLUB.point, CLUB.label)))
        assertEquals("a saved place too", listOf(CLUB, null), nila.meeting?.run { listOf(chosen?.place, added) })
        val gate = RouteStop(GeoPoint(13.02, 80.03), "Toll Gate")
        nila.model.tapMeetingMap(MapTap(ME, TappedPlace(TapSource.POI, gate.point, gate.label)))
        party.later(200)
        assertEquals(MeetingPlace(gate, "Old Town"), nila.meeting?.chosen)
        assertEquals("a row of its own, checked with its area", nila.meeting?.chosen, nila.meeting?.added)
        nila.model.chooseMeetingPlace(STALL)
        assertEquals("it stays in the list", listOf(STALL, gate), nila.meeting?.run { listOf(chosen, added?.place) })
        nila.model.back()
        assertEquals("Back changes nothing", listOf(null, null), nila.ui.create?.run { listOf(meeting, meetingPoint) })
    }

    @Test
    fun `the pump across the road is not taken for the one with the same name`() = ridesTest {
        nila.plan(HILLS.copy(start = null, stops = emptyList()))
        nila.model.pickMeetingPoint(ME)
        nila.ui
        fun tapNorthOfThePump(degrees: Double) = PUMP.place.copy(point = GeoPoint(PUMP.point.latitude + degrees, PUMP.point.longitude)).also {
            nila.model.tapMeetingMap(MapTap(it.point, TappedPlace(TapSource.POI, it.point, it.label)))
        }
        val across = tapNorthOfThePump(0.0005)
        assertEquals(listOf(across, across), nila.meeting?.run { listOf(chosen?.place, added?.place) })
        party.later(200)
        nila.maps.value += 1
        assertEquals("also when the suggestions come again", across, nila.meeting?.chosen?.place)
        tapNorthOfThePump(0.0001)
        assertEquals("the sign of the same pump", PUMP, nila.meeting?.chosen)
    }

    @Test
    fun `a saved place at Home is not offered`() = ridesTest {
        nila.home = ME
        nila.saved = listOf(CLUB, RouteStop(GeoPoint(ME.latitude + 0.001, ME.longitude), "My street"))
        nila.plan(HILLS)
        nila.model.pickMeetingPoint(null)
        assertEquals(listOf(CLUB), nila.meeting?.saved?.map { it.place })
    }

    // The name of a tap comes at once and its area later, when the leader can have chosen something else.
    @Test
    fun `a late area never brings back an earlier choice`() = ridesTest {
        nila.plan(HILLS.copy(start = null, stops = emptyList()))
        nila.model.pickMeetingPoint(ME)
        nila.ui
        nila.model.tapMeetingMap(MapTap(GeoPoint(13.02, 80.03), roadName = "Lake Road"))
        nila.model.chooseMeetingPlace(PUMP)
        party.later(200)
        assertEquals(PUMP, nila.meeting?.chosen)
        assertEquals("Old Town", nila.meeting?.added?.detail)
    }

    @Test
    fun `Change opens on the meeting point of now, and taking it again plans nothing`() = ridesTest {
        nila.plan(HILLS)
        nila.model.pickMeetingPoint(ME)
        assertEquals("a place of the trip has its row", listOf(TOWN, null), nila.meeting?.run { listOf(chosen?.place, added) })
        assertEquals(TOWN.point.surroundings(), nila.meeting?.aim?.at)
        assertEquals("a trip with a start of its own needs no suggestions", emptyList<MeetingPlace>(), nila.meeting?.suggested)
        nila.model.chooseMeetingPlace(MeetingPlace(RouteStop(GeoPoint(13.02, 80.03), "Toll Gate")))
        nila.model.meetHere()
        val plan = nila.ui.create?.plan
        nila.model.pickMeetingPoint(ME)
        assertEquals("Toll Gate", nila.meeting?.added?.place?.label)
        assertEquals(nila.meeting?.added, nila.meeting?.chosen)
        nila.model.meetHere()
        assertNull(nila.meeting)
        assertSame(plan, nila.ui.create?.plan)
    }

    @Test
    fun `Back closes the search first`() = ridesTest {
        nila.plan(HILLS)
        nila.model.pickMeetingPoint(null)
        nila.model.searchMeetingPoint("")
        nila.model.back()
        assertEquals(listOf(null, TOWN), nila.meeting?.run { listOf(query, chosen?.place) })
        nila.model.back()
        assertNull(nila.meeting)
    }

    // For example a trip to Home that was reversed.
    @Test
    fun `Home is never offered, also when the trip starts there`() = ridesTest {
        nila.home = GeoPoint(TOWN.point.latitude + 0.001, TOWN.point.longitude)
        nila.model.rideTogether(HILLS.copy(stops = emptyList()), null)
        assertNull("not for a moment", nila.model.ui.value.create?.meetingPoint)
        assertNull(nila.ui.create?.meetingPoint)
        assertEquals(SharedRoutePlan.NeedsMeetingPoint, (nila.ui.create?.plan as RidePlan.NotPlanned).plan)
        nila.model.pickMeetingPoint(ME)
        assertEquals(emptyList<MeetingPlace>(), nila.meeting?.onTrip)
        assertEquals("near the start and not near the leader, who can be far away", listOf("around ${TOWN.point.latitude}" to listOf(ME, nila.home)), nila.asked)
        nila.model.back()
        nila.plan(HILLS)
        assertEquals("the next place of the trip", CAFE, nila.ui.create?.meetingPoint)
    }

    @Test
    fun `without a map there is something to download, and the places come with the map`() = ridesTest {
        nila.covered.value = false
        nila.plan(HILLS.copy(start = null, stops = emptyList()))
        nila.model.pickMeetingPoint(ME)
        assertNotNull(nila.meeting?.gap)
        assertEquals(emptyList<MeetingPlace>(), nila.meeting?.suggested)
        assertEquals(setOf(CLUB.point), nila.meeting?.unmapped)
        nila.model.tapMeetingMap(MapTap(GeoPoint(13.02, 80.03)))
        assertEquals("it can still be chosen", setOf(CLUB.point, GeoPoint(13.02, 80.03)), nila.meeting?.unmapped)
        nila.covered.value = true
        nila.maps.value += 1
        assertNull(nila.meeting?.gap)
        assertEquals(listOf(PUMP, STALL), nila.meeting?.suggested)
        assertEquals(emptySet<GeoPoint>(), nila.meeting?.unmapped)
    }

    @Test
    fun `no map is offered for suggestions that will not come`() = ridesTest {
        nila.covered.value = false
        nila.plan(HILLS)
        nila.model.pickMeetingPoint(ME)
        assertEquals(listOf(null, emptyList<MeetingPlace>()), nila.meeting?.run { listOf(gap, suggested) })
        assertEquals("the rows say it themselves", setOf(TOWN.point, CAFE.point, CLUB.point), nila.meeting?.unmapped)
    }

    @Test
    fun `a place that is in two lists is shown once`() = ridesTest {
        nila.nearby = listOf(PUMP, MeetingPlace(CLUB), MeetingPlace(CAFE))
        nila.plan(HILLS.copy(start = null))
        nila.model.pickMeetingPoint(ME)
        assertEquals(listOf(listOf(CAFE), listOf(PUMP.place), listOf(CLUB)), nila.meeting?.run { listOf(onTrip, suggested.orEmpty(), saved).map { list -> list.map { it.place } } })
    }

    @Test
    fun `a trip from the own position asks for a meeting point`() = ridesTest {
        nila.model.rideTogether(HILLS.copy(start = null, stops = emptyList()), null)
        assertNull(nila.ui.create?.meetingPoint)
        assertEquals(SharedRoutePlan.NeedsMeetingPoint, (nila.ui.create?.plan as RidePlan.NotPlanned).plan)
        assertEquals("the own position is not offered", listOf(CAFE), HILLS.copy(ownPositions = setOf(TOWN.point)).meetingPoints(home = null))
        assertNull(HILLS.copy(ownPositions = setOf(LAKE.point)).toOutgoingShare())
        assertEquals(emptyList<Any>(), HILLS.copy(ownPositions = setOf(CAFE.point)).toOutgoingShare()?.stops)
    }

    @Test
    fun `leading needs the subscription and an account, and the draft waits for both`() = ridesTest {
        nila.mayLead.value = false
        nila.phone.signIn(null)
        nila.model.rideTogether(HILLS, "Hills")
        assertEquals(GroupScreen.NEEDS_PLAN, nila.screen)
        nila.mayLead.value = true
        assertEquals(GroupScreen.SIGN_IN, nila.screen)
        nila.model.goAway(GroupErrand.ACCOUNT)
        assertEquals("the account page is free to be seen", GroupScreen.NONE, nila.screen)
        nila.phone.signIn("Nila")
        assertEquals(GroupScreen.CREATE, nila.screen)
        assertEquals("Hills", nila.ui.create?.rideName)
    }

    @Test
    fun `a refused ride goes back to the form with the reason`() = ridesTest {
        for (refusal in listOf("SUBSCRIPTION_REQUIRED" to RideFailure.SubscriptionRequired, "ALREADY_IN_RIDE" to null)) {
            party.server.refuseWith = { request -> FakeRideServer.Refused(403, refusal.first).takeIf { request.command == "POST " } }
            nila.createRide()
            assertEquals(GroupScreen.CREATE, nila.screen)
            val draft = checkNotNull(nila.ui.create)
            assertFalse(draft.isCreating)
            assertNotNull(draft.failure)
            refusal.second?.let { assertEquals(it, draft.failure) }
            assertEquals("Sunday hills", draft.rideName)
            assertTrue(draft.canCreate)
            nila.model.back()
        }
        assertEquals(emptyList<SharedTrip>(), nila.created)
    }

    @Test
    fun `without a signal the ride waits on its page and shows the invite once it is created`() = ridesTest {
        nila.phone.loseSignal()
        nila.createRide()
        assertEquals(GroupScreen.RIDE, nila.screen)
        assertFalse(nila.phone.inRide.isCreated)
        nila.phone.findSignal()
        party.later(60_000)
        assertEquals(GroupScreen.INVITE, nila.screen)
    }

    @Test
    fun `a refusal that comes later goes back to the form too`() = ridesTest {
        nila.phone.loseSignal()
        nila.createRide()
        assertEquals(GroupScreen.RIDE, nila.screen)
        party.server.refuseWith = { request -> FakeRideServer.Refused(403, "SUBSCRIPTION_REQUIRED").takeIf { request.command == "POST " } }
        nila.phone.findSignal()
        party.later(60_000)
        assertEquals(GroupScreen.CREATE, nila.screen)
        assertEquals(RideFailure.SubscriptionRequired, nila.ui.create?.failure)
        assertEquals("Sunday hills", nila.ui.create?.rideName)
        assertEquals("nothing is left to dismiss", GroupRideState.None(), nila.phone.state)
    }

    @Test
    fun `a second ride opens the first one instead`() = ridesTest {
        nila.createRide()
        nila.model.close()
        nila.model.rideTogether(HILLS, "Other")
        assertEquals(GroupScreen.RIDE, nila.screen)
        assertEquals(RideFailure.InAnotherRide, nila.ui.failure)
        assertNull(nila.ui.create)
    }

    // Joining

    @Test
    fun `a link opens the invite, the rider waits, and the lobby follows`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        assertEquals(GroupScreen.JOIN, joel.screen)
        assertNull("the link is kept in one place", joel.invites.value)
        assertEquals("Sunday hills", (joel.ui.join?.step as JoinStep.Ready).invitation.preview.rideName)
        assertEquals("Joel", joel.ui.join?.riderName)
        joel.model.askToJoin()
        assertEquals("nothing without the consent", GroupRideState.None(), joel.phone.state)
        joel.ask()
        assertEquals(GroupScreen.WAITING, joel.screen)
        nila.model.letIn(1)
        assertEquals(GroupScreen.RIDE, joel.screen)
        assertNull(joel.ui.join)
    }

    // The link has started the app, and the stored ride and the account are still being read.
    @Test
    fun `a link waits until the phone knows who rides`() = ridesTest {
        nila.createRide()
        val link = checkNotNull(nila.phone.inRide.inviteLink)
        val phone = party.phone("Joel")
        phone.kill()
        phone.disk.isHolding = true
        phone.start()
        val joel = Screens("Joel", phone)
        joel.open(link)
        assertEquals(GroupScreen.NONE, joel.screen)
        phone.disk.release()
        assertEquals(GroupScreen.JOIN, joel.screen)
        assertTrue(joel.ui.join?.step is JoinStep.Ready)
    }

    @Test
    fun `after signing in the same invite is open again`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.phone.signIn(null)
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        assertEquals(RideFailure.SignInAgain, joel.joinFailure)
        joel.model.goAway(GroupErrand.ACCOUNT)
        assertEquals(GroupScreen.NONE, joel.screen)
        joel.phone.signIn("Joel")
        assertEquals(GroupScreen.JOIN, joel.screen)
        assertTrue(joel.ui.join?.step is JoinStep.Ready)
    }

    @Test
    fun `who comes back without signing in still sees the invite`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.phone.signIn(null)
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        joel.model.goAway(GroupErrand.ACCOUNT)
        joel.model.comeBack()
        assertEquals(GroupScreen.JOIN, joel.screen)
        assertEquals(RideFailure.SignInAgain, joel.joinFailure)
    }

    @Test
    fun `an invite that cannot be used says why`() = ridesTest {
        nila.createRide()
        val link = checkNotNull(nila.phone.inRide.inviteLink)
        val joel = Screens("Joel")
        joel.open("https://example.org/j/1#x")
        assertEquals(RideFailure.NotAnInvite, joel.joinFailure)
        joel.open(link.replace("/j/1", "/j/2"))
        assertEquals(RideFailure.InviteNeedsUpdate, joel.joinFailure)
        joel.phone.loseSignal()
        joel.open(link)
        assertEquals(RideFailure.NoSignal, joel.joinFailure)
        joel.phone.findSignal()
        joel.model.lookAtInvite()
        assertTrue(joel.ui.join?.step is JoinStep.Ready)
        for ((code, why) in listOf("RIDE_FULL" to RideFailure.RideFull, "REQUESTS_FULL" to RideFailure.RequestsFull)) {
            party.server.refuseWith = { request -> FakeRideServer.Refused(409, code).takeIf { request.command == "POST /join" } }
            joel.open(link)
            joel.ask()
            assertEquals(GroupScreen.JOIN, joel.screen)
            assertEquals(why, joel.joinFailure)
        }
        party.server.refuseWith = null
        party.server.isOn = false
        joel.open(link)
        assertEquals(RideFailure.SwitchedOff, joel.joinFailure)
        party.server.isOn = true
        nila.model.endForEveryone()
        joel.open(link)
        assertEquals(RideFailure.Gone, joel.joinFailure)
        joel.model.back()
        assertEquals(GroupScreen.NONE, joel.screen)
    }

    @Test
    fun `an invite to this ride opens it, and one to another ride changes nothing`() = ridesTest {
        nila.createRide()
        val own = checkNotNull(nila.phone.inRide.inviteLink)
        nila.model.close()
        nila.open(own)
        assertEquals(GroupScreen.RIDE, nila.screen)
        val asha = Screens("Asha").apply { createRide() }
        nila.open(checkNotNull(asha.phone.inRide.inviteLink))
        assertEquals(GroupScreen.JOIN, nila.screen)
        assertEquals(RideFailure.InAnotherRide, nila.joinFailure)
        nila.model.openRideInstead()
        assertEquals(GroupScreen.RIDE, nila.screen)
        assertEquals("Sunday hills", nila.phone.inRide.rideName)
        assertEquals(own, nila.phone.inRide.inviteLink)
    }

    @Test
    fun `a rider on another phone is asked first`() = ridesTest {
        nila.createRide()
        val old = Screens("Joel")
        letIn(old)
        val new = Screens("Joel", party.phone("JoelNew", account = "Joel"))
        new.open(checkNotNull(nila.phone.inRide.inviteLink))
        new.ask()
        assertEquals(RideFailure.OnOtherPhone(1, RideMemberState.JOINED), new.ui.join?.failure)
        assertTrue(old.phone.state is GroupRideState.InRide)
        new.model.askToJoin(leaveOtherPhone = true)
        assertEquals(GroupScreen.WAITING, new.screen)
        assertEquals(GroupScreen.ENDED, old.screen)
        assertEquals(RideEnding.OTHER_PHONE, old.phone.ending)
    }

    // In the ride

    @Test
    fun `the leader's commands reach the group`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        letIn(joel)
        nila.model.setSweep(1, true)
        assertEquals(1, nila.phone.inRide.riders.single { it.role == RideRole.SWEEP }.number)
        nila.model.startForAll()
        assertEquals(RidePhase.RIDING, joel.phone.inRide.phase)
        nila.model.handOver(1)
        assertTrue(joel.phone.inRide.isLeader)
        joel.model.remove(0)
        assertEquals(GroupScreen.ENDED, nila.screen)
        assertEquals(RideEnding.REMOVED, nila.phone.ending)
        nila.model.back()
        assertEquals(GroupScreen.NONE, nila.screen)
        assertEquals(GroupRideState.None(), nila.phone.state)
    }

    @Test
    fun `a new link closes the old one and a declined rider hears it`() = ridesTest {
        nila.createRide()
        val old = checkNotNull(nila.phone.inRide.inviteLink)
        nila.model.makeNewLink()
        assertFalse(old == nila.ui.let { (it.ride as GroupRideState.InRide).inviteLink })
        val joel = Screens("Joel")
        joel.open(old)
        assertEquals(RideFailure.Gone, joel.joinFailure)
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        joel.ask()
        nila.model.decline(nila.phone.inRide.guests.single().number)
        assertEquals(GroupScreen.ENDED, joel.screen)
        assertEquals(RideEnding.DECLINED, joel.phone.ending)
    }

    @Test
    fun `a command that fails says so and the next one starts fresh`() = ridesTest {
        nila.createRide()
        nila.phone.loseSignal()
        nila.model.startForAll()
        assertEquals(RideFailure.NoSignal, nila.ui.failure)
        assertFalse(nila.ui.isBusy)
        nila.phone.findSignal()
        nila.model.startForAll()
        assertNull(nila.ui.failure)
        assertEquals(RidePhase.RIDING, nila.phone.inRide.phase)
    }

    @Test
    fun `leaving works without a signal and while a command waits`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        letIn(joel)
        joel.phone.loseSignal()
        joel.model.retry()
        joel.model.askToLeave(true)
        assertTrue(joel.ui.asksToLeave)
        joel.model.leave()
        assertEquals(GroupScreen.NONE, joel.screen)
        assertFalse(joel.ui.asksToLeave)
        assertEquals("said once", listOf(GroupMessage(RideEnding.LEFT.sentence)), joel.messages)
        assertEquals("nothing is left to dismiss", GroupRideState.None(), joel.phone.state)
    }

    // Endings

    @Test
    fun `an ending while moving is one line, and its page comes at the next halt`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        letIn(joel)
        joel.model.close()
        // A passenger, or a rider without the lock: nothing opens by itself over the map for them either.
        joel.ride(30, hasLock = false)
        nila.model.endForEveryone()
        assertEquals(GroupScreen.NONE, joel.screen)
        assertEquals(listOf(GroupMessage(RideEnding.ENDED.sentence)), joel.messages)
        joel.halt()
        assertEquals(GroupScreen.ENDED, joel.screen)
        assertEquals("not said twice", 1, joel.messages.size)
    }

    @Test
    fun `closing the locked page leaves in one step and dismisses no ending`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        letIn(joel)
        nila.setOff()
        joel.setOff()
        nila.model.open()
        nila.model.showInvite()
        assertEquals(GroupScreen.INVITE, nila.screen)
        nila.model.close()
        assertEquals(GroupScreen.NONE, nila.screen)
        nila.model.endForEveryone()
        assertEquals(RideEnding.ENDED, joel.phone.ending)
        joel.model.open()
        assertEquals(GroupScreen.ENDED, joel.screen)
        joel.model.close()
        assertEquals(RideEnding.ENDED, joel.phone.ending)
        joel.halt()
        assertEquals(GroupScreen.ENDED, joel.screen)
        joel.model.back()
        assertEquals(GroupRideState.None(), joel.phone.state)
    }

    // While moving

    @Test
    fun `a page closes when the rider sets off, and what was typed comes back at the next halt`() = ridesTest {
        nila.model.rideTogether(HILLS, "Hills")
        nila.model.pickMeetingPoint(null)
        nila.setOff()
        assertEquals(GroupScreen.NONE, nila.screen)
        assertEquals(listOf(GroupMessage(R.string.group_locked_body)), nila.messages)
        nila.halt()
        assertEquals(GroupScreen.CREATE, nila.screen)
        assertEquals("Hills", nila.ui.create?.rideName)
        assertNotNull(nila.meeting)
        nila.model.back()
        nila.createRide()
        assertEquals(GroupScreen.INVITE, nila.screen)
        nila.setOff()
        assertEquals(GroupScreen.NONE, nila.screen)
        nila.halt()
        assertEquals("the group page is one tap away", GroupScreen.NONE, nila.screen)
        assertEquals(1, nila.messages.size)
    }

    @Test
    fun `an invite that arrives while moving waits for the next halt`() = ridesTest {
        nila.createRide()
        val link = checkNotNull(nila.phone.inRide.inviteLink)
        val joel = Screens("Joel")
        joel.setOff()
        joel.open(link)
        assertEquals(GroupScreen.NONE, joel.screen)
        assertEquals(listOf(GroupMessage(R.string.group_invite_waits)), joel.messages)
        assertEquals(R.string.group_card_invite, joel.ui.cardText)
        assertEquals("nothing is asked before the rider can see it", 0, party.server.received.count { "preview" in it.command })
        joel.halt()
        assertEquals(GroupScreen.JOIN, joel.screen)
        assertTrue(joel.ui.join?.step is JoinStep.Ready)
        joel.model.back()
        joel.setOff()
        joel.halt()
        assertEquals("closed for good", GroupScreen.NONE, joel.screen)
    }

    @Test
    fun `slowing down opens nothing, and neither does the start of a halt`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.setOff()
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        for (speed in listOf(7, 8, 7, 8, 3)) {
            joel.ride(speed)
            party.later(10_000)
            assertEquals("at $speed km/h", GroupScreen.NONE, joel.screen)
        }
        joel.ride(0)
        party.later(4_000)
        assertEquals(GroupScreen.NONE, joel.screen)
        joel.ride(2)
        party.later(999)
        assertEquals(GroupScreen.NONE, joel.screen)
        party.later(1)
        assertEquals("one halt", GroupScreen.JOIN, joel.screen)
        for (speed in listOf(3, 7)) {
            joel.ride(speed)
            assertEquals("still open at $speed km/h", GroupScreen.JOIN, joel.screen)
        }
        assertEquals("said once", listOf(GroupMessage(R.string.group_invite_waits)), joel.messages)
    }

    @Test
    fun `at the second traffic light nothing opens by itself`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.setOff()
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        joel.halt()
        assertEquals(GroupScreen.JOIN, joel.screen)
        repeat(2) {
            joel.setOff()
            assertEquals(GroupScreen.NONE, joel.screen)
            joel.halt()
            assertEquals(GroupScreen.NONE, joel.screen)
        }
        assertEquals("nothing is promised any more", listOf(GroupMessage(R.string.group_invite_waits)), joel.messages)
        assertEquals(R.string.group_card_invite, joel.ui.cardText)
        joel.model.open()
        assertTrue(joel.ui.join?.step is JoinStep.Ready)
        joel.setOff()
        val other = checkNotNull(Screens("Asha").apply { createRide() }.phone.inRide.inviteLink)
        joel.open(other)
        joel.halt()
        assertEquals("another invite is news", GroupScreen.JOIN, joel.screen)
        assertEquals(other, joel.ui.join?.link)
    }

    @Test
    fun `an ending opens by itself once and can still be found after that`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        letIn(joel)
        joel.setOff()
        nila.model.endForEveryone()
        party.settle()
        joel.halt()
        assertEquals(GroupScreen.ENDED, joel.screen)
        joel.setOff()
        joel.halt()
        assertEquals(GroupScreen.NONE, joel.screen)
        assertEquals("not dismissed", RideEnding.ENDED, joel.phone.ending)
        assertEquals(RideEnding.ENDED.title, joel.ui.cardText)
        assertEquals(RideEnding.ENDED.title, joel.ui.menuText)
        joel.model.open()
        assertEquals(GroupScreen.ENDED, joel.screen)
    }

    @Test
    fun `an ending behind a dark screen is not used up`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        letIn(joel)
        joel.model.back()
        joel.halt()
        joel.model.onHidden()
        nila.model.endForEveryone()
        party.later(60_000)
        assertEquals(GroupScreen.NONE, joel.screen)
        joel.setOff()
        assertEquals(GroupScreen.NONE, joel.screen)
        joel.halt()
        assertEquals(GroupScreen.ENDED, joel.screen)
    }

    @Test
    fun `a halt that began before the screen went dark does not count on`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        letIn(joel)
        joel.setOff()
        nila.model.endForEveryone()
        party.settle()
        joel.ride(0)
        joel.model.onHidden()
        party.later(60_000)
        assertEquals(GroupScreen.NONE, joel.screen)
        joel.ride(0)
        assertEquals("the rider may have just stopped", GroupScreen.NONE, joel.screen)
        party.later(RiderHalt.MIN_STILL_MS)
        assertEquals(GroupScreen.ENDED, joel.screen)
    }

    @Test
    fun `at home a page opens 5 seconds after the app is back`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.atHome()
        letIn(joel)
        joel.model.back()
        joel.model.onHidden()
        nila.model.endForEveryone()
        party.settle()
        assertEquals(GroupScreen.NONE, joel.screen)
        joel.atHome()
        assertEquals(GroupScreen.NONE, joel.screen)
        party.later(RiderHalt.MIN_STILL_MS)
        assertEquals(GroupScreen.ENDED, joel.screen)
    }

    @Test
    fun `an ending is not used up by a rider who rode off with a dark screen`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.atHome()
        letIn(joel)
        joel.model.back()
        joel.model.onHidden()
        nila.model.endForEveryone()
        party.settle()
        // The first word after the return is still the old one.
        joel.atHome()
        party.later(2_000)
        joel.ride(30, hasDirections = false)
        party.later(60_000)
        assertEquals(GroupScreen.NONE, joel.screen)
        joel.ride(0, hasDirections = false)
        party.later(RiderHalt.MIN_STILL_MS)
        assertEquals(GroupScreen.ENDED, joel.screen)
    }

    @Test
    fun `an invite tapped in another app opens at once`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.atHome()
        joel.model.onHidden()
        joel.atHome()
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        assertEquals(GroupScreen.JOIN, joel.screen)
    }

    @Test
    fun `a refusal and a second ending are news, and come back once more`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.setOff()
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        joel.halt()
        party.server.refuseWith = { request -> FakeRideServer.Refused(409, "RIDE_FULL").takeIf { request.command == "POST /join" } }
        joel.ask()
        assertEquals(RideFailure.RideFull, joel.joinFailure)
        joel.setOff()
        joel.halt()
        assertEquals("the refusal", GroupScreen.JOIN, joel.screen)
        joel.model.back()
        party.server.refuseWith = { null }

        letIn(joel)
        joel.model.back()
        nila.model.endForEveryone()
        assertEquals(GroupScreen.ENDED, joel.screen)
        joel.model.back()
        nila.model.back()
        nila.createRide()
        letIn(joel)
        joel.ride(5)
        nila.model.endForEveryone()
        assertEquals("on the page that is open", GroupScreen.ENDED, joel.screen)
        joel.setOff()
        joel.halt()
        assertEquals("the second ending", GroupScreen.ENDED, joel.screen)
    }

    @Test
    fun `news of a slow rider waits too`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        letIn(joel)
        joel.model.back()
        joel.ride(5)
        nila.model.endForEveryone()
        assertEquals(GroupScreen.NONE, joel.screen)
        assertEquals(listOf(GroupMessage(RideEnding.ENDED.sentence)), joel.messages)
        joel.ride(0)
        party.later(4_999)
        assertEquals(GroupScreen.NONE, joel.screen)
        party.later(1)
        assertEquals(GroupScreen.ENDED, joel.screen)
        joel.model.back()
        joel.ride(5)
        joel.open(checkNotNull(Screens("Asha").apply { createRide() }.phone.inRide.inviteLink))
        assertEquals(GroupScreen.NONE, joel.screen)
        assertEquals(GroupMessage(R.string.group_invite_waits), joel.messages.last())
        // Without another reading of the speed.
        joel.ride(0)
        party.later(5_000)
        assertEquals(GroupScreen.JOIN, joel.screen)
    }

    @Test
    fun `a position lost in a tunnel opens nothing`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.halt()
        joel.ride(null)
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        party.later(120_000)
        assertEquals(GroupScreen.NONE, joel.screen)
        joel.halt()
        assertEquals(GroupScreen.JOIN, joel.screen)
    }

    @Test
    fun `without the lock an invite opens at any speed and nothing closes`() = ridesTest {
        nila.createRide()
        val link = checkNotNull(nila.phone.inRide.inviteLink)
        val joel = Screens("Joel")
        joel.ride(50, hasLock = false)
        joel.open(link)
        assertEquals(GroupScreen.JOIN, joel.screen)
        joel.ride(5, hasLock = false)
        joel.ride(50, hasLock = false)
        assertEquals("nothing closes without the lock", GroupScreen.JOIN, joel.screen)
        assertEquals(emptyList<GroupMessage>(), joel.messages)
    }

    // The window is opened again, by a link or by the rider, while directions already run.
    @Test
    fun `nothing opens before the phone has said how the rider moves`() = ridesTest {
        nila.createRide()
        val link = checkNotNull(nila.phone.inRide.inviteLink)
        val joel = Screens("Joel")
        letIn(joel)
        nila.model.endForEveryone()
        party.settle()
        assertEquals(RideEnding.ENDED, joel.phone.ending)
        for (phone in listOf(joel.phone, party.phone("Ravi"))) {
            val invites = MutableStateFlow(link.takeIf { phone != joel.phone })
            val model = GroupRideViewModel(phone.rides, invites, MutableStateFlow(true), MutableStateFlow(0), { "Me" }, NoPlaces, flowOf(true), {}, now = { test.testScheduler.currentTime })
            party.settle()
            assertFalse(model.ui.value.isOpen)
            model.onMotion(RiderMotion(50, hasDirections = true, isLocked = true, canLock = true))
            party.settle()
            assertFalse(model.ui.value.isOpen)
            model.onMotion(RiderMotion(0, hasDirections = true, isLocked = false, canLock = true))
            party.later(RiderHalt.MIN_STILL_MS)
            assertTrue(model.ui.value.isOpen)
            model.viewModelScope.cancel()
        }
    }

    @Test
    fun `an open settings page is not closed, and nothing is said over it`() = ridesTest {
        nila.model.rideTogether(HILLS, "Hills")
        nila.model.goAway(GroupErrand.MAPS)
        nila.setOff()
        assertEquals(emptyList<GroupMessage>(), nila.messages)
        assertEquals(GroupErrand.MAPS, nila.ui.away)
        nila.model.comeBack()
        assertEquals(GroupScreen.NONE, nila.screen)
        assertEquals(listOf(GroupMessage(R.string.group_locked_body)), nila.messages)
    }

    // Requests that are taken back

    @Test
    fun `a request that is cancelled before it was sent leaves no page behind`() = ridesTest {
        nila.createRide()
        val link = checkNotNull(nila.phone.inRide.inviteLink)
        val joel = Screens("Joel")
        joel.open(link)
        joel.phone.loseSignal()
        joel.ask()
        assertEquals(GroupScreen.WAITING, joel.screen)
        joel.model.leave()
        assertEquals(GroupScreen.NONE, joel.screen)
        assertNull(joel.ui.join)
        assertNull(joel.ui.cardText)
        joel.phone.findSignal()
        joel.open(link)
        assertTrue(joel.ui.join?.step is JoinStep.Ready)
        joel.model.back()
        assertEquals(GroupScreen.NONE, joel.screen)
        assertNull(joel.ui.join)
    }

    @Test
    fun `a ride that is left before it was created leaves no form behind`() = ridesTest {
        val link = checkNotNull(Screens("Asha").apply { createRide() }.phone.inRide.inviteLink)
        nila.phone.loseSignal()
        nila.createRide()
        nila.model.leave()
        assertEquals(GroupScreen.NONE, nila.screen)
        assertNull(nila.ui.create)
        nila.phone.findSignal()
        nila.open(link)
        nila.model.back()
        assertEquals(GroupScreen.NONE, nila.screen)
        assertNull(nila.ui.join)
    }

    @Test
    fun `leaving one ride keeps the open invite to another`() = ridesTest {
        nila.createRide()
        nila.open(checkNotNull(Screens("Asha").apply { createRide() }.phone.inRide.inviteLink))
        nila.model.leave()
        assertEquals(GroupScreen.JOIN, nila.screen)
        assertNotNull(nila.ui.join)
    }

    @Test
    fun `back on an invite shows the form that was behind it`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.model.rideTogether(HILLS, "Mine")
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        assertEquals(GroupScreen.JOIN, joel.screen)
        joel.model.back()
        assertEquals(GroupScreen.CREATE, joel.screen)
        assertEquals("Mine", joel.ui.create?.rideName)
        assertTrue("planned all the same", joel.ui.create?.plan is RidePlan.Ready)
        assertNull(joel.ui.join)
        joel.model.back()
        assertEquals(GroupScreen.NONE, joel.screen)
        assertNull(joel.ui.create)
    }

    @Test
    fun `the ride menu says Riders only in a ride`() = ridesTest {
        assertNull(nila.ui.menuText)
        nila.model.rideTogether(HILLS, "Hills")
        assertEquals(R.string.group_card_form, nila.ui.menuText)
        nila.createRide()
        assertEquals(R.string.group_menu_riders, nila.ui.menuText)
        val joel = Screens("Joel")
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        assertEquals(R.string.group_card_invite, joel.ui.menuText)
        joel.ask()
        assertEquals(R.string.group_card_waiting, joel.ui.menuText)
    }

    // "Leave group and end directions" during the countdown after arriving, which would otherwise count as an arrival.
    @Test
    fun `leaving comes before the end of the directions`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        letIn(joel)
        nila.model.startForAll()
        party.settle()
        val routeId = checkNotNull(joel.phone.inRide.sharedRouteId)
        val directions = GroupRideDirections(joel.phone.rides, scope)
        directions.onStarted(routeId)
        party.later(1_000)
        fun reports() = party.server.received.count { it.command == "POST /me" }
        val before = reports()
        joel.model.leaveAndEndDirections { directions.onArrived(routeId) }
        party.later(1_000)
        assertEquals(GroupRideState.None(), joel.phone.state)
        assertEquals(RideMemberState.LEFT, nila.phone.inRide.riders.single { it.name == "Joel" }.state)
        assertEquals("no arrival is reported", before, reports())
    }

    @Test
    fun `an invite to the ride of this phone stays closed while moving too`() = ridesTest {
        nila.createRide()
        nila.model.close()
        nila.setOff()
        nila.open(checkNotNull(nila.phone.inRide.inviteLink))
        nila.model.lookAtInvite()
        assertEquals(GroupScreen.NONE, nila.screen)
        nila.halt()
        assertEquals(GroupScreen.RIDE, nila.screen)
    }

    @Test
    fun `leaving works at any speed`() = ridesTest {
        nila.createRide()
        nila.setOff()
        nila.model.askToLeave(true)
        assertTrue(nila.ui.asksToLeave)
        nila.model.leave()
        assertEquals(GroupRideState.None(), nila.phone.state)
    }

    // Commands

    @Test
    fun `a second command says that it was not done`() = ridesTest {
        nila.createRide()
        letIn(Screens("Joel"))
        nila.model.setSweep(1, true)
        nila.model.endForEveryone()
        assertTrue(nila.phone.state is GroupRideState.InRide)
        assertEquals(listOf(GroupMessage(R.string.group_command_busy)), nila.messages)
        nila.model.endForEveryone()
        assertEquals(RideEnding.ENDED, nila.phone.ending)
    }

    @Test
    fun `a command that fails without its page is said where the rider is`() = ridesTest {
        nila.createRide()
        letIn(Screens("Joel"))
        nila.model.close()
        nila.phone.loseSignal()
        nila.model.askToLeave(true)
        nila.model.endForEveryone()
        assertEquals(GroupScreen.NONE, nila.screen)
        assertEquals(listOf(GroupMessage(R.string.group_command_failed, RideFailure.NoSignal)), nila.messages)
        nila.model.open()
        assertNull("not said twice", nila.ui.failure)
    }

    @Test
    fun `a stored command that is refused later is said too`() = ridesTest {
        nila.createRide()
        letIn(Screens("Joel"))
        nila.phone.loseSignal()
        nila.model.remove(1)
        party.settle()
        nila.model.close()
        nila.messages.clear()
        party.server.refuseWith = { request -> FakeRideServer.Refused(409, "WRONG_STATE").takeIf { request.command.startsWith("POST /members") } }
        nila.phone.findSignal()
        party.later(60_000)
        assertEquals(listOf(R.string.group_command_failed), nila.messages.map { it.text })
        assertEquals(nila.phone.inRide.refusal, nila.messages.single().why)
    }

    @Test
    fun `a request that was let in no longer asks whether to cancel it`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        joel.ask()
        joel.model.askToLeave(true)
        nila.model.letIn(1)
        assertEquals(GroupScreen.RIDE, joel.screen)
        assertFalse(joel.ui.asksToLeave)
    }

    // Refusals that come later

    @Test
    fun `a late refusal is seen by a rider who has closed the page`() = ridesTest {
        nila.phone.loseSignal()
        nila.createRide()
        nila.model.back()
        assertEquals(GroupScreen.NONE, nila.screen)
        party.server.refuseWith = { request -> FakeRideServer.Refused(403, "SUBSCRIPTION_REQUIRED").takeIf { request.command == "POST " } }
        nila.phone.findSignal()
        party.later(60_000)
        assertEquals(GroupScreen.CREATE, nila.screen)
        assertEquals(RideFailure.SubscriptionRequired, nila.ui.create?.failure)
        assertEquals("Sunday hills", nila.ui.create?.rideName)
    }

    @Test
    fun `a late refusal of a request is one line while riding, and then the page for a dead invite`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        joel.phone.loseSignal()
        joel.ask()
        assertEquals(GroupScreen.WAITING, joel.screen)
        joel.setOff()
        party.server.refuseWith = { request -> FakeRideServer.Refused(409, "RIDE_FULL").takeIf { request.command == "POST /join" } }
        joel.phone.findSignal()
        party.later(60_000)
        assertEquals(GroupScreen.NONE, joel.screen)
        assertEquals(listOf(GroupMessage(R.string.group_command_failed, RideFailure.RideFull)), joel.messages)
        joel.halt()
        assertEquals(GroupScreen.JOIN, joel.screen)
        assertEquals(RideFailure.RideFull, joel.joinFailure)
    }

    @Test
    fun `the answer to one invite does not change the page of another`() = ridesTest {
        nila.createRide()
        val asha = Screens("Asha").apply { createRide() }
        val other = checkNotNull(asha.phone.inRide.inviteLink)
        val joel = Screens("Joel")
        joel.open(checkNotNull(nila.phone.inRide.inviteLink))
        joel.phone.loseSignal()
        joel.ask()
        joel.open(other)
        assertEquals(RideFailure.InAnotherRide, joel.joinFailure)
        party.server.refuseWith = { request -> FakeRideServer.Refused(409, "RIDE_FULL").takeIf { request.command == "POST /join" } }
        joel.phone.findSignal()
        party.later(60_000)
        assertEquals("the other invite is still there", other, joel.ui.join?.link)
        assertEquals(RideFailure.InAnotherRide, joel.joinFailure)
        joel.model.back()
        assertEquals("the refusal is not lost", GroupScreen.ENDED, joel.screen)
        assertEquals(RideFailure.RideFull, (joel.phone.state as GroupRideState.None).refusal)
    }

    @Test
    fun `a form that was left behind does not hide an ending`() = ridesTest {
        nila.createRide()
        val link = checkNotNull(nila.phone.inRide.inviteLink)
        val joel = Screens("Joel")
        joel.model.rideTogether(HILLS, "Mine")
        joel.model.goAway(GroupErrand.MAPS)
        joel.open(link)
        joel.ask()
        assertNull("the form does not survive another ride", joel.ui.create)
        nila.model.letIn(1)
        party.settle()
        nila.model.endForEveryone()
        assertEquals(GroupScreen.ENDED, joel.screen)
        joel.model.rideTogether(HILLS, "Next")
        assertEquals("a newer form does not either", GroupScreen.ENDED, joel.screen)
        joel.model.back()
        assertEquals(GroupScreen.CREATE, joel.screen)
    }

    @Test
    fun `the form comes back after a look at the maps`() = ridesTest {
        nila.model.rideTogether(HILLS, "Hills")
        nila.model.goAway(GroupErrand.MAPS)
        assertEquals(GroupScreen.NONE, nila.screen)
        nila.phone.signIn(null)
        nila.phone.signIn("Nila")
        assertEquals("signing in for a download does not end the look", GroupScreen.NONE, nila.screen)
        nila.model.comeBack()
        assertEquals(GroupScreen.CREATE, nila.screen)
        assertEquals("Hills", nila.ui.create?.rideName)
        nila.model.goAway(GroupErrand.MAPS)
        nila.setOff()
        nila.model.comeBack()
        assertEquals("not over the map of a moving rider", GroupScreen.NONE, nila.screen)
        assertEquals(R.string.group_card_form, nila.ui.cardText)
        nila.halt()
        assertEquals(GroupScreen.CREATE, nila.screen)
    }

    @Test
    fun `the planned route is looked at from the form`() = ridesTest {
        nila.plan(HILLS, "Hills")
        nila.model.showRoute(true)
        assertTrue(checkNotNull(nila.ui.create).showsRoute)
        nila.model.back()
        assertEquals(GroupScreen.CREATE, nila.screen)
        assertFalse(checkNotNull(nila.ui.create).showsRoute)
        nila.model.showRoute(true)
        nila.model.setMeetingPoint(CAFE)
        assertFalse("another route is looked at again", checkNotNull(nila.ui.create).showsRoute)
    }

    @Test
    fun `another ride is said first, without a signal and without a request`() = ridesTest {
        nila.createRide()
        val asha = Screens("Asha").apply { createRide() }
        nila.phone.loseSignal()
        val before = party.server.received.size
        nila.open(checkNotNull(asha.phone.inRide.inviteLink))
        assertEquals(RideFailure.InAnotherRide, nila.joinFailure)
        nila.phone.findSignal()
        nila.model.lookAtInvite()
        assertEquals(RideFailure.InAnotherRide, nila.joinFailure)
        assertEquals(0, party.server.received.drop(before).count { "preview" in it.command })
    }

    @Test
    fun `another account on the phone ends the ride with a page`() = ridesTest {
        nila.createRide()
        nila.phone.signIn("Ravi")
        assertEquals(GroupScreen.ENDED, nila.screen)
        assertFalse(nila.ui.showsInvite)
    }

    // Around the ride

    @Test
    fun `the maps along the shared route are looked at again after a download`() = ridesTest {
        nila.createRide()
        assertNotNull(nila.ui.routeGaps)
        nila.maps.value = 1
        assertNull(nila.ui.routeGaps)
    }

    @Test
    fun `closing drops what was typed`() = ridesTest {
        nila.model.rideTogether(HILLS, "Hills")
        nila.model.pickMeetingPoint(null)
        nila.model.back()
        assertEquals("one step back", GroupScreen.CREATE, nila.screen)
        nila.model.back()
        assertEquals(GroupScreen.NONE, nila.screen)
        assertNull(nila.ui.create)
    }

    // Regroup stops

    private suspend fun Scene.setOffWith(guest: Scene.Screens) {
        nila.createRide()
        letIn(guest)
        nila.model.startForAll()
        party.settle()
        for (screens in listOf(nila, guest)) screens.model.open()
        party.settle()
    }

    private val Scene.Screens.waitsAt get() = phone.inRide.regroup?.active?.place?.label

    @Test
    fun `the leader sets a stop from the maps, and clears it`() = ridesTest {
        val joel = Screens("Joel")
        setOffWith(joel)
        assertEquals("the stop of the trip", "Hill Cafe", joel.waitsAt)
        nila.model.openRegroup(100.0)
        assertEquals(GroupScreen.REGROUP, nila.screen)
        val fuel = checkNotNull(nila.ui.regroup?.places).single()
        assertEquals("from where the leader is", 600.0, fuel.alongMeters, 0.01)
        nila.model.setRegroup()
        assertEquals("nothing was chosen", GroupScreen.REGROUP, nila.screen)
        nila.model.chooseRegroup(fuel)
        nila.model.setRegroup()
        assertEquals(GroupScreen.RIDE, nila.screen)
        party.later(1_000)
        assertEquals("Fuel", joel.waitsAt)

        nila.model.openRegroup(null)
        nila.model.clearRegroup(checkNotNull(nila.phone.inRide.regroup?.active))
        assertEquals(GroupScreen.RIDE, nila.screen)
        party.later(1_000)
        assertEquals("the next one of the trip", "Hill Cafe", joel.waitsAt)
        joel.model.openRegroup(null)
        assertEquals("only the leader has that page", GroupScreen.RIDE, joel.screen)
    }

    @Test
    fun `a place is picked on the map, only on the route`() = ridesTest {
        setOffWith(Screens("Joel"))
        nila.model.openRegroup(null)
        nila.model.pickRegroup(true)
        nila.model.tapRegroup(GeoPoint(13.05, 80.01), "Far Road", null)
        assertEquals(emptyList<Any>(), nila.ui.regroup?.picked)
        assertNull(nila.ui.regroup?.chosen)
        nila.model.tapRegroup(GeoPoint(13.05, 80.0005), "Ridge Road", null)
        assertEquals("Ridge Road", nila.ui.regroup?.chosen?.place?.label)
        nila.model.back()
        assertEquals("back to the list, and nothing stays chosen", GroupScreen.REGROUP to null, nila.screen to nila.ui.regroup?.chosen)
        nila.model.pickRegroup(true)
        nila.model.tapRegroup(GeoPoint(13.05, 80.0005), null, null)
        nila.model.setRegroup()
        assertEquals(GroupScreen.RIDE, nila.screen)
        assertEquals("", nila.waitsAt)
    }

    @Test
    fun `a place behind the leader or at an end of the route is not taken`() = ridesTest {
        setOffWith(Screens("Joel"))
        nila.model.openRegroup(null)
        nila.model.pickRegroup(true)
        fun tap(latitude: Double, from: Double?) = nila.model.tapRegroup(GeoPoint(latitude, 80.0), null, from).let { checkNotNull(nila.ui.regroup) }
        for ((latitude, from) in listOf(13.0 to null, 12.9995 to null, 13.2 to null, 13.05 to 6_000.0)) {
            val draft = tap(latitude, from)
            assertEquals("$latitude", emptyList<Any>() to true, draft.picked to draft.isNotAhead)
            assertNull(draft.chosen)
        }
        assertEquals("beside the leader", 1, tap(13.05, 5_580.0).picked?.size)
        assertFalse(checkNotNull(nila.ui.regroup).isNotAhead)

        // Should one come through all the same, the page stays and says that it did not work.
        nila.model.chooseRegroup(RegroupStop(RouteStop(GeoPoint(13.0, 80.0), "Town Gate"), 0.0))
        nila.model.setRegroup()
        party.settle()
        assertEquals(GroupScreen.REGROUP, nila.screen)
        assertEquals(RideFailure.Failed(mayRepeat = false), nila.ui.failure)
    }

    @Test
    fun `the check-in page never becomes the page of the next stop`() = ridesTest {
        val joel = Screens("Joel")
        setOffWith(joel)
        suspend fun set(from: Double) {
            nila.model.openRegroup(from)
            nila.model.chooseRegroup(checkNotNull(nila.ui.regroup?.places).single())
            nila.model.setRegroup()
            party.later(1_000)
        }
        set(1_000.0)
        val fuel = checkNotNull(joel.phone.inRide.regroup?.active)
        for (screens in listOf(nila, joel)) screens.model.showCheckIn(fuel)
        for (screens in listOf(joel, nila)) {
            screens.model.checkIn(fuel)
            party.later(1_000)
        }
        for (screens in listOf(nila, joel)) {
            assertEquals("Hill Cafe", screens.waitsAt)
            assertEquals("the group page says that everyone has checked in", GroupScreen.RIDE to "Fuel", screens.screen to screens.phone.inRide.regroup?.everyoneAt?.place?.label)
        }
        // A tap that comes too late is still about the stop that the rider saw.
        joel.model.checkIn(fuel)
        party.later(1_000)
        assertEquals(emptySet<Int>(), joel.phone.inRide.regroup?.checkedIn?.keys)

        joel.model.showCheckIn(checkNotNull(joel.phone.inRide.regroup?.active))
        set(3_000.0)
        assertEquals("another stop comes first now", "Fuel" to GroupScreen.RIDE, joel.waitsAt to joel.screen)
        nila.model.clearRegroup(checkNotNull(nila.phone.inRide.regroup?.active))
        party.later(1_000)
        assertEquals("and the page does not come back with its stop", "Hill Cafe" to GroupScreen.RIDE, joel.waitsAt to joel.screen)
    }

    @Test
    fun `without a signal a stop and a check-in are kept and sent later`() = ridesTest {
        val joel = Screens("Joel")
        setOffWith(joel)
        for (screens in listOf(nila, joel)) screens.phone.loseSignal()
        nila.model.openRegroup(null)
        nila.model.chooseRegroup(checkNotNull(nila.ui.regroup?.places).single())
        nila.model.setRegroup()
        assertEquals(GroupScreen.RIDE to true, nila.screen to nila.phone.inRide.regroup?.isChangeWaiting)
        joel.model.checkIn(checkNotNull(joel.phone.inRide.regroup?.active))
        party.settle()
        assertEquals(true, joel.phone.inRide.regroup?.isCheckInWaiting)
        assertNull(joel.ui.failure)
        for (screens in listOf(nila, joel)) screens.phone.findSignal()
        party.later(60_000)
        assertEquals("Fuel", joel.waitsAt)
        assertEquals("further along than the new stop", setOf(joel.phone.number("Joel")), nila.phone.inRide.regroup?.checkedIn?.keys)
    }

    @Test
    fun `the check-in page ends with the stop and does not come back for another one`() = ridesTest {
        val joel = Screens("Joel")
        setOffWith(joel)
        joel.model.showCheckIn(checkNotNull(joel.phone.inRide.regroup?.active))
        assertEquals(GroupScreen.CHECK_IN, joel.screen)
        for (screens in listOf(joel, nila)) {
            screens.model.checkIn(checkNotNull(screens.phone.inRide.regroup?.active))
            party.later(1_000)
        }
        assertEquals("everyone is there", GroupScreen.RIDE, joel.screen)
        assertEquals("Hill Cafe", joel.phone.inRide.regroup?.everyoneAt?.place?.label)
        nila.model.openRegroup(12_000.0)
        nila.model.chooseRegroup(checkNotNull(nila.ui.regroup?.places).single())
        nila.model.setRegroup()
        party.later(1_000)
        assertEquals("Fuel", joel.waitsAt)
        assertEquals(GroupScreen.RIDE, joel.screen)
    }

    @Test
    fun `whoever hands over loses the page of the leader`() = ridesTest {
        val joel = Screens("Joel")
        setOffWith(joel)
        nila.model.openRegroup(null)
        nila.model.handOver(nila.phone.number("Joel"))
        assertEquals(GroupScreen.RIDE, nila.screen)
        assertNull(nila.ui.regroup)
        joel.model.openRegroup(null)
        assertEquals(GroupScreen.REGROUP, joel.screen)
    }

    @Test
    fun `the lock closes the pages of a stop, and no halt opens them`() = ridesTest {
        val joel = Screens("Joel")
        setOffWith(joel)
        for (open in listOf({ nila.model.openRegroup(null) }, { nila.model.showCheckIn(checkNotNull(nila.phone.inRide.regroup?.active)) })) {
            open()
            nila.setOff()
            assertEquals(GroupScreen.NONE, nila.screen)
            nila.halt()
            assertEquals("a red light changes nothing", GroupScreen.NONE, nila.screen)
            nila.model.open()
            assertEquals("the group page, and not what was open before", GroupScreen.RIDE, nila.screen)
        }
        joel.model.close()
        joel.setOff()
        joel.halt()
        assertEquals("nor does a check-in ask for itself", GroupScreen.NONE, joel.screen)
    }

    @Test
    fun `names are cut between whole characters`() = ridesTest {
        nila.model.rideTogether(HILLS, null)
        nila.model.setRiderName("\uD83C\uDFCD".repeat(80))
        val name = checkNotNull(nila.ui.create).riderName
        assertEquals(MAX_RIDER_NAME_CHARS, name.codePointCount(0, name.length))
        assertFalse(name.last().isHighSurrogate())
    }
}

// Where the leader is, two suggestions and a saved place, all far from each other.
private val ME = GeoPoint(13.0, 80.05)
private val PUMP = MeetingPlace(RouteStop(GeoPoint(13.02, 80.05), "Hilltop Petrol"), "Fuel station, Old Town", MeetingType.FUEL)
private val STALL = MeetingPlace(RouteStop(GeoPoint(13.04, 80.05), "Tea stall"), "Cafe, Old Town", MeetingType.TEA)
private val CLUB = RouteStop(GeoPoint(13.0, 80.1), "Riders club")

private object NoPlaces : GroupPlaces {
    override suspend fun home() = null
    override suspend fun saved() = emptyList<RouteStop>()
    override suspend fun search(query: String, near: GeoPoint) = emptyList<MeetingPlace>()
    override suspend fun publicPlacesAlong(line: List<GeoPoint>, avoid: List<GeoPoint>) = emptyList<MeetingPlace>()
    override suspend fun publicPlacesAround(point: GeoPoint, avoid: List<GeoPoint>) = emptyList<MeetingPlace>()
    override fun named(tap: MapTap) = MeetingPlace(RouteStop(tap.point, ""))
    override suspend fun withArea(place: MeetingPlace) = place
    override suspend fun gapAt(point: GeoPoint) = null
    override suspend fun unmapped(points: List<GeoPoint>) = emptySet<GeoPoint>()
    override suspend fun gapsAlong(line: List<GeoPoint>) = LineMapGaps.along(line) { true }
    override suspend fun stopsAlong(shared: SharedRoute, fromMeters: Double) = emptyList<RegroupStop>()
}
