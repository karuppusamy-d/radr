package net.techbuz.ridehud.data.group

import com.google.crypto.tink.Aead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.aead.XChaCha20Poly1305Key
import com.google.crypto.tink.aead.subtle.XChaCha20Poly1305Aead
import com.google.crypto.tink.hybrid.subtle.HpkeDecrypt
import com.google.crypto.tink.hybrid.subtle.HpkeEncrypt
import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.util.Bytes
import com.google.crypto.tink.util.SecretBytes
import java.security.GeneralSecurityException

// The byte formats are in docs/group-rides-encryption.md. Changing a label or an order here breaks every ride that is running.
private const val LABEL = "group-ride/v1 "

// What a key is for. "position key" is reserved for position records and must not be used for anything else.
internal enum class RideKeyUse(purpose: String) {
    INVITE_KEY("invite key"),
    JOIN_TOKEN("join token"),
    BOX_KEY("box key"),
    ITEM_KEY("item key"),
    ;

    val label = LABEL + purpose
}

internal enum class RidePurpose(purpose: String) {
    PREVIEW("preview"),
    JOIN_REQUEST("join request"),
    ACCEPT_BOX("accept box"),
    CHANGE_BOX("change box"),
    ROSTER("roster"),
    INVITE("invite"),
    REGROUP("regroup"),
    CHECKIN("checkin"),
    ROUTE("route"),
    ;

    val label = LABEL + purpose
}

// Binds a ciphertext to its place, so the server cannot move it to another ride, purpose, key or rider.
internal class RideContext private constructor(val bytes: ByteArray) {
    // For the purposes that have neither a key number nor a member number.
    constructor(rideId: RideId, purpose: RidePurpose) : this(encode(rideId, purpose, 0, 0))

    companion object {
        // Null when a number, which may come from the server, does not fit its byte.
        fun of(rideId: RideId, purpose: RidePurpose, keyNumber: Int, member: Int): RideContext? {
            val numbers = 0..RideServerLimits.MAX_NUMBER
            return if (keyNumber in numbers && member in numbers) RideContext(encode(rideId, purpose, keyNumber, member)) else null
        }

        private fun encode(rideId: RideId, purpose: RidePurpose, keyNumber: Int, member: Int): ByteArray =
            purpose.label.toByteArray(Charsets.US_ASCII) + 0 + rideId.toByteArray() + keyNumber.toByte() + member.toByte()
    }
}

internal object RideCrypto {
    const val AEAD_OVERHEAD = 24 + 16

    fun derive(secret: RideSecret, rideId: RideId, use: RideKeyUse) = RideSecret(
        Hkdf.computeHkdf(
            "HMACSHA256",
            secret.toByteArray(),
            rideId.toByteArray(),
            use.label.toByteArray(Charsets.US_ASCII),
            RideSecret.KEY_BYTES,
        ),
    )

    // Tink picks the 24 random bytes of the nonce, too many for a repeat even when the app restarts.
    fun seal(key: RideSecret, context: RideContext, content: ByteArray): ByteArray = aead(key).encrypt(content, context.bytes)

    fun open(key: RideSecret, context: RideContext, sealed: ByteArray): ByteArray? = orNull {
        aead(key).decrypt(sealed, context.bytes)
    }

    // Null when the public key, which another phone chose, is not usable.
    fun sealTo(publicKey: Bytes, context: RideContext, content: ByteArray): ByteArray? = orNull {
        HpkeEncrypt.create(RiderKeyPair.hpkePublicKey(publicKey)).encrypt(content, context.bytes)
    }

    fun openWith(pair: RiderKeyPair, context: RideContext, sealed: ByteArray): ByteArray? = orNull {
        HpkeDecrypt.create(pair.hpke).decrypt(sealed, context.bytes)
    }

    private fun aead(key: RideSecret): Aead = XChaCha20Poly1305Aead.create(
        XChaCha20Poly1305Key.create(
            SecretBytes.copyFrom(key.toByteArray(), InsecureSecretKeyAccess.get()),
        ),
    )

    private inline fun orNull(block: () -> ByteArray): ByteArray? = try {
        block()
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: RuntimeException) {
        // Some phones' providers answer a bad point or tag with an unchecked exception.
        null
    }
}
