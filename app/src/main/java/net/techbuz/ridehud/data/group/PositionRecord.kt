package net.techbuz.ridehud.data.group

import net.techbuz.ridehud.domain.group.GroupRideRules
import net.techbuz.ridehud.domain.navigation.GeoPoint
import java.nio.ByteBuffer
import kotlin.math.roundToInt

private const val RECORD_VERSION: Byte = 1
private const val HEADER_BYTES = 7
private const val BODY_BYTES = 32

private const val DEGREE_STEPS = 1e7
private const val HEADING_STEPS = 256
private const val MAX_SECONDS = 0xFFFF_FFFFL
private const val MAX_AHEAD_MS = 60_000L

private const val ON_ROUTE = 1
private const val NO_GPS = 2
private const val ARRIVED = 4
private const val STANDING = 8

// Where a rider is, as they tell the group. [alongMeters] is the last known place on the shared line, also away from it.
internal data class RiderPosition(
    val point: GeoPoint,
    val alongMeters: Int,
    val offLineMeters: Int,
    val revision: Int,
    val speedKmh: Int,
    val headingDegrees: Double,
    // 255 also stands for anything worse, or unknown.
    val accuracyMeters: Int,
    val isOnRoute: Boolean,
    val hasNoGps: Boolean,
    val hasArrived: Boolean,
    val isStanding: Boolean,
    val fixAgeSeconds: Int,
) {
    // No log may say where somebody is.
    override fun toString(): String = "RiderPosition"

    // Always as long as any other. Null when the place is not one on Earth, or a number is not allowed.
    fun encode(): ByteArray? {
        if (!point.isOnEarth() || !headingDegrees.isFinite() || revision !in 0..0xFFFF) return null
        if (minOf(alongMeters, offLineMeters, speedKmh, accuracyMeters, fixAgeSeconds) < 0) return null
        val flags = (if (isOnRoute) ON_ROUTE else 0) or (if (hasNoGps) NO_GPS else 0) or
            (if (hasArrived) ARRIVED else 0) or (if (isStanding) STANDING else 0)
        return ByteBuffer.allocate(BODY_BYTES)
            .putInt((point.latitude * DEGREE_STEPS).roundToInt())
            .putInt((point.longitude * DEGREE_STEPS).roundToInt())
            .putInt(alongMeters)
            .putShort(offLineMeters.coerceAtMost(0xFFFF).toShort())
            .putShort(revision.toShort())
            .put(speedKmh.coerceAtMost(0xFF).toByte())
            .put((headingDegrees.mod(360.0) * HEADING_STEPS / 360).roundToInt().toByte())
            .put(accuracyMeters.coerceAtMost(0xFF).toByte())
            .put(flags.toByte())
            .putShort(fixAgeSeconds.coerceAtMost(0xFFFF).toShort())
            .array()
    }

    companion object {
        // Flags and bytes that this version does not know are left alone, so that a later one can use them.
        fun decode(bytes: ByteArray): RiderPosition? {
            if (bytes.size != BODY_BYTES) return null
            val body = ByteBuffer.wrap(bytes)
            val point = GeoPoint(body.getInt() / DEGREE_STEPS, body.getInt() / DEGREE_STEPS)
            val alongMeters = body.getInt()
            if (!point.isOnEarth() || alongMeters < 0) return null
            val offLineMeters = body.readShort()
            val revision = body.readShort()
            val speedKmh = body.readByte()
            val headingDegrees = body.readByte() * 360.0 / HEADING_STEPS
            val accuracyMeters = body.readByte()
            val flags = body.readByte()
            return RiderPosition(
                point, alongMeters, offLineMeters, revision, speedKmh, headingDegrees, accuracyMeters,
                isOnRoute = flags and ON_ROUTE != 0,
                hasNoGps = flags and NO_GPS != 0,
                hasArrived = flags and ARRIVED != 0,
                isStanding = flags and STANDING != 0,
                fixAgeSeconds = body.readShort(),
            )
        }

        internal fun GeoPoint.isOnEarth() = latitude in -90.0..90.0 && longitude in -180.0..180.0
    }
}

// The 79 bytes that travel through the server, and later over Bluetooth. Everybody can read the header, and only the group the rest.
// [atMs] is when it was sent, by the server's clock in whole seconds. It is also the order.
internal class PositionRecord private constructor(val key: Int, val member: Int, val atMs: Long, val position: RiderPosition) {
    override fun toString(): String = "PositionRecord($member)"

    companion object {
        const val BYTES = HEADER_BYTES + RideCrypto.AEAD_OVERHEAD + BODY_BYTES

        fun seal(keys: RideKeys, member: Int, atMs: Long, position: RiderPosition): ByteArray? {
            val seconds = atMs / 1000
            if (member !in 0..RideServerLimits.MAX_NUMBER || seconds !in 0..MAX_SECONDS) return null
            val header = ByteBuffer.allocate(HEADER_BYTES)
                .put(RECORD_VERSION).put(keys.newest.toByte()).put(member.toByte()).putInt(seconds.toInt()).array()
            return header + keys.sealPosition(header, position.encode() ?: return null)
        }

        // Null for everything that this phone has no key for or that is not exactly a record.
        fun open(keys: RideKeys, record: ByteArray): PositionRecord? {
            if (record.size != BYTES || record[0] != RECORD_VERSION) return null
            val header = ByteBuffer.wrap(record, 1, HEADER_BYTES - 1)
            val key = header.readByte()
            val member = header.readByte()
            val seconds = header.getInt().toLong() and MAX_SECONDS
            val body = keys.openPosition(key, record.copyOf(HEADER_BYTES), record.copyOfRange(HEADER_BYTES, BYTES)) ?: return null
            return PositionRecord(key, member, seconds * 1000, RiderPosition.decode(body) ?: return null)
        }
    }
}

// The last minute of every rider. Only in memory, because nothing about where somebody was may stay on a phone.
internal class RidePositions private constructor(private val byMember: Map<Int, List<PositionRecord>>) {
    constructor() : this(emptyMap())

    operator fun get(member: Int): PositionRecord? = byMember[member]?.last()

    // The newest last.
    fun track(member: Int): List<PositionRecord> = byMember[member].orEmpty()

    // Null when nothing changes. A record from the future would block all later ones of that rider.
    // One under an older key than before could come from a removed rider, who still has that key.
    fun receive(keys: RideKeys, record: ByteArray, serverNowMs: Long): RidePositions? {
        val opened = PositionRecord.open(keys, record) ?: return null
        val held = this[opened.member]
        if (opened.atMs > serverNowMs + MAX_AHEAD_MS) return null
        if (held != null && (opened.atMs <= held.atMs || opened.key < held.key)) return null
        val track = track(opened.member).filter { opened.atMs - it.atMs <= GroupRideRules.TRACK_MS } + opened
        return RidePositions(byMember + (opened.member to track))
    }

    // Whoever leaves the ride takes their place with them.
    fun only(members: Set<Int>): RidePositions = if (members.containsAll(byMember.keys)) this else RidePositions(byMember.filterKeys { it in members })

    override fun toString(): String = "RidePositions(${byMember.size})"
}
