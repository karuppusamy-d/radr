package net.techbuz.ridehud.data.group

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.data.account.InvalidSessionException
import net.techbuz.ridehud.data.group.RideParty.TestPhone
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
        assertEquals(RideFailure.OnOtherPhone(RideMemberState.JOINED), newPhone.rides.join(invitation, "Ravi").why)
        assertEquals("asking alone changes nothing", 2, ravi.inRide.riders.size)
        newPhone.rides.join(invitation, "Ravi", leaveOtherPhone = true).isDone()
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
        newPhone.rides.join((newPhone.rides.preview(link) as RideResult.Done).value, "Ravi", leaveOtherPhone = true).isDone()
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
            accounts = MutableStateFlow(RideAccount("Nila", true)), isActive = MutableStateFlow(true), network = MutableStateFlow(net.techbuz.ridehud.data.map.online.NetworkState(true)),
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
}
