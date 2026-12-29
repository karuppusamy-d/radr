package net.techbuz.ridehud.data.group

import net.techbuz.ridehud.domain.navigation.GeoPoint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 1_798_417_849_000L

class PositionRecordTest {
    private val rideId = RideId.random()
    private val secrets = List(3) { RideSecret.randomKey() }
    private val keys = keys(0, 2)
    private val position = RiderPosition(
        GeoPoint(10.5823917, 76.9345621), alongMeters = 12_345, offLineMeters = 7, revision = 1, speedKmh = 62, headingDegrees = 90.0, accuracyMeters = 5,
        isOnRoute = true, hasNoGps = false, hasArrived = false, isStanding = false, fixAgeSeconds = 1,
    )

    private fun keys(first: Int, last: Int, ride: RideId = rideId) = checkNotNull(RideKeys.of(ride, first, secrets.subList(first, last + 1)))

    private fun sealed(keys: RideKeys = this.keys, member: Int = 3, atMs: Long = NOW, position: RiderPosition = this.position) =
        checkNotNull(PositionRecord.seal(keys, member, atMs, position))

    private fun roundTrip(position: RiderPosition) = position.encode()?.let(RiderPosition::decode)

    @Test
    fun aRecordSaysWhoWhenAndWhere() {
        val record = sealed(atMs = NOW + 999)
        assertEquals(79, record.size)
        val opened = checkNotNull(PositionRecord.open(keys, record))
        assertEquals(2 to 3, opened.key to opened.member)
        assertEquals(NOW, opened.atMs)
        assertEquals(position, opened.position)
        // The nonce is new each time, so equal positions do not look equal.
        assertFalse(record.contentEquals(sealed(atMs = NOW + 999)))
    }

    @Test
    fun everyByteIsProtected() {
        val record = sealed()
        for (i in record.indices) {
            val changed = record.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull("byte $i", PositionRecord.open(keys, changed))
        }
        assertNull(PositionRecord.open(keys, record + 0))
        assertNull(PositionRecord.open(keys, record.copyOf(78)))
        assertNull(PositionRecord.open(keys, ByteArray(0)))
        assertNull(PositionRecord.open(keys(0, 2, RideId.random()), record))
    }

    @Test
    fun onlyAPhoneWithTheKeyCanRead() {
        val old = sealed(keys(0, 1))
        assertNotNull(PositionRecord.open(keys, old))
        // Joined after that key, or has not got the new one yet.
        assertNull(PositionRecord.open(keys(2, 2), old))
        assertNull(PositionRecord.open(keys(0, 1), sealed()))
    }

    @Test
    fun aKeyForItemsDoesNotOpenPositions() {
        val uses = RideKeyUse.entries.map { RideCrypto.derive(secrets[0], rideId, it) }
        assertEquals(uses.size, uses.distinct().size)
    }

    @Test
    fun valuesStopAtTheirLimits() {
        val far = position.copy(offLineMeters = 70_000, speedKmh = 300, accuracyMeters = 1000, fixAgeSeconds = 100_000, headingDegrees = 359.9)
        assertEquals(far.copy(offLineMeters = 65_535, speedKmh = 255, accuracyMeters = 255, fixAgeSeconds = 65_535, headingDegrees = 0.0), roundTrip(far))
        assertEquals(270.0, roundTrip(position.copy(headingDegrees = -90.0))?.headingDegrees)
        val corner = position.copy(point = GeoPoint(-90.0, 180.0), alongMeters = Int.MAX_VALUE, revision = 65_535)
        assertEquals(corner, roundTrip(corner))
        for (flags in 0 until 16) {
            val flagged = position.copy(isOnRoute = flags and 1 != 0, hasNoGps = flags and 2 != 0, hasArrived = flags and 4 != 0, isStanding = flags and 8 != 0)
            assertEquals(flagged, roundTrip(flagged))
        }
    }

    @Test
    fun whatCannotBeIsNotSent() {
        val impossible = listOf(
            position.copy(point = GeoPoint(90.1, 0.0)), position.copy(point = GeoPoint(0.0, -180.1)), position.copy(point = GeoPoint(Double.NaN, 0.0)),
            position.copy(headingDegrees = Double.NaN), position.copy(alongMeters = -1), position.copy(offLineMeters = -1), position.copy(revision = 65_536),
            position.copy(revision = -1), position.copy(speedKmh = -1), position.copy(accuracyMeters = -1), position.copy(fixAgeSeconds = -1),
        )
        for (wrong in impossible) assertNull(PositionRecord.seal(keys, 3, NOW, wrong))
        assertNull(PositionRecord.seal(keys, 256, NOW, position))
        assertNull(PositionRecord.seal(keys, -1, NOW, position))
        assertNull(PositionRecord.seal(keys, 3, -1000, position))
        assertNull(PositionRecord.seal(keys, 3, 0x1_0000_0000L * 1000, position))
    }

    @Test
    fun aWrongPlaceFromAnotherPhoneIsRefused() {
        val body = checkNotNull(position.encode())
        // Latitude beyond 90 degrees, longitude beyond 180, and a distance that does not fit.
        for ((index, value) in listOf(0 to 0x7F, 4 to 0x7F, 8 to 0x80)) {
            assertNull(RiderPosition.decode(body.copyOf().also { it[index] = value.toByte() }))
        }
        assertNull(RiderPosition.decode(body.copyOf(31)))
        // A later version may use the reserved bytes and the other flags.
        val later = body.copyOf().also {
            it[19] = (it[19].toInt() or 0xF0).toByte()
            it[31] = 1
        }
        assertEquals(position, RiderPosition.decode(later))
    }

    @Test
    fun onlyNewerRecordsCount() {
        val first = checkNotNull(RidePositions().receive(keys, sealed(), NOW))
        assertNull(first.receive(keys, sealed(), NOW))
        assertNull(first.receive(keys, sealed(atMs = NOW - 1000), NOW))
        val second = checkNotNull(first.receive(keys, sealed(atMs = NOW + 1000, position = position.copy(alongMeters = 5)), NOW))
        assertEquals(5, second[3]?.position?.alongMeters)
        // Each rider has an own order.
        val both = checkNotNull(second.receive(keys, sealed(member = 4, atMs = NOW - 60_000), NOW))
        assertEquals(listOf(NOW + 1000, NOW - 60_000), listOf(both[3]?.atMs, both[4]?.atMs))
        assertNull(both[5])
    }

    @Test
    fun aRecordFromTheFutureCannotBlockLaterOnes() {
        assertNull(RidePositions().receive(keys, sealed(atMs = NOW + 61_000), NOW))
        assertNotNull(RidePositions().receive(keys, sealed(atMs = NOW + 60_000), NOW))
    }

    @Test
    fun afterTheNewKeyTheOldOneNoLongerCounts() {
        val old = checkNotNull(RidePositions().receive(keys, sealed(keys(0, 1)), NOW))
        val new = checkNotNull(old.receive(keys, sealed(atMs = NOW + 1000), NOW))
        assertNull(new.receive(keys, sealed(keys(0, 1), atMs = NOW + 2000), NOW))
        // Another rider's phone may still be offline.
        assertNotNull(new.receive(keys, sealed(keys(0, 1), member = 4, atMs = NOW + 2000), NOW))
    }

    @Test
    fun nothingPrintsWhereARiderIs() {
        val record = checkNotNull(PositionRecord.open(keys, sealed()))
        val positions = checkNotNull(RidePositions().receive(keys, sealed(), NOW))
        val text = "${record.position} $record $positions"
        assertTrue(text, listOf("10.58", "76.93", "12345", "62").none { it in text })
    }

    @Test
    fun theHeaderIsWhatTheServerReads() {
        assertArrayEquals(byteArrayOf(1, 2, 3, 0x6B, 0x31, 0xAD.toByte(), 0xB9.toByte()), sealed().copyOf(7))
    }
}
