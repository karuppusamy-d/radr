package net.techbuz.ridehud.data.navigation

import okhttp3.Response

// Attestation, bearer, and Play Billing headers sent to the RideHud backend proxy in release builds.
data class BackendProxyAuthHeaders(
    val bearerToken: String? = null,
    val appCheckToken: String? = null,
    val playIntegrityToken: String? = null,
    val playPurchaseToken: String? = null,
    val playProductId: String? = null,
    val playPurchaseType: String? = null,
) {
    override fun toString() = "BackendProxyAuthHeaders(redacted)"

    fun toHeaderMap(): Map<String, String> = buildMap {
        bearerToken?.trim()?.takeIf { it.isNotEmpty() }?.let { put("Authorization", "Bearer $it") }
        appCheckToken?.trim()?.takeIf { it.isNotEmpty() }?.let { put("X-Firebase-AppCheck", it) }
        playIntegrityToken?.trim()?.takeIf { it.isNotEmpty() }?.let { put("X-Play-Integrity-Token", it) }
        playPurchaseToken?.trim()?.takeIf { it.isNotEmpty() }?.let { put("X-Play-Purchase-Token", it) }
        playProductId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("X-Play-Product-Id", it) }
        playPurchaseType?.trim()?.takeIf { it.isNotEmpty() }?.let { put("X-Play-Purchase-Type", it) }
    }
}

fun interface BackendProxyAuthProvider {
    suspend fun getHeaders(): BackendProxyAuthHeaders
}

// Configuration seam allowing Stadia adapters to route via the backend Worker when no local debug key is present.
data class BackendProxyConfig(
    val baseUrl: String,
    val trial: OnlineTrial? = null,
    val authProvider: BackendProxyAuthProvider = BackendProxyAuthProvider { BackendProxyAuthHeaders() },
) {
    val normalizedBaseUrl: String
        get() = baseUrl.trim().trimEnd('/')

    val isConfigured: Boolean
        get() = normalizedBaseUrl.isNotEmpty()

    suspend fun recordTrial(response: Response) {
        trial?.record(response.header("X-RideHud-Quota-Remaining"), response.header("X-RideHud-Quota-Reset"))
    }

    fun routeEndpoint(): String = "$normalizedBaseUrl/v1/route"

    fun searchEndpoint(): String = "$normalizedBaseUrl/v1/search"

    fun placeEndpoint(): String = "$normalizedBaseUrl/v1/place"

    fun catalogEndpoint(): String = "$normalizedBaseUrl/v1/regions/catalog"

    fun regionManifestEndpoint(regionId: String): String = "$normalizedBaseUrl/v1/regions/$regionId/manifest"

    fun regionDownloadUrlsEndpoint(regionId: String): String =
        "$normalizedBaseUrl/v1/regions/$regionId/download-urls"
}
