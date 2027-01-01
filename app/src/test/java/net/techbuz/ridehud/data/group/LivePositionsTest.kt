package net.techbuz.ridehud.data.group

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.data.group.RideParty.TestPhone
import net.techbuz.ridehud.data.map.online.NetworkState
import net.techbuz.ridehud.domain.group.Freshness
import net.techbuz.ridehud.domain.group.NoGap
import net.techbuz.ridehud.domain.group.RiderGap
import net.techbuz.ridehud.domain.navigation.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal fun positionAt(alongMeters: Int, speedKmh: Int = 50, hasArrived: Boolean = false) = RiderPosition(
    GeoPoint(13.0 + alongMeters / 111_195.0, 80.0), alongMeters, offLineMeters = 0, revision = 0, speedKmh, headingDegrees = 0.0, accuracyMeters = 5,
    isOnRoute = true, hasNoGps = false, hasArrived, isStanding = false, fixAgeSeconds = 0,
)

// Who sends a position, who gets one, and when it is gone again. Through the real connection and the rules of the server.
@OptIn(ExperimentalCoroutinesApi::class)
class LivePositionsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var party: RideParty
    private lateinit var nila: TestPhone
    private lateinit var ravi: TestPhone
    private lateinit var meera: TestPhone

    private val server get() = party.server
    private val room get() = server.rooms.values.single()
    private val TestPhone.positions get() = rides.positions
    private val TestPhone.written get() = radio.sockets.flatMap { it.records }.size

    private fun TestPhone.server(path: String) = server.received.count { it.account == name && it.path.endsWith(path) }

    private fun TestPhone.along(member: Int) = positions.newest(member)?.position?.alongMeters

    private fun positionTest(agrees: Boolean = true, block: suspend TestScope.() -> Unit) = runTest {
        party = RideParty(this, tmp.root)
        nila = party.phone("Nila")
        ravi = party.phone("Ravi")
        meera = party.phone("Meera")
        listOf(nila, ravi, meera).forEach { it.agreesToPositions = agrees }
        block()
    }

    private fun TestPhone.begin() = positions.begin(checkNotNull((inRide.route as GroupRouteState.Ready).shared.route.routeId))

    // What the directions of the group ride do.
    private suspend fun TestPhone.ride() {
        rides.reportStarted()
        begin()
        party.later(2_000)
    }

    private suspend fun allRide(vararg phones: TestPhone = arrayOf(nila, ravi, meera)) {
        nila.lead()
        nila.letIn(*phones.filter { it !== nila }.toTypedArray())
        nila.rides.start().isDone()
        phones.forEach { it.ride() }
    }

    @Test
    fun everyoneSeesWhereTheOthersAre() = positionTest {
        allRide()
        assertTrue(ravi.positions.send(positionAt(500)))
        party.settle()
        assertEquals(500, nila.along(1))
        assertEquals(500, meera.along(1))
        assertNull("nobody gets their own", ravi.along(1))
        assertEquals(RideSharing(connection = 1, riders = 2, isConnected = true, isSending = true), ravi.positions.sharing.value)
        assertEquals("nothing sent yet", false, nila.positions.sharing.value?.isSending)
        // At the same moment, but the order must not depend on it.
        assertTrue(ravi.positions.send(positionAt(520)))
        party.settle()
        assertEquals(520, nila.along(1))
    }

    @Test
    fun theLeaderAloneDecidesWhetherARideHasLivePositions() = positionTest(agrees = false) {
        ravi.agreesToPositions = true
        allRide()
        assertFalse(room.hasLivePositions)
        assertNull(ravi.positions.sharing.value)
        assertFalse(ravi.positions.send(positionAt(1)))
        assertEquals(0, ravi.written)
        assertFalse(ravi.positions.isExpected.value)
    }

    @Test
    fun aRiderWhoHasNotAgreedSendsNothingAndGetsNothing() = positionTest {
        ravi.agreesToPositions = false
        allRide()
        assertTrue(room.hasLivePositions)
        nila.positions.send(positionAt(700))
        party.settle()
        assertEquals(700, meera.along(0))
        assertNull(ravi.along(0))
        assertNull(ravi.positions.sharing.value)
        assertFalse(ravi.positions.send(positionAt(1)))
        assertEquals(0, ravi.written)
        // Nor in the next hello, and nor after a restart of the app.
        ravi.restart()
        ravi.begin()
        assertNull(ravi.along(0))
        assertFalse(ravi.positions.send(positionAt(1)))
        assertEquals(false, ravi.stored()?.agreesToPositions)
    }

    @Test
    fun theAgreementIsStoredWithTheRide() = positionTest {
        allRide()
        ravi.restart()
        assertEquals(true, ravi.stored()?.agreesToPositions)
        assertNull("not before the directions run again", ravi.positions.sharing.value)
        ravi.begin()
        assertTrue(ravi.positions.send(positionAt(900)))
    }

    @Test
    fun theAgreementLastsWhileTheRequestWaits() = positionTest {
        val link = nila.lead()
        ravi.ask(link)
        ravi.restart()
        assertEquals(true, ravi.stored()?.agreesToPositions)
        nila.rides.accept(1).isDone()
        nila.rides.start().isDone()
        ravi.ride()
        assertTrue(ravi.positions.send(positionAt(900)))
    }

    // The same request goes out again, but it counts what every page has said.
    @Test
    fun askingAgainCanOnlyTakeTheAgreementBack() = positionTest {
        val link = nila.lead()
        val invitation = (ravi.rides.preview(link) as RideResult.Done).value
        for ((first, second) in listOf(true to false, false to true, false to false, true to true)) {
            val phone = party.phone("Guest$first$second")
            phone.loseSignal()
            phone.rides.join(invitation, phone.name, agreesToPositions = first)
            assertEquals(first, phone.stored()?.agreesToPositions)
            val request = phone.stored()?.outbox?.single()
            phone.rides.join(invitation, phone.name, agreesToPositions = second)
            assertEquals("$first, then $second", first && second, phone.stored()?.agreesToPositions)
            assertEquals("the same bytes", request, phone.stored()?.outbox?.single())
            phone.restart()
            assertEquals(first && second, phone.stored()?.agreesToPositions)
        }
    }

    @Test
    fun nothingIsSentBeforeTheRiderHasStarted() = positionTest {
        nila.lead()
        nila.letIn(ravi)
        ravi.begin()
        assertNull(ravi.positions.sharing.value)
        nila.rides.start().isDone()
        party.settle()
        assertFalse(ravi.positions.send(positionAt(1)))
        ravi.rides.reportStarted()
        assertEquals("on, but the server would drop it", null, checkNotNull(ravi.positions.sharing.value).connection)
        party.later(1_000)
        assertTrue(ravi.positions.send(positionAt(2)))
        assertEquals(1, ravi.written)
    }

    @Test
    fun alwaysSharingUntilItEndsAlsoWithoutASignal() = positionTest {
        allRide()
        ravi.positions.send(positionAt(1))
        ravi.loseSignal()
        assertEquals(RideSharing(connection = null, riders = 2, isConnected = false, isSending = false), ravi.positions.sharing.value)
        repeat(20) { assertFalse(ravi.positions.send(positionAt(it))) }
        ravi.findSignal()
        party.later(MINUTE)
        assertEquals("nothing from the dead zone goes out later", 0, ravi.written)
        assertEquals(RideSharing(connection = 2, riders = 2, isConnected = true, isSending = false), ravi.positions.sharing.value)
        assertTrue(ravi.positions.send(positionAt(2_000)))
        party.settle()
        assertEquals(1, ravi.written)
        assertEquals(2_000, nila.along(1))
        ravi.positions.end()
        assertNull(ravi.positions.sharing.value)
    }

    @Test
    fun aRideOfOneSaysSoAndSendsNothing() = positionTest {
        allRide(nila)
        assertEquals(RideSharing(connection = null, riders = 0, isConnected = true, isSending = false), nila.positions.sharing.value)
        assertFalse(nila.positions.send(positionAt(1)))
    }

    @Test
    fun aConnectionInDoubtGetsNoRecord() = positionTest {
        allRide()
        ravi.radio.isDeaf = true
        party.later(51_000)
        // The phone has asked and waits for the answer.
        assertFalse(ravi.positions.send(positionAt(1)))
        party.later(30_000)
        assertEquals("the quiet connection was given up", 2, ravi.server("/live"))
        assertEquals(1, nila.server("/live"))
    }

    @Test
    fun withoutANetworkAnOpenConnectionGetsNoRecord() = positionTest {
        allRide()
        assertTrue(ravi.positions.send(positionAt(1)))
        // Android says so long before the connection notices.
        ravi.network.value = NetworkState(online = false)
        party.settle()
        assertEquals(1, ravi.server("/live"))
        assertFalse(ravi.positions.send(positionAt(2)))
    }

    @Test
    fun aNetworkThatChangesWhileThePhoneWaitsForAnAnswerIsNoticed() = positionTest {
        allRide()
        ravi.network.value = NetworkState(online = true, unmetered = true)
        party.settle()
        assertEquals(0, ravi.socket.sent.count { it == "ping" })
        party.later(30_000)
        assertEquals("asked right after the wait, not after a silence", 1, ravi.socket.sent.count { it == "ping" })
        party.later(40_000)
        assertEquals("one change, one question", 1, ravi.socket.sent.count { it == "ping" })
    }

    @Test
    fun withoutLivePositionsTheConnectionIsAsQuietAsBefore() = positionTest(agrees = false) {
        allRide()
        party.later(10 * MINUTE)
        assertEquals(2, ravi.socket.sent.count { it == "ping" })
    }

    @Test
    fun aRecordInTheHelloCountsAndABrokenOneIsSkipped() = positionTest {
        allRide()
        nila.positions.send(positionAt(700))
        ravi.loseSignal()
        nila.positions.send(positionAt(800))
        meera.positions.send(positionAt(100))
        room.members[0].position?.let { it[20] = (it[20] + 1).toByte() }
        ravi.findSignal()
        party.later(MINUTE)
        assertEquals("the damaged one does not open", 700, ravi.along(0))
        assertEquals(100, ravi.along(2))
        assertEquals(RideLink.ONLINE, ravi.inRide.link)
    }

    @Test
    fun aServerCannotMoveAnybody() = positionTest {
        allRide()
        nila.positions.send(positionAt(700))
        val first = nila.socket.records.single()
        party.later(20_000)
        nila.positions.send(positionAt(900))
        val second = nila.socket.records.last()
        // Repeated, reordered, made up, in another name, cut off, and too long.
        for (bad in listOf(second, first, ByteArray(79) { 1 }, first.copyOf().also { it[2] = 2 }, second.copyOf(78), second + 0)) ravi.socket.receive(bad)
        party.settle()
        assertEquals(900, ravi.along(0))
        assertNull(ravi.along(2))
        assertEquals(RideLink.ONLINE, ravi.inRide.link)
    }

    @Test
    fun aRestartedAppGetsThePositionsFromTheHello() = positionTest {
        allRide()
        nila.positions.send(positionAt(700))
        ravi.restart()
        assertEquals("from the hello", 700, ravi.along(0))
    }

    @Test
    fun aPositionGoesWithItsRider() = positionTest {
        allRide()
        ravi.positions.send(positionAt(1))
        meera.positions.send(positionAt(2))
        ravi.rides.leave()
        party.settle()
        assertNull(nila.along(1))
        assertEquals(2, nila.along(2))
        nila.rides.remove(2).isDone()
        party.settle()
        assertNull(nila.along(2))
        assertNull("the ride is gone for them too", meera.along(0))
        assertNull(meera.positions.sharing.value)
    }

    @Test
    fun leavingStopsItBeforeAnythingElse() = positionTest {
        allRide()
        nila.positions.send(positionAt(5))
        ravi.disk.isHolding = true
        ravi.background.isHolding = true
        val leaving = backgroundScope.launch(Dispatchers.Unconfined) { ravi.rides.leave() }
        assertNull(ravi.positions.sharing.value)
        assertFalse(ravi.positions.send(positionAt(1)))
        ravi.disk.release()
        ravi.background.release()
        party.settle()
        assertTrue(leaving.isCompleted)
        assertNull(ravi.along(0))
    }

    @Test
    fun leavingWithoutASignalStopsItToo() = positionTest {
        allRide()
        val routeId = checkNotNull((ravi.inRide.route as GroupRouteState.Ready).shared.route.routeId)
        ravi.loseSignal()
        ravi.rides.leave()
        ravi.findSignal()
        party.later(MINUTE)
        ravi.positions.begin(routeId)
        assertFalse(ravi.positions.send(positionAt(1)))
        assertEquals("left", room.members[1].state)
        assertEquals(0, ravi.written)
    }

    @Test
    fun theEndOfTheRideEndsItAlsoWhenItCameWhileOffline() = positionTest {
        allRide()
        ravi.positions.send(positionAt(1))
        ravi.loseSignal()
        nila.rides.endForEveryone().isDone()
        party.settle()
        assertNull(nila.positions.sharing.value)
        assertNull(nila.along(1))
        assertNotNull("this phone cannot know yet", ravi.positions.sharing.value)
        ravi.findSignal()
        party.later(MINUTE)
        assertNull(ravi.positions.sharing.value)
        assertFalse(ravi.positions.send(positionAt(2)))
    }

    @Test
    fun anotherPhoneOfTheSameAccountEndsItHere() = positionTest {
        allRide()
        val newPhone = party.phone("RaviNew", account = "Ravi").also { it.agreesToPositions = true }
        val link = checkNotNull(nila.inRide.inviteLink)
        newPhone.rides.join((newPhone.rides.preview(link) as RideResult.Done).value, "Ravi", otherPlace = 1, agreesToPositions = true).isDone()
        party.settle()
        assertNull(ravi.positions.sharing.value)
        assertFalse(ravi.positions.send(positionAt(1)))
    }

    @Test
    fun aRiderWhoWasOfflineDuringAKeyChangeGoesOnWithTheNewKey() = positionTest {
        allRide()
        ravi.positions.send(positionAt(1))
        ravi.loseSignal()
        nila.rides.remove(2).isDone()
        nila.positions.send(positionAt(300))
        ravi.findSignal()
        party.later(MINUTE)
        assertEquals("under the new key", 300, ravi.along(0))
        assertTrue(ravi.positions.send(positionAt(400)))
        party.settle()
        assertEquals(1, nila.positions.newest(1)?.key)
        assertEquals(400, nila.along(1))
    }

    @Test
    fun theTimeOfTheServerCountsWhateverThePhoneThinks() = positionTest {
        ravi.clock.wallOffsetMs = 3 * HOUR
        allRide()
        assertTrue(ravi.positions.send(positionAt(1)))
        party.settle()
        assertEquals(party.serverNowMs / 1000 * 1000, nila.positions.newest(1)?.atMs)
        ravi.clock.wallOffsetMs = -5 * HOUR
        party.later(10_000)
        assertTrue(ravi.positions.send(positionAt(2)))
        party.settle()
        assertEquals(party.serverNowMs / 1000 * 1000, nila.positions.newest(1)?.atMs)
    }

    @Test
    fun afterARestartOfThePhoneNothingIsSentBeforeTheServerHasToldTheTime() = positionTest {
        allRide()
        ravi.kill()
        ravi.clock.boot++
        ravi.clock.bootedAtMs = testScheduler.currentTime
        ravi.radio.hasSignal = false
        ravi.start()
        ravi.begin()
        assertFalse(ravi.positions.send(positionAt(1)))
        ravi.findSignal()
        party.later(MINUTE)
        assertTrue(ravi.positions.send(positionAt(2)))
        party.settle()
        assertEquals(party.serverNowMs / 1000 * 1000, nila.positions.newest(1)?.atMs)
    }

    // The state for the screens

    private fun TestPhone.at(alongMeters: Int, speedKmh: Int = 50) {
        val position = positionAt(alongMeters, speedKmh)
        positions.note(position.point, alongMeters.toDouble(), isOnRoute = true, fixAgeMs = 0)
        positions.send(position)
        party.settle()
    }

    private val TestPhone.live get() = checkNotNull(positions.look())

    @Test
    fun aScreenSeesTheGroupWithoutTheRideBeingPublishedAgain() = positionTest {
        allRide()
        val seen = mutableListOf<GroupLive?>()
        backgroundScope.launch { nila.positions.live.collect { seen += it } }
        nila.at(1_000)
        ravi.at(1_200)
        meera.at(500)
        party.later(1_000)
        val states = nila.shown.size
        val live = checkNotNull(seen.last())
        assertEquals(listOf(1, 0, 2), live.order)
        assertEquals(listOf(RiderGap.Along(200), RiderGap.Along(-500)), live.riders.map { it.gap })
        assertEquals(3 to 3, live.together to live.riding)
        assertTrue(live.isAllTogether)
        assertNull(live.staleMinutes)
        assertEquals(listOf(Freshness.LIVE, Freshness.LIVE), live.riders.map { it.freshness })
        // The pins stop after a few seconds without a new position.
        party.later(5_000)
        val before = seen.size
        party.later(25_000)
        assertEquals("nothing new, so nothing is said", before, seen.size)
        party.later(180_000)
        assertEquals(listOf(Freshness.LOST_CONTACT, Freshness.LOST_CONTACT), seen.last()?.riders?.map { it.freshness })
        assertEquals(listOf(3, 3), seen.last()?.riders?.map { it.heardMinutesAgo })
        assertEquals("the ride itself has not changed", states, nila.shown.size)
    }

    private fun TestPhone.pinAlong() = live.riders[0].ahead?.let { (it.latitude - 13.0) * 111_195 }

    // 72 km/h are 20 m a second, and a pin takes one second to its place.
    @Test
    fun aPinGoesOnBetweenTwoPositionsAndNothingElseDoes() = positionTest {
        allRide()
        nila.at(1_000, speedKmh = 0)
        ravi.at(1_200, speedKmh = 72)
        val first = nila.live.riders[0]
        assertEquals(1_220.0, checkNotNull(nila.pinAlong()), 2.0)
        party.later(1_000)
        assertEquals(1_240.0, checkNotNull(nila.pinAlong()), 2.0)
        party.later(20_000)
        assertEquals("not further than four seconds", 1_280.0, checkNotNull(nila.pinAlong()), 2.0)
        assertEquals("the list stays with what was heard", first.copy(ahead = null), nila.live.riders[0].copy(ahead = null))
        party.later(30_000)
        assertEquals(Freshness.NO_UPDATE, nila.live.riders[0].freshness)
        assertNull("only the last known place", nila.live.riders[0].ahead)
        assertEquals("no direction either", listOf(true, false), listOf(first, nila.live.riders[0]).map { it.heading != null })
        ravi.at(1_200, speedKmh = 1)
        assertNull("a phone that stands does not know where it points", nila.live.riders[0].heading)
    }

    // The server kept it while this phone had no signal.
    @Test
    fun aPositionThatWasLongOnItsWayIsNotANewOne() = positionTest {
        allRide()
        nila.at(1_000)
        nila.loseSignal()
        ravi.at(1_200, speedKmh = 72)
        party.later(20_000)
        assertNull("not here yet", nila.along(1))
        nila.findSignal()
        party.later(100)
        assertEquals(1_200, nila.along(1))
        assertEquals("as old as it is", 1_280.0, checkNotNull(nila.pinAlong()), 2.0)
    }

    @Test
    fun aPositionIsSeenAsSoonAsItComes() = positionTest {
        allRide()
        val seen = mutableListOf<GroupLive?>()
        backgroundScope.launch { nila.positions.live.collect { seen += it } }
        party.later(1_300)
        ravi.at(1_200)
        party.later(10)
        assertNotNull("${seen.size}", seen.last()?.riders?.first()?.place)
    }

    @Test
    fun withoutAConnectionNobodyIsLost() = positionTest {
        allRide()
        nila.at(1_000)
        ravi.at(1_200)
        nila.loseSignal()
        party.later(40_000)
        assertFalse(nila.live.isConnected)
        assertNull("still live", nila.live.staleMinutes)
        party.later(10_000)
        assertEquals(1, nila.live.staleMinutes)
        party.later(4 * MINUTE)
        assertEquals(4, nila.live.staleMinutes)
        assertEquals(Freshness.NO_UPDATE, nila.live.riders[0].freshness)
        assertFalse(nila.live.isAllTogether)
        // Back again, and the other one really was not heard in all that time.
        nila.findSignal()
        party.later(MINUTE)
        assertTrue(nila.live.isConnected)
        assertNull(nila.live.staleMinutes)
        assertEquals(Freshness.LOST_CONTACT, nila.live.riders[0].freshness)
    }

    @Test
    fun agesDoNotCareAboutTheClockOfThePhone() = positionTest {
        allRide()
        ravi.at(1_200)
        val heardAtMs = nila.live.riders[0].heardAtMs
        nila.clock.wallOffsetMs = 7 * HOUR
        party.later(45_000)
        assertEquals(Freshness.LIVE, nila.live.riders[0].freshness)
        assertEquals("a clock time that was read once does not move", heardAtMs, nila.live.riders[0].heardAtMs)
        party.later(2_000)
        assertEquals(Freshness.NO_UPDATE, nila.live.riders[0].freshness)
    }

    // Under a roof a phone is heard, but its position gets older.
    @Test
    fun thePlaceHasATimeOfItsOwn() = positionTest {
        allRide()
        ravi.positions.send(positionAt(500).copy(hasNoGps = true, fixAgeSeconds = 180))
        party.settle()
        val rider = nila.live.riders[0]
        assertEquals(180_000L, checkNotNull(rider.heardAtMs) - checkNotNull(rider.placeAtMs))
        assertEquals(0 to 3, rider.heardMinutesAgo to rider.placeMinutesAgo)
    }

    @Test
    fun theRideSaysWhetherThisRiderHasPositions() = positionTest {
        ravi.agreesToPositions = false
        nila.lead()
        nila.letIn(ravi, meera)
        assertEquals("already before the start", listOf(true, false, true), listOf(nila, ravi, meera).map { it.inRide.hasPositions })
    }

    @Test
    fun notEverybodyIsTogetherWhileSomebodyHasNotStarted() = positionTest {
        nila.lead()
        nila.letIn(ravi, meera)
        nila.rides.start().isDone()
        nila.ride()
        ravi.ride()
        nila.at(1_000)
        ravi.at(1_200)
        assertEquals(2 to 2, nila.live.together to nila.live.riding)
        assertFalse(nila.live.isAllTogether)
        assertEquals(RiderGap.None(NoGap.NOT_STARTED), nila.live.riders[1].gap)
        assertNull(nila.live.riders[1].freshness)
    }

    @Test
    fun whoeverHasNotStartedIsNotTogetherWithTheOthersEither() = positionTest {
        nila.lead()
        nila.letIn(ravi, meera)
        nila.rides.start().isDone()
        nila.ride()
        ravi.ride()
        nila.at(1_000)
        ravi.at(1_200)
        assertEquals(2 to 2, meera.live.together to meera.live.riding)
        assertFalse(meera.live.isAllTogether)
    }

    @Test
    fun theLastRecordOfARiderSaysThatTheyHaveArrived() = positionTest {
        allRide()
        ravi.positions.send(positionAt(9_000, hasArrived = true))
        party.settle()
        assertEquals(RiderGap.None(NoGap.ARRIVED), nila.live.riders[0].gap)
        assertEquals(2, nila.live.riding)
    }

    @Test
    fun aDistanceAlongAnotherRouteSaysNothing() = positionTest {
        allRide()
        nila.at(1_000)
        ravi.positions.send(positionAt(1_200).copy(revision = 7))
        party.settle()
        assertEquals(RiderGap.Straight(200), nila.live.riders[0].gap)
    }

    @Test
    fun aRideWithoutLivePositionsHasNoSuchState() = positionTest(agrees = false) {
        allRide()
        val seen = mutableListOf<GroupLive?>()
        backgroundScope.launch { nila.positions.live.collect { seen += it } }
        party.later(MINUTE)
        assertEquals(listOf(null), seen)
    }

    @Test
    fun theOwnTrackEndsWithTheRide() = positionTest {
        allRide()
        nila.at(1_000)
        ravi.at(1_200)
        nila.positions.end()
        assertEquals(RiderGap.None(NoGap.NO_OWN_POSITION), nila.live.riders[0].gap)
        nila.positions.note(positionAt(1).point, 1.0, isOnRoute = true, fixAgeMs = 0)
        assertEquals("nothing is noted after it", RiderGap.None(NoGap.NO_OWN_POSITION), nila.live.riders[0].gap)
    }

    @Test
    fun nothingAboutAPlaceIsStoredOrPrinted() = positionTest {
        allRide()
        val before = ravi.stored()
        nila.positions.send(positionAt(7_654_321))
        ravi.positions.send(positionAt(7_654_321))
        party.settle()
        assertEquals("the file does not know of it", before, ravi.stored())
        val printed = listOf(ravi.positions, ravi.positions.sharing.value, ravi.state, ravi.positions.newest(0), ravi.live, ravi.live.riders).joinToString()
        assertFalse(printed.contains("7654321") || printed.contains("80.0"))
    }
}
