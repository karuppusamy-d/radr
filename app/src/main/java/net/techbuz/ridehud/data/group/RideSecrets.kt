package net.techbuz.ridehud.data.group

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.hybrid.HpkeParameters
import com.google.crypto.tink.hybrid.HpkePrivateKey
import com.google.crypto.tink.hybrid.HpkePublicKey
import com.google.crypto.tink.subtle.Random
import com.google.crypto.tink.subtle.X25519
import com.google.crypto.tink.util.Bytes
import com.google.crypto.tink.util.SecretBytes
import java.security.GeneralSecurityException
import java.security.MessageDigest
import kotlin.io.encoding.Base64

// Bytes nobody may see in a log or an exception. Comparing two takes the same time wherever they differ.
internal class RideSecret(bytes: ByteArray) {
    private val bytes = bytes.copyOf()

    val size: Int get() = bytes.size

    fun toByteArray(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean = other is RideSecret && MessageDigest.isEqual(bytes, other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = "RideSecret"

    companion object {
        const val KEY_BYTES = 32

        fun randomKey() = RideSecret(Random.randBytes(KEY_BYTES))

        fun keyOrNull(bytes: ByteArray): RideSecret? = if (bytes.size == KEY_BYTES) RideSecret(bytes) else null
    }
}

// Not secret, but logs must never say which ride a phone is in.
internal class RideId private constructor(private val bytes: Bytes) {
    val text: String get() = Base64Url.encode(bytes.toByteArray())

    fun toByteArray(): ByteArray = bytes.toByteArray()

    override fun equals(other: Any?): Boolean = other is RideId && bytes == other.bytes

    override fun hashCode(): Int = bytes.hashCode()

    override fun toString(): String = "RideId"

    companion object {
        fun random() = RideId(Bytes.copyFrom(Random.randBytes(RideServerLimits.RIDE_ID_BYTES)))

        fun of(bytes: ByteArray): RideId? =
            if (bytes.size == RideServerLimits.RIDE_ID_BYTES) RideId(Bytes.copyFrom(bytes)) else null

        fun parse(text: String): RideId? = Base64Url.decode(text)?.let(::of)
    }
}

// One per ride and phone. The public half goes into the join request and the roster.
internal class RiderKeyPair private constructor(val hpke: HpkePrivateKey) {
    val publicKey: Bytes get() = hpke.publicKey.publicKeyBytes

    val secret: RideSecret get() = RideSecret(hpke.privateKeyBytes.toByteArray(InsecureSecretKeyAccess.get()))

    override fun equals(other: Any?): Boolean = other is RiderKeyPair && secret == other.secret

    override fun hashCode(): Int = publicKey.hashCode()

    override fun toString(): String = "RiderKeyPair"

    companion object {
        // Raw output: Tink's 5-byte prefix would tie the format to one library.
        private val parameters = HpkeParameters.builder()
            .setKemId(HpkeParameters.KemId.DHKEM_X25519_HKDF_SHA256)
            .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
            .setAeadId(HpkeParameters.AeadId.AES_256_GCM)
            .setVariant(HpkeParameters.Variant.NO_PREFIX)
            .build()

        fun generate(): RiderKeyPair = checkNotNull(of(RideSecret(X25519.generatePrivateKey())))

        fun of(secret: RideSecret): RiderKeyPair? = try {
            val privateKey = secret.toByteArray()
            val publicKey = hpkePublicKey(Bytes.copyFrom(X25519.publicFromPrivate(privateKey)))
            RiderKeyPair(
                HpkePrivateKey.create(
                    publicKey,
                    SecretBytes.copyFrom(privateKey, InsecureSecretKeyAccess.get()),
                ),
            )
        } catch (_: GeneralSecurityException) {
            null
        }

        fun hpkePublicKey(bytes: Bytes): HpkePublicKey = HpkePublicKey.create(parameters, bytes, null)
    }
}

internal object Base64Url {
    private val codec = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    fun encode(bytes: ByteArray): String = codec.encode(bytes)

    // Null for padding, foreign characters and unused bits that are not zero, so every value has exactly one text.
    fun decode(text: String): ByteArray? = try {
        codec.decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }
}
