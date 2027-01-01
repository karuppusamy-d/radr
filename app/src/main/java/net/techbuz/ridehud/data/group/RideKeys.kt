package net.techbuz.ridehud.data.group

import kotlinx.serialization.Serializable

// Nonce, HPKE's one-time key, ride key, HPKE's tag, outer tag.
private const val KEY_BOX_BYTES = 24 + 32 + 32 + 16 + 16

// A key box as the server hands it out. It is always one of this phone's own.
internal class RideKeyBox(val key: Int, val box: ByteArray) {
    val hasRightSize: Boolean get() = box.size == KEY_BOX_BYTES
}

// The ride keys a phone holds, without gaps. A rider who joined later holds only those from their first one on.
internal class RideKeys private constructor(val rideId: RideId, val first: Int, private val keys: List<RideSecret>) {
    val newest: Int get() = first + keys.size - 1

    private val positionCiphers = keys.map { lazy { RideCrypto.cipher(RideCrypto.derive(it, rideId, RideKeyUse.POSITION_KEY)) } }

    fun toList(): List<RideSecret> = keys

    override fun equals(other: Any?): Boolean = other is RideKeys && rideId == other.rideId && first == other.first && keys == other.keys

    override fun hashCode(): Int = 31 * rideId.hashCode() + newest

    override fun toString(): String = "RideKeys($first..$newest)"

    // Step 3 of the plan. Null when the rider's public key is not usable; such a request can only be declined.
    fun boxForNewRider(invite: RideInvite, rider: RosterRider): ByteArray? =
        if (invite.rideId == rideId) invite.sealAcceptBox(keys.last(), newest, rider) else null

    // Step 4 of the plan. Null when the key numbers are used up, a public key is not usable or two riders have the same number.
    fun change(staying: List<RosterRider>): RideKeyChange? {
        if (newest >= RideServerLimits.MAX_NUMBER || staying.distinctBy { it.number }.size != staying.size) return null
        val next = RideSecret.randomKey()
        val outer = boxKey()
        val boxes = staying.associate { rider ->
            val context = RideContext.of(rideId, RidePurpose.CHANGE_BOX, newest + 1, rider.number) ?: return null
            val inner = RideCrypto.sealTo(rider.publicKey, context, next.toByteArray()) ?: return null
            rider.number to RideCrypto.seal(outer, context, inner)
        }
        return RideKeyChange(RideKeys(rideId, first, keys + next), boxes)
    }

    private fun openNext(box: RideKeyBox, pair: RiderKeyPair, member: Int): RideKeys? {
        if (!box.hasRightSize) return null
        val context = RideContext.of(rideId, RidePurpose.CHANGE_BOX, box.key, member) ?: return null
        val inner = RideCrypto.open(boxKey(), context, box.box) ?: return null
        val next = RideCrypto.openWith(pair, context, inner)?.let(RideSecret::keyOrNull) ?: return null
        return RideKeys(rideId, first, keys + next)
    }

    private fun boxKey() = RideCrypto.derive(keys.last(), rideId, RideKeyUse.BOX_KEY)

    // Always with the newest key. [member] is the rider's own number for a check-in, and null for what the group shares.
    fun sealItem(kind: RideItemKind, content: ByteArray, member: Int? = null): ByteArray? {
        if (content.size + RideCrypto.AEAD_OVERHEAD > kind.maxBytes) return null
        val context = itemContext(kind, newest, member) ?: return null
        return RideCrypto.seal(itemKey(newest), context, content)
    }

    // For what the group shares. Only the newest key opens it, or the server could bring back the roster from before a removal.
    // A check-in opens only through [CheckIns.receive], which has a rule of its own.
    fun openItem(kind: RideItemKind, key: Int, sealed: ByteArray): ByteArray? =
        if (key == newest) openWithAnyKey(kind, key, sealed, member = null) else null

    private fun openWithAnyKey(kind: RideItemKind, key: Int, sealed: ByteArray, member: Int?): ByteArray? {
        if (sealed.size > kind.maxBytes || key !in first..newest) return null
        val context = itemContext(kind, key, member) ?: return null
        return RideCrypto.open(itemKey(key), context, sealed)
    }

    fun sealRoster(roster: Roster): ByteArray? = roster.encode()?.let { sealItem(RideItemKind.ROSTER, it) }

    fun openRoster(key: Int, sealed: ByteArray): Roster? = openItem(RideItemKind.ROSTER, key, sealed)?.let(Roster::decode)

    fun sealInvite(invite: RideInvite): ByteArray? =
        if (invite.rideId == rideId) InviteContent.encode(invite.secret)?.let { sealItem(RideItemKind.INVITE, it) } else null

    fun openInvite(key: Int, sealed: ByteArray): RideInvite? =
        openItem(RideItemKind.INVITE, key, sealed)?.let(InviteContent::decode)?.let { RideInvite.of(rideId, it) }

    // For [PositionRecord] only. The header has the number of the newest key.
    fun sealPosition(header: ByteArray, content: ByteArray): ByteArray =
        RideCrypto.seal(positionCiphers.last().value, RideContext.ofPosition(rideId, header), content)

    fun openPosition(key: Int, header: ByteArray, sealed: ByteArray): ByteArray? {
        val cipher = positionCiphers.getOrNull(key - first)?.value ?: return null
        return RideCrypto.open(cipher, RideContext.ofPosition(rideId, header), sealed)
    }

    private fun itemKey(number: Int) = RideCrypto.derive(keys[number - first], rideId, RideKeyUse.ITEM_KEY)

    private fun itemContext(kind: RideItemKind, key: Int, member: Int?): RideContext? {
        if ((member != null) != (kind == RideItemKind.CHECKIN)) return null
        val purpose = when (kind) {
            RideItemKind.ROSTER -> RidePurpose.ROSTER
            RideItemKind.INVITE -> RidePurpose.INVITE
            RideItemKind.REGROUP -> RidePurpose.REGROUP
            RideItemKind.CHECKIN -> RidePurpose.CHECKIN
        }
        return RideContext.of(rideId, purpose, key, member ?: 0)
    }

    // The newest check-in of every rider, with the key it came under. Starts empty once per ride and then only grows.
    @Serializable
    class CheckIns private constructor(private val byMember: Map<Int, CheckIn>) {
        constructor() : this(emptyMap())

        @Serializable
        private data class CheckIn(val key: Int, @Serializable(SecretText::class) val content: RideSecret)

        operator fun get(member: Int): RideSecret? = byMember[member]?.content

        fun keyOf(member: Int): Int? = byMember[member]?.key

        // This phone's own, which counts here before the server has it.
        fun withOwn(member: Int, key: Int, content: RideSecret) = CheckIns(byMember + (member to CheckIn(key, content)))

        // The only way to open the check-in of another phone. Null when it does not open, or when this rider has already sent one under a newer key.
        // Otherwise the server could bring back an old one, or a removed rider could write one with the key they still have.
        fun receive(keys: RideKeys, member: Int, key: Int, sealed: ByteArray): CheckIns? {
            val held = byMember[member]
            if (held != null && key < held.key) return null
            val content = keys.openWithAnyKey(RideItemKind.CHECKIN, key, sealed, member) ?: return null
            return CheckIns(byMember + (member to CheckIn(key, RideSecret(content))))
        }

        override fun equals(other: Any?): Boolean = other is CheckIns && byMember == other.byMember

        override fun hashCode(): Int = byMember.keys.hashCode()

        override fun toString(): String = "CheckIns(${byMember.size})"
    }

    companion object {
        // For the leader of a new ride, whose phone makes key 0.
        fun create(rideId: RideId) = RideKeys(rideId, 0, listOf(RideSecret.randomKey()))

        fun of(rideId: RideId, first: Int, keys: List<RideSecret>): RideKeys? {
            if (first !in 0..RideServerLimits.MAX_NUMBER || keys.isEmpty() || first + keys.size - 1 > RideServerLimits.MAX_NUMBER) return null
            return if (keys.all { it.size == RideSecret.KEY_BYTES }) RideKeys(rideId, first, keys) else null
        }

        // Opens the boxes after [held] one by one, up to [current], the key number in the ride state.
        fun open(
            held: RideKeys?,
            boxes: List<RideKeyBox>,
            current: Int,
            invite: RideInvite,
            pair: RiderKeyPair,
            member: Int,
        ): OpenedRideKeys {
            // Two boxes with one number are as good as none, because which one counts would depend on their order.
            fun box(number: Int) = boxes.singleOrNull { it.key == number }

            var keys = held ?: run {
                // The invite opens only the very first box: many people have the link, and it must never replace a key.
                val first = boxes.map { it.key }.filter { it in 0..current }.minOrNull() ?: return OpenedRideKeys(null, current)
                val key = box(first)?.let { invite.openAcceptBox(it, pair, member) } ?: return OpenedRideKeys(null, first)
                RideKeys(invite.rideId, first, listOf(key))
            }
            while (keys.newest < current) {
                val next = keys.newest + 1
                keys = box(next)?.let { keys.openNext(it, pair, member) } ?: return OpenedRideKeys(keys, next)
            }
            return OpenedRideKeys(keys, null)
        }
    }
}

// [missing] is null when the phone has the ride's current key. Otherwise it is the first key it lacks, and it cannot read the group's items.
internal class OpenedRideKeys(val keys: RideKeys?, val missing: Int?)

// What the leader's phone sends to change the key: a box for each rider who stays, and the shared items under the new key.
// The new key itself is not given out. It counts only when the phone's own box comes back, as the server may have taken an earlier attempt.
internal class RideKeyChange(private val keys: RideKeys, val boxes: Map<Int, ByteArray>) {
    val key: Int get() = keys.newest

    fun sealRoster(roster: Roster): ByteArray? = keys.sealRoster(roster)

    fun sealInvite(invite: RideInvite): ByteArray? = keys.sealInvite(invite)

    fun sealRegroup(content: ByteArray): ByteArray? = keys.sealItem(RideItemKind.REGROUP, content)
}
