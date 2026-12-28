package net.techbuz.ridehud.data.group

// A key box as the server hands it out. It is always one of this phone's own.
internal class RideKeyBox(val key: Int, val box: ByteArray)

// The ride keys a phone holds, without gaps. A rider who joined later holds only those from their first one on.
internal class RideKeys private constructor(val rideId: RideId, val first: Int, private val keys: List<RideSecret>) {
    val newest: Int get() = first + keys.size - 1

    fun toList(): List<RideSecret> = keys

    // Step 3 of the plan. Null when the rider's public key is not usable; such a request can only be declined.
    fun boxForNewRider(invite: RideInvite, rider: RosterRider): ByteArray? {
        val context = RideContext.of(rideId, RidePurpose.ACCEPT_BOX, newest, rider.number) ?: return null
        return RideCrypto.sealTo(rider.publicKey, context, keys.last().toByteArray())?.let { invite.seal(context, it) }
    }

    // Step 4 of the plan. Null when the key numbers are used up or a public key is not usable.
    fun change(staying: List<RosterRider>): RideKeyChange? {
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
        if (box.key != newest + 1) return null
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

    // A shared item under an older key is refused, or the server could bring back the roster from before a removal.
    // Check-ins keep their old key until their rider is online again.
    fun openItem(kind: RideItemKind, key: Int, sealed: ByteArray, member: Int? = null): ByteArray? {
        if (sealed.size > kind.maxBytes || key !in first..newest) return null
        if (kind != RideItemKind.CHECKIN && key != newest) return null
        val context = itemContext(kind, key, member) ?: return null
        return RideCrypto.open(itemKey(key), context, sealed)
    }

    fun sealRoster(roster: Roster): ByteArray? = roster.encode()?.let { sealItem(RideItemKind.ROSTER, it) }

    fun openRoster(key: Int, sealed: ByteArray): Roster? = openItem(RideItemKind.ROSTER, key, sealed)?.let(Roster::decode)

    fun sealInvite(invite: RideInvite): ByteArray? = sealItem(RideItemKind.INVITE, InviteContent.encode(invite.secret))

    fun openInvite(key: Int, sealed: ByteArray): RideInvite? =
        openItem(RideItemKind.INVITE, key, sealed)?.let(InviteContent::decode)?.let { RideInvite(rideId, it) }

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

    companion object {
        // For the leader of a new ride, whose phone makes key 0.
        fun create(rideId: RideId) = RideKeys(rideId, 0, listOf(RideSecret.randomKey()))

        fun of(rideId: RideId, first: Int, keys: List<RideSecret>): RideKeys? {
            if (first !in 0..RideServerLimits.MAX_NUMBER || keys.isEmpty() || first + keys.size - 1 > RideServerLimits.MAX_NUMBER) return null
            return if (keys.all { it.size == RideSecret.KEY_BYTES }) RideKeys(rideId, first, keys) else null
        }

        // Opens every box after [held], oldest first, and stops at the first one that is missing or does not open.
        fun open(held: RideKeys?, boxes: List<RideKeyBox>, invite: RideInvite, pair: RiderKeyPair, member: Int): OpenedRideKeys {
            var keys = held
            for (box in boxes.sortedBy { it.key }) {
                val known = keys
                if (known != null && box.key <= known.newest) continue
                // The invite opens only the very first box: many people have the link, and it must never replace a key.
                val next = if (known == null) openFirst(box, invite, pair, member) else known.openNext(box, pair, member)
                keys = next ?: return OpenedRideKeys(known, refused = box.key)
            }
            return OpenedRideKeys(keys, refused = null)
        }

        private fun openFirst(box: RideKeyBox, invite: RideInvite, pair: RiderKeyPair, member: Int): RideKeys? {
            val context = RideContext.of(invite.rideId, RidePurpose.ACCEPT_BOX, box.key, member) ?: return null
            val inner = invite.open(context, box.box) ?: return null
            val key = RideCrypto.openWith(pair, context, inner)?.let(RideSecret::keyOrNull) ?: return null
            return RideKeys(invite.rideId, box.key, listOf(key))
        }
    }
}

// [refused] is the number of the box that did not open. Everything before it is in [keys].
internal class OpenedRideKeys(val keys: RideKeys?, val refused: Int?)

// [keys] are for sealing the items that go with the boxes.
// The leader's phone keeps its old keys until its own box comes back, because the server may have taken an earlier attempt.
internal class RideKeyChange(val keys: RideKeys, val boxes: Map<Int, ByteArray>)
