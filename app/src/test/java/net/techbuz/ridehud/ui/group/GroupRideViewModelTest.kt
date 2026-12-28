package net.techbuz.ridehud.ui.group

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.techbuz.ridehud.data.group.CAFE
import net.techbuz.ridehud.data.group.FakeRideServer
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.HILLS
import net.techbuz.ridehud.data.group.LAKE
import net.techbuz.ridehud.data.group.MAX_RIDER_NAME_CHARS
import net.techbuz.ridehud.data.group.RideEnding
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RideParty
import net.techbuz.ridehud.data.group.RidePhase
import net.techbuz.ridehud.data.group.RidePlan
import net.techbuz.ridehud.data.group.RideRole
import net.techbuz.ridehud.data.group.SharedRoutePlan
import net.techbuz.ridehud.data.group.SharedTrip
import net.techbuz.ridehud.data.group.TOWN
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.i18n.UiText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    private inner class Scene(test: TestScope) {
        val scope = test.backgroundScope
        val party = RideParty(test, folder.root)
        val screens = mutableListOf<Screens>()
        val nila = Screens("Nila")

        // The app of one phone, with everything around the group pages in the hands of the test.
        inner class Screens(val name: String, val phone: RideParty.TestPhone = party.phone(name)) {
            val invites = MutableStateFlow<String?>(null)
            val mayLead = MutableStateFlow(true)
            val isRiding = MutableStateFlow(false)
            val maps = MutableStateFlow(0)
            var searches = mutableListOf<String>()
            val model = GroupRideViewModel(
                phone.rides, invites, mayLead, isRiding, maps, { " $name " },
                object : GroupPlaces {
                    override suspend fun saved() = listOf(CAFE)
                    override suspend fun search(query: String, near: GeoPoint) = listOf(RouteStop(near, query)).also { searches += query }
                    override suspend fun gapsAlong(line: List<GeoPoint>) = LineMapGaps.along(line) { maps.value > 0 }
                },
            )
            val messages = mutableListOf<UiText>()
            val created = mutableListOf<SharedTrip>()
            val ui get() = party.settle().let { model.ui.value }
            val screen get() = ui.screen
            val joinFailure get() = (ui.join?.step as? JoinStep.Failed)?.why

            init {
                screens += this
                scope.launch { model.messages.toList(messages) }
                scope.launch { model.created.toList(created) }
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

    @Test
    fun `another meeting point is planned again before anything is sent`() = ridesTest {
        nila.model.rideTogether(HILLS, null)
        nila.model.pickMeetingPoint(true)
        assertEquals(listOf(CAFE), nila.ui.create?.saved)
        nila.model.searchMeetingPoint("T")
        nila.model.searchMeetingPoint("Tea stall")
        party.later(300)
        assertEquals("typing on cancels the search before it", listOf("Tea stall"), nila.searches)
        val tea = checkNotNull(nila.ui.create?.found).single()
        nila.model.setMeetingPoint(tea)
        assertEquals(tea, nila.ui.create?.meetingPoint)
        assertEquals(tea, (nila.ui.create?.plan as RidePlan.Ready).ride.shared.meetingPoint)
        assertFalse(checkNotNull(nila.ui.create).isPicking)
        assertTrue(party.server.received.isEmpty())
    }

    @Test
    fun `a trip from the own position asks for a meeting point`() = ridesTest {
        nila.model.rideTogether(HILLS.copy(start = null, stops = emptyList()), null)
        assertNull(nila.ui.create?.meetingPoint)
        assertEquals(SharedRoutePlan.NeedsMeetingPoint, (nila.ui.create?.plan as RidePlan.NotPlanned).plan)
        assertEquals("the own position is not offered", listOf(CAFE), HILLS.copy(ownPositions = setOf(TOWN.point)).meetingPoints)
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
        nila.model.signIn()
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
        joel.model.signIn()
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
        joel.model.signIn()
        joel.model.stopSigningIn()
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
        assertEquals(RideFailure.OnOtherPhone(RideMemberState.JOINED), new.ui.join?.failure)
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
        assertEquals("said once", listOf(UiText.of(RideEnding.LEFT.sentence)), joel.messages)
        assertEquals("nothing is left to dismiss", GroupRideState.None(), joel.phone.state)
    }

    // Endings

    @Test
    fun `while riding an ending is one line, and its page comes after the directions`() = ridesTest {
        nila.createRide()
        val joel = Screens("Joel")
        letIn(joel)
        joel.model.close()
        joel.isRiding.value = true
        party.settle()
        nila.model.endForEveryone()
        assertEquals(GroupScreen.NONE, joel.screen)
        assertEquals(listOf(UiText.of(RideEnding.ENDED.sentence)), joel.messages)
        joel.isRiding.value = false
        assertEquals(GroupScreen.ENDED, joel.screen)
        assertEquals("not said twice", 1, joel.messages.size)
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
        nila.model.pickMeetingPoint(true)
        nila.model.back()
        assertEquals("one step back", GroupScreen.CREATE, nila.screen)
        nila.model.back()
        assertEquals(GroupScreen.NONE, nila.screen)
        assertNull(nila.ui.create)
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
