package net.techbuz.ridehud.data.group

import com.google.crypto.tink.util.Bytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RideKeysTest {
    private class Phone(val number: Int, val invite: RideInvite) {
        val pair = RiderKeyPair.generate()
        val entry = RosterRider(number, "Rider $number", pair.publicKey)
        var keys: RideKeys? = null

        // [current] is the key number in the ride state, by default that of the newest box.
        fun open(vararg boxes: RideKeyBox, current: Int = boxes.maxOf { it.key }) =
            RideKeys.open(keys, boxes.toList(), current, invite, pair, number)

        // Returns the number of the first key that is still missing.
        fun take(vararg boxes: RideKeyBox, current: Int = boxes.maxOf { it.key }): Int? =
            open(*boxes, current = current).also { keys = it.keys }.missing
    }

    private val rideId = RideId.random()
    private val invite = RideInvite.create(rideId)
    private val leader = Phone(0, invite).apply { keys = RideKeys.create(rideId) }
    private val leaderKeys get() = checkNotNull(leader.keys)

    private fun accept(phone: Phone) = RideKeyBox(leaderKeys.newest, checkNotNull(leaderKeys.boxForNewRider(invite, phone.entry)))

    private fun joined(number: Int) = Phone(number, invite).also { assertNull(it.take(accept(it))) }

    // The leader takes the new key from its own box, like everyone else.
    private fun change(vararg staying: Phone): Map<Int, RideKeyBox> {
        val change = checkNotNull(leaderKeys.change((staying.toList() + leader).map { it.entry }))
        val boxes = change.boxes.mapValues { (_, box) -> RideKeyBox(change.key, box) }
        assertNull(leader.take(boxes.getValue(0)))
        return boxes
    }

    private fun flipped(bytes: ByteArray, at: Int) = bytes.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }

    @Test
    fun anAcceptedRiderGetsTheRideKey() {
        val rider = joined(1)
        assertEquals(leaderKeys.toList(), rider.keys?.toList())
        assertEquals(0, rider.keys?.first)
    }

    @Test
    fun anAcceptBoxOpensOnlyForItsRiderRideAndNumber() {
        val rider = Phone(1, invite)
        val box = accept(rider)
        assertNull(rider.open(box).missing)

        fun refused(pair: RiderKeyPair = rider.pair, with: RideInvite = invite, number: Int = 1, box: RideKeyBox) =
            RideKeys.open(null, listOf(box), box.key, with, pair, number).let { it.keys == null && it.missing == box.key }
        assertEquals(true, refused(pair = RiderKeyPair.generate(), box = box))
        assertEquals(true, refused(with = RideInvite.create(rideId), box = box))
        assertEquals(true, refused(with = checkNotNull(RideInvite.of(RideId.random(), invite.secret)), box = box))
        assertEquals(true, refused(number = 2, box = box))
        assertEquals(true, refused(number = 256, box = box))
        for (key in listOf(-1, 1, 256)) assertEquals(true, refused(box = RideKeyBox(key, box.box)))
        for (at in box.box.indices) assertEquals(true, refused(box = RideKeyBox(0, flipped(box.box, at))))
        for (size in box.box.indices) assertEquals(true, refused(box = RideKeyBox(0, box.box.copyOf(size))))
    }

    // Each binding is checked by itself, with the keys right and one part of the associated data wrong.
    @Test
    fun bothLayersAreBoundToRidePurposeKeyAndMember() {
        val right = checkNotNull(RideContext.of(rideId, RidePurpose.CHANGE_BOX, 1, 2))
        val wrong = listOf(
            RideContext.of(RideId.random(), RidePurpose.CHANGE_BOX, 1, 2),
            RideContext.of(rideId, RidePurpose.ACCEPT_BOX, 1, 2),
            RideContext.of(rideId, RidePurpose.CHANGE_BOX, 2, 2),
            RideContext.of(rideId, RidePurpose.CHANGE_BOX, 1, 1),
        ).map { checkNotNull(it) }
        val key = RideSecret.randomKey()
        val pair = RiderKeyPair.generate()
        val content = byteArrayOf(1, 2, 3)
        val outer = RideCrypto.seal(key, right, content)
        val inner = checkNotNull(RideCrypto.sealTo(pair.publicKey, right, content))
        assertArrayEquals(content, RideCrypto.open(key, right, outer))
        assertArrayEquals(content, RideCrypto.openWith(pair, right, inner))
        for (context in wrong) {
            assertNull(RideCrypto.open(key, context, outer))
            assertNull(RideCrypto.openWith(pair, context, inner))
        }
    }

    @Test
    fun ridersFollowAKeyChange() {
        val a = joined(1)
        val b = joined(2)
        val boxes = change(a, b)
        assertNull(a.take(boxes.getValue(1)))
        assertNull(b.take(boxes.getValue(2)))
        assertEquals(leaderKeys.toList(), a.keys?.toList())
        assertEquals(leaderKeys.toList(), b.keys?.toList())
        assertEquals(1, a.keys?.newest)
    }

    @Test
    fun swappedBoxesDoNotOpen() {
        val a = joined(1)
        val b = joined(2)
        val boxes = change(a, b)
        assertEquals(1, a.take(boxes.getValue(2)))
        assertEquals(1, b.take(boxes.getValue(1)))
        assertEquals(0, a.keys?.newest)
    }

    @Test
    fun aPhoneThatMissedTwoChangesOpensThemInOrder() {
        val a = joined(1)
        val first = change(a).getValue(1)
        val second = change(a).getValue(1)

        assertEquals(1, a.open(second).missing)
        // The server sends all boxes again after every reconnect, in whatever order.
        val acceptBox = RideKeyBox(0, ByteArray(0))
        assertNull(a.take(second, acceptBox, first))
        assertEquals(leaderKeys.toList(), a.keys?.toList())
    }

    @Test
    fun aGoodBoxIsKeptWhenTheNextOneIsBad() {
        val a = joined(1)
        val first = change(a).getValue(1)
        val second = change(a).getValue(1)
        assertEquals(2, a.take(first, RideKeyBox(2, flipped(second.box, 60))))
        assertEquals(1, a.keys?.newest)
        assertNull(a.take(first, second))
        assertEquals(2, a.keys?.newest)
    }

    @Test
    fun aRemovedRiderCannotOpenTheNewKey() {
        val a = joined(1)
        val removed = joined(2)
        val boxes = change(a)
        assertEquals(setOf(0, 1), boxes.keys)
        assertEquals(1, removed.take(boxes.getValue(1)))

        // Even with the outer layer, which the old key opens, the inner one stays shut.
        val context = checkNotNull(RideContext.of(rideId, RidePurpose.CHANGE_BOX, 1, 1))
        val boxKey = RideCrypto.derive(checkNotNull(removed.keys).toList().last(), rideId, RideKeyUse.BOX_KEY)
        val inner = checkNotNull(RideCrypto.open(boxKey, context, boxes.getValue(1).box))
        assertNull(RideCrypto.openWith(removed.pair, context, inner))

        val roster = checkNotNull(leaderKeys.sealRoster(Roster(RideSecret.randomKey(), listOf(leader.entry, a.entry))))
        assertNull(removed.keys?.openRoster(1, roster))
    }

    @Test
    fun aBoxFromSomeoneWithoutTheOuterKeyIsRefused() {
        val a = joined(1)
        val stranger = checkNotNull(RideKeys.of(rideId, 0, listOf(RideSecret.randomKey())))
        val forged = checkNotNull(stranger.change(listOf(a.entry))).boxes.getValue(1)
        assertEquals(1, a.take(RideKeyBox(1, forged)))

        // The link opens the first box only, so nobody who has just the link can replace the key later.
        val linkHolder = checkNotNull(RideKeys.of(rideId, 1, listOf(RideSecret.randomKey())))
        val fromLink = checkNotNull(linkHolder.boxForNewRider(invite, a.entry))
        assertEquals(1, a.take(RideKeyBox(1, fromLink)))
        assertEquals(0, a.keys?.newest)
    }

    @Test
    fun aLateRiderOpensRosterAndRouteAfterAKeyChange() {
        val a = joined(1)
        val route = checkNotNull(SealedRoute.seal(rideId, "line and turns".toByteArray()))
        change(a)
        val late = joined(5)
        assertEquals(1, late.keys?.first)
        assertEquals(1, late.keys?.toList()?.size)

        val roster = Roster(route.key, listOf(leader.entry, a.entry, late.entry))
        val sealed = checkNotNull(leaderKeys.sealRoster(roster))
        val opened = checkNotNull(late.keys?.openRoster(1, sealed))
        assertEquals(roster, opened)
        assertArrayEquals("line and turns".toByteArray(), SealedRoute.open(rideId, opened.routeKey, route.bytes))

        // They follow the next change like everyone else, and the leader they may become can do the same work.
        assertNull(late.take(change(a, late).getValue(5)))
        val sealedInvite = checkNotNull(leaderKeys.sealInvite(invite))
        val inherited = checkNotNull(late.keys?.openInvite(2, sealedInvite))
        val guest = Phone(6, invite)
        val box = checkNotNull(late.keys?.boxForNewRider(inherited, guest.entry))
        assertNull(guest.take(RideKeyBox(2, box)))
        assertEquals(leaderKeys.toList().last(), guest.keys?.toList()?.single())
    }

    @Test
    fun itemsAreBoundToKindKeyRideAndRider() {
        val keys = leaderKeys
        val content = "Hill Cafe".toByteArray()
        val regroup = checkNotNull(keys.sealItem(RideItemKind.REGROUP, content))
        val checkIn = checkNotNull(keys.sealItem(RideItemKind.CHECKIN, content, member = 3))
        assertArrayEquals(content, keys.openItem(RideItemKind.REGROUP, 0, regroup))
        assertEquals(RideSecret(content), RideKeys.CheckIns().receive(keys, 3, 0, checkIn)?.get(3))

        assertNull(keys.openItem(RideItemKind.INVITE, 0, regroup))
        for (member in listOf(-1, 0, 4, 256)) assertNull(RideKeys.CheckIns().receive(keys, member, 0, checkIn))
        assertNull(keys.openItem(RideItemKind.CHECKIN, 0, checkIn))
        assertNull(keys.sealItem(RideItemKind.CHECKIN, content))
        assertNull(keys.sealItem(RideItemKind.REGROUP, content, member = 0))
        for (key in listOf(-1, 1)) assertNull(keys.openItem(RideItemKind.REGROUP, key, regroup))
        assertNull(RideKeys.of(RideId.random(), 0, keys.toList())?.openItem(RideItemKind.REGROUP, 0, regroup))
        assertNull(RideKeys.create(rideId).openItem(RideItemKind.REGROUP, 0, regroup))
        for (at in regroup.indices) assertNull(keys.openItem(RideItemKind.REGROUP, 0, flipped(regroup, at)))
        assertNull(keys.openItem(RideItemKind.REGROUP, 0, ByteArray(0)))
    }

    @Test
    fun afterAKeyChangeNoSharedItemOpensWithTheOldKey() {
        val a = joined(1)
        val old = listOf(
            RideItemKind.ROSTER to checkNotNull(leaderKeys.sealRoster(Roster(RideSecret.randomKey(), listOf(leader.entry)))),
            RideItemKind.INVITE to checkNotNull(leaderKeys.sealInvite(invite)),
            RideItemKind.REGROUP to checkNotNull(leaderKeys.sealItem(RideItemKind.REGROUP, byteArrayOf(1))),
        )
        for ((kind, sealed) in old) assertNotNull(a.keys?.openItem(kind, 0, sealed))
        a.take(change(a).getValue(1))
        for ((kind, sealed) in old) assertNull(a.keys?.openItem(kind, 0, sealed))
    }

    @Test
    fun aCheckInNeverGoesBackToAnOlderKey() {
        val a = joined(1)
        val removed = joined(2)
        fun RideKeys?.checkIn(text: String) = checkNotNull(this?.sealItem(RideItemKind.CHECKIN, text.toByteArray(), member = 1))
        fun RideKeys.CheckIns?.text() = this?.get(1)?.toByteArray()?.decodeToString()
        val first = a.keys.checkIn("first")
        a.take(change(a).getValue(1))
        val forged = removed.keys.checkIn("forged")
        val second = a.keys.checkIn("second")

        // Until the rider has checked in with the new key, the old one still counts.
        val before = RideKeys.CheckIns().receive(leaderKeys, 1, 0, first)
        assertEquals("first", before.text())
        val after = checkNotNull(before?.receive(leaderKeys, 1, 1, second))
        assertEquals("second", after.text())
        assertNull(after.receive(leaderKeys, 1, 0, first))
        assertNull(after.receive(leaderKeys, 1, 0, forged))
        assertEquals("third", after.receive(leaderKeys, 1, 1, a.keys.checkIn("third")).text())

        // The rule is about one rider, not about the group.
        val other = checkNotNull(checkNotNull(removed.keys).sealItem(RideItemKind.CHECKIN, byteArrayOf(1), member = 0))
        assertNotNull(after.receive(leaderKeys, 0, 0, other)?.get(0))
    }

    @Test
    fun aLateRiderCannotOpenACheckInFromBeforeTheirFirstKey() {
        val a = joined(1)
        val old = checkNotNull(a.keys?.sealItem(RideItemKind.CHECKIN, byteArrayOf(1), member = 1))
        change(a)
        val late = checkNotNull(joined(5).keys)
        assertEquals(1, late.first)
        assertNull(RideKeys.CheckIns().receive(late, 1, 0, old))
    }

    @Test
    fun aMissingBoxIsReportedWithItsNumber() {
        val a = joined(1)
        val first = change(a).getValue(1)
        val second = change(a).getValue(1)
        // The server says that key 2 is current, whatever boxes it sends.
        assertEquals(1, a.open(current = 2).missing)
        assertEquals(1, a.open(second, current = 2).missing)
        val partly = a.open(first, current = 2)
        assertEquals(2, partly.missing)
        assertEquals(1, partly.keys?.newest)
        assertNull(a.open(first, second, current = 2).missing)
        assertNull(a.open(current = 0).missing)

        val guest = Phone(3, invite)
        assertEquals(2, guest.open(current = 2).missing)
        assertNull(guest.open(current = 2).keys)
        // A box beyond the current key says nothing that the ride state does not.
        assertEquals(0, a.open(first, second, current = 0).keys?.newest)
    }

    @Test
    fun allBoxesAgainAfterAReconnectLeadToTheNewestKey() {
        val a = Phone(1, invite)
        val accept = accept(a)
        a.take(accept)
        val first = change(a).getValue(1)
        a.take(first)
        val second = change(a).getValue(1)
        assertNull(a.take(accept, first, second))
        assertEquals(leaderKeys.toList(), a.keys?.toList())
    }

    @Test
    fun twoBoxesWithOneNumberAreRefusedInAnyOrder() {
        val a = joined(1)
        val good = change(a).getValue(1)
        val bad = RideKeyBox(1, flipped(good.box, 60))
        for (boxes in listOf(arrayOf(good, bad), arrayOf(bad, good), arrayOf(good, good))) {
            val opened = a.open(*boxes)
            assertEquals(1, opened.missing)
            assertEquals(0, opened.keys?.newest)
        }
        val guest = Phone(2, invite)
        val box = accept(guest)
        assertNull(guest.open(box, box).keys)
        // One that the phone does not need cannot do harm.
        assertNull(a.open(RideKeyBox(0, ByteArray(0)), RideKeyBox(0, ByteArray(1)), good).missing)
    }

    @Test
    fun aBoxThatSkipsAKeyIsRefused() {
        val a = joined(1)
        val context = checkNotNull(RideContext.of(rideId, RidePurpose.CHANGE_BOX, 2, 1))
        val inner = checkNotNull(RideCrypto.sealTo(a.pair.publicKey, context, RideSecret.randomKey().toByteArray()))
        val outer = RideCrypto.derive(leaderKeys.toList().last(), rideId, RideKeyUse.BOX_KEY)
        val opened = a.open(RideKeyBox(2, RideCrypto.seal(outer, context, inner)))
        assertEquals(1, opened.missing)
        assertEquals(0, opened.keys?.newest)
    }

    @Test
    fun aChangeNeedsAFreeKeyNumberAndDifferentRiders() {
        val last = checkNotNull(RideKeys.of(rideId, 255, listOf(RideSecret.randomKey())))
        assertNull(last.change(emptyList()))
        assertNotNull(leaderKeys.change(emptyList()))
        val other = RosterRider(0, "Other", RiderKeyPair.generate().publicKey)
        assertNull(leaderKeys.change(listOf(leader.entry, other)))
    }

    @Test
    fun aChangeSealsItsItemsWithTheNewKeyAndLeavesTheOldKeysAlone() {
        val a = joined(1)
        val old = leaderKeys
        val change = checkNotNull(old.change(listOf(leader.entry, a.entry)))
        assertEquals(1, change.key)
        assertEquals(0, old.newest)
        val roster = Roster(RideSecret.randomKey(), listOf(leader.entry, a.entry))
        a.take(RideKeyBox(1, change.boxes.getValue(1)))
        assertEquals(roster, a.keys?.openRoster(1, checkNotNull(change.sealRoster(roster))))
        assertEquals(invite.secret, a.keys?.openInvite(1, checkNotNull(change.sealInvite(invite)))?.secret)
        assertArrayEquals(byteArrayOf(5), a.keys?.openItem(RideItemKind.REGROUP, 1, checkNotNull(change.sealRegroup(byteArrayOf(5)))))
    }

    @Test
    fun aSecondAttemptAtAChangeDoesNotSplitTheGroup() {
        val a = joined(1)
        val staying = listOf(leader.entry, a.entry)
        val taken = checkNotNull(leaderKeys.change(staying))
        checkNotNull(leaderKeys.change(staying))
        for (phone in listOf(leader, a)) assertNull(phone.take(RideKeyBox(1, taken.boxes.getValue(phone.number))))
        assertEquals(leader.keys, a.keys)
    }

    @Test
    fun anInviteOfAnotherRideIsRefused() {
        val other = RideInvite.create(RideId.random())
        assertNull(leaderKeys.boxForNewRider(other, leader.entry))
        assertNull(leaderKeys.sealInvite(other))
        assertNull(checkNotNull(leaderKeys.change(emptyList())).sealInvite(other))
    }

    @Test
    fun equalKeysCompareEqual() {
        val keys = List(2) { RideSecret.randomKey() }
        val one = checkNotNull(RideKeys.of(rideId, 1, keys))
        assertEquals(one, RideKeys.of(rideId, 1, keys.map { RideSecret(it.toByteArray()) }))
        assertEquals(one.hashCode(), RideKeys.of(rideId, 1, keys).hashCode())
        for (other in listOf(RideKeys.of(rideId, 0, keys), RideKeys.of(RideId.random(), 1, keys), RideKeys.of(rideId, 1, keys.reversed()))) {
            assertFalse(one == other)
        }
        val pair = RiderKeyPair.generate()
        assertEquals(pair, RiderKeyPair.of(pair.secret))
        assertEquals(pair.hashCode(), RiderKeyPair.of(pair.secret).hashCode())
        assertFalse(pair == RiderKeyPair.generate())
    }

    // Counts what a call allocates, because a result of null does not tell whether something was decrypted first.
    @Test
    fun whatIsTooLongIsRefusedBeforeItIsDecrypted() {
        val a = joined(1)
        val guest = Phone(2, invite)
        val huge = ByteArray(8_000_000)
        val calls = listOf(
            { a.open(RideKeyBox(1, huge)).keys?.takeIf { it.newest == 1 } },
            { guest.open(RideKeyBox(0, huge)).keys },
            { leaderKeys.openItem(RideItemKind.REGROUP, 0, huge) },
            { RideKeys.CheckIns().receive(leaderKeys, 1, 0, huge) },
            { invite.openPreview(huge) },
            { invite.openJoinRequest(huge) },
            { SealedRoute.open(rideId, invite.secret, huge) },
        )
        for ((i, call) in calls.withIndex()) {
            call()
            val before = allocatedBytes()
            assertNull(call())
            assertTrue("call $i", allocatedBytes() - before < 1_000_000)
        }
        val context = checkNotNull(RideContext.of(rideId, RidePurpose.REGROUP, 0, 0))
        val itemKey = RideCrypto.derive(leaderKeys.toList().last(), rideId, RideKeyUse.ITEM_KEY)
        fun regroup(size: Int) = RideCrypto.seal(itemKey, context, ByteArray(size - RideCrypto.AEAD_OVERHEAD))
        assertNotNull(leaderKeys.openItem(RideItemKind.REGROUP, 0, regroup(1024)))
        assertNull(leaderKeys.openItem(RideItemKind.REGROUP, 0, regroup(1025)))
    }

    // By reflection, because the classes of the JVM are not on the compile path of an Android module.
    private fun allocatedBytes(): Long {
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        return Class.forName("com.sun.management.ThreadMXBean").getMethod("getCurrentThreadAllocatedBytes").invoke(bean) as Long
    }

    @Test
    fun itemsAndRoutesKeepTheServersSizes() {
        val room = RideItemKind.REGROUP.maxBytes - RideCrypto.AEAD_OVERHEAD
        assertEquals(RideItemKind.REGROUP.maxBytes, leaderKeys.sealItem(RideItemKind.REGROUP, ByteArray(room))?.size)
        assertNull(leaderKeys.sealItem(RideItemKind.REGROUP, ByteArray(room + 1)))
        val routeRoom = RideServerLimits.ROUTE_BYTES - RideCrypto.AEAD_OVERHEAD
        assertEquals(RideServerLimits.ROUTE_BYTES, SealedRoute.seal(rideId, ByteArray(routeRoom))?.bytes?.size)
        assertNull(SealedRoute.seal(rideId, ByteArray(routeRoom + 1)))
    }

    @Test
    fun everyRouteHasItsOwnKeyAndEveryBoxItsOwnBytes() {
        val content = byteArrayOf(1)
        val one = checkNotNull(SealedRoute.seal(rideId, content))
        val two = checkNotNull(SealedRoute.seal(rideId, content))
        assertFalse(one.key == two.key)
        assertNull(SealedRoute.open(rideId, two.key, one.bytes))
        assertNull(SealedRoute.open(RideId.random(), one.key, one.bytes))
        val nonces = List(50) { checkNotNull(leaderKeys.sealItem(RideItemKind.REGROUP, content)).copyOf(24).toList() }
        assertEquals(50, nonces.toSet().size)
    }

    @Test
    fun previewAndJoinRequestOpenOnlyWithTheirInvite() {
        val preview = RidePreview("Hills", "Nila", 24_000, 1)
        val sealed = checkNotNull(invite.sealPreview(preview))
        val request = JoinRequest("Ravi", leader.pair.publicKey)
        val sealedRequest = checkNotNull(invite.sealJoinRequest(request))
        assertEquals(preview, invite.openPreview(sealed))
        assertEquals(request, invite.openJoinRequest(sealedRequest))
        for (other in listOf(RideInvite.create(rideId), checkNotNull(RideInvite.of(RideId.random(), invite.secret)))) {
            assertNull(other.openPreview(sealed))
            assertNull(other.openJoinRequest(sealedRequest))
        }
        assertNull(invite.openPreview(sealedRequest))
        assertNull(invite.openJoinRequest(sealed))
    }

    @Test
    fun anUnusablePublicKeyIsAFailureAndNotACrash() {
        for (bytes in listOf(ByteArray(32), ByteArray(31), ByteArray(32).also { it[0] = 1 })) {
            val rider = RosterRider(1, "Bad", Bytes.copyFrom(bytes))
            assertNull(leaderKeys.boxForNewRider(invite, rider))
            assertNull(leaderKeys.change(listOf(leader.entry, rider)))
        }
        assertNull(leaderKeys.boxForNewRider(invite, leader.entry.copy(number = 256)))
    }

    @Test
    fun theKeyNumberStopsAt255() {
        val last = checkNotNull(RideKeys.of(rideId, 255, listOf(RideSecret.randomKey())))
        assertNull(last.change(listOf(leader.entry)))
        for (first in listOf(-1, 255, Int.MAX_VALUE)) assertNull(RideKeys.of(rideId, first, List(2) { RideSecret.randomKey() }))
        assertEquals(256, RideKeys.open(last, listOf(RideKeyBox(256, ByteArray(120))), 256, invite, leader.pair, 0).missing)
    }
}
