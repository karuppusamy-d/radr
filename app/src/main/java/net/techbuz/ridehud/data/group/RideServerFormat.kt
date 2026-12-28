package net.techbuz.ridehud.data.group

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Everything here follows docs/group-rides-server.md, so a change of that page is a change of this file only.
internal object RideServerLimits {
    const val RIDE_ID_BYTES = 16

    // Member numbers and key numbers are one byte each.
    const val MAX_NUMBER = 255
    const val PREVIEW_BYTES = 1024
    const val JOIN_REQUEST_BYTES = 512
    const val KEY_BOX_BYTES = 512
    const val ROUTE_BYTES = 524_288
}

internal enum class RideItemKind(val wireName: String, val maxBytes: Int) {
    ROSTER("roster", 16_384),
    INVITE("invite", 1024),
    REGROUP("regroup", 1024),

    // The only kind that each rider has their own of.
    CHECKIN("checkin", 1024),
}

@Serializable
internal enum class RideRole {
    @SerialName("leader") LEADER,
    @SerialName("sweep") SWEEP,
    @SerialName("rider") RIDER,
}

@Serializable
internal enum class RideMemberState {
    @SerialName("pending") PENDING,
    @SerialName("joined") JOINED,
    @SerialName("started") STARTED,
    @SerialName("arrived") ARRIVED,
    @SerialName("left") LEFT,
    @SerialName("removed") REMOVED,
    @SerialName("declined") DECLINED,
}

@Serializable
internal enum class RidePhase {
    @SerialName("lobby") LOBBY,
    @SerialName("riding") RIDING,
}

@Serializable
internal data class RideServerState(
    val state: RidePhase,
    val livePositions: Boolean,
    val key: Int,
    val routeVersion: Int,
    val startedAtMs: Long? = null,
    val expiresAtMs: Long,
    val leaderAwaySinceMs: Long? = null,
)

@Serializable
internal data class RideServerMember(
    val number: Int,
    val role: RideRole,
    val state: RideMemberState,
    val joinedAtMs: Long? = null,
)
