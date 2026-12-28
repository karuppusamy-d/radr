package net.techbuz.ridehud.data.group

import net.techbuz.ridehud.data.navigation.onePerPass
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import kotlin.math.roundToInt

// Where the group waits, as docs/group-rides-regroup.md describes it. Worked out from what every phone has, so that all come to the same answer.
internal data class GroupRegroup(
    // Those that are not done, in the order of the ride. The group waits at the first one.
    val stops: List<RegroupStop>,
    // The last stop that is done because everyone has checked in there.
    val everyoneAt: RegroupStop?,
    // Who has checked in for the active stop, and when in this phone's time. Null when that time cannot be true.
    val checkedIn: Map<Int, Long?> = emptyMap(),
    // The leader's change, or this rider's check-in, has not reached the server yet.
    val isChangeWaiting: Boolean = false,
    val isCheckInWaiting: Boolean = false,
) {
    val active: RegroupStop? get() = stops.firstOrNull()

    // Where this rider still has to go. Whoever has checked in may ride off without being sent back.
    fun stopsFor(member: Int?): List<RegroupStop> = if (member in checkedIn) stops.drop(1) else stops

    override fun toString(): String = "GroupRegroup(${stops.size} stops, ${checkedIn.size} checked in)"
}

// How far from the line a place may be. Setting one there changes no directions.
internal const val MAX_OFF_LINE_METERS = 100.0

private const val CM_PER_METER = 100.0

// Whole centimetres can end just past the line.
private const val ROUNDING_METERS = 0.01

// A road that the line takes twice has a stop for each time.
internal fun SharedRoute.regroupStopsNear(point: GeoPoint, name: String?): List<RegroupStop> =
    line.placesNear(point, MAX_OFF_LINE_METERS, 0.0, line.lengthMeters).onePerPass().map { regroupStopAt(it.alongMeters, name.orEmpty()) }

internal fun SharedRoute.regroupStopAt(alongMeters: Double, name: String) = RegroupStop(RouteStop(line.pointAt(alongMeters), name), alongMeters)

internal val RegroupStop.alongCm: Int get() = (alongMeters * CM_PER_METER).roundToInt()

// Null when it is not on the line of this route.
private fun SharedRoute.stopAt(place: RegroupPlace): RegroupStop? {
    regroupStops.firstOrNull { it.alongCm == place.alongCm }?.let { return it }
    val meters = place.alongCm / CM_PER_METER
    return if (meters <= line.lengthMeters + ROUNDING_METERS) RegroupStop(RouteStop(line.pointNear(meters, ROUNDING_METERS), place.name), meters) else null
}

// What the leader's phone shows and sends counts at once on that phone.
internal val GroupRide.regroupContent: RegroupContent?
    get() = (outbox.lastOrNull { it.kind == RideCommand.Kind.REGROUP }?.content ?: regroup)?.let { RegroupContent.decode(it.toByteArray()) }

// One for another line says nothing about this one.
private fun GroupRide.regroupContentOn(shared: SharedRoute) = regroupContent?.takeIf { it.revision == shared.revision }

internal fun GroupRide.checkInOf(member: Int): CheckInContent? = checkIns[member]?.let { CheckInContent.decode(it.toByteArray()) }

// Null while the group is not riding. [states] are the riders as the screen shows them.
internal fun GroupRide.regroupOn(shared: SharedRoute, states: Map<Int, RideMemberState>): GroupRegroup? {
    val startedAtMs = serverState?.takeIf { it.state == RidePhase.RIDING }?.startedAtMs ?: return null
    val content = regroupContentOn(shared)
    val doneCm = content?.doneCm ?: 0
    val left = (shared.regroupStops + listOfNotNull(content?.stop?.let(shared::stopAt)))
        .distinctBy { it.alongCm }.filter { it.alongCm > doneCm }.sortedBy { it.alongCm }
    // Who has arrived or left waits for nobody, and nobody waits for them.
    val riders = states.filterValues { it == RideMemberState.JOINED || it == RideMemberState.STARTED }.keys
    val checkIns = riders.associateWith { number -> checkInOf(number)?.takeIf { it.revision == shared.revision } }
    // Everyone has been here or further along.
    val reachedCm = checkIns.values.minOfOrNull { it?.alongCm ?: 0 } ?: 0
    val stops = left.filter { it.alongCm > reachedCm }
    val activeCm = stops.firstOrNull()?.alongCm
    return GroupRegroup(
        stops = stops,
        everyoneAt = left.lastOrNull { it.alongCm <= reachedCm },
        checkedIn = checkIns.filterValues { it != null && activeCm != null && it.alongCm >= activeCm }
            .mapValues { (_, checkIn) -> checkIn?.atMs?.takeIf { it in startedAtMs..serverState.endsAtMs }?.let(clock::onThisPhone) },
        isChangeWaiting = outbox.any { it.kind == RideCommand.Kind.REGROUP },
        isCheckInWaiting = outbox.any { it.kind == RideCommand.Kind.CHECK_IN },
    )
}

// Everyone meets at the start and ends at the destination, so neither is a place to regroup.
internal fun SharedRoute.canRegroupAt(stop: RegroupStop): Boolean = stop.alongCm in 1 until (line.lengthMeters * CM_PER_METER).roundToInt()

// A dishonest server and rider can use up the numbers, and then the highest one counts again.
internal fun numberAfter(number: Int): Int = if (number == Int.MAX_VALUE) number else number + 1

// The leader's next word on where to wait. A higher number than any this phone has seen makes the other phones take it.
private fun GroupRide.nextRegroup(shared: SharedRoute, doneCm: Int, stop: RegroupPlace?): RegroupContent {
    val number = maxOf(regroupContent?.number ?: 0, regroup?.let { RegroupContent.decode(it.toByteArray()) }?.number ?: 0)
    return RegroupContent(numberAfter(number), shared.revision, doneCm, stop)
}

// Stops of the trip before [stop] are skipped, because the group waits at this one next. Null when it is not on the line.
internal fun GroupRide.settingRegroup(shared: SharedRoute, stop: RegroupStop): RegroupContent? {
    if (stop.alongCm <= 0 || stop.alongMeters > shared.line.lengthMeters + ROUNDING_METERS) return null
    val place = RegroupPlace(stop.alongCm, cleanName(stop.place.label, MAX_PLACE_NAME_CHARS).orEmpty())
    return nextRegroup(shared, shared.regroupStops.map { it.alongCm }.filter { it < stop.alongCm }.maxOrNull() ?: 0, place)
}

// Written down as done, with everything before it.
internal fun GroupRide.finishingRegroup(shared: SharedRoute, stop: RegroupStop): RegroupContent {
    val now = regroupContentOn(shared)
    return nextRegroup(shared, maxOf(stop.alongCm, now?.doneCm ?: 0), now?.stop?.takeIf { it.alongCm > stop.alongCm })
}

// Riders who come later could not open a check-in under an older key, so it goes out again under the newest one.
internal fun GroupRide.withCheckInUnderNewestKey(): GroupRide {
    val number = ownNumber ?: return this
    val content = checkIns[number]
    if (content == null || !canRead || checkIns.keyOf(number) == keys?.newest) return this
    return withOwnCheckIn(content) ?: this
}

// Null when it cannot be encrypted.
internal fun GroupRide.withOwnCheckIn(content: RideSecret): GroupRide? {
    val number = ownNumber ?: return null
    val keys = keys ?: return null
    val sealed = keys.sealItem(RideItemKind.CHECKIN, content.toByteArray(), number) ?: return null
    return copy(
        checkIns = checkIns.withOwn(number, keys.newest, content),
        outbox = outbox.filter { it.kind != RideCommand.Kind.CHECK_IN } + RideCommand.checkIn(keys.newest, sealed),
    )
}
