package net.techbuz.ridehud.data.entitlement

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.navigation.BackendProxyAuthHeaders
import net.techbuz.ridehud.data.navigation.BackendProxyAuthProvider
import net.techbuz.ridehud.i18n.AppLocales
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

internal fun RideHudTier.purchaseType(): String = when (this) {
    RideHudTier.PRO_LIFETIME -> "inapp"
    RideHudTier.PRO_SUBSCRIPTION -> "subscription"
    RideHudTier.FREE -> error("No Free purchase")
}

internal fun Receipt.headers() = BackendProxyAuthHeaders(
    playPurchaseToken = token,
    playProductId = productId,
    playPurchaseType = tier.purchaseType(),
)

@Serializable
internal data class Decision(val subjectHash: String, val tier: RideHudTier, val expiresAtEpochSec: Long? = null)

internal interface BillingBackend {
    suspend fun verify(subject: String, productId: String, tier: RideHudTier, token: String?): Decision

    // The plan this account has without a purchase.
    suspend fun plan(subject: String): Decision
}

internal class WorkerBillingBackend(
    baseUrl: String,
    private val auth: BackendProxyAuthProvider,
    private val currentSubject: () -> String?,
    private val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).build(),
    private val context: Context? = null,
) : BillingBackend {
    private val endpoint = baseUrl.trimEnd('/') + "/v1/entitlement"

    // Installed apps must keep working when the Worker adds a response field.
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun verify(subject: String, productId: String, tier: RideHudTier, token: String?): Decision {
        return ask(subject, playProductId = productId, playPurchaseType = tier.purchaseType(), playPurchaseToken = token)
    }

    override suspend fun plan(subject: String): Decision = ask(subject)

    private suspend fun ask(
        subject: String,
        playProductId: String? = null,
        playPurchaseType: String? = null,
        playPurchaseToken: String? = null,
    ): Decision {
        val headers = auth.getHeaders().copy(
            playProductId = playProductId,
            playPurchaseType = playPurchaseType,
            playPurchaseToken = playPurchaseToken,
        )
        val request = Request.Builder().url(endpoint).post(ByteArray(0).toRequestBody())
        headers.toHeaderMap().forEach { (name, value) -> request.header(name, value) }
        return withContext(Dispatchers.IO) {
            val post = request.build()
            check(post.url.isHttps && currentSubject() == subject)
            client.newCall(post).execute().use {
                check(it.isSuccessful) {
                    context?.let(AppLocales::localizedContext)?.getString(R.string.billing_verification_unavailable)
                        ?: "Google Play verification unavailable"
                }
                json.decodeFromString<Decision>(it.body.string())
            }
        }
    }
}
