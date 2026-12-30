package net.techbuz.ridehud.data.group

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

// [sealed] is the route as the server has it; it opens with the key in the roster. [version] is the server's number for these bytes, and 0 until the leader's phone has uploaded them.
// They stay together, so a phone that lost the route also forgets the version and gets the route again.
internal data class HeldRoute(val version: Int, val sealed: RideSecret)

// Everything a phone needs to go on with its group ride after a restart. Items are kept as their content, not encrypted twice.
internal data class GroupRide(
    val id: RideId,
    // Whose place in the ride this is. No other account may go on with it.
    val account: String,
    val clock: RideClock,
    val role: RideRole,
    val keyPair: RiderKeyPair,
    // A guest's from the link; later the newest one from the invite item, for whoever takes the lead.
    val inviteSecret: RideSecret,
    // The ride's name for the screens, and what the leader encrypts again for a new link.
    val preview: RidePreview? = null,
    // Null until the server has answered the request to join.
    val ownNumber: Int? = null,
    // The exact bytes that were sent, because the server takes a fresh encryption for a second phone.
    val joinRequest: RideSecret? = null,
    // Null until the leader has accepted this phone.
    val keys: RideKeys? = null,
    val roster: Roster? = null,
    val regroup: RideSecret? = null,
    val checkIns: RideKeys.CheckIns = RideKeys.CheckIns(),
    val route: HeldRoute? = null,
    val serverState: RideServerState? = null,
    val members: List<RideServerMember> = emptyList(),
    // In the order in which they have to be sent.
    val outbox: List<RideCommand> = emptyList(),
    // Whether this rider was told that the others see their position during this ride, and agreed.
    val agreesToPositions: Boolean = false,
) {
    override fun toString(): String = "GroupRide($role)"
}

@Serializable
internal class StoredGroupRide(
    val version: Int,
    @Serializable(RideIdText::class) val id: RideId,
    val account: String,
    val clock: RideClock,
    val role: RideRole,
    @Serializable(KeyPairText::class) val keyPair: RiderKeyPair,
    @Serializable(SecretText::class) val inviteSecret: RideSecret,
    @Serializable(PreviewText::class) val preview: RidePreview? = null,
    val ownNumber: Int? = null,
    @Serializable(SecretText::class) val joinRequest: RideSecret? = null,
    val firstKey: Int = 0,
    val keys: List<@Serializable(SecretText::class) RideSecret> = emptyList(),
    @Serializable(RosterText::class) val roster: Roster? = null,
    @Serializable(SecretText::class) val regroup: RideSecret? = null,
    val checkIns: RideKeys.CheckIns = RideKeys.CheckIns(),
    val routeFile: String? = null,
    val routeVersion: Int = 0,
    val serverState: RideServerState? = null,
    val members: List<RideServerMember> = emptyList(),
    val outbox: List<RideCommand> = emptyList(),
    // Missing in what an earlier version stored, and nobody had agreed there.
    val agreesToPositions: Boolean = false,
) {
    // Null when the parts do not fit together, which means another version wrote them.
    fun toRide(sealedRoute: RideSecret?): GroupRide? {
        if (version != VERSION || inviteSecret.size != RideSecret.KEY_BYTES) return null
        val rideKeys = if (keys.isEmpty()) null else RideKeys.of(id, firstKey, keys) ?: return null
        val route = sealedRoute?.let { HeldRoute(routeVersion, it) }
        return GroupRide(
            id, account, clock, role, keyPair, inviteSecret, preview, ownNumber, joinRequest, rideKeys, roster, regroup, checkIns, route, serverState,
            members, outbox, agreesToPositions,
        )
    }

    companion object {
        const val VERSION = 1

        fun of(ride: GroupRide, routeFile: String?) = StoredGroupRide(
            version = VERSION,
            id = ride.id,
            account = ride.account,
            clock = ride.clock,
            role = ride.role,
            keyPair = ride.keyPair,
            inviteSecret = ride.inviteSecret,
            preview = ride.preview,
            ownNumber = ride.ownNumber,
            joinRequest = ride.joinRequest,
            firstKey = ride.keys?.first ?: 0,
            keys = ride.keys?.toList().orEmpty(),
            roster = ride.roster,
            regroup = ride.regroup,
            checkIns = ride.checkIns,
            routeFile = routeFile,
            routeVersion = ride.route?.version ?: 0,
            serverState = ride.serverState,
            members = ride.members,
            outbox = ride.outbox,
            agreesToPositions = ride.agreesToPositions,
        )
    }
}

internal abstract class BytesText<T : Any>(name: String, private val toBytes: (T) -> ByteArray?, private val fromBytes: (ByteArray) -> T?) :
    KSerializer<T> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("group.$name", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: T) =
        encoder.encodeString(Base64Url.encode(toBytes(value) ?: throw SerializationException("Not a valid ${descriptor.serialName}")))

    override fun deserialize(decoder: Decoder): T = Base64Url.decode(decoder.decodeString())?.let(fromBytes)
        ?: throw SerializationException("Not a valid ${descriptor.serialName}")
}

internal object SecretText : BytesText<RideSecret>("Secret", RideSecret::toByteArray, ::RideSecret)

internal object RideIdText : BytesText<RideId>("RideId", RideId::toByteArray, RideId::of)

internal object PreviewText : BytesText<RidePreview>("Preview", RidePreview::encode, RidePreview::decode)

internal object RosterText : BytesText<Roster>("Roster", Roster::encode, Roster::decode)

internal object KeyPairText : BytesText<RiderKeyPair>("KeyPair", { it.secret.toByteArray() }, { RiderKeyPair.of(RideSecret(it)) })
