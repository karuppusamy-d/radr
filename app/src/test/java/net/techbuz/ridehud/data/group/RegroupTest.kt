package net.techbuz.ridehud.data.group

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.data.group.RideParty.TestPhone
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Regroup stops and check-ins of a whole group on one server.
class RegroupTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var party: RideParty
    private lateinit var nila: TestPhone
    private lateinit var ravi: TestPhone
    private lateinit var meera: TestPhone
    private val pump = RouteStop(GeoPoint(13.15, 80.0), "Ridge Pump")

    // Nila leads the other two, and the group is riding past the cafe and the pump.
    private fun riding(block: suspend TestScope.() -> Unit) = runTest {
        party = RideParty(this, tmp.root)
        nila = party.phone("Nila")
        ravi = party.phone("Ravi")
        meera = party.phone("Meera")
        nila.lead(HILLS.copy(stops = listOf(CAFE, pump)))
        nila.letIn(ravi, meera)
        nila.rides.start().isDone()
        party.settle()
        block()
    }

    private val all get() = listOf(nila, ravi, meera)
    private val room get() = party.server.rooms.values.single()
    private val TestPhone.regroup get() = checkNotNull(inRide.regroup)
    private val TestPhone.waitsAt get() = regroup.active?.place?.label
    private val TestPhone.shared get() = (inRide.route as GroupRouteState.Ready).shared
    private fun TestPhone.stopAt(km: Double, name: String) = RegroupStop(RouteStop(shared.line.pointAt(km * 1000), name), km * 1000)
    private suspend fun TestPhone.checkIn() = rides.checkIn(checkNotNull(regroup.active)).isDone().also { party.later(1_000) }
    private suspend fun TestPhone.set(stop: RegroupStop) = rides.setRegroupStop(stop).isDone().also { party.later(1_000) }
    private suspend fun TestPhone.clear() = rides.clearRegroupStop(checkNotNull(regroup.active)).isDone().also { party.later(1_000) }
    private fun item(kind: String, member: Int? = null) = room.items.single { it.kind == kind && it.member == member }
    private fun assertAllWaitAt(name: String?) = all.forEach { assertEquals(it.name, name, it.waitsAt) }

    // The rules

    @Test
    fun theStopsOfTheTripAreRegroupStopsFromTheStart() = runTest {
        party = RideParty(this, tmp.root)
        nila = party.phone("Nila")
        nila.lead()
        assertNull("nobody waits before the ride has started", nila.inRide.regroup)
        assertEquals(RideFailure.NotStarted, nila.rides.setRegroupStop(nila.shared.regroupStops[0]).why)
        nila.rides.start().isDone()
        assertEquals("Hill Cafe", nila.waitsAt)
        assertTrue("nothing had to be sent for it", room.items.none { it.kind == "regroup" })
    }

    @Test
    fun aStopIsDoneWhenEveryoneHasCheckedIn() = riding {
        nila.checkIn()
        ravi.checkIn()
        assertAllWaitAt("Hill Cafe")
        assertEquals(setOf(0, 1), meera.regroup.checkedIn.keys)
        assertEquals("a second tap changes nothing", 1, ravi.stored()!!.checkInOf(1)!!.number.also { ravi.checkIn() })
        assertEquals(1, ravi.stored()!!.checkInOf(1)!!.number)
        meera.checkIn()
        assertAllWaitAt("Ridge Pump")
        for (phone in all) {
            assertEquals("Hill Cafe", phone.regroup.everyoneAt?.place?.label)
            assertEquals(emptyMap<Int, Long?>(), phone.regroup.checkedIn)
        }
        all.forEach { it.checkIn() }
        assertAllWaitAt(null)
        assertEquals("Ridge Pump", ravi.regroup.everyoneAt?.place?.label)
    }

    @Test
    fun nobodyWaitsForARiderWhoHasGone() = riding {
        nila.checkIn()
        ravi.checkIn()
        meera.rides.leave()
        party.later(1_000)
        assertEquals("Ridge Pump", nila.waitsAt)
        nila.checkIn()
        ravi.rides.reportArrived()
        party.later(1_000)
        assertNull(nila.waitsAt)
    }

    @Test
    fun aRiderWhoComesLaterDoesNotBringADoneStopBack() = riding {
        all.forEach { it.checkIn() }
        val asha = party.phone("Asha")
        nila.letIn(asha)
        (all + asha).forEach { assertEquals(it.name, "Ridge Pump", it.waitsAt) }
        assertEquals("what the leader wrote down says it", 1, asha.stored()!!.regroupContent!!.number)
    }

    @Test
    fun theLeaderSetsAPlaceOfTheLineAndClearsIt() = riding {
        nila.set(nila.stopAt(5.0, "Lookout"))
        assertAllWaitAt("Lookout")
        assertEquals(5_000.0, ravi.regroup.active!!.alongMeters, 0.01)
        nila.clear()
        assertAllWaitAt("Hill Cafe")
        // The cafe is before it, so the group does not wait there.
        nila.set(nila.stopAt(14.0, ""))
        assertAllWaitAt("")
        assertEquals(listOf("", "Ridge Pump"), meera.regroup.stops.map { it.place.label })
        nila.clear()
        nila.clear()
        assertAllWaitAt(null)
        assertNull("cleared, and not because everyone came", ravi.regroup.everyoneAt)
        nila.set(nila.shared.regroupStops[0])
        assertEquals("a stop cleared by mistake can be set again", listOf("Hill Cafe", "Ridge Pump"), ravi.regroup.stops.map { it.place.label })
    }

    @Test
    fun onlyTheLeaderSetsAStopAndOnlyOnTheLine() = riding {
        assertEquals(RideFailure.NotLeader, ravi.rides.setRegroupStop(ravi.stopAt(5.0, "Lookout")).why)
        assertEquals(RideFailure.NotLeader, ravi.rides.clearRegroupStop(ravi.regroup.active!!).why)
        for (meters in listOf(1_000_000.0, 0.0)) {
            assertEquals("nothing is stored, so nobody hears that it was", RideFailure.Failed(mayRepeat = false), nila.rides.setRegroupStop(RegroupStop(CAFE, meters)).why)
        }
        party.later(1_000)
        assertTrue(room.items.none { it.kind == "regroup" })
        assertEquals("Hill Cafe", nila.waitsAt)
        val cafe = nila.regroup.active!!
        nila.clear()
        nila.rides.clearRegroupStop(cafe).isDone()
        assertEquals("a late second tap does not clear the next one", "Ridge Pump", nila.waitsAt)
        ravi.rides.checkIn(cafe).isDone()
        assertNull("nor is anybody checked in where nobody waits", ravi.stored()!!.checkInOf(1))
    }

    // Whole centimetres can end just past the line, and the other phones take such a stop.
    @Test
    fun aStopThatIsReadAtTheVeryEndCanBeSetAgain() = riding {
        val end = nila.shared.line.lengthMeters
        nila.set(RegroupStop(RouteStop(nila.shared.line.pointAt(end), "Last"), end + 0.004))
        assertEquals("Last", ravi.regroup.stops.last().place.label)
    }

    // Without a signal, and with lost answers

    @Test
    fun aStopSetWithoutASignalIsSentLaterAndOnlyTheLastOne() = riding {
        nila.loseSignal()
        nila.rides.setRegroupStop(nila.stopAt(5.0, "Lookout")).isDone()
        nila.rides.setRegroupStop(nila.stopAt(6.0, "Bridge")).isDone()
        nila.rides.checkIn(nila.regroup.active!!).isDone()
        assertEquals("Bridge", nila.waitsAt)
        assertTrue(nila.regroup.isChangeWaiting && nila.regroup.isCheckInWaiting)
        nila.restart()
        assertEquals("Bridge", nila.waitsAt)
        assertEquals(setOf(0), nila.regroup.checkedIn.keys)
        assertEquals("Hill Cafe", ravi.waitsAt)
        nila.findSignal()
        party.later(2_000)
        assertAllWaitAt("Bridge")
        assertEquals(setOf(0), ravi.regroup.checkedIn.keys)
        assertFalse(nila.inRide.isSending || nila.regroup.isChangeWaiting || nila.regroup.isCheckInWaiting)
        assertEquals(1, party.server.commands("PUT /items/regroup").size)
    }

    @Test
    fun aLostAnswerIsRepeatedAfterARestart() = riding {
        all.take(2).forEach { it.radio.losesAnswerTo = { command -> command.startsWith("PUT /items/") } }
        nila.set(nila.stopAt(5.0, "Lookout"))
        ravi.checkIn()
        assertTrue(nila.regroup.isChangeWaiting && ravi.regroup.isCheckInWaiting)
        all.take(2).forEach {
            it.kill()
            it.radio.losesAnswerTo = { false }
            it.start()
        }
        party.later(2_000)
        assertFalse(nila.regroup.isChangeWaiting || ravi.regroup.isCheckInWaiting)
        for (kind in listOf("regroup", "checkin")) assertEquals(kind, 1, party.server.commands("PUT /items/$kind").also { assertTrue(it.size > 1) }.map { it.text }.toSet().size)
        assertEquals("Lookout", meera.waitsAt)
        assertEquals(setOf(1), meera.regroup.checkedIn.keys)
    }

    @Test
    fun aCheckInDoesNotHoldUpTheLeader() = riding {
        party.server.refuseWith = { request -> FakeRideServer.Refused(500, "INTERNAL_ERROR").takeIf { request.command == "PUT /items/checkin" } }
        nila.checkIn()
        nila.rides.remove(1).isDone()
        assertEquals(1, room.key)
    }

    // Keys

    @Test
    fun aKeyChangeCarriesTheStopAndEveryCheckIn() = riding {
        nila.set(nila.stopAt(5.0, "Lookout"))
        ravi.checkIn()
        meera.loseSignal()
        meera.rides.checkIn(meera.regroup.active!!).isDone()
        val asha = party.phone("Asha")
        nila.letIn(asha)
        nila.rides.remove(asha.inRide.self!!.number).isDone()
        meera.findSignal()
        party.later(6_000)
        assertEquals(1, item("regroup").key)
        assertEquals("the phone sends its own again", 1, item("checkin", member = 1).key)
        assertEquals(1, item("checkin", member = 2).key)
        assertFalse(meera.regroup.isCheckInWaiting)
        // Somebody whose first key is the new one sees all of it.
        val kiran = party.phone("Kiran")
        nila.letIn(kiran)
        assertEquals("Lookout", kiran.waitsAt)
        assertEquals(setOf(1, 2), kiran.regroup.checkedIn.keys)
        assertNull(nila.inRide.refusal)
    }

    @Test
    fun aStopSetRightAfterARemovalWaitsForTheNewKey() = riding {
        nila.radio.isLate = true
        nila.rides.remove(1).isDone()
        nila.rides.setRegroupStop(nila.stopAt(5.0, "Lookout")).isDone()
        party.later(2_000)
        assertTrue("sealed with the old key", nila.regroup.isChangeWaiting)
        nila.radio.isLate = false
        nila.socket.arrive()
        party.later(1_000)
        assertEquals("Lookout", meera.waitsAt)
        assertFalse(nila.regroup.isChangeWaiting)
        assertNull(nila.inRide.refusal)
    }

    // The rider did nothing wrong and has nothing to repeat, so the page must not say that something was not done.
    @Test
    fun aCheckInUnderAnOldKeyGoesOutAgainWithoutAWord() = riding {
        nila.radio.isLate = true
        nila.rides.remove(1).isDone()
        nila.rides.checkIn(nila.regroup.active!!).isDone()
        party.later(60_000)
        assertNull(nila.inRide.refusal)
        nila.radio.isLate = false
        nila.radio.sockets.last().arrive()
        party.later(60_000)
        assertEquals(1, item("checkin", member = 0).key)
        assertFalse(nila.regroup.isCheckInWaiting)
        assertNull(nila.inRide.refusal)
    }

    @Test
    fun aHelloKeepsTheCheckInsThatThePhoneHas() = riding {
        ravi.checkIn()
        room.items = room.items.filter { it.kind != "checkin" }
        nila.restart()
        assertEquals("a server that hides it changes nothing", setOf(1), nila.regroup.checkedIn.keys)
    }

    // A handover needs the server, so without a signal the stop stays with the leader and is sent by them.
    @Test
    fun aHandoverWithAStopThatIsNotSent() = riding {
        nila.loseSignal()
        nila.rides.setRegroupStop(nila.stopAt(5.0, "Lookout")).isDone()
        assertTrue(nila.rides.handOver(1) is RideResult.Failed)
        nila.findSignal()
        party.later(2_000)
        assertAllWaitAt("Lookout")

        // The server is there, but does not take the stop.
        party.server.refuseWith = { request -> FakeRideServer.Refused(500, "INTERNAL_ERROR").takeIf { request.command == "PUT /items/regroup" } }
        nila.rides.setRegroupStop(nila.stopAt(6.0, "Bridge")).isDone()
        party.settle()
        assertEquals("Bridge", nila.waitsAt)
        assertTrue("first the stop, or the next leader could not know of it", nila.rides.handOver(1) is RideResult.Failed)
        party.server.refuseWith = null
        party.later(MINUTE)
        assertAllWaitAt("Bridge")
        nila.rides.handOver(1).isDone()
        party.settle()
        ravi.set(ravi.stopAt(7.0, "Ford"))
        assertAllWaitAt("Ford")
        assertEquals("counted on by the next leader", 3, meera.stored()!!.regroupContent!!.number)
    }

    // Other phones and the server are not trusted

    // Two leaders can come to the same number, for example when one never saw the stop of the other.
    @Test
    fun theSameNumberTwiceLeadsToOneAnswer() = riding {
        val keys = nila.stored()!!.keys!!
        fun put(name: String, km: Int) {
            val content = RegroupContent(5, nila.shared.revision, 0, RegroupPlace(km * 100_000, name)).encode()!!
            room.putItem("Nila", "regroup", json("key" to 0, "data" to Base64Url.encode(keys.sealItem(RideItemKind.REGROUP, content)!!)))
            party.settle()
        }
        ravi.loseSignal()
        put("Lookout", 5)
        put("Bridge", 7)
        ravi.findSignal()
        meera.restart()
        party.later(2_000)
        assertAllWaitAt("Bridge")
        put("Lookout", 5)
        assertAllWaitAt("Lookout")
    }

    @Test
    fun theHighestNumberIsNotTheEndOfCheckingIn() = riding {
        val keys = nila.stored()!!.keys!!
        val content = CheckInContent(Int.MAX_VALUE, 7, 500_000, party.serverNowMs).encode()!!
        room.putItem("Ravi", "checkin", json("key" to 0, "data" to Base64Url.encode(keys.sealItem(RideItemKind.CHECKIN, content, 1)!!)))
        party.settle()
        assertEquals(emptyMap<Int, Long?>(), ravi.regroup.checkedIn)
        ravi.checkIn()
        assertAllWaitAt("Hill Cafe")
        for (phone in all) assertEquals(phone.name, setOf(1), phone.regroup.checkedIn.keys)
    }

    @Test
    fun aServerCannotBringBackAnOlderStopOrCheckIn() = riding {
        nila.set(nila.stopAt(5.0, "Lookout"))
        val oldStop = item("regroup")
        ravi.checkIn()
        val oldCheckIn = item("checkin", member = 1)
        nila.clear()
        ravi.checkIn()
        room.items = listOf(oldStop, oldCheckIn) + room.items.filter { it.kind != "regroup" && it.kind != "checkin" }
        meera.restart()
        assertEquals("Hill Cafe", meera.waitsAt)
        assertEquals(setOf(1), meera.regroup.checkedIn.keys)
        // The next leader goes on from the highest number that their phone has seen.
        nila.rides.handOver(2).isDone()
        party.settle()
        assertEquals("Hill Cafe", meera.waitsAt)
        meera.set(meera.stopAt(8.0, "Bridge"))
        assertAllWaitAt("Bridge")
        assertEquals(3, ravi.stored()!!.regroupContent!!.number)
    }

    @Test
    fun aStopThatWaitedOnThePhoneOfAnOldLeaderIsDropped() = riding {
        nila.loseSignal()
        nila.rides.setRegroupStop(nila.stopAt(5.0, "Lookout")).isDone()
        party.later(16 * MINUTE)
        ravi.rides.takeOver().isDone()
        party.settle()
        ravi.set(ravi.stopAt(7.0, "Bridge"))
        nila.findSignal()
        party.later(MINUTE)
        assertAllWaitAt("Bridge")
        assertEquals(RideFailure.NotLeader, nila.inRide.refusal)
        assertFalse(nila.inRide.isSending)
    }

    @Test
    fun oddContentsChangeNothing() = riding {
        nila.set(nila.stopAt(5.0, "Lookout"))
        val keys = nila.stored()!!.keys!!
        fun put(account: String, kind: RideItemKind, content: ByteArray?, member: Int? = null) {
            room.putItem(account, kind.wireName, json("key" to 0, "data" to Base64Url.encode(keys.sealItem(kind, content!!, member)!!)))
            party.settle()
        }
        for (content in listOf(ByteArray(0), byteArrayOf(1), byteArrayOf(2, 0, 0, 0, 9), ByteArray(984) { 1 })) {
            put("Nila", RideItemKind.REGROUP, content)
            put("Ravi", RideItemKind.CHECKIN, content, member = 1)
        }
        assertAllWaitAt("Lookout")
        assertEquals(emptyMap<Int, Long?>(), meera.regroup.checkedIn)
        // Well formed, but for another line, beyond this one, or at a time that cannot be.
        put("Ravi", RideItemKind.CHECKIN, CheckInContent(1, 7, 500_000, party.serverNowMs).encode(), member = 1)
        assertEquals(emptyMap<Int, Long?>(), meera.regroup.checkedIn)
        put("Ravi", RideItemKind.CHECKIN, CheckInContent(2, 0, 500_000, Long.MIN_VALUE).encode(), member = 1)
        assertEquals(mapOf(1 to null), meera.regroup.checkedIn)
        put("Nila", RideItemKind.REGROUP, RegroupContent(2, 0, 0, RegroupPlace(Int.MAX_VALUE, "Moon")).encode())
        assertEquals("Hill Cafe", meera.waitsAt)
        put("Nila", RideItemKind.REGROUP, RegroupContent(Int.MAX_VALUE, 7, 0, null).encode())
        assertEquals("Hill Cafe", meera.waitsAt)
        nila.set(nila.stopAt(5.0, "Lookout"))
        assertEquals("the highest number is not the end", "Lookout", meera.waitsAt)
        assertEquals(RideLink.ONLINE, meera.inRide.link)
    }

    // The bytes, as docs/group-rides-encryption.md describes them

    @Test
    fun theContentsHaveTheirBytes() {
        val stop = RegroupContent(number = 258, revision = 3, doneCm = 772, stop = RegroupPlace(66_051, "Tea"))
        val bytes = byteArrayOf(1, 0, 0, 1, 2, 0, 3, 0, 0, 3, 4, 1, 0, 1, 2, 3, 3, 'T'.code.toByte(), 'e'.code.toByte(), 'a'.code.toByte())
        assertEquals(bytes.toList(), stop.encode()!!.toList())
        assertEquals(stop, RegroupContent.decode(bytes))
        val none = stop.copy(stop = null)
        assertEquals(bytes.take(11) + 0, none.encode()!!.toList())
        assertEquals(none, RegroupContent.decode(none.encode()!!))
        val checkIn = CheckInContent(number = 258, revision = 3, alongCm = 66_051, atMs = 1)
        assertEquals(listOf<Byte>(1, 0, 0, 1, 2, 0, 3, 0, 1, 2, 3, 0, 0, 0, 0, 0, 0, 0, 1), checkIn.encode()!!.toList())
        assertEquals(checkIn, CheckInContent.decode(checkIn.encode()!!))
        for (cut in bytes.indices) assertNull(RegroupContent.decode(bytes.copyOf(cut)))
        for (cut in 0..18) assertNull(CheckInContent.decode(checkIn.encode()!!.copyOf(cut)))
        assertNull(RegroupContent.decode(bytes + 0))
        assertNull(CheckInContent.decode(checkIn.encode()!! + 0))
    }

    @Test
    fun impossibleContentsAreNeitherWrittenNorRead() {
        val good = RegroupContent(1, 0, 100, RegroupPlace(200, "Tea"))
        val bad = listOf(
            good.copy(number = 0), good.copy(number = -1), good.copy(revision = 0x10000), good.copy(doneCm = -1), good.copy(doneCm = 200),
            good.copy(stop = RegroupPlace(-5, "Tea")), good.copy(stop = RegroupPlace(200, "a\u202Eb")), good.copy(stop = RegroupPlace(200, "x".repeat(61))),
        )
        bad.forEach { assertNull(it.encode()) }
        val bytes = good.encode()!!
        fun with(at: Int, value: Int) = bytes.copyOf().also { it[at] = value.toByte() }
        assertNull("number", RegroupContent.decode(with(1, 0x80)))
        assertNull("done", RegroupContent.decode(with(7, 0x80)))
        assertNull("kind", RegroupContent.decode(with(11, 2)))
        assertNull("before what is done", RegroupContent.decode(with(15, 50)))
        assertNull("name", RegroupContent.decode(with(18, 0xFF)))
        val checkIn = CheckInContent(1, 0, 5, 9)
        listOf(checkIn.copy(number = 0), checkIn.copy(alongCm = 0), checkIn.copy(revision = -1)).forEach { assertNull(it.encode()) }
    }

    @Test
    fun allCheckInsHaveTheSameEncryptedLength() = riding {
        nila.checkIn()
        nila.clear()
        ravi.checkIn()
        assertNotEquals(item("checkin", 0).data, item("checkin", 1).data)
        assertEquals(item("checkin", 0).data.length, item("checkin", 1).data.length)
    }
}
