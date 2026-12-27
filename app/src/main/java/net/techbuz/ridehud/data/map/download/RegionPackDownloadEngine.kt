package net.techbuz.ridehud.data.map.download

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.map.InstalledRegionPack
import net.techbuz.ridehud.data.map.OfflineRegionStore
import net.techbuz.ridehud.data.map.catalog.ChecksumMismatchException
import net.techbuz.ridehud.data.map.catalog.RegionCatalogClient
import net.techbuz.ridehud.data.map.catalog.RegionDownloadGrant
import net.techbuz.ridehud.data.map.catalog.RegionPackCrypto
import net.techbuz.ridehud.data.map.catalog.RegionPackManifest
import net.techbuz.ridehud.data.map.catalog.UpdateCadence
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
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
    private val context: Context? = null,
) {
    private fun localized(): Context? = context?.let(AppLocales::localizedContext)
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
            val ctx = localized()
            val needMb = ctx?.let { RideHudFormat.megabytes(it, budget.requiredBytes) } ?: formatMiB(budget.requiredBytes)
            val freeMb = ctx?.let { RideHudFormat.megabytes(it, budget.availableBytes) } ?: formatMiB(budget.availableBytes)
            throw InsufficientStorageException(
                requiredBytes = budget.requiredBytes,
                availableBytes = budget.availableBytes,
                message = ctx?.getString(R.string.region_download_insufficient_storage, manifest.displayName, needMb, freeMb)
                    ?: "Not enough free storage for ${manifest.displayName}. Needs $needMb, only $freeMb free.",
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
            suspend fun requestGrant(start: Int): RegionDownloadGrant {
                val grant = catalogClient.requestDownloadGrant(
                    regionId = manifest.regionId,
                    fileNames = pendingSpecs.drop(start).map { it.filename },
                    channel = channel,
                ).getOrThrow()
                val ctx = localized()
                require(grant.regionId == manifest.regionId) {
                    ctx?.getString(R.string.region_download_grant_mismatch, manifest.regionId)
                        ?: "Grant does not match ${manifest.regionId}"
                }
                require(grant.buildId == null || manifest.buildId == null || grant.buildId == manifest.buildId) {
                    ctx?.getString(R.string.region_download_build_changed)
                        ?: "Region build changed. Retry to fetch the current manifest."
                }
                return grant
            }

            var grant = requestGrant(0)
            for ((index, spec) in pendingSpecs.withIndex()) {
                currentCoroutineContext().ensureActive()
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

                suspend fun transfer() {
                    val ctx = localized()
                    val presigned = grant.urlFor(spec.filename)
                        ?: throw IOException(
                            ctx?.getString(R.string.region_download_missing_url, spec.filename)
                                ?: "Download grant missing URL for ${spec.filename}",
                        )
                    require(presigned.sha256 == null || presigned.sha256.equals(spec.sha256, ignoreCase = true)) {
                        ctx?.getString(R.string.region_download_file_changed)
                            ?: "Region file changed. Retry to fetch the current manifest."
                    }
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
                }

                try {
                    transfer()
                } catch (e: HttpDownloadException) {
                    // A previous large file can outlive the signed URLs for the rest of the pack.
                    if (e.statusCode != 403) throw e
                    grant = requestGrant(index)
                    transfer()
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

                currentCoroutineContext().ensureActive()
                if (verifiedFile.exists() && !verifiedFile.delete()) {
                    throw IOException(
                        localized()?.getString(R.string.region_download_replace_failed, spec.filename)
                            ?: "Failed to replace staged file ${spec.filename}",
                    )
                }
                if (!partFile.renameTo(verifiedFile)) {
                    throw IOException(
                        localized()?.getString(R.string.region_download_verify_failed, spec.filename)
                            ?: "Failed to mark ${spec.filename} verified in staging",
                    )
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
