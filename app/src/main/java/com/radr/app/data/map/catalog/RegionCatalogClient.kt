package com.radr.app.data.map.catalog

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException

// Seam for Milestone 5 backend proxy auth headers (App Check, Play Integrity, Play receipt tokens).
fun interface RegionAuthHeadersProvider {
    suspend fun headers(): Map<String, String>
}

class RegionCatalogHttpException(
    val statusCode: Int,
    message: String,
) : IOException(message)

class RegionQuotaExceededException(message: String) : IOException(message)

class ProMonthlyUpdatesRequiredException(message: String) : IOException(message)

class RegionBackendUnconfiguredException(message: String) : IllegalStateException(message)

interface RegionCatalogClient {
    val isRemoteConfigured: Boolean

    suspend fun fetchCatalog(): Result<RegionCatalog>

    suspend fun fetchManifest(regionId: String): Result<RegionPackManifest>

    suspend fun requestDownloadGrant(
        regionId: String,
        fileNames: List<String>,
        channel: UpdateCadence? = null,
    ): Result<RegionDownloadGrant>
}

// Talks to the Milestone 5 backend proxy for region catalog metadata and short-lived presigned R2 URLs.
class HttpRegionCatalogClient(
    baseUrl: String,
    private val httpClient: OkHttpClient = OkHttpClient(),
    private val authHeaders: RegionAuthHeadersProvider = RegionAuthHeadersProvider { emptyMap() },
) : RegionCatalogClient {

    private val normalizedBaseUrl: String = baseUrl.trim().trimEnd('/')

    override val isRemoteConfigured: Boolean
        get() = normalizedBaseUrl.isNotEmpty()

    override suspend fun fetchCatalog(): Result<RegionCatalog> = withContext(Dispatchers.IO) {
        if (!isRemoteConfigured) {
            return@withContext Result.failure(RegionBackendUnconfiguredException(UNCONFIGURED_MESSAGE))
        }
        runCatching {
            val body = executeGet("$normalizedBaseUrl/v1/regions/catalog")
            RegionCatalogJson.decodeCatalog(body).getOrThrow()
        }
    }

    override suspend fun fetchManifest(regionId: String): Result<RegionPackManifest> = withContext(Dispatchers.IO) {
        if (!isRemoteConfigured) {
            return@withContext Result.failure(RegionBackendUnconfiguredException(UNCONFIGURED_MESSAGE))
        }
        runCatching {
            val body = executeGet("$normalizedBaseUrl/v1/regions/$regionId/manifest")
            RegionCatalogJson.decodeManifest(body).getOrThrow()
        }
    }

    override suspend fun requestDownloadGrant(
        regionId: String,
        fileNames: List<String>,
        channel: UpdateCadence?,
    ): Result<RegionDownloadGrant> = withContext(Dispatchers.IO) {
        if (!isRemoteConfigured) {
            return@withContext Result.failure(RegionBackendUnconfiguredException(UNCONFIGURED_MESSAGE))
        }
        runCatching {
            val payload = RegionCatalogJson.encodeDownloadUrlsRequest(
                DownloadUrlsRequest(files = fileNames, channel = channel?.wireValue),
            )
            val requestBuilder = Request.Builder()
                .url("$normalizedBaseUrl/v1/regions/$regionId/download-urls")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            applyHeaders(requestBuilder)
            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                val body = response.body.string()
                if (!response.isSuccessful) {
                    throw mapHttpError(response.code, body)
                }
                RegionCatalogJson.decodeDownloadGrant(body).getOrThrow()
            }
        }
    }

    private suspend fun executeGet(url: String): String {
        val requestBuilder = Request.Builder().url(url).get()
        applyHeaders(requestBuilder)
        httpClient.newCall(requestBuilder.build()).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                throw mapHttpError(response.code, body)
            }
            return body
        }
    }

    private suspend fun applyHeaders(builder: Request.Builder) {
        authHeaders.headers().forEach { (key, value) ->
            if (key.isNotBlank() && value.isNotBlank()) {
                builder.header(key, value)
            }
        }
    }

    private fun mapHttpError(code: Int, body: String): IOException {
        if (code == 403 && body.contains(ERROR_PRO_MONTHLY_UPDATES, ignoreCase = true)) {
            return ProMonthlyUpdatesRequiredException("Monthly map updates require Radr Pro (HTTP $code)")
        }
        if (code == 429 || (code == 403 && (body.contains(ERROR_REGION_QUOTA, ignoreCase = true) || body.contains("quota", ignoreCase = true)))) {
            return RegionQuotaExceededException("Region download quota reached on server (HTTP $code)")
        }
        return RegionCatalogHttpException(code, "Region catalog request failed with HTTP $code")
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val ERROR_REGION_QUOTA = "REGION_QUOTA_EXCEEDED"
        const val ERROR_PRO_MONTHLY_UPDATES = "PRO_REQUIRED_FOR_MONTHLY_UPDATES"
        const val UNCONFIGURED_MESSAGE = "Region download server is not configured in this build. You can still import .pmtiles manually."
    }
}

// Serves remote catalog with on-disk cache fallback and bundled regional catalog when offline or unconfigured.
class CachingRegionCatalogClient(
    private val remote: RegionCatalogClient?,
    private val cacheFile: File,
    private val fallbackCatalog: RegionCatalog = BundledRegionCatalog.catalog,
) : RegionCatalogClient {

    override val isRemoteConfigured: Boolean
        get() = remote?.isRemoteConfigured == true

    override suspend fun fetchCatalog(): Result<RegionCatalog> = withContext(Dispatchers.IO) {
        if (remote != null && remote.isRemoteConfigured) {
            val remoteResult = remote.fetchCatalog()
            if (remoteResult.isSuccess) {
                val catalog = remoteResult.getOrThrow()
                saveCache(catalog)
                return@withContext Result.success(catalog)
            }
        }
        val cached = readCache()
        Result.success(cached ?: fallbackCatalog)
    }

    override suspend fun fetchManifest(regionId: String): Result<RegionPackManifest> = withContext(Dispatchers.IO) {
        if (remote != null && remote.isRemoteConfigured) {
            val remoteResult = remote.fetchManifest(regionId)
            if (remoteResult.isSuccess) return@withContext remoteResult
        }
        val entry = (readCache() ?: fallbackCatalog).regions.firstOrNull { it.regionId == regionId }
            ?: return@withContext Result.failure(NoSuchElementException("Region $regionId not found in catalog"))
        val inline = entry.toInlineManifestOrNull()
            ?: return@withContext Result.failure(IOException("Manifest for $regionId requires network connection"))
        Result.success(inline)
    }

    override suspend fun requestDownloadGrant(
        regionId: String,
        fileNames: List<String>,
        channel: UpdateCadence?,
    ): Result<RegionDownloadGrant> {
        val activeRemote = remote?.takeIf { it.isRemoteConfigured }
            ?: return Result.failure(RegionBackendUnconfiguredException(HttpRegionCatalogClient.UNCONFIGURED_MESSAGE))
        return activeRemote.requestDownloadGrant(regionId, fileNames, channel)
    }

    private fun readCache(): RegionCatalog? {
        if (!cacheFile.isFile) return null
        return runCatching {
            RegionCatalogJson.decodeCatalog(cacheFile.readText(Charsets.UTF_8)).getOrThrow()
        }.getOrNull()
    }

    private fun saveCache(catalog: RegionCatalog) {
        try {
            cacheFile.parentFile?.mkdirs()
            val part = File(cacheFile.parentFile, "${cacheFile.name}.part")
            part.writeText(RegionCatalogJson.encodeCatalog(catalog), Charsets.UTF_8)
            if (cacheFile.exists()) cacheFile.delete()
            part.renameTo(cacheFile)
        } catch (_: IOException) {
            // Cache write failure is non-fatal; callers still receive the freshly fetched catalog.
        }
    }
}

// Offline-safe preview catalog matching M2 launch regions in tools/region-builder/config/regions.json plus international previews.
object BundledRegionCatalog {
    private const val PLACEHOLDER_HASH = "0000000000000000000000000000000000000000000000000000000000000000"
    private const val DEFAULT_BUILD_ID = "20261220T000000Z"
    private const val DEFAULT_BUILD_DATE = "2026-12-20T00:00:00Z"
    private const val DEFAULT_OSM_TIMESTAMP = "2026-12-20T00:00:00Z"

    val catalog: RegionCatalog = RegionCatalog(
        schemaVersion = RegionPackManifest.SUPPORTED_SCHEMA_VERSION,
        generatedAt = DEFAULT_BUILD_DATE,
        regions = listOf(
            sampleRegion(
                id = "in-tamil-nadu",
                displayName = "Tamil Nadu",
                countryCode = "IN",
                countryName = "India",
                subdivisionCodes = listOf("IN-TN"),
                bbox = RegionBbox(76.23, 8.07, 80.35, 13.56),
                mapMb = 185L,
                valhallaMb = 62L,
                placesMb = 18L,
            ),
            sampleRegion(
                id = "in-kerala",
                displayName = "Kerala",
                countryCode = "IN",
                countryName = "India",
                subdivisionCodes = listOf("IN-KL"),
                bbox = RegionBbox(74.86, 8.29, 77.42, 12.79),
                mapMb = 148L,
                valhallaMb = 48L,
                placesMb = 14L,
            ),
            sampleRegion(
                id = "in-karnataka",
                displayName = "Karnataka",
                countryCode = "IN",
                countryName = "India",
                subdivisionCodes = listOf("IN-KA"),
                bbox = RegionBbox(74.05, 11.59, 78.59, 18.45),
                mapMb = 210L,
                valhallaMb = 74L,
                placesMb = 21L,
            ),
            sampleRegion(
                id = "in-andhra-pradesh",
                displayName = "Andhra Pradesh",
                countryCode = "IN",
                countryName = "India",
                subdivisionCodes = listOf("IN-AP"),
                bbox = RegionBbox(76.76, 12.62, 84.76, 19.16),
                mapMb = 195L,
                valhallaMb = 66L,
                placesMb = 19L,
            ),
            sampleRegion(
                id = "in-telangana",
                displayName = "Telangana",
                countryCode = "IN",
                countryName = "India",
                subdivisionCodes = listOf("IN-TS"),
                bbox = RegionBbox(77.24, 15.83, 81.32, 19.92),
                mapMb = 160L,
                valhallaMb = 54L,
                placesMb = 16L,
            ),
            sampleRegion(
                id = "in-goa",
                displayName = "Goa",
                countryCode = "IN",
                countryName = "India",
                subdivisionCodes = listOf("IN-GA"),
                bbox = RegionBbox(73.68, 14.89, 74.34, 15.80),
                mapMb = 38L,
                valhallaMb = 14L,
                placesMb = 4L,
            ),
            sampleRegion(
                id = "in-puducherry",
                displayName = "Puducherry",
                countryCode = "IN",
                countryName = "India",
                subdivisionCodes = listOf("IN-PY"),
                bbox = RegionBbox(75.50, 10.82, 82.26, 16.76),
                mapMb = 24L,
                valhallaMb = 9L,
                placesMb = 3L,
            ),
            sampleRegion(
                id = "de-berlin",
                displayName = "Berlin",
                countryCode = "DE",
                countryName = "Germany",
                subdivisionCodes = listOf("DE-BE"),
                bbox = RegionBbox(13.09, 52.34, 13.76, 52.68),
                mapMb = 92L,
                valhallaMb = 32L,
                placesMb = 11L,
            ),
            sampleRegion(
                id = "de-bavaria",
                displayName = "Bavaria",
                countryCode = "DE",
                countryName = "Germany",
                subdivisionCodes = listOf("DE-BY"),
                bbox = RegionBbox(8.98, 47.27, 13.84, 50.56),
                mapMb = 240L,
                valhallaMb = 88L,
                placesMb = 24L,
            ),
            sampleRegion(
                id = "gb-greater-london",
                displayName = "Greater London",
                countryCode = "GB",
                countryName = "United Kingdom",
                subdivisionCodes = emptyList(),
                bbox = RegionBbox(-0.51, 51.28, 0.33, 51.69),
                mapMb = 115L,
                valhallaMb = 40L,
                placesMb = 15L,
            ),
            sampleRegion(
                id = "us-california",
                displayName = "California",
                countryCode = "US",
                countryName = "United States",
                subdivisionCodes = listOf("US-CA"),
                bbox = RegionBbox(-124.48, 32.53, -114.13, 42.01),
                mapMb = 310L,
                valhallaMb = 112L,
                placesMb = 34L,
            ),
            sampleRegion(
                id = "us-delaware",
                displayName = "Delaware",
                countryCode = "US",
                countryName = "United States",
                subdivisionCodes = listOf("US-DE"),
                bbox = RegionBbox(-75.79, 38.45, -75.05, 39.84),
                mapMb = 44L,
                valhallaMb = 16L,
                placesMb = 5L,
            ),
        ),
    )

    private fun sampleRegion(
        id: String,
        displayName: String,
        countryCode: String,
        countryName: String,
        subdivisionCodes: List<String>,
        bbox: RegionBbox,
        mapMb: Long,
        valhallaMb: Long,
        placesMb: Long,
    ): RegionCatalogEntry {
        val mib = 1_048_576L
        val files = listOf(
            RegionPackFile(
                filename = RegionPackManifest.FILE_MAP_PMTILES,
                role = RegionPackFile.ROLE_MAP,
                sha256 = PLACEHOLDER_HASH,
                compressedBytes = mapMb * mib,
                uncompressedBytes = mapMb * mib,
                compression = RegionPackFile.COMPRESSION_NONE,
            ),
            RegionPackFile(
                filename = RegionPackManifest.FILE_VALHALLA_TILES,
                role = RegionPackFile.ROLE_ROUTING,
                sha256 = PLACEHOLDER_HASH,
                uncompressedSha256 = PLACEHOLDER_HASH,
                compressedBytes = valhallaMb * mib,
                uncompressedBytes = (valhallaMb * 22L / 10L) * mib,
                compression = RegionPackFile.COMPRESSION_ZSTD,
            ),
            RegionPackFile(
                filename = RegionPackManifest.FILE_PLACES_SQLITE,
                role = RegionPackFile.ROLE_SEARCH,
                sha256 = PLACEHOLDER_HASH,
                uncompressedSha256 = PLACEHOLDER_HASH,
                compressedBytes = placesMb * mib,
                uncompressedBytes = (placesMb * 28L / 10L) * mib,
                compression = RegionPackFile.COMPRESSION_ZSTD,
            ),
        )
        return RegionCatalogEntry(
            regionId = id,
            displayName = displayName,
            countryCode = countryCode,
            subdivisionCodes = subdivisionCodes,
            bbox = bbox,
            buildId = DEFAULT_BUILD_ID,
            buildDate = DEFAULT_BUILD_DATE,
            osmTimestamp = DEFAULT_OSM_TIMESTAMP,
            manifestKey = "packs/$id/$DEFAULT_BUILD_ID/manifest.json",
            downloadBytes = files.sumOf { it.compressedBytes },
            installBytes = files.sumOf { it.uncompressedBytes },
            tier = RegionPackManifest.TIER_FREE,
            files = files,
            countryName = countryName,
            stateName = displayName,
        )
    }
}
