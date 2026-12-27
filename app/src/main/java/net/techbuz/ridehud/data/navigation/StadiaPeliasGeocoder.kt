package net.techbuz.ridehud.data.navigation

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.Geocoder
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.i18n.AppLocales
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

// The message is shown to the rider as is.
class OnlineSearchException(message: String) : IOException(message)

// Stadia Maps Pelias geocoder adapter supporting local debug keys, backend proxy routing, and local Chennai fallback.
class StadiaPeliasGeocoder(
    private val apiKey: String,
    private val endpointBaseUrl: String = DEFAULT_ENDPOINT,
    httpClient: OkHttpClient = OkHttpClient(),
    private val proxyConfig: BackendProxyConfig? = null,
    private val languageProvider: () -> String = { "en" },
    private val context: Context? = null,
) : Geocoder {

    private val httpClient = if (apiKey.isBlank() && proxyConfig?.isConfigured == true) {
        httpClient.newBuilder().followRedirects(false).build()
    } else {
        httpClient
    }

    private fun currentLang(): String = languageProvider().trim().ifEmpty { "en" }

    override suspend fun search(
        query: String,
        focusPoint: GeoPoint?,
    ): Result<List<SearchResult>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext Result.success(emptyList())

        val useDirectDebugKey = apiKey.isNotBlank()
        val activeProxy = proxyConfig?.takeIf { it.isConfigured }
        if (!useDirectDebugKey && activeProxy == null) {
            val matches = LOCAL_CHENNAI_POIS.filter { poi ->
                poi.title.contains(trimmed, ignoreCase = true) ||
                    poi.subtitle.contains(trimmed, ignoreCase = true)
            }
            return@withContext Result.success(matches)
        }

        runCatching {
            val targetBaseUrl = if (useDirectDebugKey) endpointBaseUrl else activeProxy!!.searchEndpoint()
            val urlBuilder = targetBaseUrl.toHttpUrl().newBuilder()
                .addQueryParameter("text", trimmed)
                .addQueryParameter("size", "6")
                .addQueryParameter("lang", currentLang())
            if (useDirectDebugKey) {
                urlBuilder.addQueryParameter("api_key", apiKey)
            } else {
                // Full search reduces "Mysore Palace" to "Mysore"; the Worker still uses it when autocomplete finds nothing.
                urlBuilder.addQueryParameter("mode", "autocomplete")
            }
            if (focusPoint != null) {
                urlBuilder.addQueryParameter("focus.point.lat", focusPoint.latitude.toString())
                urlBuilder.addQueryParameter("focus.point.lon", focusPoint.longitude.toString())
            }
            fetchPlaces(urlBuilder.build(), activeProxy.takeUnless { useDirectDebugKey })
        }
    }

    override suspend fun locate(result: SearchResult): Result<GeoPoint> = withContext(Dispatchers.IO) {
        val proxy = proxyConfig?.takeIf { it.isConfigured }
        if (result.point != null || proxy == null) return@withContext super.locate(result)
        runCatching {
            val url = proxy.placeEndpoint().toHttpUrl().newBuilder()
                .addQueryParameter("id", result.id)
                .addQueryParameter("lang", currentLang())
                .build()
            val message = context?.let(AppLocales::localizedContext)?.getString(R.string.geocode_place_lookup_no_coords)
                ?: "Place lookup returned no coordinates"
            fetchPlaces(url, proxy).firstNotNullOfOrNull { it.point } ?: throw IOException(message)
        }
    }

    private suspend fun fetchPlaces(url: HttpUrl, proxy: BackendProxyConfig?): List<SearchResult> {
        val request = Request.Builder().url(url).get()
        proxy?.authProvider?.getHeaders()?.toHeaderMap()?.forEach { (name, value) -> request.header(name, value) }
        val localized = context?.let(AppLocales::localizedContext)
        return httpClient.newCall(request.build()).execute().use { response ->
            proxy?.recordTrial(response)
            val body = response.body.string()
            if (!response.isSuccessful) {
                riderMessage(localized, body)?.let { throw OnlineSearchException(it) }
                val message = localized?.getString(R.string.geocode_http_failed, response.code)
                    ?: "Pelias geocoding failed with HTTP ${response.code}"
                throw IOException(message)
            }
            parsePeliasGeoJson(body)
        }
    }

    @Serializable
    private data class ProxyError(val error: Detail? = null) {
        @Serializable
        data class Detail(val code: String? = null)
    }

    @Serializable
    private data class PeliasResponse(
        val features: List<PeliasFeature> = emptyList(),
    )

    @Serializable
    private data class PeliasFeature(
        val geometry: PeliasGeometry? = null,
        val properties: PeliasProperties? = null,
    )

    @Serializable
    private data class PeliasGeometry(
        val coordinates: List<Double> = emptyList(),
    )

    @Serializable
    private data class PeliasProperties(
        val id: String? = null,
        val gid: String? = null,
        val name: String? = null,
        val label: String? = null,
        @SerialName("formatted_address_line") val formattedAddressLine: String? = null,
        @SerialName("coarse_location") val coarseLocation: String? = null,
        val locality: String? = null,
        val region: String? = null,
    )

    companion object {
        private const val DEFAULT_ENDPOINT = "https://api.stadiamaps.com/geocoding/v1/search"
        private val json = Json { ignoreUnknownKeys = true }

        private val LOCAL_CHENNAI_POIS = listOf(
            SearchResult("poi-marina", "Marina Beach", "Kamarajar Salai, Chennai (local)", GeoPoint(13.0500, 80.2824)),
            SearchResult("poi-anna-salai", "Anna Salai", "Mount Road, Chennai (local)", GeoPoint(13.0604, 80.2580)),
            SearchResult("poi-central", "Chennai Central", "Park Town, Chennai (local)", GeoPoint(13.0827, 80.2750)),
            SearchResult("poi-guindy", "Guindy National Park", "Guindy, Chennai (local)", GeoPoint(13.0067, 80.2384)),
            SearchResult("poi-besant", "Elliot's Beach", "Besant Nagar, Chennai (local)", GeoPoint(12.9990, 80.2720)),
            SearchResult("poi-tnagar", "T. Nagar", "Usman Road, Chennai (local)", GeoPoint(13.0418, 80.2341)),
        )

        private fun riderMessage(context: Context?, errorBody: String): String? =
            when (runCatching { json.decodeFromString<ProxyError>(errorBody) }.getOrNull()?.error?.code) {
                "TRIAL_QUOTA_EXCEEDED" -> context?.getString(R.string.geocode_trial_quota_exceeded)
                    ?: "You have used all your free online requests for this month."
                "RATE_LIMIT_EXCEEDED" -> context?.getString(R.string.geocode_rate_limit_exceeded)
                    ?: "Too many online requests. Wait a minute and try again."
                else -> null
            }

        fun parsePeliasGeoJson(rawJson: String): List<SearchResult> {
            val parsed = json.decodeFromString<PeliasResponse>(rawJson)
            return parsed.features.mapIndexedNotNull { idx, feature ->
                val props = feature.properties ?: return@mapIndexedNotNull null
                val coords = feature.geometry?.coordinates.orEmpty()
                // Without coordinates only the gid can still lead to the place.
                if (coords.size < 2 && props.gid == null) return@mapIndexedNotNull null
                val title = props.name?.takeIf { it.isNotBlank() }
                    ?: props.label?.takeIf { it.isNotBlank() }
                    ?: props.formattedAddressLine?.takeIf { it.isNotBlank() }
                    ?: return@mapIndexedNotNull null
                val subtitle = props.label?.takeIf { it.isNotBlank() && it != title }
                    ?: props.formattedAddressLine?.takeIf { it.isNotBlank() && it != title }
                    ?: props.coarseLocation?.takeIf { it.isNotBlank() && it != title }
                    ?: listOfNotNull(props.locality, props.region).joinToString(", ")
                SearchResult(
                    id = props.gid ?: props.id ?: "pelias-$idx",
                    title = title,
                    subtitle = subtitle,
                    point = if (coords.size < 2) null else GeoPoint(latitude = coords[1], longitude = coords[0]),
                )
            }
        }
    }
}
