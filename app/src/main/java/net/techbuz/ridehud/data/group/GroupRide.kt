package net.techbuz.ridehud.data.group

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

// Everything a phone needs to go on with its group ride after a restart. Items are kept as their content, not encrypted twice.
internal data class GroupRide(
    val id: RideId,
    val role: RideRole,
    val keyPair: RiderKeyPair,
    // A guest's from the link; later the newest one from the invite item, for whoever takes the lead.
    val inviteSecret: RideSecret,
    // Null until the server has answered the request to join.
    val ownNumber: Int? = null,
    // The exact bytes that were sent, because the server takes a fresh encryption for a second phone.
    val joinRequest: RideSecret? = null,
    // Null until the leader has accepted this phone.
    val keys: RideKeys? = null,
    val roster: Roster? = null,
    val regroup: RideSecret? = null,
    val checkIns: Map<Int, RideSecret> = emptyMap(),
    // As the server has it. It opens with the key in the roster.
    val sealedRoute: RideSecret? = null,
    val serverState: RideServerState? = null,
    val members: List<RideServerMember> = emptyList(),
) {
    override fun toString(): String = "GroupRide($role)"
}

@Serializable
internal class StoredGroupRide(
    val version: Int,
    @Serializable(RideIdText::class) val id: RideId,
    val role: RideRole,
    @Serializable(KeyPairText::class) val keyPair: RiderKeyPair,
    @Serializable(SecretText::class) val inviteSecret: RideSecret,
    val ownNumber: Int? = null,
    @Serializable(SecretText::class) val joinRequest: RideSecret? = null,
    val firstKey: Int = 0,
    val keys: List<@Serializable(SecretText::class) RideSecret> = emptyList(),
    @Serializable(RosterText::class) val roster: Roster? = null,
    @Serializable(SecretText::class) val regroup: RideSecret? = null,
    val checkIns: Map<Int, @Serializable(SecretText::class) RideSecret> = emptyMap(),
    val routeFile: String? = null,
    val serverState: RideServerState? = null,
    val members: List<RideServerMember> = emptyList(),
) {
    // Null when the parts do not fit together, which means another version wrote them.
    fun toRide(sealedRoute: RideSecret?): GroupRide? {
        if (version != VERSION || inviteSecret.size != RideSecret.KEY_BYTES) return null
        val rideKeys = if (keys.isEmpty()) null else RideKeys.of(id, firstKey, keys) ?: return null
        return GroupRide(
            id, role, keyPair, inviteSecret, ownNumber, joinRequest, rideKeys, roster, regroup, checkIns, sealedRoute, serverState, members,
        )
    }

    companion object {
        const val VERSION = 1

        fun of(ride: GroupRide, routeFile: String?) = StoredGroupRide(
            version = VERSION,
            id = ride.id,
            role = ride.role,
            keyPair = ride.keyPair,
            inviteSecret = ride.inviteSecret,
            ownNumber = ride.ownNumber,
            joinRequest = ride.joinRequest,
            firstKey = ride.keys?.first ?: 0,
            keys = ride.keys?.toList().orEmpty(),
            roster = ride.roster,
            regroup = ride.regroup,
            checkIns = ride.checkIns,
            routeFile = routeFile,
            serverState = ride.serverState,
            members = ride.members,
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

internal object RosterText : BytesText<Roster>("Roster", Roster::encode, Roster::decode)

internal object KeyPairText : BytesText<RiderKeyPair>("KeyPair", { it.secret.toByteArray() }, { RiderKeyPair.of(RideSecret(it)) })
