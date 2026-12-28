package net.techbuz.ridehud.data.group

import com.google.crypto.tink.util.Bytes
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.data.navigation.RouteTracker
import net.techbuz.ridehud.data.storage.cleanLine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteStop
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.DataFormatException
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import kotlin.math.roundToInt
import kotlin.math.roundToLong

// Every byte is in docs/group-rides-route.md. A change of the format, or of an order or limit below, needs a new version.
private const val PACKAGE_VERSION: Byte = 1
private const val MICRO = 1e6
private const val POINT_BYTES = 8
private const val HASH_BYTES = 32
private const val CM_PER_METER = 100.0
private const val MAX_REVISION = 0xFFFF
private const val MAX_TURNS = 2_000

// About 1,800 km of hill roads. With more, a phone would need longer to open the package and to start the ride.
private const val MAX_POINTS = 50_000
private const val MAX_TEXT_CHARS = 60
private const val MAX_LENGTH_METERS = 10_000_000.0

// A tiny package must not fill the memory of the phone that opens it.
private const val MAX_CONTENT_BYTES = 2 * 1024 * 1024
private const val MAX_PACKED_BYTES = RideServerLimits.ROUTE_BYTES - RideCrypto.AEAD_OVERHEAD

// How far a distance may be off because it is in whole centimetres, or because another phone calculates a little differently.
private const val ROUNDING_METERS = 0.01

// Only decides between stretches that are equally near, and must be the engine's own value to choose the same one.
private const val OFF_ROUTE_METERS = 45.0

private val PROFILES = listOf(RiderProfile.UNKNOWN, RiderProfile.MOTORCYCLE, RiderProfile.BICYCLE)
private val TURN_TYPES = listOf(
    ManeuverType.UNKNOWN, ManeuverType.DEPART, ManeuverType.ARRIVE, ManeuverType.STRAIGHT, ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT,
    ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT, ManeuverType.UTURN, ManeuverType.MERGE,
    ManeuverType.FORK, ManeuverType.ROUNDABOUT, ManeuverType.EXIT_ROUNDABOUT,
)
private val TURN_MODIFIERS = listOf(
    ManeuverModifier.UNKNOWN, ManeuverModifier.NONE, ManeuverModifier.STRAIGHT, ManeuverModifier.LEFT, ManeuverModifier.RIGHT, ManeuverModifier.SLIGHT_LEFT,
    ManeuverModifier.SLIGHT_RIGHT, ManeuverModifier.SHARP_LEFT, ManeuverModifier.SHARP_RIGHT, ManeuverModifier.UTURN,
)

internal data class RegroupStop(val place: RouteStop, val alongMeters: Double) {
    override fun toString(): String = "RegroupStop"
}

// The shared route as every phone of the group has it, the leader's too: rounding changes the length of a line, so all must measure on the same bytes.
internal data class SharedRoute(
    val route: NavigationRoute,
    val meetingPoint: RouteStop,
    val regroupStops: List<RegroupStop>,
    val revision: Int,
    val lineHash: Bytes,
) {
    override fun toString(): String = "SharedRoute(revision $revision)"
}

internal sealed interface PackedRoute {
    // [shared] is what [bytes] decode to. The leader's phone goes on with it and not with the route it planned.
    class Ready(val bytes: ByteArray, val shared: SharedRoute) : PackedRoute

    data object PlannedOnline : PackedRoute

    data object TooLong : PackedRoute

    // Not a route that arrives at each stop and then at the destination.
    data object Invalid : PackedRoute
}

internal sealed interface OpenedRoute {
    class Opened(val shared: SharedRoute) : OpenedRoute

    data object NewerVersion : OpenedRoute

    data object Damaged : OpenedRoute
}

internal object RoutePackage {
    fun encode(plan: SharedRoutePlan.Planned, revision: Int = 0): PackedRoute {
        val route = plan.route
        if (!route.source.isOnPhone) return PackedRoute.PlannedOnline
        val labels = route.stops.map { it.label } + route.destinationLabel
        val arrivals = route.maneuvers.count { it.maneuverType == ManeuverType.ARRIVE }
        val arrivesLast = route.maneuvers.lastOrNull()?.maneuverType == ManeuverType.ARRIVE
        if (revision !in 0..MAX_REVISION || !arrivesLast || arrivals != labels.size || route.stops.size > MAX_STOPS) return PackedRoute.Invalid
        if (route.geometry.size < 2 || !route.geometry.all { it.isOnTheMap() } || !route.maneuvers.all { it.location.isOnTheMap() }) return PackedRoute.Invalid
        if (route.maneuvers.size > MAX_TURNS || route.geometry.size > MAX_POINTS) return PackedRoute.TooLong

        val lineBytes = encodeLine(route.geometry)
        val line = checkNotNull(decodeLine(ByteBuffer.wrap(lineBytes), route.geometry.size))
        val length = RouteLine(line).lengthMeters
        // Written so that NaN fails too.
        if (!(length > 0.0)) return PackedRoute.Invalid
        if (!(length <= MAX_LENGTH_METERS)) return PackedRoute.TooLong

        val content = ByteArrayOutputStream()
        val nextLabel = labels.iterator()
        with(DataOutputStream(content)) {
            writeShort(revision)
            writeByte(PROFILES.indexOf(route.riderProfile))
            write(sha256(lineBytes))
            writeInt(line.size)
            write(lineBytes)
            writeText(plan.meetingPoint.label)
            writeShort(route.maneuvers.size)
            // Rounding must not put the arrival beyond the end, and the product can be rounded up as well.
            val end = (length * CM_PER_METER).toLong().let { if (it / CM_PER_METER > length) it - 1 else it }
            // The engine finds the turns of the original on its line in this way, so the shared route has them in the same places.
            // Rounded like the line, or a turn at the end of a very short leg could be nearer to the next one.
            val along = RouteTracker(line, OFF_ROUTE_METERS).maneuverPositions(route.maneuvers.map { it.copy(location = it.location.rounded()) })
            route.maneuvers.forEachIndexed { i, turn ->
                writeByte(TURN_TYPES.indexOf(turn.maneuverType))
                writeByte(TURN_MODIFIERS.indexOf(turn.maneuverModifier))
                writeInt((along[i] * CM_PER_METER).roundToLong().coerceAtMost(end).toInt())
                writeText(if (turn.maneuverType == ManeuverType.ARRIVE) nextLabel.next() else turn.roadName)
            }
        }
        val packed = ByteArrayOutputStream().apply {
            write(PACKAGE_VERSION.toInt())
            DeflaterOutputStream(this).use(content::writeTo)
        }.toByteArray()
        if (packed.size > MAX_PACKED_BYTES) return PackedRoute.TooLong
        val opened = decode(packed) as? OpenedRoute.Opened ?: return PackedRoute.Invalid
        return PackedRoute.Ready(packed, opened.shared)
    }

    // Another phone wrote this, so every value is checked and nothing is thrown.
    fun decode(bytes: ByteArray): OpenedRoute {
        if (bytes.isEmpty() || bytes.size > MAX_PACKED_BYTES) return OpenedRoute.Damaged
        val version = bytes[0].toInt() and 0xFF
        if (version > PACKAGE_VERSION) return OpenedRoute.NewerVersion
        if (version < PACKAGE_VERSION) return OpenedRoute.Damaged
        val shared = try {
            unpack(bytes)?.let { readContent(ByteBuffer.wrap(it)) }
        } catch (_: BufferUnderflowException) {
            null
        }
        return if (shared == null) OpenedRoute.Damaged else OpenedRoute.Opened(shared)
    }

    private fun readContent(content: ByteBuffer): SharedRoute? {
        val revision = content.readShort()
        val profile = PROFILES.getOrNull(content.readByte()) ?: return null
        val hash = content.take(HASH_BYTES)
        val count = content.getInt()
        if (count !in 2..MAX_POINTS) return null
        val lineBytes = content.take(count * POINT_BYTES)
        if (!hash.contentEquals(sha256(lineBytes))) return null
        val points = decodeLine(ByteBuffer.wrap(lineBytes), count) ?: return null
        val line = RouteLine(points)
        if (!(line.lengthMeters > 0.0 && line.lengthMeters <= MAX_LENGTH_METERS)) return null
        val meetingPoint = RouteStop(points.first(), content.readText() ?: return null)
        val turns = readTurns(content, line) ?: return null
        if (content.hasRemaining()) return null

        val arrivals = turns.filter { it.type == ManeuverType.ARRIVE }
        if (turns.last().type != ManeuverType.ARRIVE || arrivals.size > MAX_STOPS + 1) return null
        val regroupStops = arrivals.dropLast(1).map { RegroupStop(RouteStop(it.place, it.text), it.alongMeters) }
        val route = NavigationRoute(
            routeId = "group-$revision-${Base64Url.encode(hash.copyOf(HASH_BYTES / 2))}",
            destinationLabel = arrivals.last().text,
            riderProfile = profile,
            totalDistanceMeters = line.lengthMeters.roundToInt(),
            geometry = points,
            maneuvers = turns.mapIndexed { i, turn ->
                RouteManeuver(
                    maneuverId = "g-${i + 1}",
                    maneuverType = turn.type,
                    maneuverModifier = turn.modifier,
                    roadName = SidecarJson.truncateRoadName(turn.text).orEmpty(),
                    location = turn.place,
                    distanceFromStartMeters = turn.alongMeters.roundToInt(),
                )
            },
            stops = regroupStops.map { it.place },
        )
        return SharedRoute(route, meetingPoint, regroupStops, revision, Bytes.copyFrom(hash))
    }

    private class Turn(val type: ManeuverType, val modifier: ManeuverModifier, val alongMeters: Double, val place: GeoPoint, val text: String)

    // Turns and stops are only distances along the line, so none can be anywhere else.
    private fun readTurns(content: ByteBuffer, line: RouteLine): List<Turn>? {
        val count = content.readShort()
        if (count !in 1..MAX_TURNS) return null
        var last = 0L
        return List(count) {
            val type = TURN_TYPES.getOrNull(content.readByte()) ?: return null
            val modifier = TURN_MODIFIERS.getOrNull(content.readByte()) ?: return null
            val centimeters = content.getInt().toLong() and 0xFFFFFFFFL
            val meters = centimeters / CM_PER_METER
            if (centimeters < last || !(meters <= line.lengthMeters + ROUNDING_METERS)) return null
            last = centimeters
            Turn(type, modifier, minOf(meters, line.lengthMeters), line.pointNear(meters, ROUNDING_METERS), content.readText() ?: return null)
        }
    }

    private fun GeoPoint.isOnTheMap() = latitude in -90.0..90.0 && longitude in -180.0..180.0

    private fun GeoPoint.rounded() = GeoPoint((latitude * MICRO).roundToInt() / MICRO, (longitude * MICRO).roundToInt() / MICRO)

    // The first point from 0, every other one from the point before it. Small numbers pack well.
    private fun encodeLine(points: List<GeoPoint>): ByteArray {
        val out = ByteBuffer.allocate(points.size * POINT_BYTES)
        var lat = 0
        var lon = 0
        for (point in points) {
            val nextLat = (point.latitude * MICRO).roundToInt()
            val nextLon = (point.longitude * MICRO).roundToInt()
            out.putInt(nextLat - lat).putInt(nextLon - lon)
            lat = nextLat
            lon = nextLon
        }
        return out.array()
    }

    private fun decodeLine(bytes: ByteBuffer, count: Int): List<GeoPoint>? {
        var lat = 0L
        var lon = 0L
        return List(count) {
            lat += bytes.getInt()
            lon += bytes.getInt()
            GeoPoint(lat / MICRO, lon / MICRO).also { if (!it.isOnTheMap()) return null }
        }
    }

    private fun unpack(bytes: ByteArray): ByteArray? {
        val inflater = Inflater()
        try {
            inflater.setInput(bytes, 1, bytes.size - 1)
            val content = ByteArrayOutputStream()
            val chunk = ByteArray(16 * 1024)
            while (!inflater.finished()) {
                val read = inflater.inflate(chunk)
                // Cut off, or asking for a dictionary.
                if (read == 0 && !inflater.finished()) return null
                // Before writing, which could double the memory it takes.
                if (content.size() + read > MAX_CONTENT_BYTES) return null
                content.write(chunk, 0, read)
            }
            return content.toByteArray().takeIf { inflater.remaining == 0 }
        } catch (_: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun DataOutputStream.writeText(text: String) {
        val utf8 = shareable(text).toByteArray(Charsets.UTF_8)
        writeByte(utf8.size)
        write(utf8)
    }

    // Place names come from maps, files and links. One odd character in them must not stop the ride from being shared.
    private fun shareable(text: String): String {
        val clean = StringBuilder()
        text.codePoints().forEach { char ->
            // A letter in front, because [isValidName] also refuses a name with nothing to see in it.
            val alone = String(Character.toChars(char))
            clean.append(if (isValidName("x$alone", 2)) alone else " ")
        }
        val line = clean.toString().cleanLine(Int.MAX_VALUE)
        val end = if (line.codePointCount(0, line.length) > MAX_TEXT_CHARS) line.offsetByCodePoints(0, MAX_TEXT_CHARS) else line.length
        return line.substring(0, end).trim().takeIf { isValidName(it, MAX_TEXT_CHARS) }.orEmpty()
    }

    // Null when it is not allowed. Empty is, because many roads have no name.
    private fun ByteBuffer.readText(): String? {
        val text = try {
            take(readByte()).decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            return null
        }
        return text.takeIf { it.isEmpty() || isValidName(it, MAX_TEXT_CHARS) }
    }

    private fun ByteBuffer.readByte(): Int = get().toInt() and 0xFF

    private fun ByteBuffer.readShort(): Int = getShort().toInt() and 0xFFFF

    private fun ByteBuffer.take(size: Int): ByteArray = ByteArray(size).also { get(it) }
}
