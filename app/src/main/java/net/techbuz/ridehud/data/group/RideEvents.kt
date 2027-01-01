package net.techbuz.ridehud.data.group

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.techbuz.ridehud.core.protocol.SidecarJson

// What the server sends over the live connection, as docs/group-rides-server.md describes it.
internal sealed interface RideEvent {
    @Serializable
    class Hello(
        val serverTimeMs: Long,
        val you: You,
        val ride: RideServerState? = null,
        val members: List<Member> = emptyList(),
        val keys: List<Box> = emptyList(),
        val items: List<Item> = emptyList(),
        // Of the other riders, only in a ride with live positions.
        val positions: List<String> = emptyList(),
    ) : RideEvent

    @Serializable
    class MemberChanged(val member: Member) : RideEvent

    @Serializable
    class KeyChanged(val key: Int, val box: String) : RideEvent

    @Serializable
    class ItemChanged(val kind: String, val key: Int, val data: String, val member: Int? = null) : RideEvent

    @Serializable
    class RouteChanged(val version: Int) : RideEvent

    @Serializable
    class StateChanged(val ride: RideServerState) : RideEvent

    @Serializable
    class You(val number: Int, val role: RideRole, val state: RideMemberState)

    @Serializable
    class Member(
        val number: Int,
        val role: RideRole,
        val state: RideMemberState,
        val joinedAtMs: Long? = null,
        val request: String? = null,
    )

    @Serializable
    class Box(val key: Int, val box: String)

    @Serializable
    class Item(val kind: String, val key: Int, val data: String, val member: Int? = null)

    companion object {
        // The largest hello, with 255 key boxes and 20 requests, has a third of this.
        private const val MAX_CHARS = 1 shl 20

        // Null for everything the phone does not know or cannot read.
        fun parse(text: String): RideEvent? {
            if (text.length > MAX_CHARS) return null
            val json = try {
                SidecarJson.json.parseToJsonElement(text) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            } ?: return null
            val format: DeserializationStrategy<RideEvent> = when ((json["type"] as? JsonPrimitive)?.content) {
                "hello" -> Hello.serializer()
                "member" -> MemberChanged.serializer()
                "key" -> KeyChanged.serializer()
                "item" -> ItemChanged.serializer()
                "route" -> RouteChanged.serializer()
                "state" -> StateChanged.serializer()
                else -> return null
            }
            return decodeOrNull(format, json)
        }
    }
}

// A guest who waits for the leader. [request] is null when it does not open.
internal class WaitingGuest(val number: Int, val request: JoinRequest?) {
    override fun toString(): String = "WaitingGuest($number)"
}

private val NUMBERS = 0..RideServerLimits.MAX_NUMBER

internal val RideMemberState.isInRide: Boolean
    get() = this == RideMemberState.JOINED || this == RideMemberState.STARTED || this == RideMemberState.ARRIVED

// The phone has the ride's current key and can read what the group shares.
internal val GroupRide.canRead: Boolean get() = keys != null && serverState != null && keys.newest == serverState.key

internal val GroupRide.invite: RideInvite? get() = RideInvite.of(id, inviteSecret)

// The ride with what only the memory holds: [guests] are the leader's business and come again with every hello.
// Each function answers what an event makes of it. The server is not trusted, so whatever does not fit changes nothing.
internal data class LiveRide(val ride: GroupRide, val guests: List<WaitingGuest> = emptyList()) {
    override fun toString(): String = "LiveRide"

    // Null when it cannot be true. The caller has checked that the number is this phone's.
    fun after(hello: RideEvent.Hello, now: RideTime): LiveRide? {
        val clock = RideClock.at(hello.serverTimeMs, now)
        val state = hello.ride
        if (state == null) {
            return if (hello.you.state == RideMemberState.PENDING && ride.isAsking) copy(ride = ride.copy(clock = clock)) else null
        }
        val accepted = hello.members.filter { it.state != RideMemberState.PENDING }
        val self = accepted.singleOrNull { it.number == hello.you.number }
        val isWhole = isPossible(state) && self != null && self.state.isInRide && self.state == hello.you.state && self.role == hello.you.role &&
            hello.members.all { it.number in NUMBERS } && hello.members.distinctBy { it.number }.size == hello.members.size &&
            accepted.singleOrNull { it.role == RideRole.LEADER }?.state?.isInRide == true
        if (!isWhole) return null

        val joined = copy(
            ride = ride.copy(
                clock = clock,
                role = hello.you.role,
                serverState = state,
                keys = ride.keysWith(hello.keys, state.key),
                members = accepted.map { RideServerMember(it.number, it.role, it.state, it.joinedAtMs) }.sortedBy { it.number },
            ),
            guests = emptyList(),
        )
        // The items come first: a new leader opens the requests with the invite secret in them.
        val withItems = hello.items.fold(joined) { live, item -> live.withItem(item.kind, item.key, item.data, item.member) }
        return hello.members.filter { it.state == RideMemberState.PENDING }.fold(withItems) { live, member -> live.after(member) }
    }

    fun after(event: RideEvent.MemberChanged): LiveRide = after(event.member)

    private fun after(member: RideEvent.Member): LiveRide {
        if (member.number !in NUMBERS) return this
        val others = guests.filter { it.number != member.number }
        if (member.state == RideMemberState.PENDING) {
            if (ride.role != RideRole.LEADER) return this
            val request = member.request?.let(Base64Url::decode)?.let { ride.invite?.openJoinRequest(it) }
            return copy(guests = (others + WaitingGuest(member.number, request)).sortedBy { it.number })
        }
        // Never accepted, so not a rider: the request was cancelled or declined.
        if (member.joinedAtMs == null) return copy(guests = others)
        // There is one leader and one sweep, and neither is somebody who has gone.
        val isUnique = member.role != RideRole.RIDER
        if (isUnique && !member.state.isInRide) return this
        val rest = ride.members.filter { it.number != member.number }.map { if (isUnique && it.role == member.role) it.copy(role = RideRole.RIDER) else it }
        val role = when {
            member.number == ride.ownNumber -> member.role
            isUnique && member.role == ride.role -> RideRole.RIDER
            else -> ride.role
        }
        val changed = RideServerMember(member.number, member.role, member.state, member.joinedAtMs)
        return LiveRide(
            ride.copy(role = role, members = (rest + changed).sortedBy { it.number }),
            // A phone that stops leading forgets who is waiting.
            if (role == RideRole.LEADER) others else emptyList(),
        )
    }

    fun after(event: RideEvent.KeyChanged): LiveRide {
        val state = ride.serverState ?: return this
        if (event.key !in NUMBERS || event.key < state.key) return this
        return copy(ride = ride.copy(serverState = state.copy(key = event.key), keys = ride.keysWith(listOf(RideEvent.Box(event.key, event.box)), event.key)))
    }

    fun after(event: RideEvent.ItemChanged): LiveRide = withItem(event.kind, event.key, event.data, event.member)

    fun after(event: RideEvent.RouteChanged): LiveRide {
        val state = ride.serverState?.takeIf { event.version > it.routeVersion } ?: return this
        return copy(ride = ride.copy(serverState = state.copy(routeVersion = event.version)))
    }

    fun after(event: RideEvent.StateChanged): LiveRide = if (isPossible(event.ride)) copy(ride = ride.copy(serverState = event.ride)) else this

    // A key number never goes back, or the server could make the group use a key that a removed rider still has.
    // Neither does the start of the ride, which says when the keys and names have to go.
    private fun isPossible(state: RideServerState): Boolean {
        val startedAtMs = ride.serverState?.startedAtMs
        return state.key in NUMBERS && state.key >= (ride.keys?.newest ?: 0) && state.routeVersion >= 0 &&
            (state.state == RidePhase.RIDING) == (state.startedAtMs != null) && (startedAtMs == null || state.startedAtMs == startedAtMs)
    }

    private fun withItem(kind: String, key: Int, data: String, member: Int?): LiveRide {
        val keys = ride.keys ?: return this
        val sealed = Base64Url.decode(data)
        return copy(
            ride = when (kind) {
                RideItemKind.ROSTER.wireName -> ride.copy(roster = sealed?.let { keys.openRoster(key, it) }?.takeIf(::namesThisPhone) ?: ride.roster)
                RideItemKind.INVITE.wireName -> ride.copy(inviteSecret = sealed?.let { keys.openInvite(key, it) }?.secret?.takeUnless { isReplacingLink } ?: ride.inviteSecret)
                RideItemKind.REGROUP.wireName -> {
                    if (key != keys.newest) return this
                    val content = sealed?.let { keys.openItem(RideItemKind.REGROUP, key, it) }
                    val held = ride.regroup?.let { RegroupContent.decode(it.toByteArray()) }
                    // The same number twice comes from two leaders, and then all phones follow the order of the server.
                    if (held != null && (content?.let(RegroupContent::decode)?.number ?: 0) < held.number) return this
                    // Empty when nobody can read it. A leader must send it again with every new key, or could not remove anyone.
                    ride.copy(regroup = content?.let(::RideSecret) ?: ride.regroup ?: RideSecret(ByteArray(0)))
                }
                RideItemKind.CHECKIN.wireName -> {
                    if (sealed == null || member !in NUMBERS) return this
                    val received = ride.copy(checkIns = ride.checkIns.receive(keys, checkNotNull(member), key, sealed) ?: return this)
                    // Under one key the server could still bring back an older one.
                    if ((received.checkInOf(member)?.number ?: return this) < (ride.checkInOf(member)?.number ?: 0)) return this
                    received
                }
                else -> return this
            },
        )
    }

    // The leader's own newer link is on its way, so the server still has the old one.
    private val isReplacingLink get() = ride.outbox.any { it.kind == RideCommand.Kind.NEW_LINK || it.kind == RideCommand.Kind.INVITE }

    // Otherwise the next key change would shut this phone out, or give its place to somebody else.
    private fun namesThisPhone(roster: Roster) = roster.riders.any { it.number == ride.ownNumber && it.publicKey == ride.keyPair.publicKey }
}

private fun GroupRide.keysWith(boxes: List<RideEvent.Box>, current: Int): RideKeys? {
    val invite = invite ?: return keys
    val own = boxes.map { RideKeyBox(it.key, Base64Url.decode(it.box) ?: ByteArray(0)) }
    return RideKeys.open(keys, own, current, invite, keyPair, ownNumber ?: return keys).keys
}
