package com.radr.app.data.entitlement

import com.radr.app.data.navigation.BackendProxyAuthHeaders
import com.radr.app.data.navigation.BackendProxyAuthProvider
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal fun sha256Hex(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).toHexString()

internal fun RadrTier.purchaseType(): String = when (this) {
    RadrTier.PRO_LIFETIME -> "inapp"
    RadrTier.PRO_SUBSCRIPTION -> "subscription"
    RadrTier.FREE -> error("No Free purchase")
}

internal fun Receipt.headers() = BackendProxyAuthHeaders(
    playPurchaseToken = token,
    playProductId = productId,
    playPurchaseType = tier.purchaseType(),
)

@Serializable
internal data class Decision(val subjectHash: String, val tier: RadrTier, val expiresAtEpochSec: Long? = null)

internal fun interface BillingBackend {
    suspend fun verify(subject: String, productId: String, tier: RadrTier, token: String?): Decision
}

internal class WorkerBillingBackend(
    baseUrl: String,
    private val auth: BackendProxyAuthProvider,
    private val currentSubject: () -> String?,
    private val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).build(),
) : BillingBackend {
    private val endpoint = baseUrl.trimEnd('/') + "/v1/entitlement"

    // Installed apps must keep working when the Worker adds a response field.
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun verify(subject: String, productId: String, tier: RadrTier, token: String?): Decision {
        val headers = auth.getHeaders().copy(
            playProductId = productId,
            playPurchaseType = tier.purchaseType(),
            playPurchaseToken = token,
        )
        val request = Request.Builder().url(endpoint).post(ByteArray(0).toRequestBody())
        headers.toHeaderMap().forEach { (name, value) -> request.header(name, value) }
        return withContext(Dispatchers.IO) {
            val post = request.build()
            check(post.url.isHttps && currentSubject() == subject)
            client.newCall(post).execute().use {
                check(it.isSuccessful) { "Play verification unavailable" }
                json.decodeFromString<Decision>(it.body.string())
            }
        }
    }
}
