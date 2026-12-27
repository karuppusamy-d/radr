package net.techbuz.ridehud.data.map.download

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import net.techbuz.ridehud.R
import net.techbuz.ridehud.appContainer
import net.techbuz.ridehud.data.map.catalog.ChecksumMismatchException
import net.techbuz.ridehud.data.map.catalog.ProMonthlyUpdatesRequiredException
import net.techbuz.ridehud.data.map.catalog.RegionBackendUnconfiguredException
import net.techbuz.ridehud.data.map.catalog.RegionCatalogHttpException
import net.techbuz.ridehud.data.map.catalog.RegionCatalogJson
import net.techbuz.ridehud.data.map.catalog.RegionEntitlementPolicy
import net.techbuz.ridehud.data.map.catalog.RegionQuotaExceededException
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.offline.valhalla.archive.ZstdDecompressionException
import kotlinx.coroutines.CancellationException
import java.io.IOException

// Background WorkManager job running resumable region pack downloads with exponential backoff on transient failures.
class RegionDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val localized = AppLocales.localizedContext(applicationContext)
        val manifestJson = inputData.getString(KEY_MANIFEST_JSON)
            ?: return Result.failure(workDataOf(KEY_ERROR to localized.getString(R.string.region_download_missing_manifest)))
        val requiresWifi = inputData.getBoolean(KEY_REQUIRES_WIFI, true)
        val manifest = RegionCatalogJson.decodeManifest(manifestJson).getOrElse { err ->
            return Result.failure(workDataOf(KEY_ERROR to (err.message ?: localized.getString(R.string.region_download_invalid_manifest))))
        }

        val container = applicationContext.appContainer
        val manager = container.regionDownloadManager
        val engine = manager.createEngine()

        val channel = RegionEntitlementPolicy.updateCadence(container.entitlements.state.value)

        return try {
            engine.downloadAndInstall(
                manifest = manifest,
                requiresWifi = requiresWifi,
                channel = channel,
            ) { progress ->
                setProgress(
                    workDataOf(
                        KEY_REGION_ID to progress.regionId,
                        KEY_STATUS to progress.status.name,
                        KEY_DOWNLOADED_BYTES to progress.downloadedBytes,
                        KEY_TOTAL_BYTES to progress.totalBytes,
                        KEY_CURRENT_FILE to progress.currentFile,
                    ),
                )
            }
            Result.success(workDataOf(KEY_REGION_ID to manifest.regionId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val retryable = isRetryableFailure(e) && runAttemptCount < MAX_RETRY_ATTEMPTS
            if (retryable) {
                Result.retry()
            } else {
                val message = e.message ?: localized.getString(R.string.region_download_failed_generic)
                Result.failure(workDataOf(KEY_REGION_ID to manifest.regionId, KEY_ERROR to message))
            }
        }
    }

    companion object {
        const val WORK_TAG = "ridehud_region_download"
        const val KEY_REGION_ID = "region_id"
        const val KEY_MANIFEST_JSON = "manifest_json"
        const val KEY_REQUIRES_WIFI = "requires_wifi"
        const val KEY_STATUS = "status"
        const val KEY_DOWNLOADED_BYTES = "downloaded_bytes"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_CURRENT_FILE = "current_file"
        const val KEY_ERROR = "error"
        const val MAX_RETRY_ATTEMPTS = 3

        fun uniqueWorkName(regionId: String): String = "ridehud_region_download_$regionId"

        fun isRetryableFailure(error: Throwable): Boolean = when (error) {
            is ChecksumMismatchException -> false
            is ZstdDecompressionException -> false
            is InsufficientStorageException -> false
            is RegionQuotaExceededException -> false
            is ProMonthlyUpdatesRequiredException -> false
            is RegionBackendUnconfiguredException -> false
            is RegionDownloadGateException -> false
            is IllegalArgumentException -> false
            is RegionCatalogHttpException -> isRetryableRegionHttpStatus(error.statusCode)
            is HttpDownloadException -> error.retryable
            is IOException -> true
            else -> false
        }
    }
}
