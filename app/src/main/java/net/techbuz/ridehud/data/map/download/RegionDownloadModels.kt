package net.techbuz.ridehud.data.map.download

import net.techbuz.ridehud.data.map.catalog.RegionDownloadGate
import java.io.IOException

enum class RegionDownloadStatus {
    QUEUED,
    DOWNLOADING,
    VERIFYING,
    EXTRACTING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class RegionDownloadProgress(
    val regionId: String,
    val displayName: String,
    val status: RegionDownloadStatus,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val currentFile: String? = null,
    val errorMessage: String? = null,
    val requiresWifi: Boolean = true,
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f) else 0f

    val isActive: Boolean
        get() = status == RegionDownloadStatus.QUEUED ||
            status == RegionDownloadStatus.DOWNLOADING ||
            status == RegionDownloadStatus.VERIFYING ||
            status == RegionDownloadStatus.EXTRACTING
}

class InsufficientStorageException(
    val requiredBytes: Long,
    val availableBytes: Long,
    message: String,
) : IOException(message)

internal fun isRetryableRegionHttpStatus(code: Int): Boolean =
    code == 408 || code == 429 || code in 500..599

class HttpDownloadException(
    val statusCode: Int,
    val retryable: Boolean,
    message: String,
) : IOException(message)

class RegionDownloadGateException(
    val gate: RegionDownloadGate,
    message: String,
) : IllegalStateException(message)
