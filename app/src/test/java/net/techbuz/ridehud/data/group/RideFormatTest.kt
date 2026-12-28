package net.techbuz.ridehud.data.group

import com.google.crypto.tink.util.Bytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val HOST = "ridehud.example"

class RideFormatTest {
    private val rideId = RideId.random()
    private val invite = RideInvite.create(rideId)
    private val pair = RiderKeyPair.generate()
    private val id = rideId.text
    private val secret = Base64Url.encode(invite.secret.toByteArray())

    @Test
    fun aLinkGivesBackTheInvite() {
        for (link in listOf(invite.link(HOST), "HTTPS://RideHud.Example/j/1$id#$secret")) {
            val parsed = RideInvite.parse(link, HOST) as InviteLink.Valid
            assertEquals(rideId, parsed.invite.rideId)
            assertEquals(invite.secret, parsed.invite.secret)
        }
    }

    @Test
    fun aNewerLinkIsToldFromABrokenOne() {
        assertEquals(InviteLink.NewerVersion, RideInvite.parse("https://$HOST/j/2anything", HOST))
        // The last character of the ride ID and of the secret has unused bits, which must be zero.
        val broken = listOf(
            "", "https://$HOST", "https://$HOST/j/", "https://$HOST/j/1", "https://$HOST/j/0$id#$secret", "https://$HOST/j/x$id#$secret",
            "http://$HOST/j/1$id#$secret", "https://other.example/j/1$id#$secret", "https://$HOST.other.example/j/1$id#$secret", "https://$HOST.co1$id#$secret",
            "https://$HOST/x/1$id#$secret", "https://$HOST/j/1$id", "https://$HOST/j/1$id#", "https://$HOST/j/1$id#$secret#",
            "https://$HOST/j/1$id#${secret}A", "https://$HOST/j/1$id#${secret.drop(1)}", "https://$HOST/j/1$id#$secret=",
            "https://$HOST/j/1${id.dropLast(1)}B#$secret", "https://$HOST/j/1$id#${secret.dropLast(1)}B", "https://$HOST/j/1$id?x=1#$secret",
            "https://$HOST/j/1${id.drop(1)}#$secret", "https://$HOST/j/1$id#${secret.dropLast(1)} ", "https://$HOST/j/1$id#${secret.dropLast(1)}+",
        )
        for (link in broken) assertEquals(link, InviteLink.Invalid, RideInvite.parse(link, HOST))
    }

    @Test
    fun namesAreBoundedAndPlain() {
        val wide = String(Character.toChars(0x1F3CD))
        val good = listOf(
            "Nila", "x".repeat(24), wide.repeat(24), "Anne-Marie O'Neil", "7",
            // Tamil: Kiran, Karthik. Hindi: Priya, and one with each joiner. Arabic: Muhammad with vowel marks. Persian with a non-joiner. Hebrew: Moshe with points.
            "\u0b95\u0bbf\u0bb0\u0ba3\u0bcd", "\u0b95\u0bbe\u0bb0\u0bcd\u0ba4\u0bcd\u0ba4\u0bbf\u0b95\u0bcd", "\u092a\u094d\u0930\u093f\u092f\u093e",
            "\u0915\u094d\u200d\u0937", "\u0915\u094d\u200c\u0937", "\u0645\u064f\u062d\u064e\u0645\u0651\u064e\u062f",
            "\u0639\u0644\u06cc\u200c\u0631\u0636\u0627", "\u05de\u05b9\u05e9\u05c1\u05b6\u05d4", "Jose\u0301", "\u1112\u1161\u11ab",
            // A family with joiners, a heart with a variation selector, and the flag of Scotland, which is made of tag characters.
            "\ud83d\udc68\u200d\ud83d\udc69\u200d\ud83d\udc67", "\u2764\ufe0f", "\ud83c\udff4" + listOf(0x67, 0x62, 0x73, 0x63, 0x74, 0x7F).joinToString("") { String(Character.toChars(0xE0000 + it)) },
        )
        for (name in good) {
            assertEquals(name, JoinRequest(name, pair.publicKey).encode()?.let(JoinRequest::decode)?.name)
        }
        val bad = listOf(
            "", "  ", "\u200b", "\u200d", "\u0301", "\u0bbf", "\u20dd", "\ufe0f", "\udb40\udd00", "\u3164", "\u2800", "\uffa0", "\u115f\u1160",
            " Nila", "Nila ", "\u00a0Nila", "Nila\u3000", "Ni\u200bla", "Ni\u00adla", "Ni\u2060la", "Ni\ufeffla", "Ni\u200ela", "Ni\u200fla", "Ni\u061cla", "Ni\u034fla", "Ni\u180ela", "Ni\u2061la", "Ni\u206fla", "Nila\u3164", "\u2800Nila", "Nila\uffa0",
            "x".repeat(25), wide.repeat(25), "a\nb", "a\u0000", "a\u0085", "a\u2028b", "\u202eevil", "\u2066x",
        )
        for (name in bad) {
            assertNull(JoinRequest(name, pair.publicKey).encode())
            assertNull(JoinRequest.decode(requestWithName(name.toByteArray())))
        }
        // Half an emoji has no UTF-8 form, so only the sending side can meet it.
        for (name in listOf("\ud83c", "a\udccd")) assertNull(JoinRequest(name, pair.publicKey).encode())
        assertNotNull(RidePreview("x".repeat(40), "Nila", 0, 0).encode())
        assertNull(RidePreview("x".repeat(41), "Nila", 0, 0).encode())
    }

    private fun requestWithName(name: ByteArray) = byteArrayOf(1) + pair.publicKey.toByteArray() + name.size.toByte() + name

    @Test
    fun invalidUtf8IsRefused() {
        assertNotNull(JoinRequest.decode(requestWithName("Nila".toByteArray())))
        assertNull(JoinRequest.decode(requestWithName(byteArrayOf('N'.code.toByte(), 0xC0.toByte(), 0x80.toByte()))))
    }

    @Test
    fun everyContentRefusesOtherLengthsAndVersions() {
        val roster = Roster(RideSecret.randomKey(), listOf(RosterRider(0, "Nila", pair.publicKey), RosterRider(255, "Joel", pair.publicKey)))
        val contents = listOf<Pair<ByteArray?, (ByteArray) -> Any?>>(
            JoinRequest("Nila", pair.publicKey).encode() to JoinRequest::decode,
            RidePreview("Hills", "Nila", Int.MAX_VALUE, 255).encode() to RidePreview::decode,
            roster.encode() to Roster::decode,
            InviteContent.encode(invite.secret) to InviteContent::decode,
        )
        for ((encoded, decode) in contents) {
            val bytes = checkNotNull(encoded)
            assertNotNull(decode(bytes))
            for (size in bytes.indices) assertNull(decode(bytes.copyOf(size)))
            assertNull(decode(bytes + 0))
            assertNull(decode(byteArrayOf(2) + bytes.drop(1)))
        }
    }

    @Test
    fun aRosterHasEachNumberOnceAndInOrder() {
        val key = RideSecret.randomKey()
        fun rider(number: Int) = RosterRider(number, "R$number", pair.publicKey)
        assertEquals(listOf(1, 7), Roster(key, listOf(rider(7), rider(1))).encode()?.let(Roster::decode)?.riders?.map { it.number })
        assertNull(Roster(key, listOf(rider(1), rider(1))).encode())
        assertNull(Roster(key, listOf(rider(256))).encode())
        assertNull(Roster(key, emptyList()).encode())
        assertNull(Roster(key, listOf(RosterRider(1, "R", Bytes.copyFrom(ByteArray(31))))).encode())

        val entry = pair.publicKey.toByteArray() + 1 + 'R'.code.toByte()
        fun raw(vararg numbers: Int) =
            numbers.fold(byteArrayOf(1) + key.toByteArray() + numbers.size.toByte()) { all, n -> all + n.toByte() + entry }
        assertNotNull(Roster.decode(raw(1, 200)))
        assertNull(Roster.decode(raw(2, 1)))
        assertNull(Roster.decode(raw(1, 1)))
        assertNull(Roster.decode(raw()))
    }

    @Test
    fun aPreviewRefusesALengthThatDoesNotFit() {
        assertNull(RidePreview("Hills", "Nila", -1, 0).encode())
        assertNull(RidePreview("Hills", "Nila", 1, 256).encode())
        val bytes = checkNotNull(RidePreview("Hills", "Nila", 1, 1).encode())
        bytes[1] = 0x80.toByte()
        assertNull(RidePreview.decode(bytes))
    }

    @Test
    fun theLongestContentsFitTheServersLimits() {
        val wide = String(Character.toChars(0x1F3CD))
        val preview = checkNotNull(invite.sealPreview(RidePreview(wide.repeat(40), wide.repeat(24), 1, 1)))
        assertTrue(preview.size <= RideServerLimits.PREVIEW_BYTES)
        // 160 bytes for the ride's name: its length does not fit a signed byte.
        assertEquals(wide.repeat(40), invite.openPreview(preview)?.rideName)
        val request = checkNotNull(invite.sealJoinRequest(JoinRequest(wide.repeat(24), pair.publicKey)))
        assertTrue(request.size <= RideServerLimits.JOIN_REQUEST_BYTES)
        val keys = RideKeys.create(rideId)
        val riders = List(20) { RosterRider(it, wide.repeat(24), pair.publicKey) }
        assertNotNull(keys.sealRoster(Roster(RideSecret.randomKey(), riders)))
        assertTrue(checkNotNull(keys.boxForNewRider(invite, riders[1])).size <= RideServerLimits.KEY_BOX_BYTES)
        assertTrue(checkNotNull(keys.change(riders)).boxes.values.all { it.size <= RideServerLimits.KEY_BOX_BYTES })
    }

    @Test
    fun nothingSecretOrPersonalIsPrinted() {
        val keys = RideKeys.create(rideId)
        val request = JoinRequest("Nila", pair.publicKey)
        val preview = RidePreview("Hills", "Nila", 1, 1)
        val roster = Roster(invite.secret, listOf(RosterRider(0, "Nila", pair.publicKey)))
        val checkIn = checkNotNull(keys.sealItem(RideItemKind.CHECKIN, "Nila".toByteArray(), member = 0))
        val checkIns = checkNotNull(RideKeys.CheckIns().receive(keys, 0, 0, checkIn))
        val route = checkNotNull(SealedRoute.seal(rideId, "Hills".toByteArray()))
        val box = RideKeyBox(0, checkNotNull(keys.boxForNewRider(invite, roster.riders[0])))
        val ride = GroupRide(
            rideId, "firebase:demo:rider", RideClock(1, 1, 1, 1), RideRole.LEADER, pair, invite.secret, preview,
            keys = keys, roster = roster, checkIns = checkIns, route = HeldRoute(1, RideSecret(route.bytes)),
            outbox = listOf(RideCommand.newLink(invite, preview.encode()!!), RideCommand.accept(1, 0, box.box, roster, route.bytes)),
        )
        val live = LiveRide(ride, listOf(WaitingGuest(1, request)))
        val printed = listOf(
            box, checkIns, route, ride.route, checkNotNull(keys.change(roster.riders)), RideKeys.open(null, listOf(box), 0, invite, pair, 0),
            RideContext(rideId, RidePurpose.ROUTE), invite.joinToken,
            rideId, invite, invite.secret, pair, keys, request, preview, roster, roster.riders, ride, StoredRide.Loaded(ride),
            ride.outbox, live, live.guests, live.toState(RideLink.ONLINE, GroupRouteState.None), (live.toState(RideLink.ONLINE, GroupRouteState.None) as GroupRideState.InRide).riders,
            RideErrand(RideErrand.Kind.LEAVE, rideId, ride.account, ride.clock), Invitation(invite, preview, RidePhase.LOBBY, 1), RideAccount(ride.account, true),
            GroupRideState.Asked(preview, true, RideLink.ONLINE), GroupGuest(1, "Nila"),
            StoredGroupRide.of(ride, null), RideInvite.parse(invite.link(HOST), HOST),
        ).joinToString()
        val secrets = listOf(rideId.toByteArray(), invite.secret.toByteArray(), invite.joinToken.toByteArray(), pair.secret.toByteArray(), route.key.toByteArray()) +
            keys.toList().map { it.toByteArray() }
        val words = secrets.flatMap { bytes -> listOf(Base64Url.encode(bytes), bytes.joinToString("") { "%02x".format(it) }, bytes.joinToString()) }
        for (word in words + "Nila" + "Hills") assertFalse(word, printed.contains(word, ignoreCase = true))
        // The default text of an object ends in its hash, which would be made from the key here.
        for (secret in listOf(pair, keys, invite.secret)) assertFalse(secret.toString().contains(Integer.toHexString(secret.hashCode())))
    }

    @Test
    fun anInviteNeedsASecretOf32Bytes() {
        for (size in listOf(0, 31, 33)) {
            assertNull(RideInvite.of(rideId, RideSecret(ByteArray(size))))
            assertNull(InviteContent.encode(RideSecret(ByteArray(size))))
        }
        assertEquals(invite.joinToken, RideInvite.of(rideId, invite.secret)?.joinToken)
    }
}
