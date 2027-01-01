package net.techbuz.ridehud.data.group

import java.security.MessageDigest

private const val LINK_VERSION = '1'
private val NEWER_LINK_VERSIONS = '2'..'9'

// The secret from the link, and what follows from it. A new link for the same ride is a new instance.
internal class RideInvite private constructor(val rideId: RideId, val secret: RideSecret) {
    private val key = RideCrypto.derive(secret, rideId, RideKeyUse.INVITE_KEY)

    val joinToken: RideSecret = RideCrypto.derive(secret, rideId, RideKeyUse.JOIN_TOKEN)

    // The server gets only this until someone uses the link.
    val joinTokenHash: ByteArray get() = MessageDigest.getInstance("SHA-256").digest(joinToken.toByteArray())

    // Whoever has this text can ask to join, so it must not be logged.
    fun link(host: String): String = "https://$host/j/$LINK_VERSION${rideId.text}#${Base64Url.encode(secret.toByteArray())}"

    fun sealPreview(preview: RidePreview): ByteArray? =
        preview.encode()?.let { RideCrypto.seal(key, RideContext(rideId, RidePurpose.PREVIEW), it) }

    fun openPreview(sealed: ByteArray): RidePreview? {
        if (sealed.size > RideServerLimits.PREVIEW_BYTES) return null
        return RideCrypto.open(key, RideContext(rideId, RidePurpose.PREVIEW), sealed)?.let(RidePreview::decode)
    }

    // The member number is not known yet, so it is not bound here. The key box and the roster bind it.
    fun sealJoinRequest(request: JoinRequest): ByteArray? =
        request.encode()?.let { RideCrypto.seal(key, RideContext(rideId, RidePurpose.JOIN_REQUEST), it) }

    fun openJoinRequest(sealed: ByteArray): JoinRequest? {
        if (sealed.size > RideServerLimits.JOIN_REQUEST_BYTES) return null
        return RideCrypto.open(key, RideContext(rideId, RidePurpose.JOIN_REQUEST), sealed)?.let(JoinRequest::decode)
    }

    // Both layers of the box that lets a rider in. [RideKeys] decides when to use these two.
    fun sealAcceptBox(rideKey: RideSecret, keyNumber: Int, rider: RosterRider): ByteArray? {
        val context = RideContext.of(rideId, RidePurpose.ACCEPT_BOX, keyNumber, rider.number) ?: return null
        return RideCrypto.sealTo(rider.publicKey, context, rideKey.toByteArray())?.let { RideCrypto.seal(key, context, it) }
    }

    fun openAcceptBox(box: RideKeyBox, pair: RiderKeyPair, member: Int): RideSecret? {
        if (!box.hasRightSize) return null
        val context = RideContext.of(rideId, RidePurpose.ACCEPT_BOX, box.key, member) ?: return null
        val inner = RideCrypto.open(key, context, box.box) ?: return null
        return RideCrypto.openWith(pair, context, inner)?.let(RideSecret::keyOrNull)
    }

    companion object {
        // Printed QR codes hold it, so it must stay in use.
        const val HOST = "ridehud.techbuz.net"

        fun create(rideId: RideId) = RideInvite(rideId, RideSecret.randomKey())

        // Null when the secret is not 32 bytes long.
        fun of(rideId: RideId, secret: RideSecret): RideInvite? =
            if (secret.size == RideSecret.KEY_BYTES) RideInvite(rideId, secret) else null

        fun parse(link: String, host: String): InviteLink {
            val origin = "https://$host"
            if (!link.startsWith(origin, ignoreCase = true) || !link.startsWith("/j/", origin.length)) return InviteLink.Invalid
            val rest = link.substring(origin.length + 3)
            val version = rest.firstOrNull() ?: return InviteLink.Invalid
            if (version in NEWER_LINK_VERSIONS) return InviteLink.NewerVersion
            val parts = rest.drop(1).split('#')
            if (version != LINK_VERSION || parts.size != 2) return InviteLink.Invalid
            val rideId = RideId.parse(parts[0]) ?: return InviteLink.Invalid
            val secret = Base64Url.decode(parts[1])?.let(::RideSecret) ?: return InviteLink.Invalid
            return of(rideId, secret)?.let(InviteLink::Valid) ?: InviteLink.Invalid
        }
    }
}

internal sealed interface InviteLink {
    class Valid(val invite: RideInvite) : InviteLink

    // The app shows "Update RideHud to join".
    data object NewerVersion : InviteLink

    data object Invalid : InviteLink
}
