package net.techbuz.ridehud.data.group

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.data.account.InvalidSessionException
import net.techbuz.ridehud.data.group.RideParty.TestPhone
import net.techbuz.ridehud.data.map.online.NetworkState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.ProviderException
import java.security.UnrecoverableKeyException

@OptIn(ExperimentalCoroutinesApi::class)
class GroupRideRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var party: RideParty
    private lateinit var nila: TestPhone
    private lateinit var ravi: TestPhone
    private lateinit var meera: TestPhone

    private fun rideTest(block: suspend TestScope.() -> Unit) = runTest {
        party = RideParty(this, tmp.root)
        nila = party.phone("Nila")
        ravi = party.phone("Ravi")
        meera = party.phone("Meera")
        block()
    }

    private val server get() = party.server
    private val room get() = server.rooms.values.single()

    private fun GroupRideState.InRide.roles() = riders.map { Triple(it.name, it.role, it.state) }

    private suspend fun TestPhone.hasNothingStored() {
        assertEquals(StoredRide.None, store().load())
        assertTrue(dir.list().orEmpty().all { it == GroupRideStore.ERRANDS_FILE })
    }

    // The whole ride

    @Test
    fun threePhonesRideTogetherFromTheInviteToTheEnd() = rideTest {
        assertEquals(GroupRideState.None(), nila.state)
        val link = nila.lead()
        assertEquals(listOf(Triple("Nila", RideRole.LEADER, RideMemberState.JOINED)), nila.inRide.roles())
        assertEquals(RideLink.ONLINE, nila.inRide.link)
        assertFalse(nila.inRide.isSending)

        val invitation = (ravi.rides.preview(link) as RideResult.Done).value
        assertEquals("Sunday hills", invitation.preview.rideName)
        assertEquals("Nila", invitation.preview.leaderName)
        assertEquals(1, invitation.preview.regroupStops)
        assertEquals(19, invitation.freePlaces)
        assertTrue(invitation.preview.lengthMeters in 22_000..22_500)
        ravi.rides.join(invitation, "  Ravi ").isDone()
        assertEquals(GroupRideState.Asked(invitation.preview, isSent = true, RideLink.ONLINE), ravi.state)
        assertEquals(listOf(GroupGuest(1, "Ravi")), nila.inRide.guests)

        nila.rides.accept(1).isDone()
        nila.letIn(meera)
        val names = listOf("Nila", "Ravi", "Meera")
        for (phone in listOf(nila, ravi, meera)) {
            assertEquals(names, phone.inRide.riders.map { it.name })
            assertEquals(phone.name, phone.inRide.self?.name)
            assertEquals("Sunday hills", phone.inRide.rideName)
            assertEquals(emptyList<GroupGuest>(), phone.inRide.guests)
            assertFalse(phone.inRide.isKeyMissing)
        }
        assertNull("only a leader shares the link", ravi.inRide.inviteLink)
        val routes = listOf(nila, ravi, meera).map { (it.inRide.route as GroupRouteState.Ready).shared }
        assertEquals("all measure on the same line", 1, routes.toSet().size)
        assertEquals("Town Gate", routes.first().meetingPoint.label)
        assertEquals(listOf("Hill Cafe"), routes.first().regroupStops.map { it.place.label })
        assertEquals("the leader does not get its own route back", 2, server.commands("GET /route").size)

        nila.rides.setSweep(meera.inRide.self!!.number, isSweep = true).isDone()
        assertEquals(RideRole.SWEEP, ravi.inRide.riders[2].role)
        nila.rides.start().isDone()
        assertTrue(listOf(nila, ravi, meera).all { it.inRide.phase == RidePhase.RIDING })
        assertEquals("starting marks nobody", RideMemberState.JOINED, nila.inRide.self?.state)

        for (phone in listOf(nila, ravi, meera)) phone.rides.reportStarted()
        party.later(1_000)
        assertTrue(ravi.inRide.riders.all { it.state == RideMemberState.STARTED })
        for (phone in listOf(nila, ravi)) phone.rides.reportArrived()
        party.later(1_000)
        assertEquals("a leader who arrives keeps the role", RideRole.LEADER, meera.inRide.riders[0].role)
        meera.rides.reportArrived()
        party.later(1_000)
        for (phone in listOf(nila, ravi, meera)) {
            assertEquals(RideEnding.ENDED, phone.ending)
            phone.hasNothingStored()
        }
        assertTrue(server.rooms.isEmpty())
        nila.rides.dismissEnding()
        assertEquals(GroupRideState.None(), nila.state)
    }

    @Test
    fun onlyCreatingARideShowsThePurchase() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        assertEquals(listOf("POST "), server.received.filter { "X-Play-Purchase-Token" in it.headers }.map { it.command })
        assertEquals("the token is only for whoever has no place yet", setOf("GET /preview", "POST /join"), server.received.filter { "X-Ride-Join-Token" in it.headers }.map { it.command }.toSet())
    }

    @Test
    fun aRideGoesOnAfterARestart() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        val before = listOf(nila.inRide, ravi.inRide)
        ravi.loseSignal()
        nila.restart()
        ravi.restart()
        assertEquals(before[0], nila.inRide)
        assertEquals("also without a signal", before[1].copy(link = RideLink.WAITING), ravi.inRide)
        nila.letIn(meera)
        assertEquals(3, nila.inRide.riders.size)
    }

    @Test
    fun theLeaderLooksAtTheRouteBeforeAnythingIsSent() = rideTest {
        val plan = nila.rides.plan(HILLS, CAFE) as RidePlan.Ready
        assertEquals("Hill Cafe", plan.ride.shared.meetingPoint.label)
        assertEquals(emptyList<RegroupStop>(), plan.ride.shared.regroupStops)
        val noStart = HILLS.copy(start = null, stops = emptyList())
        assertEquals(SharedRoutePlan.NeedsMeetingPoint, (nila.rides.plan(noStart) as RidePlan.NotPlanned).plan)
        assertTrue(server.received.isEmpty())
        nila.hasNothingStored()
    }

    // Repeats

    @Test
    fun aLostAnswerWhileCreatingIsRepeatedWithTheSameBytesAfterARestart() = rideTest {
        for (lost in listOf("POST ", "PUT /items/roster", "PUT /items/invite", "PUT /route")) {
            server.received.clear()
            val phone = party.phone("Leader $lost".filter { it.isLetter() })
            val planned = (phone.rides.plan(HILLS) as RidePlan.Ready).ride
            phone.radio.losesAnswerTo = { it == lost }
            val result = phone.rides.create(planned, "Hills", "Nila")
            if (lost == "POST ") {
                assertEquals(RideFailure.NoSignal, result.why)
                assertFalse(phone.inRide.isCreated)
                assertNull(phone.inRide.inviteLink)
            } else {
                assertTrue("the ride itself exists", result is RideResult.Done && phone.inRide.isCreated)
            }
            assertTrue(phone.inRide.isSending)
            phone.kill()
            phone.radio.losesAnswerTo = { false }
            phone.start()
            party.later(2_000)
            assertFalse(lost, phone.inRide.isSending)
            assertNotNull(phone.inRide.inviteLink)
            val sent = server.received.filter { it.command == lost }
            assertTrue(sent.size > 1)
            for (repeat in sent) assertArrayEquals(lost, sent[0].body, repeat.body)
            val mine = server.rooms.values.single { it.members[0].account == sent[0].account }
            assertEquals(1, mine.routeVersion)
            assertEquals(setOf("roster", "invite"), mine.items.map { it.kind }.toSet())
            phone.rides.endForEveryone().isDone()
        }
    }

    @Test
    fun aLostAnswerToARequestIsRepeatedWithTheSameBytesAfterARestart() = rideTest {
        val link = nila.lead()
        val invitation = (ravi.rides.preview(link) as RideResult.Done).value
        ravi.radio.losesAnswerTo = { it == "POST /join" }
        assertEquals(RideFailure.NoSignal, ravi.rides.join(invitation, "Ravi").why)
        assertFalse((ravi.state as GroupRideState.Asked).isSent)
        // The leader sees the request already.
        nila.rides.accept(1).isDone()
        ravi.kill()
        ravi.radio.losesAnswerTo = { false }
        ravi.start()
        party.later(2_000)
        assertEquals(listOf("Nila", "Ravi"), ravi.inRide.riders.map { it.name })
        val sent = server.commands("POST /join")
        assertEquals(1, sent.map { it.text }.toSet().size)
        assertEquals("one place, however often it is asked for", 2, room.members.size)
    }

    @Test
    fun aLostAnswerToAnAcceptOrARemoveIsRepeatedWithTheSameBytesAfterARestart() = rideTest {
        val link = nila.lead()
        ravi.ask(link)
        nila.radio.losesAnswerTo = { it == "POST /members/1" }
        assertEquals(RideFailure.NoSignal, nila.rides.accept(1).why)
        nila.kill()
        nila.radio.losesAnswerTo = { false }
        nila.start()
        party.later(2_000)
        assertEquals(listOf("Nila", "Ravi"), nila.inRide.riders.map { it.name })
        assertEquals(1, server.commands("POST /members/1").also { assertTrue(it.size > 1) }.map { it.text }.toSet().size)
        nila.letIn(meera)
        assertEquals(listOf("Nila", "Ravi", "Meera"), ravi.inRide.riders.map { it.name })

        server.received.clear()
        nila.radio.losesAnswerTo = { it == "POST /members/1" }
        assertEquals(RideFailure.NoSignal, nila.rides.remove(1).why)
        nila.kill()
        nila.radio.losesAnswerTo = { false }
        nila.start()
        party.later(2_000)
        assertEquals(1, server.commands("POST /members/1").also { assertTrue(it.size > 1) }.map { it.text }.toSet().size)
        assertEquals("the key changed once", 1, room.key)
        assertFalse(nila.inRide.isKeyMissing || meera.inRide.isKeyMissing)
        assertEquals(listOf("Nila", "Meera"), nila.stored()?.roster?.riders?.map { it.name })
        assertEquals(nila.stored()?.keys?.toList()?.last(), meera.stored()?.keys?.toList()?.last())
    }

    @Test
    fun anAcceptThatNeverLeftThePhoneIsSentWhenTheSignalIsBack() = rideTest {
        ravi.ask(nila.lead())
        nila.loseSignal()
        assertEquals(RideFailure.NoSignal, nila.rides.accept(1).why)
        val command = nila.stored()!!.outbox.single()
        // Another tap sends the same thing, not a second box.
        assertEquals(RideFailure.NoSignal, nila.rides.accept(1).why)
        assertEquals(listOf(command), nila.stored()!!.outbox)
        nila.findSignal()
        party.later(1_000)
        assertEquals(command.body, server.commands("POST /members/1").single().text)
        assertEquals(2, ravi.inRide.riders.size)
        assertFalse(nila.inRide.isSending)
    }

    @Test
    fun aSecondTapAfterALostAnswerIsTheSameCommand() = rideTest {
        ravi.ask(nila.lead())
        suspend fun twice(kind: String, tap: suspend () -> RideResult<Unit>) {
            nila.radio.losesAnswerTo = { it == kind }
            assertEquals(RideFailure.NoSignal, tap().why)
            nila.radio.losesAnswerTo = { false }
            tap().isDone()
        }
        twice("POST /members/1") { nila.rides.accept(1) }
        twice("POST /invite") { nila.rides.makeNewLink() }
        twice("POST /members/1") { nila.rides.remove(1) }
        assertEquals(1, room.key)
        assertEquals(1, server.commands("POST /invite").map { it.text }.toSet().size)
    }

    @Test
    fun aLostAnswerToANewLinkKeepsThatLink() = rideTest {
        val old = nila.lead()
        nila.radio.losesAnswerTo = { it == "POST /invite" }
        assertEquals(RideFailure.NoSignal, nila.rides.makeNewLink().why)
        nila.kill()
        nila.radio.losesAnswerTo = { false }
        nila.start()
        party.later(2_000)
        assertEquals(1, server.commands("POST /invite").also { assertTrue(it.size > 1) }.map { it.text }.toSet().size)
        assertFalse(nila.inRide.inviteLink == old)
        ravi.ask(nila.inRide.inviteLink!!)
        assertEquals("Ravi", nila.inRide.guests.single().name)
        // The shared item has it too, for a later leader.
        val shared = room.items.single { it.kind == "invite" }
        val opened = nila.stored()!!.keys!!.openInvite(shared.key, Base64Url.decode(shared.data)!!)
        assertEquals(nila.inRide.inviteLink, opened?.link(RideInvite.HOST))
    }

    @Test
    fun theOldLinkDoesNotComeBackWithTheSharedItems() = rideTest {
        nila.lead()
        server.refuseWith = { request -> FakeRideServer.Refused(500, "INTERNAL_ERROR").takeIf { request.command == "PUT /items/invite" } }
        nila.rides.makeNewLink().isDone()
        val link = nila.inRide.inviteLink
        nila.restart()
        assertEquals("the server still shares the old one", RideLink.ONLINE to link, nila.inRide.link to nila.inRide.inviteLink)
        server.refuseWith = null
        party.later(MINUTE)
        assertFalse(nila.inRide.isSending)
        assertEquals(link, nila.inRide.inviteLink)
    }

    @Test
    fun lostAnswersToTheOtherCommandsAreHarmless() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        nila.radio.losesAnswerTo = { true }
        assertEquals(RideFailure.NoSignal, nila.rides.setSweep(1, isSweep = true).why)
        assertEquals(RideFailure.NoSignal, nila.rides.start().why)
        nila.radio.losesAnswerTo = { false }
        nila.rides.setSweep(1, isSweep = true).isDone()
        nila.rides.start().isDone()
        assertEquals(RideRole.SWEEP, nila.inRide.riders[1].role)
        nila.radio.losesAnswerTo = { true }
        assertEquals(RideFailure.NoSignal, nila.rides.handOver(1).why)
        nila.radio.losesAnswerTo = { false }
        party.settle()
        assertEquals("the server did it, so this phone no longer leads", RideFailure.NotLeader, nila.rides.handOver(1).why)
        assertTrue(ravi.inRide.isLeader)
        ravi.radio.losesAnswerTo = { true }
        // The live connection tells of the end before the answer could.
        assertEquals(RideFailure.NoSignal, ravi.rides.endForEveryone().why)
        assertEquals(RideEnding.ENDED, ravi.ending)
    }

    @Test
    fun endingARideThatIsAlreadyGoneIsSuccess() = rideTest {
        nila.lead()
        nila.isActive.value = false
        party.settle()
        nila.radio.losesAnswerTo = { it == "POST /state" }
        assertEquals(RideFailure.NoSignal, nila.rides.endForEveryone().why)
        assertTrue(server.rooms.isEmpty() && nila.state is GroupRideState.InRide)
        nila.radio.losesAnswerTo = { false }
        nila.rides.endForEveryone().isDone()
        assertEquals(RideEnding.ENDED, nila.ending)
        nila.hasNothingStored()
    }

    @Test
    fun anArrivalWhoseAnswerWasLostEndsTheRide() = rideTest {
        nila.lead()
        nila.rides.start().isDone()
        nila.isActive.value = false
        nila.radio.losesAnswerTo = { it == "POST /me" }
        nila.rides.reportArrived()
        party.later(1_500)
        assertEquals(RideMemberState.ARRIVED, nila.inRide.self?.state)
        assertTrue(nila.inRide.isSending && server.rooms.isEmpty())
        nila.radio.losesAnswerTo = { false }
        party.later(5_000)
        assertEquals(RideEnding.ENDED, nila.ending)
    }

    @Test
    fun aRideThatCannotBeStoredIsNotSent() = rideTest {
        val planned = (nila.rides.plan(HILLS) as RidePlan.Ready).ride
        nila.keystore.failure = ProviderException()
        assertEquals(RideFailure.StorageFailed, nila.rides.create(planned, "Hills", "Nila").why)
        assertTrue(server.received.isEmpty())
        assertEquals(GroupRideState.None(), nila.state)
        nila.keystore.failure = null
        ravi.ask(nila.lead())
        nila.keystore.failure = ProviderException()
        assertEquals(RideFailure.StorageFailed, nila.rides.accept(1).why)
        assertTrue(server.commands("POST /members").isEmpty())
    }

    // Keys and riders

    @Test
    fun twoGuestsLetInOneAfterTheOtherAreBothInTheRoster() = rideTest {
        val link = nila.lead()
        ravi.ask(link)
        meera.ask(link)
        // Without its live connection the phone hears nothing but the answers.
        nila.radio.isDeaf = true
        nila.rides.accept(1).isDone()
        nila.rides.accept(2).isDone()
        assertEquals(listOf("Nila", "Ravi", "Meera"), meera.inRide.riders.map { it.name })
    }

    @Test
    fun aRiderWhoMissedTwoRemovalsOpensTheKeysInOrder() = rideTest {
        val joel = party.phone("Joel")
        nila.lead()
        nila.letIn(ravi, meera, joel)
        joel.loseSignal()
        nila.rides.remove(nila.number("Ravi")).isDone()
        nila.rides.remove(nila.number("Meera")).isDone()
        assertEquals(2, room.key)
        assertEquals(0, joel.stored()?.keys?.newest)
        joel.restart()
        joel.findSignal()
        assertEquals(2, joel.stored()?.keys?.newest)
        assertFalse(joel.inRide.isKeyMissing)
        assertEquals(listOf("Nila", "Joel"), joel.stored()?.roster?.riders?.map { it.name })
        assertEquals(nila.stored()?.keys?.toList(), joel.stored()?.keys?.toList())
        // A late rider gets the newest key only, and with it the roster, the route and the link.
        val kiran = party.phone("Kiran")
        nila.letIn(kiran)
        assertEquals(2, kiran.stored()?.keys?.first)
        assertTrue(kiran.inRide.route is GroupRouteState.Ready)
    }

    @Test
    fun aRemovedRiderLosesEverythingAndCannotComeBack() = rideTest {
        val link = nila.lead()
        nila.letIn(ravi, meera)
        nila.rides.remove(1).isDone()
        assertEquals(RideEnding.REMOVED, ravi.ending)
        ravi.hasNothingStored()
        assertEquals(listOf("Nila" to RideMemberState.JOINED, null to RideMemberState.REMOVED, "Meera" to RideMemberState.JOINED), meera.inRide.riders.map { it.name to it.state })
        assertEquals(RideFailure.Removed, ravi.rides.preview(link).why)

        // Removed while offline: the phone hears of it when it opens the connection.
        meera.loseSignal()
        nila.rides.remove(2).isDone()
        assertEquals(2, meera.inRide.riders.count { it.state.isInRide })
        meera.findSignal()
        assertEquals(RideEnding.REMOVED, meera.ending)
        meera.hasNothingStored()
    }

    @Test
    fun aRiderWhoLeftCanStillBeRemoved() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        ravi.rides.leave()
        party.settle()
        assertEquals(RideMemberState.LEFT, nila.inRide.riders[1].state)
        assertEquals(listOf("Nila", "Ravi", "Meera"), nila.stored()?.roster?.riders?.map { it.name })
        nila.rides.remove(1).isDone()
        assertEquals(1, meera.stored()?.keys?.newest)
        assertEquals(listOf("Nila", "Meera"), meera.stored()?.roster?.riders?.map { it.name })
    }

    @Test
    fun aRegroupStopMovesToTheNewKey() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        // Setting one comes with pull request 5, so the test puts it there.
        fun putRegroup(sealed: ByteArray) = room.putItem("Nila", "regroup", json("key" to room.key, "data" to Base64Url.encode(sealed)))
        putRegroup(nila.stored()!!.keys!!.sealItem(RideItemKind.REGROUP, byteArrayOf(1, 7))!!)
        party.settle()
        nila.rides.remove(1).isDone()
        assertEquals(1, room.items.single { it.kind == "regroup" }.key)
        assertEquals(RideSecret(byteArrayOf(1, 7)), meera.stored()?.regroup)
    }

    @Test
    fun aRegroupStopThatNobodyCanReadDoesNotKeepARiderInTheRide() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        room.putItem("Nila", "regroup", json("key" to 0, "data" to Base64Url.encode(ByteArray(50))))
        party.settle()
        nila.rides.remove(1).isDone()
        assertEquals(1, room.key)
    }

    @Test
    fun aRemovalThatTheServerFindsIncompleteCanBeTriedAgain() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        server.refuseWith = { request -> if (request.text.contains("remove")) FakeRideServer.Refused(409, "KEY_CHANGE_INCOMPLETE", mapOf("members" to listOf(2))) else null }
        val connections = server.commands("GET /live").size
        assertEquals(RideFailure.OutOfDate, nila.rides.remove(1).why)
        server.refuseWith = null
        assertEquals("nothing of it is left to be sent", emptyList<RideCommand>(), nila.stored()?.outbox)
        party.settle()
        assertEquals("a new hello brings what was missing", connections + 1, server.commands("GET /live").size)
        nila.rides.remove(1).isDone()
    }

    @Test
    fun commandsAreRefusedBeforeTheyCanDoHarm() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        assertEquals(RideFailure.NotLeader, ravi.rides.accept(1).why)
        assertEquals(RideFailure.NotLeader, ravi.rides.remove(2).why)
        assertEquals(RideFailure.NotLeader, ravi.rides.start().why)
        assertEquals(RideFailure.NotLeader, ravi.rides.endForEveryone().why)
        assertEquals(RideFailure.NotLeader, ravi.rides.makeNewLink().why)
        assertEquals(RideFailure.HandOverFirst, nila.rides.remove(0).why)
        assertEquals(RideFailure.WrongMemberState(null), nila.rides.accept(9).why)
        assertEquals(RideFailure.WrongMemberState(RideMemberState.JOINED), nila.rides.accept(1).why)
        assertEquals(RideFailure.WrongMemberState(RideMemberState.JOINED), nila.rides.decline(1).why)
        assertEquals(RideFailure.InAnotherRide, nila.rides.create((nila.rides.plan(HILLS) as RidePlan.Ready).ride, "Hills", "Nila").why)
        assertEquals(RideFailure.InThisRide, ravi.rides.preview(nila.inRide.inviteLink!!).why)
        assertEquals(RideFailure.NoRide, party.phone("Kiran").rides.start().why)
        assertEquals(0, room.key)
    }

    @Test
    fun aDeclinedGuestIsTold() = rideTest {
        val link = nila.lead()
        ravi.ask(link)
        nila.rides.decline(1).isDone()
        assertEquals(RideEnding.DECLINED, ravi.ending)
        assertEquals(emptyList<GroupGuest>(), nila.inRide.guests)
        ravi.hasNothingStored()
        assertEquals(RideFailure.Declined, ravi.rides.preview(link).why)
    }

    @Test
    fun namesAreCleanedBeforeTheyAreSealed() = rideTest {
        val link = nila.lead()
        val invitation = (ravi.rides.preview(link) as RideResult.Done).value
        for (bad in listOf("", "  ", "\u200B", "\u202E")) assertEquals(RideFailure.NameNotAllowed, ravi.rides.join(invitation, bad).why)
        ravi.rides.join(invitation, " Ravi\u202E \n Kumar the third of his name").isDone()
        assertEquals("Ravi Kumar the third of", nila.inRide.guests.single().name)
        val planned = (meera.rides.plan(HILLS) as RidePlan.Ready).ride
        assertEquals(RideFailure.NameNotAllowed, meera.rides.create(planned, "\u200B", "Meera").why)
    }

    @Test
    fun aGuestWhoseRequestDoesNotOpenCanOnlyBeDeclined() = rideTest {
        nila.lead()
        room.join("Stranger", FakeRideServer.Received("Stranger", "POST", "", json("request" to Base64Url.encode(ByteArray(80))).toString().toByteArray(), mapOf("X-Ride-Join-Token" to nila.token())))
        assertEquals(listOf(GroupGuest(1, null)), nila.inRide.guests)
        assertEquals(RideFailure.UnreadableRequest, nila.rides.accept(1).why)
        nila.rides.decline(1).isDone()
    }

    private suspend fun TestPhone.token() = Base64Url.encode(stored()!!.invite!!.joinToken.toByteArray())

    // Who leads

    @Test
    fun aRiderTakesOverWhenTheLeaderIsGone() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        assertEquals("not in the lobby", RideFailure.NotStarted, ravi.rides.takeOver().why)
        nila.rides.setSweep(meera.inRide.self!!.number, isSweep = true).isDone()
        nila.rides.start().isDone()
        assertNull(ravi.inRide.takeOverAtMs)
        assertEquals("connected", RideFailure.LeaderPresent(null), ravi.rides.takeOver().why)

        // The time is shown by the clock of the phone, which is wrong here.
        ravi.clock.wallOffsetMs = 40 * MINUTE
        ravi.restart()
        nila.loseSignal()
        val from = ravi.clock.wallMs + 15 * MINUTE
        party.later(5 * MINUTE)
        assertEquals(from, ravi.inRide.takeOverAtMs)
        assertEquals(RideFailure.LeaderPresent(from), ravi.rides.takeOver().why)
        party.later(10 * MINUTE)
        assertEquals("the sweep goes first", RideFailure.SweepPresent, ravi.rides.takeOver().why)
        meera.loseSignal()
        val joel = party.phone("Joel").also { it.ask(nila.inRide.inviteLink!!) }
        assertEquals("a rider does not see who waits", emptyList<GroupGuest>(), ravi.inRide.guests)

        ravi.rides.takeOver().isDone()
        assertTrue(ravi.inRide.isLeader)
        assertEquals("the invite came with the shared items", nila.inRide.inviteLink, ravi.inRide.inviteLink)
        ravi.rides.accept(ravi.inRide.guests.single().number).isDone()
        assertEquals(listOf("Nila", "Ravi", "Meera", "Joel"), joel.inRide.riders.map { it.name })
        ravi.rides.remove(0).isDone()
        assertEquals(1, joel.stored()?.keys?.newest)
        nila.findSignal()
        assertEquals(RideEnding.REMOVED, nila.ending)
        // The new leader makes a link that names them.
        ravi.rides.makeNewLink().isDone()
        assertEquals("Ravi", (party.phone("Kiran").rides.preview(ravi.inRide.inviteLink!!) as RideResult.Done).value.preview.leaderName)
    }

    @Test
    fun aLeaderWhoHandsOverForgetsWhoIsWaiting() = rideTest {
        val link = nila.lead()
        nila.letIn(ravi)
        meera.ask(link)
        assertEquals(1, nila.inRide.guests.size)
        nila.rides.handOver(1).isDone()
        assertFalse(nila.inRide.isLeader)
        assertEquals(emptyList<GroupGuest>(), nila.inRide.guests)
        assertNull(nila.inRide.inviteLink)
        assertEquals("Meera", ravi.inRide.guests.single().name)
        ravi.rides.accept(2).isDone()
        assertEquals(3, meera.inRide.riders.size)
    }

    @Test
    fun theSweepLeadsWhenTheLeaderLeaves() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        nila.rides.setSweep(2, isSweep = true).isDone()
        nila.rides.leave()
        assertEquals(RideEnding.LEFT, nila.ending)
        assertTrue(meera.inRide.isLeader)
        nila.hasNothingStored()
    }

    // Links

    @Test
    fun aNewLinkCancelsTheRequestsThatWait() = rideTest {
        val old = nila.lead()
        nila.letIn(meera)
        ravi.ask(old)
        nila.rides.makeNewLink().isDone()
        assertEquals(RideEnding.INVITE_GONE, ravi.ending)
        assertEquals(emptyList<GroupGuest>(), nila.inRide.guests)
        assertEquals(RideFailure.Gone, ravi.rides.preview(old).why)
        assertEquals("riders are not affected", 2, meera.inRide.riders.size)
        nila.letIn(ravi)
        assertEquals(3, ravi.inRide.riders.size)
    }

    @Test
    fun onlyAnInviteOfThisVersionIsAsked() = rideTest {
        val link = nila.lead()
        assertEquals(RideFailure.InviteNeedsUpdate, ravi.rides.preview(link.replace("/j/1", "/j/2")).why)
        assertEquals(RideFailure.NotAnInvite, ravi.rides.preview("https://example.org/j/1").why)
        assertTrue(server.commands("GET /preview").isEmpty())
        val mistyped = link.dropLast(5) + "AAAAA".let { if (link.endsWith(it)) "QQQQQ" else it }
        assertTrue(ravi.rides.preview(mistyped).why in listOf(RideFailure.Gone, RideFailure.NotAnInvite))
    }

    @Test
    fun aFullRideAndTheOtherLimitsHaveTheirOwnAnswers() = rideTest {
        val link = nila.lead()
        val invitation = (ravi.rides.preview(link) as RideResult.Done).value
        val codes = mapOf("RIDE_FULL" to RideFailure.RideFull, "REQUESTS_FULL" to RideFailure.RequestsFull, "JOIN_LIMIT" to RideFailure.JoinLimit, "INVALID_REQUEST" to RideFailure.Failed(mayRepeat = false))
        for ((code, why) in codes) {
            server.refuseWith = { FakeRideServer.Refused(409, code) }
            assertEquals(why, ravi.rides.join(invitation, "Ravi").why)
            assertEquals(GroupRideState.None(RideEnding.REFUSED, why), ravi.state)
            ravi.hasNothingStored()
        }
        server.refuseWith = null
        party.later(5 * MINUTE)
        assertEquals("a refused request left nothing to give back", 0, server.commands("POST /leave").size)

        meera.isSubscriber = false
        val planned = (meera.rides.plan(HILLS) as RidePlan.Ready).ride
        assertEquals(RideFailure.SubscriptionRequired, meera.rides.create(planned, "Hills", "Meera").why)
        meera.isSubscriber = true
        for ((refusal, why) in listOf(
            FakeRideServer.Refused(403, "SUBSCRIPTION_REQUIRED") to RideFailure.SubscriptionRequired,
            FakeRideServer.Refused(429, "RIDE_QUOTA_EXCEEDED", retryAfter = 7_200) to RideFailure.TooManyNewRides(2 * HOUR),
        )) {
            server.refuseWith = { request -> refusal.takeIf { request.command == "POST " } }
            assertEquals(why, meera.rides.create(planned, "Hills", "Meera").why)
            assertEquals(RideEnding.REFUSED, meera.ending)
        }
        server.refuseWith = { request -> FakeRideServer.Refused(503, "BILLING_UNAVAILABLE").takeIf { request.command == "POST " } }
        assertEquals(RideFailure.BillingUnavailable, meera.rides.create(planned, "Hills", "Meera").why)
        assertFalse(meera.inRide.isCreated)
        server.refuseWith = null
        meera.rides.retry().isDone()
        assertTrue(meera.inRide.isCreated)
    }

    // A second phone

    @Test
    fun aSecondPhoneTakesThePlaceOver() = rideTest {
        val link = nila.lead()
        nila.letIn(ravi)
        val newPhone = party.phone("RaviNew", account = "Ravi")
        val invitation = (newPhone.rides.preview(link) as RideResult.Done).value
        assertEquals(RideFailure.OnOtherPhone(1, RideMemberState.JOINED), newPhone.rides.join(invitation, "Ravi").why)
        assertEquals("asking alone changes nothing", 2, ravi.inRide.riders.size)
        newPhone.rides.join(invitation, "Ravi", otherPlace = 1).isDone()
        assertEquals(RideEnding.OTHER_PHONE, ravi.ending)
        ravi.hasNothingStored()
        nila.rides.accept(2).isDone()
        assertEquals(2, newPhone.inRide.self?.number)
    }

    @Test
    fun aPhoneWhosePlaceIsGoneGivesUpAndTheOtherOneGoesOn() = rideTest {
        val link = nila.lead()
        nila.letIn(ravi)
        ravi.kill()
        val newPhone = party.phone("RaviNew", account = "Ravi")
        newPhone.rides.join((newPhone.rides.preview(link) as RideResult.Done).value, "Ravi", otherPlace = 1).isDone()
        nila.rides.accept(2).isDone()
        ravi.start()
        assertEquals(RideEnding.OTHER_PHONE, ravi.ending)
        ravi.hasNothingStored()
        // Opening the ride there has closed the connection here. This phone keeps the ride but does not fight for it.
        assertEquals(RideLink.OTHER_PHONE, newPhone.inRide.link)
        party.later(10 * MINUTE)
        assertEquals(RideLink.OTHER_PHONE, newPhone.inRide.link)
        newPhone.rides.connectAgain()
        assertEquals(RideLink.ONLINE, newPhone.inRide.link)
        assertEquals("the old phone must not take the account out", 0, room.members.count { it.number == 2 && !it.isActive })
    }

    // The same account on a new phone, while the old one has no signal.
    private suspend fun RideParty.takeOver(link: String): RideParty.TestPhone {
        val new = phone("RaviNew", account = "Ravi")
        val invitation = (new.rides.preview(link) as RideResult.Done).value
        val other = new.rides.join(invitation, "Ravi").why as RideFailure.OnOtherPhone
        new.rides.join(invitation, "Ravi", otherPlace = other.number).isDone()
        return new
    }

    @Test
    fun aLateGoodbyeOfTheOldPhoneLeavesTheNewOneInTheRide() = rideTest {
        val link = nila.lead()
        nila.letIn(ravi)
        nila.rides.start().isDone()
        ravi.loseSignal()
        ravi.rides.reportStarted()
        ravi.rides.reportArrived()
        ravi.rides.leave()
        val new = party.takeOver(link)
        nila.rides.accept(2).isDone()
        ravi.findSignal()
        party.later(2 * MINUTE)
        assertEquals(emptyList<RideErrand>(), ravi.store().loadErrands())
        assertEquals(listOf("joined", "left", "joined"), room.members.map { it.state })
        assertEquals(RideLink.ONLINE, new.inRide.link)
    }

    @Test
    fun aReportOfTheOldPhoneIsNotOneOfTheNewOne() = rideTest {
        val link = nila.lead()
        nila.letIn(ravi)
        nila.rides.start().isDone()
        ravi.loseSignal()
        ravi.rides.reportArrived()
        party.takeOver(link)
        nila.rides.accept(2).isDone()
        // It still thinks it is in the ride.
        ravi.findSignal()
        party.later(2 * MINUTE)
        assertEquals(RideEnding.OTHER_PHONE, ravi.ending)
        assertEquals(listOf("joined", "left", "joined"), room.members.map { it.state })
    }

    @Test
    fun givingUpAPlaceThatIsGoneMeanwhileTouchesNoOther() = rideTest {
        val link = nila.lead()
        nila.letIn(ravi)
        val new = party.takeOver(link)
        // The rider was asked about place 1 and took a while to answer.
        val third = party.phone("RaviThird", account = "Ravi")
        val invitation = (third.rides.preview(link) as RideResult.Done).value
        assertEquals(RideFailure.OnOtherPhone(2, RideMemberState.PENDING), third.rides.join(invitation, "Ravi", otherPlace = 1).why)
        assertEquals(listOf("joined", "left", "pending"), room.members.map { it.state })
        assertTrue(new.state is GroupRideState.Asked)
    }

    @Test
    fun aRequestWithoutAnAnswerIsTakenBackAloneByItself() = rideTest {
        val link = nila.lead()
        val invitation = (ravi.rides.preview(link) as RideResult.Done).value
        // The server has the request, but this phone never hears its number.
        ravi.radio.losesAnswerTo = { it == "POST /join" }
        assertEquals(RideFailure.NoSignal, ravi.rides.join(invitation, "Ravi").why)
        ravi.loseSignal()
        ravi.rides.leave()
        party.takeOver(link)
        ravi.radio.losesAnswerTo = { false }
        ravi.findSignal()
        party.later(2 * MINUTE)
        assertEquals(emptyList<RideErrand>(), ravi.store().loadErrands())
        assertEquals(listOf("joined", "left", "pending"), room.members.map { it.state })

        // Without another phone the request does go away.
        meera.radio.losesAnswerTo = { it == "POST /join" }
        meera.rides.join((meera.rides.preview(link) as RideResult.Done).value, "Meera")
        meera.rides.leave()
        party.later(2 * MINUTE)
        assertEquals("left", room.members[3].state)
    }

    // Without a signal

    @Test
    fun leavingWithoutASignalIsToldLaterAlsoFromTheNextRide() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        val first = room
        ravi.loseSignal()
        ravi.rides.leave()
        assertEquals(RideEnding.LEFT, ravi.ending)
        ravi.hasNothingStored()
        ravi.restart()
        assertEquals("a restart does not bring the ride back", GroupRideState.None(), ravi.state)
        assertEquals("joined", first.members[1].state)

        val joel = party.phone("Joel")
        val other = joel.lead()
        // The answers of the first ride get lost for a while, so the errand is still there when the next ride begins.
        ravi.radio.losesAnswerTo = { it == "POST /leave" }
        ravi.radio.hasSignal = true
        ravi.ask(other)
        joel.rides.accept(1).isDone()
        assertEquals(2, ravi.inRide.riders.size)
        ravi.restart()
        ravi.radio.losesAnswerTo = { false }
        party.later(2 * MINUTE)
        assertEquals("left", first.members[1].state)
        assertEquals(emptyList<RideErrand>(), ravi.store().loadErrands())
        assertEquals("the new ride is not touched", 2, ravi.inRide.riders.count { it.state.isInRide })
    }

    @Test
    fun aRiderWhoComesBackIsNotTakenOutByTheOldErrand() = rideTest {
        val link = nila.lead()
        nila.letIn(ravi)
        val invitation = (meera.rides.preview(link) as RideResult.Done).value
        ravi.radio.losesAnswerTo = { it == "POST /leave" }
        server.refuseWith = { request -> FakeRideServer.Refused(500, "INTERNAL_ERROR").takeIf { request.command == "POST /leave" } }
        ravi.rides.leave()
        party.settle()
        assertEquals("nothing is sent before the errand", RideFailure.NoSignal, ravi.rides.join(invitation, "Ravi").why)
        assertTrue(ravi.state is GroupRideState.None)
        ravi.radio.losesAnswerTo = { false }
        server.refuseWith = null
        ravi.rides.join(invitation, "Ravi").isDone()
        party.later(5 * MINUTE)
        assertEquals(listOf("joined", "left", "pending"), room.members.map { it.state })
        assertTrue(ravi.state is GroupRideState.Asked)
    }

    @Test
    fun anArrivalWithoutASignalIsNotLost() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        nila.rides.start().isDone()
        val first = room
        ravi.loseSignal()
        ravi.rides.reportStarted()
        ravi.rides.reportArrived()
        assertEquals(RideMemberState.ARRIVED, ravi.inRide.self?.state)
        // The directions have ended and the app is closed.
        ravi.isActive.value = false
        ravi.restart()
        ravi.findSignal()
        party.later(1_000)
        assertEquals("arrived", first.members[1].state)
        assertEquals(RideMemberState.ARRIVED, nila.inRide.riders[1].state)

        meera.loseSignal()
        meera.rides.reportArrived()
        meera.rides.leave()
        meera.restart()
        server.received.clear()
        meera.findSignal()
        party.later(MINUTE)
        assertEquals(listOf("POST /me", "POST /leave"), server.received.filter { it.account == "Meera" }.map { it.command })
    }

    @Test
    fun leavingDoesNotWaitForACommandThatHangs() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        val gate = CompletableDeferred<Unit>()
        nila.beforeHeaders = { gate.await() }
        val starting = async { nila.rides.start() }
        party.settle()
        nila.rides.leave()
        assertEquals(RideEnding.LEFT, nila.ending)
        assertEquals("the server has not heard of it yet", "joined", room.members[0].state)
        gate.complete(Unit)
        party.settle()
        assertEquals("one after the other", listOf("POST /state", "POST /leave"), server.received.filter { it.account == "Nila" }.takeLast(2).map { it.command })
        starting.await()
        assertTrue(ravi.inRide.isLeader)
        assertEquals(RideEnding.LEFT, nila.ending)
    }

    @Test
    fun cancellingARideThatWasPerhapsCreatedEndsIt() = rideTest {
        nila.radio.losesAnswerTo = { it == "POST " }
        nila.rides.create((nila.rides.plan(HILLS) as RidePlan.Ready).ride, "Hills", "Nila")
        assertEquals(1, server.rooms.size)
        nila.rides.leave()
        party.settle()
        assertTrue(server.rooms.isEmpty())
    }

    @Test
    fun aRideThatEndedWhileThePhoneWasOffline() = rideTest {
        val link = nila.lead()
        nila.letIn(ravi)
        meera.ask(link)
        ravi.loseSignal()
        meera.kill()
        nila.rides.endForEveryone().isDone()
        nila.hasNothingStored()
        assertEquals(2, ravi.inRide.riders.size)
        ravi.findSignal()
        meera.start()
        assertEquals(RideEnding.ENDED, ravi.ending)
        assertEquals("a guest is not told which", RideEnding.INVITE_GONE, meera.ending)
        ravi.hasNothingStored()
        meera.hasNothingStored()
    }

    // The connection

    @Test
    fun theConnectionIsOpenOnlyWhileItIsNeeded() = rideTest {
        nila.isActive.value = false
        nila.lead()
        assertTrue(nila.radio.sockets.isEmpty())
        assertEquals(RideLink.IDLE, nila.inRide.link)
        nila.isActive.value = true
        assertEquals(RideLink.ONLINE, nila.inRide.link)
        nila.isActive.value = false
        assertEquals(RideLink.IDLE, nila.inRide.link)
        assertTrue(nila.radio.sockets.isEmpty())
        assertNotNull("the server knows at once", room.leaderAwaySinceMs)
        nila.isActive.value = true
        party.settle()
        nila.rides.leave()
        party.settle()
        assertTrue(nila.radio.sockets.isEmpty())
        server.received.clear()
        party.later(HOUR)
        assertTrue("no ride, no connection", server.received.isEmpty())
    }

    @Test
    fun aLostConnectionComesBackAfterOneTwoFourAndAtMostSixtySeconds() = rideTest {
        nila.lead()
        party.later(MINUTE)
        val lostAt = party.serverNowMs
        val tries = mutableListOf<Long>()
        nila.radio.hasSignal = false
        server.received.clear()
        var known = 0
        val attempts = nila.countConnections()
        while (tries.size < 9) {
            party.later(100)
            if (attempts() > known) {
                known = attempts()
                tries += party.serverNowMs - lostAt
            }
        }
        val waits = listOf(tries[0]) + tries.zipWithNext { a, b -> b - a }
        val limits = listOf(1_000, 2_000, 4_000, 8_000, 16_000, 32_000, 60_000, 60_000, 60_000)
        for ((wait, limit) in waits.zip(limits)) assertTrue("$waits", wait in limit * 3 / 4 - 100..limit + 100L)
        assertTrue("with a random part", waits.takeLast(3).toSet().size > 1)
        assertEquals(RideLink.WAITING, nila.inRide.link)
        // Android reports a network.
        nila.network.value = nila.network.value.copy(unmetered = true)
        nila.radio.hasSignal = true
        assertEquals(RideLink.ONLINE, nila.inRide.link)
    }

    // Counts how often the phone asks for its sign-in headers, which it does before every try.
    private fun TestPhone.countConnections(): () -> Int {
        var count = 0
        beforeHeaders = { count++ }
        return { count }
    }

    @Test
    fun thePhoneSaysPingAndNoticesADeadConnection() = rideTest {
        nila.lead()
        val socket = nila.socket
        party.later(20 * MINUTE)
        assertTrue("${socket.sent}", socket.sent.size >= 4 && socket.sent.all { it == "ping" })
        assertTrue("the same connection", nila.socket === socket)
        nila.radio.isDeaf = true
        party.later(3 * MINUTE)
        nila.radio.isDeaf = false
        party.later(2_000)
        assertFalse(nila.socket === socket)
        assertEquals(RideLink.ONLINE, nila.inRide.link)
        // A change of network is a reason to look at once.
        val second = nila.socket
        val pings = second.sent.size
        party.later(MINUTE)
        nila.network.value = nila.network.value.copy(unmetered = true)
        party.settle()
        assertEquals(pings + 1, second.sent.size)
    }

    @Test
    fun whatArrivesOnAReplacedConnectionIsIgnored() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        val old = ravi.socket
        ravi.isActive.value = false
        party.settle()
        ravi.isActive.value = true
        party.settle()
        old.listener.onMessage(old, json("type" to "state", "ride" to json("state" to "riding", "livePositions" to false, "key" to 0, "routeVersion" to 9, "expiresAtMs" to 1)).toString())
        old.listener.onClosing(old, 4001, "")
        assertEquals(RidePhase.LOBBY, ravi.inRide.phase)
        assertEquals(RideLink.ONLINE, ravi.inRide.link)
    }

    @Test
    fun aServerUpdateOnlyCostsTheConnection() = rideTest {
        nila.lead()
        for (code in listOf(1001, 1003, 1012, 4999)) {
            nila.socket.closedByServer(code)
            assertEquals(RideLink.WAITING, nila.inRide.link)
            party.later(20_000)
            assertEquals(RideLink.ONLINE, nila.inRide.link)
        }
    }

    // Damaged or hostile

    @Test
    fun damagedEventsChangeNothing() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        val before = ravi.inRide
        val keys = ravi.stored()?.keys
        val rider = json("number" to 7, "role" to "rider", "state" to "joined", "joinedAtMs" to 1)
        val state = room.view()
        val junk = Base64Url.encode(ByteArray(120))
        val events = listOf(
            "", "[]", "{", "null", "[".repeat(5_000), """{"type":4}""", """{"type":"later","x":1}""", """{"type":"member"}""", """{"type":"hello"}""",
            json("type" to "member", "member" to changed(rider, "number" to 256)), json("type" to "member", "member" to changed(rider, "number" to -1)),
            json("type" to "member", "member" to changed(rider, "role" to "king")), json("type" to "member", "member" to changed(rider, "state" to "pending", "request" to junk)),
            json("type" to "key", "key" to -1, "box" to junk), json("type" to "key", "key" to 300, "box" to junk),
            json("type" to "state", "ride" to changed(state, "key" to 256)), json("type" to "state", "ride" to changed(state, "routeVersion" to -1)),
            json("type" to "item", "kind" to "roster", "key" to 0, "data" to junk), json("type" to "item", "kind" to "roster", "key" to 0, "data" to "***"),
            json("type" to "item", "kind" to "roster", "key" to 5, "data" to junk), json("type" to "item", "kind" to "invite", "key" to 0, "data" to junk),
            json("type" to "item", "kind" to "checkin", "key" to 0, "data" to junk), json("type" to "item", "kind" to "checkin", "member" to 999, "key" to 0, "data" to junk),
            json("type" to "item", "kind" to "later", "key" to 0, "data" to junk), json("type" to "route", "version" to -3),
        )
        for (event in events) {
            ravi.socket.receive(event.toString())
            assertEquals(event.toString().take(80), before, ravi.inRide)
        }
        assertEquals(keys, ravi.stored()?.keys)
    }

    private fun changed(old: kotlinx.serialization.json.JsonObject, vararg fields: Pair<String, Any?>) = kotlinx.serialization.json.JsonObject(old + json(*fields))

    @Test
    fun aHelloThatCannotBeTrueIsAskedForAgain() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        nila.rides.remove(2).isDone()
        val before = ravi.inRide
        val stored = ravi.stored()
        val good = room.helloFor(room.members[1])
        val ride = room.view()
        val members = good.getValue("members") as kotlinx.serialization.json.JsonArray
        val bad = listOf(
            changed(good, "ride" to null), changed(good, "ride" to changed(ride, "key" to 0)), changed(good, "ride" to changed(ride, "key" to 900)),
            changed(good, "members" to emptyList<Any>()), changed(good, "members" to members.drop(1)), changed(good, "members" to members + members[1]),
            changed(good, "you" to json("number" to 1, "role" to "leader", "state" to "joined")), changed(good, "you" to json("number" to 1, "role" to "rider", "state" to "pending")),
            changed(good, "ride" to null, "you" to json("number" to 1, "role" to "rider", "state" to "pending")),
        )
        for (hello in bad) {
            val connections = server.commands("GET /live").size
            ravi.socket.receive(hello)
            assertEquals(hello.toString(), before.copy(link = RideLink.WAITING), ravi.inRide)
            party.later(MINUTE)
            assertEquals("it starts again", connections + 1, server.commands("GET /live").size)
            assertEquals(before, ravi.inRide)
        }
        assertEquals(stored?.keys, ravi.stored()?.keys)
        assertEquals(stored?.roster, ravi.stored()?.roster)
    }

    @Test
    fun aRosterThatDoesNotNameThisPhoneIsNotUsed() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        val leader = nila.stored()!!
        val real = leader.roster!!
        val stranger = RosterRider(1, "Ravi", RiderKeyPair.generate().publicKey)
        for (riders in listOf(real.riders.take(1), listOf(real.riders[0], stranger))) {
            val sealed = leader.keys!!.sealRoster(Roster(RideSecret.randomKey(), riders))!!
            ravi.socket.receive(json("type" to "item", "kind" to "roster", "key" to 0, "data" to Base64Url.encode(sealed)))
            party.settle()
            assertEquals(real, ravi.stored()?.roster)
            assertTrue(ravi.inRide.route is GroupRouteState.Ready)
        }
    }

    @Test
    fun aKeyBoxThatDoesNotOpenLeavesTheOldKeys() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        server.refuseWith = { request ->
            if (request.text.contains("remove")) room.members[1].boxes += 1 to "AAAA"
            null
        }
        ravi.kill()
        nila.rides.remove(2).isDone()
        assertFalse(nila.inRide.isKeyMissing)
        ravi.start()
        // Two boxes with one number: which one counts would depend on their order.
        assertTrue(ravi.inRide.isKeyMissing)
        assertEquals(0, ravi.stored()?.keys?.newest)
        assertEquals("the names from before", listOf("Nila", "Ravi", "Meera"), ravi.inRide.riders.map { it.name })
        nila.rides.handOver(1).isDone()
        party.settle()
        assertEquals("without the key nobody can be let in", RideFailure.KeyMissing, ravi.rides.makeNewLink().why)
    }

    @Test
    fun aGuestWhoseBoxIsDamagedIsInTheRideButCannotReadIt() = rideTest {
        ravi.ask(nila.lead())
        server.refuseWith = { request ->
            if (request.text.contains("accept")) room.members[1].boxes += 0 to Base64Url.encode(ByteArray(120))
            null
        }
        nila.rides.accept(1).isDone()
        assertTrue(ravi.inRide.isKeyMissing)
        assertEquals(listOf(null, null), ravi.inRide.riders.map { it.name })
        assertEquals("Sunday hills", ravi.inRide.rideName)
    }

    @Test
    fun aRouteThatDoesNotOpenIsSaidOnceAndNotAskedForAgain() = rideTest {
        nila.lead()
        val good = room.route!!
        val newer = SealedRoute.seal(RideId.parse(room.id)!!, byteArrayOf(2, 0))!!
        for ((bytes, expected) in listOf(ByteArray(200) to GroupRouteState.Damaged, good.copyOf(good.size - 1) to GroupRouteState.Damaged, newer.bytes to GroupRouteState.Damaged)) {
            room.route = bytes
            val phone = party.phone("Guest${bytes.size}")
            nila.letIn(phone)
            assertEquals(expected, phone.inRide.route)
            val asked = server.commands("GET /route").size
            party.later(30 * MINUTE)
            phone.restart()
            assertEquals(asked, server.commands("GET /route").size)
            assertEquals(expected, phone.inRide.route)
        }
        // A new version is asked for.
        room.route = good
        room.routeVersion = 2
        room.broadcast(json("type" to "route", "version" to 2))
        assertTrue(party.phone("Last").also { nila.letIn(it) }.inRide.route is GroupRouteState.Ready)
    }

    @Test
    fun aRouteFromANewerAppSaysSo() {
        val id = RideId.random()
        val pair = RiderKeyPair.generate()
        val sealed = SealedRoute.seal(id, byteArrayOf(2, 0))!!
        val ride = GroupRide(id, "a", RideClock(null, 0, 0, 0), RideRole.RIDER, pair, RideSecret.randomKey(), roster = Roster(sealed.key, listOf(RosterRider(0, "Nila", pair.publicKey))))
        assertEquals(GroupRouteState.None, ride.openRoute())
        assertEquals(GroupRouteState.NeedsUpdate, ride.copy(route = HeldRoute(1, RideSecret(sealed.bytes))).openRoute())
    }

    @Test
    fun aRouteThatDidNotArriveIsAskedForAgain() = rideTest {
        nila.lead()
        ravi.radio.losesAnswerTo = { it == "GET /route" }
        nila.letIn(ravi)
        assertEquals(GroupRouteState.Loading, ravi.inRide.route)
        ravi.radio.losesAnswerTo = { false }
        party.later(5_000)
        assertTrue(ravi.inRide.route is GroupRouteState.Ready)
        assertEquals(1, ravi.stored()?.route?.version)
    }

    // Limits, sign-in and the switch

    @Test
    fun afterTooManyRequestsNothingIsSentBeforeItsTime() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        server.refuseWith = { FakeRideServer.Refused(429, "RATE_LIMIT_EXCEEDED", retryAfter = 40) }
        assertEquals(RideFailure.TooManyRequests(40_000), nila.rides.setSweep(1, isSweep = true).why)
        server.refuseWith = null
        server.received.clear()
        nila.rides.reportStarted()
        party.later(10_000)
        assertEquals(RideFailure.TooManyRequests(30_000), nila.rides.setSweep(1, isSweep = true).why)
        nila.isActive.value = false
        party.settle()
        nila.isActive.value = true
        party.later(29_000)
        assertTrue("${server.received.map { it.command }}", server.received.isEmpty())
        party.later(3_000)
        assertEquals(RideLink.ONLINE, nila.inRide.link)
        nila.rides.setSweep(1, isSweep = true).isDone()

        // The same for the connection itself.
        server.refuseWith = { request -> FakeRideServer.Refused(429, "RATE_LIMIT_EXCEEDED", retryAfter = 50).takeIf { request.command == "GET /live" } }
        nila.radio.sockets.single().closedByServer(1012)
        party.later(2_000)
        server.refuseWith = null
        server.received.clear()
        party.later(47_000)
        assertTrue(server.received.isEmpty())
        party.later(5_000)
        assertEquals(RideLink.ONLINE, nila.inRide.link)
    }

    @Test
    fun anExpiredSignInWaitsForTheRider() = rideTest {
        nila.lead()
        nila.beforeHeaders = { throw InvalidSessionException() }
        assertEquals(RideFailure.SignInAgain, nila.rides.setSweep(0, isSweep = true).why)
        nila.accounts.value = RideAccount("Nila", hasSession = false)
        assertEquals(RideLink.SIGN_IN_AGAIN, nila.inRide.link)
        assertTrue(nila.radio.sockets.isEmpty())
        nila.rides.reportStarted()
        nila.restart()
        party.later(HOUR)
        assertEquals("the ride is kept", 1, nila.inRide.riders.size)
        nila.beforeHeaders = {}
        nila.signIn("Nila")
        assertEquals(RideLink.ONLINE, nila.inRide.link)

        ravi.accounts.value = null
        assertEquals(RideFailure.SignInAgain, ravi.rides.preview(nila.inRide.inviteLink!!).why)
        meera.beforeHeaders = { throw IOException() }
        assertEquals(RideFailure.NotVerified, meera.rides.preview(nila.inRide.inviteLink!!).why)
        meera.loseSignal()
        assertEquals(RideFailure.NoSignal, meera.rides.preview(nila.inRide.inviteLink!!).why)
    }

    @Test
    fun theServerSwitchIsNotTheEndOfARide() = rideTest {
        val link = nila.lead()
        server.isOn = false
        assertEquals(RideFailure.SwitchedOff, ravi.rides.preview(link).why)
        val planned = (ravi.rides.plan(HILLS) as RidePlan.Ready).ride
        assertEquals(RideFailure.SwitchedOff, ravi.rides.create(planned, "Hills", "Ravi").why)
        assertEquals("no ride that appears later by itself", GroupRideState.None(RideEnding.REFUSED, RideFailure.SwitchedOff), ravi.state)
        nila.socket.closedByServer(1012)
        party.later(2_000)
        assertEquals(RideLink.SWITCHED_OFF, nila.inRide.link)
        server.isOn = true
        party.later(10 * MINUTE)
        assertEquals(RideLink.ONLINE, nila.inRide.link)
        assertEquals(1, server.rooms.size)
    }

    @Test
    fun anAnswerFromSomethingInBetweenEndsNothing() = rideTest {
        nila.lead()
        for (refusal in listOf(FakeRideServer.Refused(500, "INTERNAL_ERROR"), FakeRideServer.Refused(404, "SOMETHING"), FakeRideServer.Refused(405, "METHOD_NOT_ALLOWED"))) {
            server.refuseWith = { refusal }
            assertEquals(RideFailure.Failed(mayRepeat = refusal.status == 500), nila.rides.start().why)
            assertTrue(nila.state is GroupRideState.InRide)
        }
    }

    // Time

    @Test
    fun aRideEndsAfterTwelveHoursWhateverThePhoneThinksTheDateIs() = rideTest {
        for (offset in listOf(-400 * 24 * HOUR, 0L, 400 * 24 * HOUR)) {
            val phone = party.phone("Phone${offset / HOUR + 9_600}")
            phone.clock.wallOffsetMs = offset
            phone.lead()
            party.later(HOUR)
            phone.rides.start().isDone()
            assertEquals(phone.clock.wallMs + 12 * HOUR, phone.inRide.endsAtMs)
            phone.loseSignal()
            party.later(11 * HOUR)
            // The rider sets the clock, and later starts the phone again.
            phone.clock.wallOffsetMs += 3 * HOUR
            party.later(30 * MINUTE)
            assertTrue(phone.state is GroupRideState.InRide)
            party.later(31 * MINUTE)
            assertEquals(RideEnding.EXPIRED, phone.ending)
            phone.hasNothingStored()
        }
    }

    @Test
    fun aRideEndsAfterARestartOfThePhoneToo() = rideTest {
        nila.clock.wallOffsetMs = 24 * HOUR
        nila.lead()
        nila.rides.start().isDone()
        nila.loseSignal()
        nila.kill()
        party.later(6 * HOUR)
        nila.clock.boot++
        nila.clock.bootedAtMs = nila.clock.elapsedMs + nila.clock.bootedAtMs
        nila.start()
        assertTrue(nila.state is GroupRideState.InRide)
        nila.kill()
        party.later(6 * HOUR)
        nila.start()
        assertEquals(RideEnding.EXPIRED, nila.ending)
        nila.hasNothingStored()
    }

    @Test
    fun aRequestThatNobodyAnswersIsNotKeptForever() = rideTest {
        ravi.ask(nila.lead())
        ravi.loseSignal()
        party.later(7 * 24 * HOUR)
        assertTrue(ravi.state is GroupRideState.Asked)
        party.later(13 * HOUR)
        assertEquals(RideEnding.EXPIRED, ravi.ending)
    }

    @Test
    fun anExpiredRideIsNotCalledEnded() = rideTest {
        nila.lead()
        nila.isActive.value = false
        party.later(8 * 24 * HOUR)
        nila.isActive.value = true
        assertEquals(RideEnding.EXPIRED, nila.ending)
    }

    // Accounts

    @Test
    fun signingOutLeavesTheRide() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        ravi.rides.leaveBeforeSignOut()
        ravi.signIn(null)
        assertEquals(RideEnding.SIGNED_OUT, ravi.ending)
        assertEquals("left", room.members[1].state)
        ravi.hasNothingStored()
        assertEquals(emptyList<RideErrand>(), ravi.store().loadErrands())
    }

    @Test
    fun signingOutDoesNotWaitForASignal() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        ravi.beforeHeaders = { CompletableDeferred<Unit>().await() }
        val before = party.serverNowMs
        ravi.rides.leaveBeforeSignOut()
        assertTrue(party.serverNowMs - before <= 3_000)
        ravi.beforeHeaders = {}
        ravi.signIn(null)
        ravi.signIn("Other")
        ravi.restart()
        party.later(MINUTE)
        ravi.ask(nila.inRide.inviteLink!!)
        ravi.rides.leave()
        party.settle()
        assertEquals("another account sends only its own", listOf("joined", "left"), room.members.drop(1).map { it.state })
        ravi.signIn("Ravi")
        assertEquals("left", room.members[1].state)
    }

    @Test
    fun noAccountGoesOnWithTheRideOfAnother() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        ravi.kill()
        ravi.accounts.value = RideAccount("Other", hasSession = true)
        server.received.clear()
        ravi.start()
        assertEquals(RideEnding.SIGNED_OUT, ravi.ending)
        ravi.hasNothingStored()
        assertTrue(server.received.isEmpty())
    }

    // Storage

    @Test
    fun anUnreadableRideIsLookedAtTwiceBeforeItIsDeleted() = rideTest {
        nila.lead()
        nila.kill()
        nila.keystore.failure = UnrecoverableKeyException()
        nila.start()
        nila.keystore.failure = null
        assertEquals(GroupRideState.Loading, nila.state)
        party.later(1_000)
        assertEquals("the second look found it", 1, nila.inRide.riders.size)
        nila.kill()
        nila.keystore.failure = UnrecoverableKeyException()
        nila.start()
        party.later(1_000)
        nila.keystore.failure = null
        assertEquals(RideEnding.LOST, nila.ending)
        nila.hasNothingStored()
    }

    @Test
    fun aRideThatCannotBeReadJustNowIsNeitherReplacedNorDeleted() = rideTest {
        val link = nila.lead()
        val planned = (nila.rides.plan(HILLS) as RidePlan.Ready).ride
        nila.kill()
        val file = File(nila.dir, GroupRideStore.RIDE_FILE).readBytes()
        nila.keystore.failure = ProviderException()
        nila.start()
        assertEquals(GroupRideState.StorageBusy, nila.state)
        assertEquals(RideFailure.StorageBusy, nila.rides.create(planned, "Hills", "Nila").why)
        assertEquals(RideFailure.StorageBusy, nila.rides.start().why)
        nila.rides.leave()
        party.later(10 * MINUTE)
        assertArrayEquals(file, File(nila.dir, GroupRideStore.RIDE_FILE).readBytes())
        nila.keystore.failure = null
        party.later(MINUTE)
        assertEquals(link, nila.inRide.inviteLink)

        nila.kill()
        nila.keystore.failure = ProviderException()
        nila.start()
        nila.rides.giveUpStoredRide()
        assertEquals(GroupRideState.None(), nila.state)
        nila.keystore.failure = null
        nila.hasNothingStored()
        party.later(5 * MINUTE)
        nila.lead()
    }

    @Test
    fun aBuildWithoutGroupRidesDoesNothing() = rideTest {
        val rides = GroupRideRepository(
            server = null, nila.store(), SharedRoutePlanner(net.techbuz.ridehud.data.navigation.FallbackRoutingProvider(null, StraightRouter, StraightRouter) { error("Not asked") }) { true },
            accounts = MutableStateFlow(RideAccount("Nila", true)), isActive = MutableStateFlow(true), network = MutableStateFlow(NetworkState(true)),
            mayLead = { true }, scope = backgroundScope, time = nila.clock,
        )
        party.settle()
        assertEquals(GroupRideState.NotAvailable, rides.state.value)
        val link = RideInvite.create(RideId.random()).link(RideInvite.HOST)
        assertEquals(RideFailure.NotAvailable, rides.preview(link).why)
        assertEquals(RideFailure.NotAvailable, rides.start().why)
        rides.leave()
        rides.leaveBeforeSignOut()
        rides.reportArrived()
        rides.dismissEnding()
        assertEquals(GroupRideState.NotAvailable, rides.state.value)
        assertTrue(server.received.isEmpty())
    }

    // What a screen or a service does that closes before the work is done.
    private fun TestPhone.fromAClosedScreen(vararg calls: suspend (GroupRideRepository) -> Unit) {
        val screen = CoroutineScope(Dispatchers.Unconfined + Job())
        for (call in calls) screen.launch { call(rides) }
        screen.cancel()
    }

    @Test
    fun whatARiderDidGoesOnWhenItsScreenCloses() = rideTest {
        val link = nila.lead()
        nila.letIn(ravi, meera)
        nila.rides.start().isDone()
        party.settle()
        // Another change is being written, so the storage is not free.
        fun TestPhone.whileStoring(vararg calls: suspend (GroupRideRepository) -> Unit) {
            disk.isHolding = true
            room.routeVersion++
            socket.receive(json("type" to "route", "version" to room.routeVersion))
            party.settle()
            fromAClosedScreen(*calls)
            disk.release()
            party.later(5_000)
        }
        ravi.whileStoring({ it.reportStarted() }, { it.reportArrived() })
        assertEquals("arrived", room.members[1].state)
        meera.whileStoring({ it.leave() })
        assertEquals(RideEnding.LEFT to "left", meera.ending to room.members[2].state)
        meera.whileClosed { it.dismissEnding() }
        assertEquals(GroupRideState.None(), meera.state)
        nila.whileStoring({ it.setSweep(1, isSweep = true) })
        assertEquals("sweep", room.members[1].role)
        nila.radio.sockets.single().closedByServer(4003)
        party.settle()
        nila.whileClosed { it.connectAgain() }
        assertEquals(RideLink.ONLINE, nila.inRide.link)

        val joel = party.phone("Joel")
        val invitation = (joel.rides.preview(link) as RideResult.Done).value
        joel.whileClosed { it.join(invitation, "Joel") }
        assertEquals("Joel", nila.inRide.guests.single().name)
        nila.whileClosed { it.accept(3) }
        assertEquals("joined", room.members[3].state)
        nila.whileClosed { it.remove(3) }
        assertEquals("removed", room.members[3].state)
        ravi.whileStoring({ it.leaveBeforeSignOut() })
        assertEquals(RideEnding.SIGNED_OUT to "left", ravi.ending to room.members[1].state)
    }

    private fun TestPhone.whileClosed(call: suspend (GroupRideRepository) -> Unit) {
        fromAClosedScreen(call)
        party.settle()
    }

    @Test
    fun whatARiderDidWhileTheAppWasStartingGoesOnToo() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        nila.rides.start().isDone()
        for (phone in listOf(ravi, meera)) {
            phone.kill()
            phone.disk.isHolding = true
            phone.start()
            assertEquals(GroupRideState.Loading, phone.state)
        }
        ravi.fromAClosedScreen({ it.leave() })
        meera.fromAClosedScreen({ it.reportArrived() })
        for (phone in listOf(ravi, meera)) phone.disk.release()
        party.later(5_000)
        assertEquals(listOf("joined", "left", "arrived"), room.members.map { it.state })

        nila.kill()
        nila.keystore.failure = ProviderException()
        nila.start()
        nila.whileClosed { it.giveUpStoredRide() }
        assertEquals(GroupRideState.None(), nila.state)
    }

    // From the answer to [command] on, what the app starts last goes first. The loops that watch the state look only after [andThen].
    private suspend fun TestPhone.rightAfterSending(command: String, isSent: () -> Boolean, andThen: suspend (GroupRideRepository) -> Unit, isDone: () -> Boolean) {
        server.refuseWith = { request ->
            if (request.command == command && !radio.losesAnswerTo(command)) background.isHolding = true
            null
        }
        radio.losesAnswerTo = { false }
        party.later(MINUTE)
        assertTrue(background.isHolding)
        fun letLastGoFirst(until: () -> Boolean) {
            while (!until()) {
                background.releaseLast()
                party.settle()
            }
        }
        letLastGoFirst(isSent)
        val screen = CoroutineScope(Dispatchers.Unconfined + Job())
        screen.launch { andThen(rides) }
        party.settle()
        letLastGoFirst(isDone)
        server.refuseWith = null
        background.release()
        party.later(5 * MINUTE)
        screen.cancel()
    }

    private val sendingLocks = GroupRideRepository::class.java.getDeclaredField("sending").apply { isAccessible = true }

    // The function that sent something has finished once nobody holds this.
    private val TestPhone.isIdle get() = !(sendingLocks.get(rides) as Mutex).isLocked

    @Test
    fun aReportRightAfterTheLastOneWasSentIsNotForgotten() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        nila.rides.start().isDone()
        party.settle()
        ravi.radio.losesAnswerTo = { it == "POST /me" }
        ravi.rides.reportStarted()
        fun isSending() = (ravi.rides.state.value as GroupRideState.InRide).isSending
        ravi.rightAfterSending("POST /me", { !isSending() && ravi.isIdle }, { it.reportArrived() }, ::isSending)
        assertEquals("arrived", room.members[1].state)
    }

    @Test
    fun leavingRightAfterTheLastErrandWasSentIsNotForgotten() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        val first = room
        ravi.radio.losesAnswerTo = { it == "POST /leave" }
        ravi.rides.leave()
        party.settle()
        ravi.ask(meera.lead())
        val second = server.rooms.values.single { it !== first }
        ravi.rightAfterSending("POST /leave", { !ravi.dir.resolve(GroupRideStore.ERRANDS_FILE).exists() && ravi.isIdle }, { it.leave() }, { ravi.rides.state.value is GroupRideState.None })
        assertEquals("left", second.members[1].state)
        assertEquals(emptyList<RideErrand>(), ravi.store().loadErrands())
    }

    @Test
    fun aReportWithoutASignalDoesNotHoldUpTheLeader() = rideTest {
        ravi.ask(nila.lead())
        nila.letIn(meera)
        nila.rides.start().isDone()
        nila.loseSignal()
        nila.rides.reportStarted()
        assertEquals(RideFailure.NoSignal, nila.rides.remove(2).why)
        assertEquals(listOf(RideCommand.Kind.REMOVE, RideCommand.Kind.OWN_STATE), nila.stored()?.outbox?.map { it.kind })
        nila.findSignal()
        party.later(5_000)
        assertEquals("removed", room.members[2].state)
        assertEquals("started", room.members[0].state)
        // Also when only the report cannot be sent.
        server.refuseWith = { request -> FakeRideServer.Refused(500, "INTERNAL_ERROR").takeIf { request.command == "POST /me" } }
        nila.rides.reportArrived()
        nila.rides.accept(1).isDone()
    }

    @Test
    fun onlyTheFirstOfTwoCommandsIsStoredWithoutASignal() = rideTest {
        val link = nila.lead()
        val joel = party.phone("Joel")
        nila.letIn(joel)
        ravi.ask(link)
        meera.ask(link)
        nila.loseSignal()
        assertEquals(RideFailure.NoSignal, nila.rides.accept(2).why)
        val notStored = RideFailure.NotStored(RideFailure.NoSignal)
        assertFalse(notStored.isOpen)
        assertEquals(notStored, nila.rides.accept(3).why)
        assertEquals(notStored, nila.rides.remove(1).why)
        assertEquals(notStored, nila.rides.makeNewLink().why)
        assertEquals("the first one again", RideFailure.NoSignal, nila.rides.accept(2).why)
        nila.findSignal()
        party.later(MINUTE)
        assertEquals(listOf("joined", "joined", "joined", "pending"), room.members.map { it.state })
        nila.rides.accept(3).isDone()
    }

    @Test
    fun aRefusalWithNobodyWaitingForItIsInTheState() = rideTest {
        ravi.ask(nila.lead())
        val full = { request: FakeRideServer.Received -> FakeRideServer.Refused(409, "RIDE_FULL").takeIf { request.text.contains("accept") } }
        fun acceptLater() {
            nila.loseSignal()
            server.refuseWith = full
        }
        acceptLater()
        assertEquals(RideFailure.NoSignal, nila.rides.accept(1).why)
        nila.findSignal()
        party.later(2_000)
        assertEquals(RideFailure.RideFull, nila.inRide.refusal)
        nila.rides.dismissEnding()
        assertNull(nila.inRide.refusal)

        acceptLater()
        nila.rides.accept(1)
        nila.findSignal()
        party.later(2_000)
        assertEquals(RideFailure.RideFull, nila.inRide.refusal)
        nila.rides.setSweep(0, isSweep = true)
        assertNull("the next command", nila.inRide.refusal)

        // Whoever asks gets the answer, and then the state need not say it as well.
        acceptLater()
        nila.rides.accept(1)
        nila.radio.hasSignal = true
        assertEquals(RideFailure.RideFull, nila.rides.retry().why)
        assertNull(nila.inRide.refusal)
        assertFalse(nila.inRide.isSending)

        // Another command sends it on its way, and answers only for itself.
        acceptLater()
        nila.rides.accept(1)
        nila.radio.hasSignal = true
        nila.rides.makeNewLink().isDone()
        assertEquals(RideFailure.RideFull, nila.inRide.refusal)

        meera.loseSignal()
        meera.rides.create((meera.rides.plan(HILLS) as RidePlan.Ready).ride, "Hills", "Meera")
        server.refuseWith = { request -> FakeRideServer.Refused(403, "SUBSCRIPTION_REQUIRED").takeIf { request.command == "POST " } }
        meera.radio.hasSignal = true
        assertEquals(RideFailure.SubscriptionRequired, meera.rides.retry().why)
        assertEquals(GroupRideState.None(RideEnding.REFUSED, RideFailure.SubscriptionRequired), meera.state)
    }

    // Stored without a signal, [stored] is on its way again by itself when [taps] come. They get their turn after the answer to it.
    private suspend fun TestPhone.behindItsRepeat(stored: suspend (GroupRideRepository) -> Unit, vararg taps: suspend (GroupRideRepository) -> RideResult<Unit>): List<RideFailure?> = coroutineScope {
        loseSignal()
        stored(rides)
        val requests = mutableListOf<Runnable>()
        radio.waiting = requests
        findSignal()
        party.later(2_000)
        val answers = taps.map { tap -> async { tap(rides) } }
        party.settle()
        assertTrue("they wait", answers.all { it.isActive })
        radio.waiting = null
        requests.single().run()
        answers.awaitAll().map { (it as? RideResult.Failed)?.why }
    }

    private fun refuse(vararg commands: String) {
        server.refuseWith = { request -> FakeRideServer.Refused(409, "RIDE_FULL").takeIf { request.command in commands } }
    }

    @Test
    fun aRefusalThatComesWhileACallWaitsIsNotLost() = rideTest {
        ravi.ask(nila.lead())
        refuse("POST /members/1")
        assertEquals(listOf(RideFailure.RideFull), nila.behindItsRepeat({ it.accept(1) }, { it.retry() }))
        assertNull("the rider has heard it", nila.inRide.refusal)
        assertEquals(listOf(null), nila.behindItsRepeat({ it.accept(1) }, { it.makeNewLink() }))
        assertEquals("nobody has heard it", RideFailure.RideFull, nila.inRide.refusal)
        nila.rides.retry().isDone()
        assertNull("the next call", nila.inRide.refusal)

        for ((code, why) in listOf("SUBSCRIPTION_REQUIRED" to RideFailure.SubscriptionRequired, "NOT_FOUND" to RideFailure.SwitchedOff)) {
            server.refuseWith = { request -> FakeRideServer.Refused(if (why == RideFailure.SwitchedOff) 404 else 403, code).takeIf { request.command == "POST " } }
            val planned = (meera.rides.plan(HILLS) as RidePlan.Ready).ride
            assertEquals(listOf(why), meera.behindItsRepeat({ it.create(planned, "Hills", "Meera") }, { it.retry() }))
            assertEquals(GroupRideState.None(RideEnding.REFUSED, why), meera.state)
        }
    }

    @Test
    fun aSecondRefusalOfTheSameKindIsNotTakenForTheFirst() = rideTest {
        nila.lead()
        refuse("POST /invite", "PUT /items/invite")
        for ((call, answer) in listOf<Pair<suspend (GroupRideRepository) -> RideResult<Unit>, RideFailure>>(
            suspend { rides: GroupRideRepository -> rides.retry() } to RideFailure.RideFull,
            suspend { rides: GroupRideRepository -> rides.setSweep(0, isSweep = true) } to RideFailure.HandOverFirst,
        )) {
            nila.loseSignal()
            assertEquals(RideFailure.NoSignal, nila.rides.makeNewLink().why)
            val requests = mutableListOf<Runnable>()
            nila.radio.waiting = requests
            nila.findSignal()
            party.later(2_000)
            requests.removeFirst().run()
            party.settle()
            assertEquals(RideFailure.RideFull, nila.inRide.refusal)
            val waiting = async { call(nila.rides) }
            party.settle()
            nila.radio.waiting = null
            requests.single().run()
            assertEquals(answer, waiting.await().why)
            assertEquals(RideFailure.RideFull.takeIf { answer != it }, nila.inRide.refusal)
        }
    }

    @Test
    fun aRepeatedTapHearsWhatBecameOfTheFirst() = rideTest {
        ravi.ask(nila.lead())
        meera.ask(checkNotNull(nila.inRide.inviteLink))
        refuse("POST /members/1")
        assertEquals(listOf(RideFailure.RideFull), nila.behindItsRepeat({ it.accept(1) }, { it.accept(1) }))
        assertNull(nila.inRide.refusal)
        server.refuseWith = null
        assertEquals(listOf(null, null), nila.behindItsRepeat({ it.accept(1) }, { it.accept(1) }, { it.retry() }))
        assertEquals("another guest", listOf(null, RideFailure.WrongMemberState(RideMemberState.JOINED)), nila.behindItsRepeat({ it.accept(2) }, { it.accept(2) }, { it.accept(1) }))

        refuse("POST /members/2")
        assertEquals(listOf(RideFailure.RideFull), nila.behindItsRepeat({ it.remove(2) }, { it.remove(2) }))
        server.refuseWith = null
        assertEquals(listOf(null), nila.behindItsRepeat({ it.remove(2) }, { it.remove(2) }))
        assertEquals(listOf("joined", "joined", "removed"), room.members.map { it.state })

        val link = nila.inRide.inviteLink
        refuse("POST /invite", "PUT /items/invite")
        assertEquals(listOf(RideFailure.RideFull), nila.behindItsRepeat({ it.makeNewLink() }, { it.makeNewLink() }))
        assertEquals(link, nila.inRide.inviteLink)
        server.refuseWith = null
        server.received.clear()
        assertEquals(listOf(null), nila.behindItsRepeat({ it.makeNewLink() }, { it.makeNewLink() }))
        assertEquals("one new link", 1, server.commands("POST /invite").size)
        party.phone("Joel").ask(checkNotNull(nila.inRide.inviteLink))
    }

    @Test
    fun aTapWithNothingOfItsKindWaitingIsANewCommand() = rideTest {
        ravi.ask(nila.lead())
        server.received.clear()
        assertEquals(listOf(null, null), nila.behindItsRepeat({ it.accept(1) }, { it.makeNewLink() }, { it.makeNewLink() }))
        assertEquals(2, server.commands("POST /invite").size)
    }

    @Test
    fun aRepeatedRemovalThatEndedTheRideIsDone() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        nila.rides.start().isDone()
        nila.rides.reportArrived()
        party.later(2_000)
        assertEquals(listOf(null), nila.behindItsRepeat({ it.remove(1) }, { it.remove(1) }))
        assertEquals(RideEnding.ENDED, nila.ending)
    }

    // The roster

    @Test
    fun aRosterThatArrivesLateDoesNotLoseARider() = rideTest {
        val joel = party.phone("Joel")
        val link = nila.lead()
        for (guest in listOf(ravi, meera, joel)) guest.ask(link)
        // The live connection stalls, but the answers arrive.
        nila.radio.isLate = true
        nila.rides.accept(1).isDone()
        nila.rides.accept(2).isDone()
        // Ravi and the roster with Ravi alone.
        nila.socket.arrive(2)
        party.settle()
        assertEquals(RideFailure.OutOfDate, nila.rides.accept(3).why)
        nila.radio.isLate = false
        party.settle()
        nila.rides.accept(3).isDone()
        party.settle()
        for (phone in listOf(nila, ravi, meera, joel)) assertEquals(listOf("Nila", "Ravi", "Meera", "Joel"), phone.stored()?.roster?.riders?.map { it.name })
        nila.rides.remove(1).isDone()
    }

    @Test
    fun aRepeatThatChangesNothingLeavesTheNewerRosterAlone() = rideTest {
        val joel = party.phone("Joel")
        for (isRemoval in listOf(false, true)) {
            val leader = party.phone("Leader$isRemoval")
            val second = party.phone("Second$isRemoval")
            val third = party.phone("Third$isRemoval")
            val link = leader.lead()
            val ride = checkNotNull(server.rooms.values.singleOrNull { it.members[0].account == leader.name })
            leader.letIn(second)
            third.ask(link)
            if (isRemoval) leader.rides.accept(2).isDone()
            leader.rides.start().isDone()
            party.settle()
            leader.radio.losesAnswerTo = { it == "POST /members/2" }
            assertEquals(RideFailure.NoSignal, (if (isRemoval) leader.rides.remove(2) else leader.rides.accept(2)).why)
            leader.loseSignal()
            party.later(16 * MINUTE)
            second.rides.takeOver().isDone()
            party.settle()
            joel.ask(second.inRide.inviteLink!!)
            second.rides.accept(3).isDone()
            party.settle()
            second.rides.handOver(0).isDone()
            leader.radio.losesAnswerTo = { it.startsWith("POST /members") }
            leader.findSignal()
            assertEquals(RideLink.ONLINE, leader.inRide.link)
            leader.radio.losesAnswerTo = { false }
            party.later(MINUTE)
            assertFalse(leader.inRide.isSending)
            assertEquals(ride.active.size, leader.stored()?.roster?.riders?.size)
            assertTrue(leader.stored()?.roster?.riders.orEmpty().any { it.name == "Joel" })
            joel.rides.leave()
            party.settle()
            leader.rides.endForEveryone().isDone()
        }
    }

    @Test
    fun aRiderWhoCameBackIsNotRemovedUnderTheOldNumber() = rideTest {
        val link = nila.lead()
        nila.letIn(ravi)
        ravi.rides.leave()
        party.settle()
        ravi.ask(link)
        assertEquals(RideFailure.WrongMemberState(RideMemberState.LEFT), nila.rides.remove(1).why)
        nila.rides.accept(2).isDone()
        nila.rides.remove(2).isDone()
        assertEquals(RideEnding.REMOVED, ravi.ending)
    }

    @Test
    fun aRideTakesTwentyRidersAndTwentyRequests() = rideTest {
        val link = nila.lead()
        ravi.ask(link)
        fun stranger(state: String) = room.members.add(FakeRideServer.Member(room.members.size, "s${room.members.size}", "rider", state, null, party.serverNowMs))
        repeat(19) { stranger("pending") }
        val invitation = (meera.rides.preview(link) as RideResult.Done).value
        assertEquals(RideFailure.RequestsFull, meera.rides.join(invitation, "Meera").why)
        room.members.filter { it.number > 1 }.forEach { it.state = "joined" }
        assertEquals(RideFailure.RideFull, nila.rides.accept(1).why)
        assertEquals("the request stays", 1, nila.inRide.guests.size)
        assertEquals(RideFailure.RideFull, meera.rides.join(invitation, "Meera").why)
        room.members.filter { it.number > 1 }.forEach { it.state = "left" }
        repeat(10) {
            meera.rides.join(invitation, "Meera").isDone()
            meera.rides.leave()
            party.settle()
        }
        assertEquals(RideFailure.JoinLimit, meera.rides.join(invitation, "Meera").why)
    }

    @Test
    fun aRemovalThatEndsTheRideIsDoneWhenItsAnswerWasLost() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        nila.rides.start().isDone()
        nila.rides.reportArrived()
        party.later(2_000)
        nila.isActive.value = false
        party.settle()
        nila.radio.losesAnswerTo = { it == "POST /members/1" }
        assertEquals(RideFailure.NoSignal, nila.rides.remove(1).why)
        assertTrue(server.rooms.isEmpty())
        nila.radio.losesAnswerTo = { false }
        nila.rides.remove(1).isDone()
        assertEquals(RideEnding.ENDED, nila.ending)
    }

    @Test
    fun aCommandWaitsForTheKeyThatTheLastOneMade() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        nila.radio.isLate = true
        nila.rides.remove(1).isDone()
        val next = async { nila.rides.remove(2) }
        party.later(3_000)
        assertTrue(nila.inRide.isKeyMissing && next.isActive)
        nila.socket.arrive()
        party.settle()
        next.await().isDone()
        assertEquals("not for ever", RideFailure.KeyMissing, nila.rides.makeNewLink().why)
    }

    @Test
    fun aKeyThatIsOlderThanTheOneInUseIsIgnored() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        nila.rides.remove(2).isDone()
        val before = ravi.stored()
        val box = room.members[1].boxes.first().second
        ravi.socket.receive(json("type" to "key", "key" to 0, "box" to box))
        party.settle()
        assertFalse(ravi.inRide.isKeyMissing)
        assertEquals(before?.keys?.toList(), ravi.stored()?.keys?.toList())
        assertEquals(before?.serverState, ravi.stored()?.serverState)
    }

    @Test
    fun aChangeThatCannotBeStoredStillCounts() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        ravi.keystore.failure = ProviderException()
        nila.letIn(meera)
        nila.rides.remove(2).isDone()
        assertEquals(RideMemberState.REMOVED, ravi.inRide.riders[2].state)
        assertFalse(ravi.inRide.isKeyMissing)
        ravi.keystore.failure = null
        nila.rides.start().isDone()
        party.settle()
        assertEquals("the next change stores it as well", 1, ravi.stored()?.keys?.newest)
    }

    @Test
    fun aRiderWithARouteGetsANewOne() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        val leader = nila.stored()!!
        val plan = nila.rides.plan(HILLS, CAFE) as RidePlan.Ready
        val sealed = SealedRoute.seal(leader.id, plan.ride.packed)!!
        val roster = Roster(sealed.key, leader.roster!!.riders)
        val states = ravi.shown.size
        ravi.radio.losesAnswerTo = { it == "GET /route" }
        // No function does this yet, so the test does what a leader would send.
        room.putItem("Nila", "roster", json("key" to 0, "data" to Base64Url.encode(leader.keys!!.sealRoster(roster)!!)))
        party.settle()
        room.route = sealed.bytes
        room.routeVersion = 2
        room.broadcast(json("type" to "route", "version" to 2))
        party.settle()
        assertEquals("not damaged, only old", GroupRouteState.Loading, ravi.inRide.route)
        ravi.radio.losesAnswerTo = { false }
        party.later(5_000)
        assertEquals("Hill Cafe", (ravi.inRide.route as GroupRouteState.Ready).shared.meetingPoint.label)
        assertTrue(ravi.shown.size > states)
    }

    // What follows from who leads and from the start

    @Test
    fun aNewLeaderOrSweepTakesTheRoleFromTheOneBefore() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        party.phone("Joel").ask(nila.inRide.inviteLink!!)
        nila.rides.setSweep(1, isSweep = true).isDone()
        party.settle()
        fun member(number: Int, role: String, state: String = "joined") = json("type" to "member", "member" to json("number" to number, "role" to role, "state" to state, "joinedAtMs" to 1))
        nila.socket.receive(member(2, "sweep"))
        assertEquals(listOf(RideRole.LEADER, RideRole.RIDER, RideRole.SWEEP), nila.inRide.riders.map { it.role })
        nila.socket.receive(member(1, "leader", "left"))
        assertEquals("nobody who is gone leads", RideRole.LEADER, nila.inRide.self?.role)
        assertEquals(1, nila.inRide.guests.size)
        nila.socket.receive(member(1, "leader"))
        assertEquals(listOf(RideRole.RIDER, RideRole.LEADER, RideRole.SWEEP), nila.inRide.riders.map { it.role })
        assertFalse(nila.inRide.isLeader)
        assertEquals(emptyList<GroupGuest>(), nila.inRide.guests)
        assertNull(nila.inRide.inviteLink)
        assertEquals(RideFailure.NotLeader, nila.rides.start().why)
    }

    @Test
    fun aStartedRideStaysStarted() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        val lobby = room.view()
        ravi.socket.receive(json("type" to "state", "ride" to changed(lobby, "state" to "riding")))
        assertEquals("a start has a time", RidePhase.LOBBY, ravi.inRide.phase)
        nila.rides.start().isDone()
        val before = ravi.inRide
        party.later(HOUR)
        val riding = room.view()
        for (state in listOf(lobby, changed(riding, "startedAtMs" to party.serverNowMs), changed(riding, "startedAtMs" to null), changed(riding, "state" to "lobby"))) {
            ravi.socket.receive(json("type" to "state", "ride" to state))
            assertEquals(before.phase to before.endsAtMs, ravi.inRide.phase to ravi.inRide.endsAtMs)
        }
        room.startedAtMs = party.serverNowMs
        ravi.restart()
        party.later(MINUTE)
        assertEquals(before.endsAtMs, ravi.inRide.endsAtMs)
        assertFalse(ravi.inRide.link == RideLink.ONLINE)
    }

    @Test
    fun aLeaderWhosePhoneIsSilentIsGoneAfterFifteenMinutes() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        nila.rides.start().isDone()
        // The battery is empty. The server still has the connection.
        nila.radio.isDeaf = true
        nila.kill()
        party.later(10 * MINUTE)
        assertNull(ravi.inRide.takeOverAtMs)
        assertEquals(RideFailure.LeaderPresent(null), ravi.rides.takeOver().why)
        party.later(5 * MINUTE)
        ravi.rides.takeOver().isDone()
        assertTrue(ravi.inRide.isLeader)
    }

    @Test
    fun startedAfterArrivedDoesNotGoBack() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        nila.rides.start().isDone()
        ravi.loseSignal()
        ravi.rides.reportArrived()
        ravi.rides.reportStarted()
        assertEquals(RideMemberState.ARRIVED, ravi.inRide.self?.state)
        ravi.findSignal()
        party.later(2_000)
        assertEquals("arrived", room.members[1].state)
        ravi.loseSignal()
        ravi.rides.reportStarted()
        assertEquals(RideMemberState.ARRIVED, ravi.inRide.self?.state)
    }

    @Test
    fun aNewLinkLeavesNoGuestsBehind() = rideTest {
        ravi.ask(nila.lead())
        assertEquals(1, nila.inRide.guests.size)
        nila.radio.isLate = true
        nila.rides.makeNewLink().isDone()
        assertEquals(emptyList<GroupGuest>(), nila.inRide.guests)
    }

    // Starting and joining

    @Test
    fun joiningTheSameRideAgainIsTheSameRequest() = rideTest {
        val invitation = (ravi.rides.preview(nila.lead()) as RideResult.Done).value
        val otherLink = meera.lead()
        val other = (ravi.rides.preview(otherLink) as RideResult.Done).value
        ravi.radio.losesAnswerTo = { it == "POST /join" }
        assertEquals(RideFailure.NoSignal, ravi.rides.join(invitation, "Ravi").why)
        ravi.radio.losesAnswerTo = { false }
        ravi.rides.join(invitation, "Ravi").isDone()
        assertEquals(1, server.commands("POST /join").map { it.text }.toSet().size)
        assertEquals(RideFailure.InThisRide, ravi.rides.join(invitation, "Ravi").why)
        assertEquals(RideFailure.InAnotherRide, ravi.rides.join(other, "Ravi").why)
        val sent = server.received.size
        assertEquals(RideFailure.InAnotherRide, ravi.rides.preview(otherLink).why)
        assertEquals("known without asking", sent, server.received.size)
    }

    @Test
    fun aRideIsNotMadeForAnAccountThatIsGone() = rideTest {
        val invitation = (ravi.rides.preview(nila.lead()) as RideResult.Done).value
        val sent = server.received.size
        // The session ends while the command waits for its turn.
        for (after in listOf(RideAccount("Ravi", hasSession = false), null)) {
            val gate = CompletableDeferred<Unit>()
            ravi.beforeHeaders = { gate.await() }
            val turn = async { ravi.rides.join(invitation, "Ravi", otherPlace = 1) }
            party.settle()
            val joining = async { ravi.rides.join(invitation, "Ravi") }
            party.settle()
            ravi.accounts.value = after
            party.settle()
            gate.complete(Unit)
            assertEquals(RideFailure.SignInAgain, turn.await().why)
            assertEquals(RideFailure.SignInAgain, joining.await().why)
            ravi.beforeHeaders = {}
            ravi.signIn("Ravi")
        }
        assertEquals(sent, server.received.size)

        // Or while the request is being made: here the account changes as the place on the other phone is given up.
        party.phone("RaviOld", account = "Ravi").ask(nila.inRide.inviteLink!!)
        val requests = mutableListOf<Runnable>()
        ravi.radio.waiting = requests
        val joining = async { ravi.rides.join(invitation, "Ravi", otherPlace = 1) }
        party.settle()
        ravi.radio.waiting = null
        ravi.signIn("Other")
        requests.single().run()
        assertEquals(RideFailure.StorageFailed, joining.await().why)
        party.settle()
        assertEquals(1, server.commands("POST /join").size)
        assertTrue(ravi.state is GroupRideState.None)
        assertTrue(ravi.shown.none { it is GroupRideState.Asked })
        ravi.hasNothingStored()
    }

    // Without anybody looking

    @Test
    fun aRideThatTheServerRefusedAtOnceLeavesNoErrand() = rideTest {
        val planned = (nila.rides.plan(HILLS) as RidePlan.Ready).ride
        server.isOn = false
        nila.rides.create(planned, "Hills", "Nila")
        assertEquals(emptyList<RideErrand>(), nila.store().loadErrands())
        server.received.clear()
        party.later(HOUR)
        assertTrue(server.received.isEmpty())

        // A first try whose answer was lost may have worked.
        server.isOn = true
        nila.radio.losesAnswerTo = { it == "POST " }
        nila.rides.create(planned, "Hills", "Nila")
        nila.radio.losesAnswerTo = { false }
        server.isOn = false
        party.later(5_000)
        assertEquals(RideEnding.REFUSED, nila.ending)
        assertEquals(1, nila.store().loadErrands().size)
        nila.isActive.value = false
        party.later(MINUTE)
        server.received.clear()
        party.later(24 * HOUR)
        assertTrue("hidden, it does not ask again and again", server.received.isEmpty())
        server.isOn = true
        nila.isActive.value = true
        party.later(10 * MINUTE)
        assertTrue(server.rooms.isEmpty())
        assertEquals(emptyList<RideErrand>(), nila.store().loadErrands())
    }

    @Test
    fun aRequestThatMayHaveArrivedIsTakenBackWhenTheServerIsSwitchedOff() = rideTest {
        val invitation = (ravi.rides.preview(nila.lead()) as RideResult.Done).value
        server.isOn = false
        assertEquals(RideFailure.SwitchedOff, ravi.rides.join(invitation, "Ravi").why)
        assertEquals("the first try", emptyList<RideErrand>(), ravi.store().loadErrands())

        server.isOn = true
        ravi.radio.losesAnswerTo = { it == "POST /join" }
        assertEquals(RideFailure.NoSignal, ravi.rides.join(invitation, "Ravi").why)
        ravi.radio.losesAnswerTo = { false }
        server.isOn = false
        party.later(5_000)
        assertEquals(GroupRideState.None(RideEnding.REFUSED, RideFailure.SwitchedOff), ravi.state)
        assertEquals("pending", room.members[1].state)
        server.isOn = true
        party.later(10 * MINUTE)
        assertEquals("left", room.members[1].state)
        assertEquals(emptyList<RideErrand>(), ravi.store().loadErrands())
    }

    @Test
    fun hiddenAndWithoutANetworkNothingIsTried() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        nila.rides.start().isDone()
        for (phone in listOf(ravi, meera)) {
            phone.isActive.value = false
            phone.loseSignal()
        }
        ravi.rides.reportStarted()
        meera.rides.leave()
        party.later(2 * MINUTE)
        val tries = listOf(ravi, meera).map { it.countConnections() }
        party.later(5 * HOUR)
        assertEquals(listOf(0, 0), tries.map { it() })
        ravi.findSignal()
        assertEquals("started", room.members[1].state)
        // Opening the app is a reason to try as well.
        meera.radio.hasSignal = true
        meera.isActive.value = true
        party.settle()
        assertEquals("left", room.members[2].state)
    }

    @Test
    fun aHiddenRideEndsOnTimeToo() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        nila.rides.start().isDone()
        party.settle()
        ravi.isActive.value = false
        party.later(12 * HOUR + MINUTE)
        assertEquals(RideEnding.EXPIRED, ravi.ending)
        ravi.hasNothingStored()
    }

    @Test
    fun errandsThatAreTooOldAreDeleted() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        ravi.loseSignal()
        ravi.rides.leave()
        ravi.kill()
        party.later(9 * 24 * HOUR)
        ravi.start()
        assertFalse(ravi.dir.exists())
    }

    // Starting the app

    @Test
    fun aRideThatWasAlreadyLeftDoesNotComeBack() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        val stopBeforeDeleting = ravi.keepFiles()
        ravi.loseSignal()
        ravi.rides.leave()
        ravi.kill()
        stopBeforeDeleting()
        ravi.radio.hasSignal = true
        ravi.network.value = NetworkState(online = true)
        // Sending is faster than reading the ride.
        ravi.disk.isHolding = true
        ravi.start()
        repeat(6) {
            ravi.disk.release()
            ravi.disk.isHolding = true
            party.settle()
        }
        ravi.disk.release()
        party.later(5_000)
        assertEquals(setOf(GroupRideState.Loading, GroupRideState.None()), ravi.shown.toSet())
        assertEquals("left", room.members[1].state)
        ravi.hasNothingStored()
    }

    @Test
    fun aRideThatIsOverOrOfAnotherAccountIsNeverShown() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        for (phone in listOf(ravi, meera)) phone.kill()
        ravi.accounts.value = null
        ravi.start()
        assertEquals(RideEnding.SIGNED_OUT, ravi.ending)
        party.later(8 * 24 * HOUR)
        server.received.clear()
        meera.start()
        assertEquals(RideEnding.EXPIRED, meera.ending)
        for (phone in listOf(ravi, meera)) assertTrue(phone.shown.none { it is GroupRideState.InRide })
        assertTrue(server.received.isEmpty())
    }

    @Test
    fun aRideWaitsUntilItIsKnownWhoIsSignedIn() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        ravi.kill()
        ravi.isAccountKnown.value = false
        ravi.start()
        party.later(2_000)
        assertEquals(GroupRideState.Loading, ravi.state)
        val link = nila.inRide.inviteLink!!
        assertEquals("a screen does not wait for ever", RideFailure.NotVerified, ravi.rides.preview(link).why)
        ravi.isAccountKnown.value = true
        assertEquals(2, ravi.inRide.riders.size)
    }

    @Test
    fun anExpiredRideIsNotConnected() = rideTest {
        nila.lead()
        nila.isActive.value = false
        nila.kill()
        nila.start()
        server.received.clear()
        // The phone slept, so no timer has run.
        nila.clock.bootedAtMs -= 8 * 24 * HOUR
        nila.isActive.value = true
        assertEquals(RideEnding.EXPIRED, nila.ending)
        assertTrue(server.commands("GET /live").isEmpty())
    }

    @Test
    fun signingOutWhileTheAppStartsLeavesTheRide() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        ravi.kill()
        ravi.disk.isHolding = true
        ravi.start()
        val signingOut = async { ravi.rides.leaveBeforeSignOut() }
        party.later(1_000)
        ravi.disk.release()
        signingOut.await()
        assertEquals("left", room.members[1].state)

        meera.kill()
        meera.disk.isHolding = true
        meera.start()
        val before = party.serverNowMs
        meera.rides.leaveBeforeSignOut()
        assertEquals("never longer than this", 3_000L, party.serverNowMs - before)
    }

    @Test
    fun anAcceptedRiderIsNotAGuestAgain() = rideTest {
        ravi.ask(nila.lead())
        server.refuseWith = { request ->
            if (request.text.contains("accept")) room.members[1].boxes += 0 to Base64Url.encode(ByteArray(120))
            null
        }
        nila.rides.accept(1).isDone()
        assertTrue(ravi.inRide.isKeyMissing)
        ravi.socket.receive(json("type" to "hello", "serverTimeMs" to 1, "you" to json("number" to 1, "role" to "rider", "state" to "pending")))
        party.settle()
        assertEquals("that hello cannot be true", RideLink.WAITING, ravi.inRide.link)
    }

    @Test
    fun ridersAreInOrderAfterEveryHello() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        val hello = room.helloFor(room.members[1])
        val members = hello.getValue("members") as kotlinx.serialization.json.JsonArray
        ravi.socket.receive(changed(hello, "members" to members.reversed()))
        assertEquals(listOf(0, 1, 2), ravi.inRide.riders.map { it.number })
    }

    // Blocking

    private suspend fun TestPhone.names() = (rides.blocks() as RideResult.Done).value.map { it.name }

    @Test
    fun aBlockedRiderKeepsTheNameOnThisPhoneOnly() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        ravi.rides.block(2).isDone()
        party.later(MINUTE)
        ravi.rides.block(0).isDone()
        assertEquals("the newest first", listOf("Nila", "Meera"), ravi.names())
        assertEquals("nobody else has the list", emptyList<String?>(), meera.names() + nila.names())
        for (sent in server.received.filter { "block" in it.text }) assertFalse(sent.text, "Meera" in sent.text || "Nila" in sent.text)
        ravi.rides.leave()
        party.settle()
        ravi.restart()
        assertEquals("also after the ride and a restart", listOf("Nila", "Meera"), ravi.names())
        val otherPhone = party.phone("Ravi's tablet", account = "Ravi")
        assertEquals("the server has no names", listOf(null, null), otherPhone.names())
        val id = (ravi.rides.blocks() as RideResult.Done).value.first().id
        ravi.rides.unblock(id).isDone()
        assertEquals(listOf("Meera"), ravi.names())
        assertEquals(listOf("Meera"), ravi.store().loadBlocked().map { it.name })
    }

    @Test
    fun theNameIsKeptWhenTheAnswerToABlockIsLost() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        nila.radio.losesAnswerTo = { it.startsWith("POST /members") }
        assertTrue(nila.rides.block(1) is RideResult.Failed)
        nila.radio.losesAnswerTo = { false }
        assertEquals(listOf("Ravi"), nila.names())
    }

    @Test
    fun namesOfBlocksThatAreGoneAreDeletedButNotThoseOfAnotherAccount() = rideTest {
        nila.lead()
        nila.letIn(ravi, meera)
        server.refuseWith = { request -> FakeRideServer.Refused(409, "BLOCK_LIMIT").takeIf { "block" in request.text } }
        assertEquals(RideFailure.BlockLimit, (nila.rides.block(1) as RideResult.Failed).why)
        server.refuseWith = null
        nila.rides.block(2).isDone()
        nila.store().saveBlocked(nila.store().loadBlocked() + BlockedName("x", "somebody else", "Joel"))
        assertEquals(listOf("Meera"), nila.names())
        assertEquals("the block of Ravi was refused", listOf("Meera", "Joel"), nila.store().loadBlocked().map { it.name })
    }

    @Test
    fun aDeletedAccountLeavesNoNames() = rideTest {
        nila.lead()
        nila.letIn(ravi)
        nila.rides.block(1).isDone()
        nila.rides.forgetBlockedNames()
        assertEquals(emptyList<BlockedName>(), nila.store().loadBlocked())
    }

    @Test
    fun theBlocksNeedAnAccount() = rideTest {
        nila.signIn(null)
        assertEquals(RideFailure.SignInAgain, (nila.rides.blocks() as RideResult.Failed).why)
        assertEquals(RideFailure.SignInAgain, (nila.rides.unblock("a") as RideResult.Failed).why)
        assertEquals(emptyList<Any>(), server.received)
    }

    @Test
    fun aReportNamesTheRideOfTheServer() = rideTest {
        nila.lead()
        assertEquals(room.id, nila.inRide.rideId)
    }
}
