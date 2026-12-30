package net.techbuz.ridehud.data.group

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

// A command as it was sent, kept until the server has answered: a repeat must have the same bytes, also after the app was killed.
@Serializable
internal data class RideCommand(
    val kind: Kind,
    // Below the ride's own address.
    val path: String,
    // Null for the route, which is stored as [GroupRide.route].
    val body: String? = null,
    // What becomes true on this phone once the server has taken it.
    val member: Int? = null,
    val key: Int? = null,
    @Serializable(RosterText::class) val roster: Roster? = null,
    @Serializable(SecretText::class) val inviteSecret: RideSecret? = null,
    val state: RideMemberState? = null,
    @Serializable(SecretText::class) val content: RideSecret? = null,
) {
    // Reports of this rider. Nothing else depends on them, and they may have to wait.
    val isReport: Boolean get() = kind == Kind.OWN_STATE || kind == Kind.CHECK_IN

    enum class Kind { CREATE, JOIN, ACCEPT, REMOVE, NEW_LINK, ROSTER, INVITE, ROUTE, REGROUP, OWN_STATE, CHECK_IN }

    override fun toString(): String = "RideCommand($kind)"

    companion object {
        const val OWN_STATE = "me"

        fun create(invite: RideInvite, preview: ByteArray, hasLivePositions: Boolean = false) = RideCommand(
            Kind.CREATE, "",
            json {
                put("id", invite.rideId.text)
                put("joinTokenHash", invite.joinTokenHash)
                put("preview", preview)
                if (hasLivePositions) put("livePositions", true)
            },
        )

        fun join(request: ByteArray) = RideCommand(Kind.JOIN, "join", json { put("request", request) })

        fun accept(member: Int, key: Int, box: ByteArray, roster: Roster, sealedRoster: ByteArray) = RideCommand(
            Kind.ACCEPT, "members/$member",
            json {
                put("action", "accept")
                put("key", key)
                put("box", box)
                putJsonObject("items") { put(RideItemKind.ROSTER.wireName, sealedRoster) }
            },
            member = member, key = key, roster = roster,
        )

        fun remove(member: Int, change: RideKeyChange, roster: Roster, items: Map<RideItemKind, ByteArray>) = RideCommand(
            Kind.REMOVE, "members/$member",
            json {
                put("action", "remove")
                put("key", change.key)
                putJsonArray("boxes") {
                    change.boxes.forEach { (number, box) ->
                        addJsonObject {
                            put("member", number)
                            put("box", box)
                        }
                    }
                }
                putJsonObject("items") { items.forEach { (kind, sealed) -> put(kind.wireName, sealed) } }
            },
            member = member, key = change.key, roster = roster,
        )

        fun newLink(invite: RideInvite, preview: ByteArray) = RideCommand(
            Kind.NEW_LINK, "invite",
            json {
                put("joinTokenHash", invite.joinTokenHash)
                put("preview", preview)
            },
            inviteSecret = invite.secret,
        )

        fun roster(key: Int, sealed: ByteArray) = RideCommand(Kind.ROSTER, "items/${RideItemKind.ROSTER.wireName}", item(key, sealed), key = key)

        fun invite(key: Int, sealed: ByteArray) = RideCommand(Kind.INVITE, "items/${RideItemKind.INVITE.wireName}", item(key, sealed), key = key)

        fun regroup(key: Int, sealed: ByteArray, content: RideSecret) =
            RideCommand(Kind.REGROUP, "items/${RideItemKind.REGROUP.wireName}", item(key, sealed), key = key, content = content)

        fun checkIn(key: Int, sealed: ByteArray) = RideCommand(Kind.CHECK_IN, "items/${RideItemKind.CHECKIN.wireName}", item(key, sealed), key = key)

        val route = RideCommand(Kind.ROUTE, "route")

        fun ownState(number: Int, state: RideMemberState) = RideCommand(
            Kind.OWN_STATE, OWN_STATE,
            json {
                put("number", number)
                put("state", if (state == RideMemberState.ARRIVED) "arrived" else "started")
            },
            state = state,
        )

        // Not a command, because the phone forgets the ride first. Without an answer to the request to join there is no number yet.
        fun leaving(number: Int?, request: RideSecret? = null): String = json {
            if (number != null) put("number", number) else request?.let { put("request", it.toByteArray()) }
        }

        private fun item(key: Int, sealed: ByteArray) = json {
            put("key", key)
            put("data", sealed)
        }

        private fun json(build: JsonObjectBuilder.() -> Unit): String = buildJsonObject(build).toString()

        private fun JsonObjectBuilder.put(name: String, bytes: ByteArray) = put(name, Base64Url.encode(bytes))
    }
}

// What the server still has to hear about a ride this phone has already forgotten.
// It holds no secret and is not encrypted, so that a broken Keystore cannot keep a rider in a ride they left.
@Serializable
internal data class RideErrand(
    val kind: Kind,
    @Serializable(RideIdText::class) val rideId: RideId,
    val account: String,
    val since: RideClock,
    // Names the place on this phone. The account may have another one by the time it is sent.
    val body: String = "",
) {
    enum class Kind { ARRIVED, LEAVE }

    override fun toString(): String = "RideErrand($kind)"
}
