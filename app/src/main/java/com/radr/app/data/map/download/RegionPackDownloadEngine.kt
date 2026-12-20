package com.radr.app.data.map.download

import com.radr.app.data.map.InstalledRegionPack
import com.radr.app.data.map.OfflineRegionStore
import com.radr.app.data.map.catalog.ChecksumMismatchException
import com.radr.app.data.map.catalog.RegionCatalogClient
import com.radr.app.data.map.catalog.RegionPackCrypto
import com.radr.app.data.map.catalog.RegionPackManifest
import com.radr.app.data.map.catalog.UpdateCadence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

// Executes the full atomic download -> SHA-256 verify -> Zstd unpack -> swap pipeline for one region pack.
class RegionPackDownloadEngine(
    private val store: OfflineRegionStore,
    private val catalogClient: RegionCatalogClient,
    private val fileDownloader: ResumableFileDownloader = ResumableFileDownloader(),
    private val availableBytesProvider: () -> Long,
) {
    suspend fun downloadAndInstall(
        manifest: RegionPackManifest,
        requiresWifi: Boolean = true,
        channel: UpdateCadence? = null,
        onProgress: suspend (RegionDownloadProgress) -> Unit = {},
    ): InstalledRegionPack = withContext(Dispatchers.IO) {
        manifest.validate().getOrThrow()

        val stagingDir = store.stagingDirFor(manifest.regionId)
        store.saveStagingManifest(manifest)

        val totalBytes = manifest.totalCompressedBytes
        val existingStaged = store.stagedBytesFor(manifest)
        val budget = store.checkStorageBudget(manifest, availableBytesProvider(), existingStaged)
        if (!budget.hasSufficientSpace) {
            throw InsufficientStorageException(
                requiredBytes = budget.requiredBytes,
                availableBytes = budget.availableBytes,
                message = "Not enough free storage for ${manifest.displayName}. Needs ${formatMiB(budget.requiredBytes)}, only ${formatMiB(budget.availableBytes)} free.",
            )
        }

        // Skip files already verified in staging so resuming a multi-file pack only fetches remaining artifacts.
        var completedBytesBeforeCurrent = 0L
        val pendingSpecs = manifest.files.filter { spec ->
            val verifiedFile = File(stagingDir, spec.filename)
            val alreadyVerified = verifiedFile.isFile && RegionPackCrypto.verifySha256(verifiedFile, spec.sha256)
            if (alreadyVerified) {
                completedBytesBeforeCurrent += spec.compressedBytes
                false
            } else {
                if (verifiedFile.exists()) verifiedFile.delete()
                true
            }
        }

        if (pendingSpecs.isNotEmpty()) {
            val grant = catalogClient.requestDownloadGrant(
                regionId = manifest.regionId,
                fileNames = pendingSpecs.map { it.filename },
                channel = channel,
            ).getOrThrow()

            for (spec in pendingSpecs) {
                currentCoroutineContext().ensureActive()
                val presigned = grant.urlFor(spec.filename)
                    ?: throw IOException("Download grant missing URL for ${spec.filename}")
                val partFile = File(stagingDir, "${spec.filename}.part")
                val verifiedFile = File(stagingDir, spec.filename)

                var lastReportedBytes = -1L
                val baseBytes = completedBytesBeforeCurrent
                onProgress(
                    RegionDownloadProgress(
                        regionId = manifest.regionId,
                        displayName = manifest.displayName,
                        status = RegionDownloadStatus.DOWNLOADING,
                        downloadedBytes = (baseBytes + partFile.length()).coerceAtMost(totalBytes),
                        totalBytes = totalBytes,
                        currentFile = spec.filename,
                        requiresWifi = requiresWifi,
                    ),
                )

                fileDownloader.downloadFile(
                    url = presigned.url,
                    partFile = partFile,
                    expectedBytes = spec.compressedBytes,
                    extraHeaders = presigned.headers,
                ) { fileDownloaded, _ ->
                    val aggregate = (baseBytes + fileDownloaded).coerceAtMost(totalBytes)
                    if (lastReportedBytes < 0L || aggregate - lastReportedBytes >= PROGRESS_REPORT_STEP_BYTES || aggregate == totalBytes) {
                        lastReportedBytes = aggregate
                        onProgress(
                            RegionDownloadProgress(
                                regionId = manifest.regionId,
                                displayName = manifest.displayName,
                                status = RegionDownloadStatus.DOWNLOADING,
                                downloadedBytes = aggregate,
                                totalBytes = totalBytes,
                                currentFile = spec.filename,
                                requiresWifi = requiresWifi,
                            ),
                        )
                    }
                }

                onProgress(
                    RegionDownloadProgress(
                        regionId = manifest.regionId,
                        displayName = manifest.displayName,
                        status = RegionDownloadStatus.VERIFYING,
                        downloadedBytes = (baseBytes + spec.compressedBytes).coerceAtMost(totalBytes),
                        totalBytes = totalBytes,
                        currentFile = spec.filename,
                        requiresWifi = requiresWifi,
                    ),
                )

                try {
                    RegionPackCrypto.requireSha256(partFile, spec.sha256, spec.filename)
                } catch (e: ChecksumMismatchException) {
                    partFile.delete()
                    throw e
                }

                if (verifiedFile.exists() && !verifiedFile.delete()) {
                    throw IOException("Failed to replace staged file ${spec.filename}")
                }
                if (!partFile.renameTo(verifiedFile)) {
                    throw IOException("Failed to mark ${spec.filename} verified in staging")
                }
                completedBytesBeforeCurrent += spec.compressedBytes
            }
        }

        currentCoroutineContext().ensureActive()
        onProgress(
            RegionDownloadProgress(
                regionId = manifest.regionId,
                displayName = manifest.displayName,
                status = RegionDownloadStatus.EXTRACTING,
                downloadedBytes = totalBytes,
                totalBytes = totalBytes,
                currentFile = null,
                requiresWifi = requiresWifi,
            ),
        )

        val installed = store.installPackFromStaging(manifest, stagingDir).getOrThrow()
        onProgress(
            RegionDownloadProgress(
                regionId = manifest.regionId,
                displayName = manifest.displayName,
                status = RegionDownloadStatus.COMPLETED,
                downloadedBytes = totalBytes,
                totalBytes = totalBytes,
                currentFile = null,
                requiresWifi = requiresWifi,
            ),
        )
        installed
    }

    private fun formatMiB(bytes: Long): String = String.format(java.util.Locale.US, "%.0f MB", bytes / 1_048_576.0)

    companion object {
        private const val PROGRESS_REPORT_STEP_BYTES = 256L * 1024L
    }
}
