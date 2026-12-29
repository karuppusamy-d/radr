package net.techbuz.ridehud.data.group

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.techbuz.ridehud.domain.navigation.GeoPoint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// The file was made by another implementation, so a failure here means that phones of two versions cannot read each other.
class RideVectorsTest {
    private val vectors = Json.parseToJsonElement(
        checkNotNull(javaClass.classLoader?.getResource("group-ride-vectors-v1.json")).readText(),
    ).jsonObject

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.bytes(name: String) = checkNotNull(Base64Url.decode(text(name)))
    private fun JsonObject.number(name: String) = getValue(name).jsonPrimitive.int
    private fun texts(name: String) = vectors.getValue(name).jsonArray.map { it.jsonPrimitive.content }
    private fun part(name: String) = vectors.getValue(name).jsonObject

    private val rideId = checkNotNull(RideId.parse(vectors.text("rideId")))
    private val invite = checkNotNull(RideInvite.of(rideId, RideSecret(vectors.bytes("inviteSecret"))))
    private val rideKeys = texts("rideKeys").map { RideSecret(checkNotNull(Base64Url.decode(it))) }
    private val rider = checkNotNull(RiderKeyPair.of(RideSecret(vectors.bytes("riderPrivateKey"))))
    private val leader = checkNotNull(RiderKeyPair.of(RideSecret(vectors.bytes("leaderPrivateKey"))))
    private val names = texts("names")
    private val roster = Roster(
        RideSecret(vectors.bytes("routeKey")),
        listOf(RosterRider(0, names[0], leader.publicKey), RosterRider(3, names[1], rider.publicKey)),
    )

    private fun derived(secret: RideSecret, use: RideKeyUse) = Base64Url.encode(RideCrypto.derive(secret, rideId, use).toByteArray())

    @Test
    fun derivesTheSameKeys() {
        assertEquals(vectors.text("inviteKey"), derived(invite.secret, RideKeyUse.INVITE_KEY))
        assertEquals(vectors.text("joinToken"), Base64Url.encode(invite.joinToken.toByteArray()))
        assertEquals(vectors.text("joinTokenHash"), Base64Url.encode(invite.joinTokenHash))
        assertEquals(texts("boxKeys"), rideKeys.map { derived(it, RideKeyUse.BOX_KEY) })
        assertEquals(texts("itemKeys"), rideKeys.map { derived(it, RideKeyUse.ITEM_KEY) })
        assertEquals(texts("positionKeys"), rideKeys.map { derived(it, RideKeyUse.POSITION_KEY) })
        assertEquals(vectors.text("riderPublicKey"), Base64Url.encode(rider.publicKey.toByteArray()))
        assertEquals(vectors.text("leaderPublicKey"), Base64Url.encode(leader.publicKey.toByteArray()))
    }

    @Test
    fun buildsAndReadsTheSameLink() {
        assertEquals(vectors.text("link"), invite.link("ridehud.techbuz.net"))
        val parsed = RideInvite.parse(vectors.text("link"), "ridehud.techbuz.net") as InviteLink.Valid
        assertEquals(rideId, parsed.invite.rideId)
        assertEquals(invite.secret, parsed.invite.secret)
    }

    @Test
    fun readsTheSamePreviewAndJoinRequest() {
        val preview = RidePreview(vectors.text("rideName"), names[0], vectors.number("lengthMeters"), vectors.number("regroupStops"))
        assertEquals(preview, invite.openPreview(part("preview").bytes("sealed")))
        assertArrayEquals(part("preview").bytes("content"), preview.encode())

        val request = JoinRequest(names[1], rider.publicKey)
        assertEquals(request, invite.openJoinRequest(part("joinRequest").bytes("sealed")))
        assertArrayEquals(part("joinRequest").bytes("content"), request.encode())
    }

    @Test
    fun opensTheSameKeyBoxes() {
        val boxes = vectors.getValue("riderBoxes").jsonArray.map { it.jsonObject }
        for (box in boxes) {
            val purpose = if (box.number("key") == 0) RidePurpose.ACCEPT_BOX else RidePurpose.CHANGE_BOX
            val context = checkNotNull(RideContext.of(rideId, purpose, box.number("key"), 3))
            assertArrayEquals(rideKeys[box.number("key")].toByteArray(), RideCrypto.openWith(rider, context, box.bytes("inner")))
        }
        val opened = RideKeys.open(null, boxes.map { RideKeyBox(it.number("key"), it.bytes("box")) }, current = 2, invite, rider, member = 3)
        assertNull(opened.missing)
        assertEquals(rideKeys, opened.keys?.toList())
    }

    @Test
    fun readsTheSameItemsAndRoute() {
        for (item in vectors.getValue("items").jsonArray.map { it.jsonObject }) {
            val kind = RideItemKind.entries.single { it.wireName == item.text("kind") }
            val key = item.number("key")
            val held = checkNotNull(RideKeys.of(rideId, 0, rideKeys))
            if (kind == RideItemKind.CHECKIN) {
                val checkIns = RideKeys.CheckIns().receive(held, item.number("member"), key, item.bytes("sealed"))
                assertEquals(RideSecret(item.bytes("content")), checkIns?.get(item.number("member")))
                continue
            }
            assertArrayEquals(item.bytes("content"), held.openItem(kind, key, item.bytes("sealed")))
            if (kind == RideItemKind.ROSTER) {
                assertEquals(roster, held.openRoster(key, item.bytes("sealed")))
                assertArrayEquals(item.bytes("content"), roster.encode())
            }
            if (kind == RideItemKind.INVITE) {
                assertEquals(invite.secret, held.openInvite(key, item.bytes("sealed"))?.secret)
                assertArrayEquals(item.bytes("content"), InviteContent.encode(invite.secret))
            }
        }
        assertArrayEquals(part("route").bytes("content"), SealedRoute.open(rideId, roster.routeKey, part("route").bytes("sealed")))
    }

    @Test
    fun readsTheSamePositions() {
        val held = checkNotNull(RideKeys.of(rideId, 0, rideKeys))
        for (vector in vectors.getValue("positions").jsonArray.map { it.jsonObject }) {
            val opened = checkNotNull(PositionRecord.open(held, vector.bytes("record")))
            assertEquals(vector.number("key"), opened.key)
            assertEquals(vector.number("member"), opened.member)
            assertEquals(vector.text("atSeconds").toLong() * 1000, opened.atMs)
            val flags = vector.number("flags")
            val expected = RiderPosition(
                GeoPoint(vector.text("latitude").toDouble(), vector.text("longitude").toDouble()), vector.number("alongMeters"), vector.number("offLineMeters"),
                vector.number("revision"), vector.number("speedKmh"), vector.text("headingDegrees").toDouble(), vector.number("accuracyMeters"),
                isOnRoute = flags and 1 != 0, hasNoGps = flags and 2 != 0, hasArrived = flags and 4 != 0, isStanding = flags and 8 != 0,
                fixAgeSeconds = vector.number("fixAgeSeconds"),
            )
            assertEquals(expected, opened.position)
            assertArrayEquals(vector.bytes("content"), expected.encode())
        }
    }
}
