package com.radr.app.data.map

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.map.catalog.RegionCatalogJson
import com.radr.app.data.map.catalog.RegionEntitlementPolicy
import com.radr.app.data.map.catalog.RegionPackCrypto
import com.radr.app.data.map.catalog.RegionPackManifest
import com.radr.app.data.map.catalog.RegionUpdateStatus
import com.radr.offline.valhalla.archive.ZstdDecompressor
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

enum class RegionSource {
    MANUAL_IMPORT,
    CATALOG_PACK,
}

data class InstalledRegion(
    val fileName: String,
    val file: File,
    val sizeBytes: Long,
    val regionId: String? = null,
    val displayName: String = fileName,
    val countryCode: String? = null,
    val buildDate: String? = null,
    val source: RegionSource = RegionSource.MANUAL_IMPORT,
    val valhallaTilesFile: File? = null,
    val placesDbFile: File? = null,
)

data class InstalledRegionPack(
    val manifest: RegionPackManifest,
    val packDir: File,
    val mapFile: File,
    val valhallaTilesFile: File,
    val placesDbFile: File,
    val totalDiskBytes: Long,
) {
    fun toInstalledRegion(): InstalledRegion = InstalledRegion(
        fileName = OfflineRegionStore.packSelectionKey(manifest.regionId),
        file = mapFile,
        sizeBytes = totalDiskBytes,
        regionId = manifest.regionId,
        displayName = manifest.displayName,
        countryCode = manifest.countryCode,
        buildDate = manifest.buildDate,
        source = RegionSource.CATALOG_PACK,
        valhallaTilesFile = valhallaTilesFile,
        placesDbFile = placesDbFile,
    )
}

data class StorageBudgetCheck(
    val requiredBytes: Long,
    val availableBytes: Long,
    val hasSufficientSpace: Boolean,
    val deficitBytes: Long,
)

// Manages manual .pmtiles imports under filesDir/maps and structured region packs under filesDir/regions/<regionId>.
class OfflineRegionStore(
    private val mapsDir: File,
    private val regionsDir: File = File(mapsDir.parentFile ?: mapsDir, "regions"),
    private val storageHeadroomBytes: Long = DEFAULT_STORAGE_HEADROOM_BYTES,
) {
    constructor(context: Context) : this(
        mapsDir = File(context.applicationContext.filesDir, "maps"),
        regionsDir = File(context.applicationContext.filesDir, "regions"),
    )

    fun listRegions(): List<InstalledRegion> {
        val packs = listInstalledPacks()
            .sortedBy { it.manifest.displayName.lowercase() }
            .map { it.toInstalledRegion() }
        val manual = listManualRegions()
        return packs + manual
    }

    fun listManualRegions(): List<InstalledRegion> {
        if (!mapsDir.isDirectory) return emptyList()
        return mapsDir.listFiles { f -> f.isFile && f.name.endsWith(".pmtiles", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase() }
            ?.map { InstalledRegion(fileName = it.name, file = it, sizeBytes = it.length()) }
            ?: emptyList()
    }

    fun listInstalledPacks(): List<InstalledRegionPack> {
        if (!regionsDir.isDirectory) return emptyList()
        val dirs = regionsDir.listFiles { f -> f.isDirectory && !f.name.startsWith(".") } ?: return emptyList()
        return dirs.mapNotNull { dir -> loadInstalledPack(dir) }
            .sortedBy { it.manifest.displayName.lowercase() }
    }

    fun getInstalledPack(regionId: String): InstalledRegionPack? {
        val clean = regionId.trim().lowercase()
        if (!REGION_ID_SAFE_REGEX.matches(clean)) return null
        val dir = File(regionsDir, clean)
        if (!dir.isDirectory) return null
        return loadInstalledPack(dir)
    }

    fun installedPackCount(): Int = listInstalledPacks().size

    fun totalInstalledBytes(): Long = listRegions().sumOf { it.sizeBytes }

    // Reconciles preferred region key from DataStore with packs and manual files actually present on disk.
    fun resolveActiveRegion(preferredFileName: String?): InstalledRegion? {
        val installed = listRegions()
        if (installed.isEmpty()) return null
        if (preferredFileName != null) {
            installed.firstOrNull { it.fileName == preferredFileName || it.regionId == preferredFileName }?.let { return it }
        }
        return installed.first()
    }

    fun deleteRegion(fileName: String): Boolean {
        val packId = extractPackRegionId(fileName)
        if (packId != null) {
            return deleteRegionPack(packId)
        }
        if (getInstalledPack(fileName) != null) {
            return deleteRegionPack(fileName)
        }
        val safeName = sanitizeFileName(fileName)
        val target = File(mapsDir, safeName)
        if (!target.exists()) return false
        return target.delete()
    }

    fun deleteRegionPack(regionId: String): Boolean {
        val safeId = sanitizeRegionId(regionId)
        val target = File(regionsDir, safeId)
        if (!target.exists()) return false
        return target.deleteRecursively()
    }

    fun stagingDirFor(regionId: String): File =
        File(File(regionsDir, STAGING_DIR_NAME), sanitizeRegionId(regionId))

    // Budget only the files that saving this manifest will actually reclaim.
    private fun obsoleteStagingFiles(manifest: RegionPackManifest): List<File> {
        val previous = loadStagingManifest(manifest.regionId) ?: return emptyList()
        val staging = stagingDirFor(manifest.regionId)
        return previous.files.filterNot { old ->
            manifest.files.any { it.filename == old.filename && it.sha256.equals(old.sha256, ignoreCase = true) }
        }.flatMap { old ->
            listOf(File(staging, old.filename), File(staging, "${old.filename}.part"))
        }
    }

    fun saveStagingManifest(manifest: RegionPackManifest) {
        val staging = stagingDirFor(manifest.regionId)
        if (!staging.exists() && !staging.mkdirs()) {
            throw IOException("Failed to create staging directory for ${manifest.regionId}")
        }
        for (obsolete in obsoleteStagingFiles(manifest)) {
            if (obsolete.exists() && !obsolete.delete()) throw IOException("Cannot discard stale ${obsolete.name}")
        }
        val part = File(staging, "$MANIFEST_FILE_NAME.part")
        val target = File(staging, MANIFEST_FILE_NAME)
        part.writeText(RegionCatalogJson.encodeManifest(manifest), Charsets.UTF_8)
        if (!part.renameTo(target)) {
            part.delete()
            throw IOException("Failed to write staging manifest for ${manifest.regionId}")
        }
    }

    fun loadStagingManifest(regionId: String): RegionPackManifest? {
        val clean = regionId.trim().lowercase()
        if (!REGION_ID_SAFE_REGEX.matches(clean)) return null
        val manifestFile = File(File(File(regionsDir, STAGING_DIR_NAME), clean), MANIFEST_FILE_NAME)
        if (!manifestFile.isFile) return null
        return RegionCatalogJson.decodeManifest(manifestFile.readText(Charsets.UTF_8)).getOrNull()
    }

    fun listPendingStagingManifests(): List<RegionPackManifest> {
        val stagingRoot = File(regionsDir, STAGING_DIR_NAME)
        if (!stagingRoot.isDirectory) return emptyList()
        return stagingRoot.listFiles { f -> f.isDirectory }
            ?.mapNotNull { dir ->
                val manifestFile = File(dir, MANIFEST_FILE_NAME)
                if (!manifestFile.isFile) return@mapNotNull null
                RegionCatalogJson.decodeManifest(manifestFile.readText(Charsets.UTF_8)).getOrNull()
            }
            ?.sortedBy { it.displayName.lowercase() }
            ?: emptyList()
    }

    internal fun retainedStagingBytes(regionId: String): Long {
        // An unreadable manifest after a storage failure must not stop the WorkManager observer.
        val staged = try {
            loadStagingManifest(regionId)
        } catch (_: IOException) {
            null
        }
        return staged?.let { countStagedBytes(it) } ?: 0L
    }

    fun stagedBytesFor(manifest: RegionPackManifest): Long =
        countStagedBytes(manifest, loadStagingManifest(manifest.regionId))

    private fun countStagedBytes(manifest: RegionPackManifest, previous: RegionPackManifest? = null): Long {
        val staging = stagingDirFor(manifest.regionId)
        if (!staging.isDirectory) return 0L
        return manifest.files.sumOf { spec ->
            val old = previous?.files?.find { it.filename == spec.filename }
            if (old != null && !old.sha256.equals(spec.sha256, ignoreCase = true)) return@sumOf 0L
            val verified = File(staging, spec.filename)
            val partial = File(staging, "${spec.filename}.part")
            when {
                verified.isFile -> verified.length().coerceAtMost(spec.compressedBytes)
                partial.isFile -> partial.length().coerceAtMost(spec.compressedBytes)
                else -> 0L
            }
        }
    }

    fun clearStaging(regionId: String): Boolean {
        val staging = stagingDirFor(regionId)
        if (!staging.exists()) return true
        return staging.deleteRecursively()
    }

    // Peak space covers remaining compressed download plus decompressed Valhalla tar/SQLite files and headroom.
    fun estimateRequiredBytes(manifest: RegionPackManifest, existingStagedBytes: Long = 0L): Long {
        val remainingDownload = (manifest.totalCompressedBytes - existingStagedBytes).coerceAtLeast(0L)
        val extractedArchivesBytes = manifest.files
            .filter { it.filename != RegionPackManifest.FILE_MAP_PMTILES }
            .sumOf { it.uncompressedBytes }
        return remainingDownload + extractedArchivesBytes + storageHeadroomBytes
    }

    fun checkStorageBudget(
        manifest: RegionPackManifest,
        availableBytes: Long,
        existingStagedBytes: Long = stagedBytesFor(manifest),
    ): StorageBudgetCheck {
        val reclaimable = obsoleteStagingFiles(manifest).filter { it.isFile }.sumOf { it.length() }
        val required = (estimateRequiredBytes(manifest, existingStagedBytes) - reclaimable).coerceAtLeast(0L)
        val sufficient = availableBytes >= required
        return StorageBudgetCheck(
            requiredBytes = required,
            availableBytes = availableBytes,
            hasSufficientSpace = sufficient,
            deficitBytes = (required - availableBytes).coerceAtLeast(0L),
        )
    }

    fun checkUpdate(manifest: RegionPackManifest, entitlement: EntitlementState): RegionUpdateStatus {
        val installed = getInstalledPack(manifest.regionId)
        return RegionEntitlementPolicy.evaluateUpdate(
            installedBuildDate = installed?.manifest?.buildDate,
            availableBuildDate = manifest.buildDate,
            entitlement = entitlement,
        )
    }

    // Verifies compressed SHA-256s, decompresses Zstd files to valhalla_tiles.tar and places.sqlite with header and uncompressed SHA-256 checks, then swaps atomically.
    suspend fun installPackFromStaging(
        manifest: RegionPackManifest,
        stagingDir: File = stagingDirFor(manifest.regionId),
    ): Result<InstalledRegionPack> = runCatching {
        manifest.validate().getOrThrow()
        if (!regionsDir.exists() && !regionsDir.mkdirs()) {
            throw IOException("Failed to create regions directory")
        }

        val stagedFiles = manifest.files.associate { spec ->
            val verified = File(stagingDir, spec.filename)
            val part = File(stagingDir, "${spec.filename}.part")
            val source = when {
                verified.isFile -> verified
                part.isFile -> part
                else -> throw IOException("Missing staged file ${spec.filename} for ${manifest.regionId}")
            }
            RegionPackCrypto.requireSha256(source, spec.sha256, spec.filename)
            spec.filename to (spec to source)
        }

        val (_, stagedMap) = stagedFiles.getValue(RegionPackManifest.FILE_MAP_PMTILES)
        if (!isValidPmtilesV3Header(stagedMap)) {
            throw IllegalArgumentException("Downloaded map.pmtiles for ${manifest.regionId} is not a valid PMTiles v3 archive")
        }

        val (valhallaSpec, stagedValhalla) = stagedFiles.getValue(RegionPackManifest.FILE_VALHALLA_TILES)
        val (placesSpec, stagedPlaces) = stagedFiles.getValue(RegionPackManifest.FILE_PLACES_SQLITE)

        val safeId = sanitizeRegionId(manifest.regionId)
        val unpackDir = File(regionsDir, ".unpack-$safeId-${System.nanoTime()}")
        if (!unpackDir.mkdirs()) {
            throw IOException("Failed to create unpack directory for $safeId")
        }

        try {
            val targetValhallaTar = File(unpackDir, VALHALLA_TILES_FILE_NAME)
            ZstdDecompressor.decompressFile(
                source = stagedValhalla,
                destination = targetValhallaTar,
                expectedOutputSha256Hex = valhallaSpec.uncompressedSha256,
                maxOutputBytes = maxExtractBudget(valhallaSpec.uncompressedBytes),
                validate = ZstdDecompressor::requireValidTarHeader,
            ).getOrThrow()

            val targetPlacesDb = File(unpackDir, PLACES_DB_FILE_NAME)
            ZstdDecompressor.decompressFile(
                source = stagedPlaces,
                destination = targetPlacesDb,
                expectedOutputSha256Hex = placesSpec.uncompressedSha256,
                maxOutputBytes = maxExtractBudget(placesSpec.uncompressedBytes),
                validate = ZstdDecompressor::requireValidSqliteHeader,
            ).getOrThrow()

            val manifestTarget = File(unpackDir, MANIFEST_FILE_NAME)
            manifestTarget.writeText(RegionCatalogJson.encodeManifest(manifest), Charsets.UTF_8)

            val finalDir = File(regionsDir, safeId)
            // Retain the largest verified artifact in staging until both extractions succeed.
            val targetMap = File(unpackDir, RegionPackManifest.FILE_MAP_PMTILES)
            moveOrCopyFile(stagedMap, targetMap)
            try {
                atomicSwapDirectory(unpackDir, finalDir)
            } catch (e: IOException) {
                if (!stagedMap.exists()) targetMap.renameTo(stagedMap)
                throw e
            }
            stagingDir.deleteRecursively()

            loadInstalledPack(finalDir)
                ?: throw IOException("Installed region pack ${manifest.regionId} failed post-install verification")
        } catch (t: Throwable) {
            unpackDir.deleteRecursively()
            throw t
        }
    }

    fun importFromUri(context: Context, uri: Uri): Result<InstalledRegion> = runCatching {
        val displayName = queryDisplayName(context, uri) ?: "region-${System.currentTimeMillis()}.pmtiles"
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open selected document")
        stream.use { input ->
            importFromStream(displayName, input).getOrThrow()
        }
    }

    fun importFromStream(rawFileName: String, input: InputStream): Result<InstalledRegion> = runCatching {
        if (!mapsDir.exists() && !mapsDir.mkdirs()) {
            throw IOException("Failed to create maps directory")
        }
        val finalName = sanitizeFileName(rawFileName)
        val partFile = File(mapsDir, "$finalName.part")
        val targetFile = File(mapsDir, finalName)

        try {
            FileOutputStream(partFile).use { out ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                }
                out.fd.sync()
            }

            if (!isValidPmtilesV3Header(partFile)) {
                throw IllegalArgumentException("Selected file is not a valid PMTiles v3 archive")
            }

            if (targetFile.exists() && !targetFile.delete()) {
                throw IOException("Failed to replace existing region $finalName")
            }
            if (!partFile.renameTo(targetFile)) {
                throw IOException("Failed to finalize imported region $finalName")
            }

            InstalledRegion(
                fileName = targetFile.name,
                file = targetFile,
                sizeBytes = targetFile.length(),
            )
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        }
    }

    fun isValidPmtilesV3Header(file: File): Boolean {
        if (!file.isFile || file.length() < PMTILES_MIN_HEADER_BYTES) return false
        val header = ByteArray(8)
        RandomAccessFile(file, "r").use { raf ->
            raf.readFully(header)
        }
        return header.contentEquals(PMTILES_V3_MAGIC)
    }

    private fun loadInstalledPack(dir: File): InstalledRegionPack? {
        val manifestFile = File(dir, MANIFEST_FILE_NAME)
        val mapFile = File(dir, RegionPackManifest.FILE_MAP_PMTILES)
        val valhallaTilesFile = File(dir, VALHALLA_TILES_FILE_NAME)
        val placesDbFile = File(dir, PLACES_DB_FILE_NAME)
        if (!manifestFile.isFile ||
            !mapFile.isFile ||
            !valhallaTilesFile.isFile ||
            valhallaTilesFile.length() <= 0L ||
            !placesDbFile.isFile ||
            placesDbFile.length() <= 0L
        ) {
            return null
        }
        val manifest = RegionCatalogJson.decodeManifest(manifestFile.readText(Charsets.UTF_8)).getOrNull() ?: return null
        if (!isValidPmtilesV3Header(mapFile)) return null
        return InstalledRegionPack(
            manifest = manifest,
            packDir = dir,
            mapFile = mapFile,
            valhallaTilesFile = valhallaTilesFile,
            placesDbFile = placesDbFile,
            totalDiskBytes = directorySizeBytes(dir),
        )
    }

    private fun atomicSwapDirectory(sourceDir: File, targetDir: File) {
        if (!targetDir.exists()) {
            if (!sourceDir.renameTo(targetDir)) {
                throw IOException("Failed to move unpacked region into ${targetDir.name}")
            }
            return
        }
        val backupDir = File(regionsDir, ".backup-${targetDir.name}-${System.nanoTime()}")
        if (!targetDir.renameTo(backupDir)) {
            throw IOException("Failed to stage backup for existing region ${targetDir.name}")
        }
        if (!sourceDir.renameTo(targetDir)) {
            backupDir.renameTo(targetDir)
            throw IOException("Failed to swap updated region into ${targetDir.name}")
        }
        backupDir.deleteRecursively()
    }

    private fun moveOrCopyFile(source: File, destination: File) {
        if (source.renameTo(destination)) return
        FileInputStream(source).use { input ->
            FileOutputStream(destination).use { out ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                }
                out.fd.sync()
            }
        }
    }

    private fun maxExtractBudget(declaredUncompressedBytes: Long): Long {
        val overhead = (declaredUncompressedBytes / 10L).coerceAtLeast(MIN_EXTRACT_OVERHEAD_BYTES)
        return declaredUncompressedBytes + overhead
    }

    private fun directorySizeBytes(root: File): Long {
        if (!root.exists()) return 0L
        if (root.isFile) return root.length()
        return root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    private fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
            .ifEmpty { "region" }
        return if (base.endsWith(".pmtiles", ignoreCase = true)) base else "$base.pmtiles"
    }

    private fun sanitizeRegionId(raw: String): String {
        val clean = raw.trim().lowercase()
        require(REGION_ID_SAFE_REGEX.matches(clean)) { "Unsafe regionId: $raw" }
        return clean
    }

    companion object {
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val PMTILES_MIN_HEADER_BYTES = 127L
        private const val DEFAULT_STORAGE_HEADROOM_BYTES = 64L * 1024L * 1024L
        private const val MIN_EXTRACT_OVERHEAD_BYTES = 16L * 1024L * 1024L
        private const val STAGING_DIR_NAME = ".staging"
        private const val MANIFEST_FILE_NAME = "manifest.json"
        const val VALHALLA_TILES_FILE_NAME = "valhalla_tiles.tar"
        const val PLACES_DB_FILE_NAME = "places.sqlite"
        private const val PACK_KEY_PREFIX = "pack:"
        private val REGION_ID_SAFE_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")

        fun packSelectionKey(regionId: String): String = "$PACK_KEY_PREFIX$regionId"

        fun extractPackRegionId(selectionKey: String): String? =
            selectionKey.takeIf { it.startsWith(PACK_KEY_PREFIX) }?.removePrefix(PACK_KEY_PREFIX)?.takeIf { it.isNotEmpty() }

        // PMTiles v3 spec magic bytes: 7-byte ASCII "PMTiles" followed by version byte 0x03.
        val PMTILES_V3_MAGIC: ByteArray = byteArrayOf(
            0x50, 0x4D, 0x54, 0x69, 0x6C, 0x65, 0x73, 0x03,
        )
    }
}
