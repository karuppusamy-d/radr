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
            "Nila", "x".repeat(24), wide.repeat(24), "\u0b95\u0bbf\u0bb0\u0ba3\u0bcd", "\u0915\u094d\u200d\u0937", "Anne-Marie O'Neil",
        )
        for (name in good) {
            assertEquals(name, JoinRequest(name, pair.publicKey).encode()?.let(JoinRequest::decode)?.name)
        }
        val bad = listOf(
            "", "  ", "\u200b", "x".repeat(25), wide.repeat(25), "a\nb", "a\u0000", "a\u0085", "a\u2028b", "\u202eevil", "\u2066x",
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
        val ride = GroupRide(rideId, RideRole.LEADER, pair, invite.secret, keys = keys, roster = roster)
        val printed = listOf(
            rideId, invite, invite.secret, pair, keys, request, preview, roster, roster.riders, ride, StoredRide.Loaded(ride),
            StoredGroupRide.of(ride, null), RideInvite.parse(invite.link(HOST), HOST),
        ).joinToString()
        for (word in listOf(id, secret, "Nila", "Hills", Base64Url.encode(pair.secret.toByteArray()))) assertFalse(printed.contains(word))
    }
}
