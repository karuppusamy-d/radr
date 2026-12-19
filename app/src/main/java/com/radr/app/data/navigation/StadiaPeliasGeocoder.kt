package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.Geocoder
import com.radr.app.domain.navigation.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

// Stadia Maps Pelias geocoder adapter with deterministic local Chennai POI fallback when no API key is configured.
class StadiaPeliasGeocoder(
    private val apiKey: String,
    private val endpointBaseUrl: String = DEFAULT_ENDPOINT,
    private val httpClient: OkHttpClient = OkHttpClient(),
) : Geocoder {

    override suspend fun search(
        query: String,
        focusPoint: GeoPoint?,
    ): Result<List<SearchResult>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext Result.success(emptyList())

        if (apiKey.isBlank()) {
            val matches = LOCAL_CHENNAI_POIS.filter { poi ->
                poi.title.contains(trimmed, ignoreCase = true) ||
                    poi.subtitle.contains(trimmed, ignoreCase = true)
            }
            return@withContext Result.success(matches)
        }

        runCatching {
            val urlBuilder = endpointBaseUrl.toHttpUrl().newBuilder()
                .addQueryParameter("text", trimmed)
                .addQueryParameter("size", "6")
                .addQueryParameter("api_key", apiKey)
            if (focusPoint != null) {
                urlBuilder.addQueryParameter("focus.point.lat", focusPoint.latitude.toString())
                urlBuilder.addQueryParameter("focus.point.lon", focusPoint.longitude.toString())
            }
            val request = Request.Builder().url(urlBuilder.build()).get().build()
            httpClient.newCall(request).execute().use { response ->
                val body = response.body.string()
                if (!response.isSuccessful) {
                    throw IOException("Pelias geocoding failed with HTTP ${response.code}")
                }
                parsePeliasGeoJson(body)
            }
        }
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
        val name: String? = null,
        val label: String? = null,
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

        fun parsePeliasGeoJson(rawJson: String): List<SearchResult> {
            val parsed = json.decodeFromString<PeliasResponse>(rawJson)
            return parsed.features.mapIndexedNotNull { idx, feature ->
                val coords = feature.geometry?.coordinates ?: return@mapIndexedNotNull null
                if (coords.size < 2) return@mapIndexedNotNull null
                val props = feature.properties ?: return@mapIndexedNotNull null
                val title = props.name?.takeIf { it.isNotBlank() }
                    ?: props.label?.takeIf { it.isNotBlank() }
                    ?: return@mapIndexedNotNull null
                val subtitle = props.label?.takeIf { it.isNotBlank() && it != title }
                    ?: listOfNotNull(props.locality, props.region).joinToString(", ")
                SearchResult(
                    id = props.id ?: "pelias-$idx",
                    title = title,
                    subtitle = subtitle,
                    point = GeoPoint(latitude = coords[1], longitude = coords[0]),
                )
            }
        }
    }
}
