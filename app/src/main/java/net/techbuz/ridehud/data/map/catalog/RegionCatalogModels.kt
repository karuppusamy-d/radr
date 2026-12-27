package net.techbuz.ridehud.data.map.catalog

import net.techbuz.ridehud.domain.navigation.GeoPoint
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import java.text.Collator
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale

// Accepts both M2 ISO-8601 UTC timestamps and plain YYYY-MM-DD dates for build_date interoperability.
object RegionDates {
    fun parseInstant(raw: String): Instant? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { Instant.parse(trimmed) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(trimmed).toInstant() }.getOrNull()
            ?: runCatching { LocalDate.parse(trimmed).atStartOfDay(ZoneOffset.UTC).toInstant() }.getOrNull()
    }

    fun parseUtcDate(raw: String): LocalDate? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { Instant.parse(trimmed).atZone(ZoneOffset.UTC).toLocalDate() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(trimmed).withOffsetSameInstant(ZoneOffset.UTC).toLocalDate() }.getOrNull()
            ?: runCatching { LocalDate.parse(trimmed) }.getOrNull()
    }

    fun isValidBuildDate(raw: String): Boolean = parseInstant(raw) != null

    fun formatShortDate(raw: String): String = parseUtcDate(raw)?.toString() ?: raw
}

@Serializable(with = RegionBboxSerializer::class)
data class RegionBbox(
    val minLon: Double,
    val minLat: Double,
    val maxLon: Double,
    val maxLat: Double,
) {
    fun contains(point: GeoPoint): Boolean = point.longitude in minLon..maxLon && point.latitude in minLat..maxLat

    fun isValid(): Boolean =
        minLon.isFinite() &&
            minLat.isFinite() &&
            maxLon.isFinite() &&
            maxLat.isFinite() &&
            minLon >= -180.0 &&
            maxLon <= 180.0 &&
            minLat >= -90.0 &&
            maxLat <= 90.0 &&
            minLon <= maxLon &&
            minLat <= maxLat
}

// Serializes canonically as GeoJSON [minLon, minLat, maxLon, maxLat] while accepting object form on decode.
object RegionBboxSerializer : KSerializer<RegionBbox> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("RegionBbox") {
        element<Double>("minLon")
        element<Double>("minLat")
        element<Double>("maxLon")
        element<Double>("maxLat")
    }

    override fun serialize(encoder: Encoder, value: RegionBbox) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("RegionBboxSerializer only supports JSON encoding")
        val array = JsonArray(
            listOf(
                JsonPrimitive(value.minLon),
                JsonPrimitive(value.minLat),
                JsonPrimitive(value.maxLon),
                JsonPrimitive(value.maxLat),
            ),
        )
        jsonEncoder.encodeJsonElement(array)
    }

    override fun deserialize(decoder: Decoder): RegionBbox {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("RegionBboxSerializer only supports JSON decoding")
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonArray -> {
                if (element.size != 4) {
                    throw SerializationException("bbox array must have exactly 4 coordinates, found ${element.size}")
                }
                RegionBbox(
                    minLon = element[0].jsonPrimitive.double,
                    minLat = element[1].jsonPrimitive.double,
                    maxLon = element[2].jsonPrimitive.double,
                    maxLat = element[3].jsonPrimitive.double,
                )
            }

            is JsonObject -> {
                fun readField(vararg keys: String): Double {
                    for (key in keys) {
                        val primitive = element[key]?.jsonPrimitive ?: continue
                        return primitive.double
                    }
                    throw SerializationException("bbox object missing required keys: ${keys.joinToString("/")}")
                }
                RegionBbox(
                    minLon = readField("min_lon", "west", "minLon"),
                    minLat = readField("min_lat", "south", "minLat"),
                    maxLon = readField("max_lon", "east", "maxLon"),
                    maxLat = readField("max_lat", "north", "maxLat"),
                )
            }

            else -> throw SerializationException("bbox must be a 4-element array or object")
        }
    }
}

@Serializable
data class RegionPackFile(
    @SerialName("filename") val filename: String,
    @SerialName("sha256") val sha256: String,
    @SerialName("compressed_bytes") val compressedBytes: Long,
    @SerialName("uncompressed_bytes") val uncompressedBytes: Long,
    @SerialName("role") val role: String? = null,
    @SerialName("uncompressed_sha256") val uncompressedSha256: String? = null,
    @SerialName("compression") val compression: String? = null,
) {
    fun validate(): Result<Unit> = runCatching {
        require(filename.isNotBlank() && !filename.contains('/') && !filename.contains('\\') && !filename.contains("..")) {
            "Invalid pack filename: $filename"
        }
        require(SHA256_REGEX.matches(sha256)) {
            "Invalid sha256 for $filename"
        }
        if (uncompressedSha256 != null) {
            require(SHA256_REGEX.matches(uncompressedSha256)) {
                "Invalid uncompressed_sha256 for $filename"
            }
        }
        if (role != null) {
            require(role in VALID_ROLES) {
                "Invalid role '$role' for $filename"
            }
        }
        if (compression != null) {
            require(compression in VALID_COMPRESSIONS) {
                "Invalid compression '$compression' for $filename"
            }
            if (compression == COMPRESSION_ZSTD) {
                require(uncompressedSha256 != null) {
                    "uncompressed_sha256 is required when compression is zstd for $filename"
                }
            }
        }
        require(compressedBytes > 0L) {
            "compressed_bytes must be positive for $filename"
        }
        require(uncompressedBytes > 0L) {
            "uncompressed_bytes must be positive for $filename"
        }
    }

    companion object {
        const val ROLE_MAP = "map"
        const val ROLE_ROUTING = "routing"
        const val ROLE_SEARCH = "search"
        const val COMPRESSION_NONE = "none"
        const val COMPRESSION_ZSTD = "zstd"

        private val VALID_ROLES = setOf(ROLE_MAP, ROLE_ROUTING, ROLE_SEARCH)
        private val VALID_COMPRESSIONS = setOf(COMPRESSION_NONE, COMPRESSION_ZSTD)
        private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    }
}

@Serializable
data class RegionPackManifest(
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("region_id") val regionId: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("country_code") val countryCode: String,
    @SerialName("build_date") val buildDate: String,
    @SerialName("bbox") val bbox: RegionBbox,
    @SerialName("osm_timestamp") val osmTimestamp: String,
    @SerialName("files") val files: List<RegionPackFile>,
    @SerialName("build_id") val buildId: String? = null,
    @SerialName("subdivision_codes") val subdivisionCodes: List<String> = emptyList(),
    @SerialName("attribution") val attribution: String? = null,
    @SerialName("country_name") val countryName: String? = null,
    @SerialName("state_name") val stateName: String? = null,
) {
    val totalCompressedBytes: Long
        get() = files.sumOf { it.compressedBytes }

    val totalUncompressedBytes: Long
        get() = files.sumOf { it.uncompressedBytes }

    val mapFile: RegionPackFile?
        get() = files.firstOrNull { it.filename == FILE_MAP_PMTILES || it.role == RegionPackFile.ROLE_MAP }

    val valhallaTilesFile: RegionPackFile?
        get() = files.firstOrNull { it.filename == FILE_VALHALLA_TILES || it.role == RegionPackFile.ROLE_ROUTING }

    val placesDbFile: RegionPackFile?
        get() = files.firstOrNull { it.filename == FILE_PLACES_SQLITE || it.role == RegionPackFile.ROLE_SEARCH }

    val resolvedCountryName: String
        get() = resolveCountryDisplayName(countryCode, countryName)

    fun resolvedCountryName(locale: Locale): String = resolveCountryDisplayName(countryCode, countryName, locale)

    fun toCatalogEntry(tier: String = TIER_FREE, manifestKey: String? = null): RegionCatalogEntry = RegionCatalogEntry(
        regionId = regionId,
        displayName = displayName,
        countryCode = countryCode,
        subdivisionCodes = subdivisionCodes,
        bbox = bbox,
        buildId = buildId,
        buildDate = buildDate,
        osmTimestamp = osmTimestamp,
        manifestKey = manifestKey,
        downloadBytes = totalCompressedBytes,
        installBytes = totalUncompressedBytes,
        tier = tier,
        files = files,
        countryName = countryName,
        stateName = stateName,
        attribution = attribution,
    )

    fun validate(): Result<Unit> = runCatching {
        require(schemaVersion == SUPPORTED_SCHEMA_VERSION) {
            "Unsupported manifest schema_version: $schemaVersion"
        }
        require(REGION_ID_REGEX.matches(regionId)) {
            "Invalid region_id: $regionId"
        }
        require(displayName.isNotBlank()) {
            "display_name must not be blank"
        }
        require(COUNTRY_CODE_REGEX.matches(countryCode)) {
            "Invalid country_code: $countryCode"
        }
        require(RegionDates.isValidBuildDate(buildDate)) {
            "Invalid ISO build_date: $buildDate"
        }
        require(bbox.isValid()) {
            "Invalid bbox for $regionId: $bbox"
        }
        require(osmTimestamp.isNotBlank()) {
            "osm_timestamp must not be blank"
        }
        val names = files.map { it.filename }
        require(names.size == names.toSet().size) {
            "Duplicate filenames in manifest for $regionId"
        }
        val missing = REQUIRED_FILES - names.toSet()
        require(missing.isEmpty()) {
            "Manifest for $regionId missing required files: ${missing.sorted().joinToString()}"
        }
        files.forEach { it.validate().getOrThrow() }
    }

    companion object {
        const val SUPPORTED_SCHEMA_VERSION = 1
        const val FILE_MAP_PMTILES = "map.pmtiles"
        const val FILE_VALHALLA_TILES = "valhalla_tiles.tar.zst"
        const val FILE_PLACES_SQLITE = "places.sqlite.zst"
        const val TIER_FREE = "free"
        const val TIER_PRO = "pro"
        val REQUIRED_FILES: Set<String> = setOf(FILE_MAP_PMTILES, FILE_VALHALLA_TILES, FILE_PLACES_SQLITE)

        internal val REGION_ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")
        internal val COUNTRY_CODE_REGEX = Regex("^[A-Za-z]{2}$")
        internal val VALID_TIERS = setOf(TIER_FREE, TIER_PRO)

        internal fun resolveCountryDisplayName(
            countryCode: String,
            explicitName: String?,
            locale: Locale = Locale.getDefault(),
        ): String {
            val code = countryCode.trim().uppercase(Locale.US)
            if (COUNTRY_CODE_REGEX.matches(code)) {
                val display = Locale.Builder().setRegion(code).build().getDisplayCountry(locale)
                if (display.isNotBlank() && !display.equals(code, ignoreCase = true)) return display
            }
            val explicit = explicitName?.trim()?.takeIf { it.isNotEmpty() }
            if (explicit != null) return explicit
            return code
        }
    }
}

// Summary entry returned by M2/M5 GET /v1/regions/catalog; inline files are optional and fetched via /manifest when absent.
@Serializable
data class RegionCatalogEntry(
    @SerialName("region_id") val regionId: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("country_code") val countryCode: String,
    @SerialName("bbox") val bbox: RegionBbox,
    @SerialName("build_date") val buildDate: String,
    @SerialName("osm_timestamp") val osmTimestamp: String,
    @SerialName("build_id") val buildId: String? = null,
    @SerialName("subdivision_codes") val subdivisionCodes: List<String> = emptyList(),
    @SerialName("manifest_key") val manifestKey: String? = null,
    @SerialName("download_bytes") val downloadBytes: Long? = null,
    @SerialName("install_bytes") val installBytes: Long? = null,
    @SerialName("tier") val tier: String = RegionPackManifest.TIER_FREE,
    @SerialName("claimed") val claimed: Boolean? = null,
    @SerialName("available_on_tier") val availableOnTier: Boolean? = null,
    @SerialName("files") val files: List<RegionPackFile>? = null,
    @SerialName("country_name") val countryName: String? = null,
    @SerialName("state_name") val stateName: String? = null,
    @SerialName("attribution") val attribution: String? = null,
) {
    val resolvedDownloadBytes: Long
        get() = downloadBytes ?: files?.sumOf { it.compressedBytes } ?: 0L

    val resolvedInstallBytes: Long
        get() = installBytes ?: files?.sumOf { it.uncompressedBytes } ?: 0L

    val resolvedCountryName: String
        get() = RegionPackManifest.resolveCountryDisplayName(countryCode, countryName)

    fun resolvedCountryName(locale: Locale): String = RegionPackManifest.resolveCountryDisplayName(countryCode, countryName, locale)

    fun toInlineManifestOrNull(): RegionPackManifest? {
        val inlineFiles = files ?: return null
        val candidate = RegionPackManifest(
            schemaVersion = RegionPackManifest.SUPPORTED_SCHEMA_VERSION,
            regionId = regionId,
            displayName = displayName,
            countryCode = countryCode,
            buildDate = buildDate,
            bbox = bbox,
            osmTimestamp = osmTimestamp,
            files = inlineFiles,
            buildId = buildId,
            subdivisionCodes = subdivisionCodes,
            attribution = attribution,
            countryName = countryName,
            stateName = stateName,
        )
        return candidate.takeIf { it.validate().isSuccess }
    }

    fun validate(): Result<Unit> = runCatching {
        require(RegionPackManifest.REGION_ID_REGEX.matches(regionId)) {
            "Invalid region_id: $regionId"
        }
        require(displayName.isNotBlank()) {
            "display_name must not be blank"
        }
        require(RegionPackManifest.COUNTRY_CODE_REGEX.matches(countryCode)) {
            "Invalid country_code: $countryCode"
        }
        require(RegionDates.isValidBuildDate(buildDate)) {
            "Invalid ISO build_date: $buildDate"
        }
        require(bbox.isValid()) {
            "Invalid bbox for $regionId: $bbox"
        }
        require(osmTimestamp.isNotBlank()) {
            "osm_timestamp must not be blank"
        }
        require(tier in RegionPackManifest.VALID_TIERS) {
            "Invalid tier '$tier' for $regionId"
        }
        require(resolvedDownloadBytes >= 0L && resolvedInstallBytes >= 0L) {
            "Byte sizes must be non-negative for $regionId"
        }
        if (files != null) {
            val inline = toInlineManifestOrNull()
            require(inline != null) { "Invalid inline files in catalog entry for $regionId" }
        }
    }
}

data class CountryCatalogGroup(
    val countryCode: String,
    val countryName: String,
    val regions: List<RegionCatalogEntry>,
)

@Serializable
data class RegionCatalog(
    @SerialName("schema_version") val schemaVersion: Int = RegionPackManifest.SUPPORTED_SCHEMA_VERSION,
    @SerialName("generated_at") val generatedAt: String? = null,
    @SerialName("regions") val regions: List<RegionCatalogEntry> = emptyList(),
) {
    fun validate(): Result<Unit> = runCatching {
        require(schemaVersion == RegionPackManifest.SUPPORTED_SCHEMA_VERSION) {
            "Unsupported catalog schema_version: $schemaVersion"
        }
        val ids = regions.map { it.regionId }
        require(ids.size == ids.toSet().size) {
            "Duplicate region_id entries in catalog"
        }
        regions.forEach { it.validate().getOrThrow() }
    }

    fun groupedByCountry(locale: Locale = Locale.getDefault()): List<CountryCatalogGroup> {
        val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
        return regions
            .groupBy { it.countryCode.uppercase(Locale.US) }
            .map { (code, items) ->
                val sorted = items.sortedWith { a, b -> collator.compare(a.displayName, b.displayName) }
                CountryCatalogGroup(
                    countryCode = code,
                    countryName = sorted.first().resolvedCountryName(locale),
                    regions = sorted,
                )
            }
            .sortedWith { a, b -> collator.compare(a.countryName, b.countryName) }
    }
}

@Serializable
data class PresignedFileUrl(
    @SerialName("filename") val filename: String,
    @SerialName("url") val url: String,
    @SerialName("role") val role: String? = null,
    @SerialName("sha256") val sha256: String? = null,
    @SerialName("uncompressed_sha256") val uncompressedSha256: String? = null,
    @SerialName("compressed_bytes") val compressedBytes: Long? = null,
    @SerialName("uncompressed_bytes") val uncompressedBytes: Long? = null,
    @SerialName("compression") val compression: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("headers") val headers: Map<String, String> = emptyMap(),
)

@Serializable
data class RegionDownloadGrant(
    @SerialName("region_id") val regionId: String,
    @SerialName("build_id") val buildId: String? = null,
    @SerialName("build_date") val buildDate: String? = null,
    @SerialName("channel") val channel: String? = null,
    @SerialName("tier") val tier: String? = null,
    @SerialName("expires_in_seconds") val expiresInSeconds: Long? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("files") val files: List<PresignedFileUrl>,
) {
    fun urlFor(filename: String): PresignedFileUrl? = files.firstOrNull { it.filename == filename }
}

@Serializable
internal data class DownloadUrlsRequest(
    @SerialName("files") val files: List<String>,
    @SerialName("channel") val channel: String? = null,
)

object RegionCatalogJson {
    val codec: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    fun decodeCatalog(rawJson: String): Result<RegionCatalog> = runCatching {
        val parsed = codec.decodeFromString(RegionCatalog.serializer(), rawJson)
        parsed.validate().getOrThrow()
        parsed
    }

    fun decodeManifest(rawJson: String): Result<RegionPackManifest> = runCatching {
        val parsed = codec.decodeFromString(RegionPackManifest.serializer(), rawJson)
        parsed.validate().getOrThrow()
        parsed
    }

    fun decodeDownloadGrant(rawJson: String): Result<RegionDownloadGrant> = runCatching {
        codec.decodeFromString(RegionDownloadGrant.serializer(), rawJson)
    }

    fun encodeCatalog(catalog: RegionCatalog): String = codec.encodeToString(RegionCatalog.serializer(), catalog)

    fun encodeManifest(manifest: RegionPackManifest): String = codec.encodeToString(RegionPackManifest.serializer(), manifest)

    internal fun encodeDownloadUrlsRequest(request: DownloadUrlsRequest): String =
        codec.encodeToString(DownloadUrlsRequest.serializer(), request)
}
