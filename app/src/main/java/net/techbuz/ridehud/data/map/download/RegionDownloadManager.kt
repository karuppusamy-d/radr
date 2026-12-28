package net.techbuz.ridehud.data.map.download

import android.content.Context
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.EntitlementRepository
import net.techbuz.ridehud.data.map.OfflineRegionStore
import net.techbuz.ridehud.data.map.catalog.RegionCatalogClient
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.catalog.RegionCatalogJson
import net.techbuz.ridehud.data.map.catalog.RegionDates
import net.techbuz.ridehud.data.map.catalog.RegionDownloadGate
import net.techbuz.ridehud.data.map.catalog.RegionEntitlementPolicy
import net.techbuz.ridehud.data.map.catalog.RegionPackManifest
import net.techbuz.ridehud.data.settings.RideHudPreferencesRepository
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

// Seam around WorkManager so scheduling and cancellation logic can be tested without an Android process.
interface RegionWorkScheduler {
    fun enqueue(manifest: RegionPackManifest, wifiOnly: Boolean): UUID
    fun cancel(regionId: String)
}

class AndroidRegionWorkScheduler(private val context: Context) : RegionWorkScheduler {
    private val workManager: WorkManager get() = WorkManager.getInstance(context.applicationContext)

    override fun enqueue(manifest: RegionPackManifest, wifiOnly: Boolean): UUID {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .build()

        val request = OneTimeWorkRequestBuilder<RegionDownloadWorker>()
            .setConstraints(constraints)
            .setInputData(
                workDataOf(
                    RegionDownloadWorker.KEY_REGION_ID to manifest.regionId,
                    RegionDownloadWorker.KEY_MANIFEST_JSON to RegionCatalogJson.encodeManifest(manifest),
                    RegionDownloadWorker.KEY_REQUIRES_WIFI to wifiOnly,
                ),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
            .addTag(RegionDownloadWorker.WORK_TAG)
            .addTag(regionTag(manifest.regionId))
            .build()

        workManager.enqueueUniqueWork(
            RegionDownloadWorker.uniqueWorkName(manifest.regionId),
            ExistingWorkPolicy.REPLACE,
            request,
        )
        return request.id
    }

    override fun cancel(regionId: String) {
        workManager.cancelUniqueWork(RegionDownloadWorker.uniqueWorkName(regionId))
    }

    companion object {
        fun regionTag(regionId: String): String = "ridehud_region:$regionId"
    }
}

// Coordinates entitlement gating, storage checks, WorkManager background jobs, and live progress state.
class RegionDownloadManager(
    private val store: OfflineRegionStore,
    private val catalogClient: RegionCatalogClient,
    private val entitlements: EntitlementRepository,
    private val settingsRepository: RideHudPreferencesRepository,
    private val scheduler: RegionWorkScheduler,
    private val scope: CoroutineScope,
    private val availableBytesProvider: () -> Long,
    private val httpClient: OkHttpClient = OkHttpClient(),
    private val context: Context? = null,
) {
    constructor(
        context: Context,
        store: OfflineRegionStore,
        catalogClient: RegionCatalogClient,
        entitlements: EntitlementRepository,
        settingsRepository: RideHudPreferencesRepository,
        scope: CoroutineScope,
        httpClient: OkHttpClient = OkHttpClient(),
    ) : this(
        store = store,
        catalogClient = catalogClient,
        entitlements = entitlements,
        settingsRepository = settingsRepository,
        scheduler = AndroidRegionWorkScheduler(context.applicationContext),
        scope = scope,
        availableBytesProvider = { queryAllocatableBytes(context.applicationContext) },
        httpClient = httpClient,
        context = context.applicationContext,
    ) {
        observeWorkManager(context.applicationContext)
    }

    private fun localized(): Context? = context?.let(AppLocales::localizedContext)

    val wifiOnlyDownloads: StateFlow<Boolean> = settingsRepository.settings
        .map { it.wifiOnlyDownloads }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, true)

    private val _downloads = MutableStateFlow<Map<String, RegionDownloadProgress>>(restorePausedStaging())
    val downloads: StateFlow<Map<String, RegionDownloadProgress>> = _downloads.asStateFlow()

    private val _completedRegionIds = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val completedRegionIds: SharedFlow<String> = _completedRegionIds.asSharedFlow()

    // Finished and not deleted since. A finished download leaves [downloads] before its region is in the installed list.
    private val _finishedIds = MutableStateFlow<Set<String>>(emptySet())
    val finishedIds: StateFlow<Set<String>> = _finishedIds.asStateFlow()

    fun createEngine(): RegionPackDownloadEngine = RegionPackDownloadEngine(
        store = store,
        catalogClient = catalogClient,
        fileDownloader = ResumableFileDownloader(httpClient = httpClient),
        availableBytesProvider = availableBytesProvider,
        context = context,
    )

    // Only an explicit pause suppresses live work. Staging alone does not tell us if WorkManager is still running.
    private val paused = mutableSetOf<String>()
    private val workIds = mutableMapOf<String, UUID>()
    private val pendingManifests = mutableMapOf<String, Any>()

    suspend fun enqueueCatalogEntry(entry: RegionCatalogEntry): Result<Unit> =
        resolveAndEnqueue(entry.regionId, entry.toInlineManifestOrNull())

    private suspend fun resolveAndEnqueue(regionId: String, inline: RegionPackManifest? = null): Result<Unit> {
        // Cancel and newer requests must win even if the HTTP response arrives after staging was cleared.
        val request = Any()
        synchronized(this) { pendingManifests[regionId] = request }
        try {
            val result = inline?.let { Result.success(it) } ?: catalogClient.fetchManifest(regionId)
            return synchronized(this) {
                if (pendingManifests[regionId] !== request) throw CancellationException("Manifest request superseded")
                val manifest = result.getOrElse { return Result.failure(it) }
                if (manifest.regionId != regionId) {
                    val msg = localized()?.getString(R.string.region_download_manifest_mismatch, regionId)
                        ?: "Manifest does not match $regionId"
                    return Result.failure(IllegalArgumentException(msg))
                }
                enqueueDownload(manifest)
            }
        } finally {
            synchronized(this) { pendingManifests.remove(regionId, request) }
        }
    }

    suspend fun resumeOrRetry(regionId: String, fallbackEntry: RegionCatalogEntry? = null): Result<Unit> {
        val staged = store.loadStagingManifest(regionId)
        val entry = fallbackEntry?.takeIf { it.regionId == regionId }
        // A failed grant or checksum can mean the server has rotated builds since the last catalog refresh.
        if (_downloads.value[regionId]?.status == RegionDownloadStatus.FAILED && catalogClient.isRemoteConfigured) {
            return resolveAndEnqueue(regionId)
        }
        val availableDate = entry?.let { RegionDates.parseInstant(it.buildDate) }
        val stagedDate = staged?.let { RegionDates.parseInstant(it.buildDate) }
        val newerBuild = availableDate != null && stagedDate != null && availableDate > stagedDate
        if (staged != null && !newerBuild) {
            return resolveAndEnqueue(regionId, staged)
        }
        return resolveAndEnqueue(regionId, entry?.toInlineManifestOrNull())
    }

    @Synchronized
    fun enqueueDownload(manifest: RegionPackManifest): Result<Unit> = runCatching {
        manifest.validate().getOrThrow()
        pendingManifests.remove(manifest.regionId)

        val installedBuildDates = store.listInstalledPacks().associate { it.manifest.regionId to it.manifest.buildDate }
        val activeNewIds = _downloads.value.values
            .filter { (it.isActive || it.status == RegionDownloadStatus.PAUSED) && it.regionId !in installedBuildDates }
            .map { it.regionId }
            .toSet()

        val gate = RegionEntitlementPolicy.evaluateDownload(
            regionId = manifest.regionId,
            availableBuildDate = manifest.buildDate,
            installedPackBuildDates = installedBuildDates,
            activeNewDownloadIds = activeNewIds,
            entitlement = entitlements.state.value,
        )
        val ctx = localized()
        when (gate) {
            RegionDownloadGate.Allowed -> Unit
            is RegionDownloadGate.QuotaReached -> throw RegionDownloadGateException(
                gate = gate,
                message = ctx?.resources?.getQuantityString(
                    R.plurals.region_download_quota_gate,
                    gate.freeRegionQuota,
                    gate.freeRegionQuota,
                ) ?: "Free plan includes up to ${gate.freeRegionQuota} regional packs. Delete a pack or upgrade to RideHud Pro for unlimited regions.",
            )

            is RegionDownloadGate.UpdateLockedUntilQuarter -> throw RegionDownloadGateException(
                gate = gate,
                message = ctx?.getString(R.string.region_download_update_locked, gate.nextFreeEligibleDate)
                    ?: "Monthly map updates require RideHud Pro. Your next Free quarterly update unlocks on ${gate.nextFreeEligibleDate}.",
            )
        }

        val stagedBytes = store.stagedBytesFor(manifest)
        // The other downloads have not used all of their space yet.
        val promised = _downloads.value.values.filter { it.isActive && it.regionId != manifest.regionId }
            .mapNotNull { store.loadStagingManifest(it.regionId) }
            .sumOf(store::outstandingBytes)
        val budget = store.checkStorageBudget(manifest, (availableBytesProvider() - promised).coerceAtLeast(0L), stagedBytes)
        if (!budget.hasSufficientSpace) {
            val needMb = ctx?.let { RideHudFormat.megabytes(it, budget.requiredBytes) }
                ?: String.format(Locale.US, "%.0f MB", budget.requiredBytes / 1_048_576.0)
            val freeMb = ctx?.let { RideHudFormat.megabytes(it, budget.availableBytes) }
                ?: String.format(Locale.US, "%.0f MB", budget.availableBytes / 1_048_576.0)
            throw InsufficientStorageException(
                requiredBytes = budget.requiredBytes,
                availableBytes = budget.availableBytes,
                message = ctx?.getString(R.string.region_download_insufficient_storage, manifest.displayName, needMb, freeMb)
                    ?: "Not enough free storage for ${manifest.displayName} (needs $needMb, $freeMb free).",
            )
        }

        store.saveStagingManifest(manifest)
        val wifiOnly = wifiOnlyDownloads.value
        workIds[manifest.regionId] = scheduler.enqueue(manifest, wifiOnly)
        paused.remove(manifest.regionId)
        _downloads.update { current ->
            current + (
                manifest.regionId to RegionDownloadProgress(
                    regionId = manifest.regionId,
                    displayName = manifest.displayName,
                    status = RegionDownloadStatus.QUEUED,
                    downloadedBytes = stagedBytes,
                    totalBytes = manifest.totalCompressedBytes,
                    requiresWifi = wifiOnly,
                )
            )
        }
    }

    @Synchronized
    fun pauseDownload(regionId: String) {
        val current = _downloads.value[regionId] ?: return
        pendingManifests.remove(regionId)
        paused.add(regionId)
        _downloads.update { map ->
            map + (
                regionId to current.copy(
                    status = RegionDownloadStatus.PAUSED,
                    errorMessage = null,
                )
            )
        }
        scheduler.cancel(regionId)
    }

    fun resumeDownload(manifest: RegionPackManifest): Result<Unit> = enqueueDownload(manifest)

    fun retryDownload(manifest: RegionPackManifest): Result<Unit> = enqueueDownload(manifest)

    @Synchronized
    fun cancelDownload(regionId: String) {
        pendingManifests.remove(regionId)
        paused.remove(regionId)
        workIds.remove(regionId)
        scheduler.cancel(regionId)
        store.clearStaging(regionId)
        _finishedIds.update { it - regionId }
        _downloads.update { it - regionId }
    }

    fun setWifiOnly(enabled: Boolean) {
        scope.launch {
            settingsRepository.setWifiOnlyDownloads(enabled)
            updateNetworkConstraints(enabled)
        }
    }

    @Synchronized
    private fun updateNetworkConstraints(enabled: Boolean) {
        for ((regionId, current) in _downloads.value) {
            if (current.requiresWifi == enabled || !current.isActive || current.status == RegionDownloadStatus.EXTRACTING) continue
            val manifest = store.loadStagingManifest(regionId) ?: continue
            workIds[regionId] = scheduler.enqueue(manifest, enabled)
            _downloads.update { it + (regionId to current.copy(status = RegionDownloadStatus.QUEUED, requiresWifi = enabled)) }
        }
    }

    private fun restorePausedStaging(): Map<String, RegionDownloadProgress> =
        store.listPendingStagingManifests().associate { manifest ->
            manifest.regionId to RegionDownloadProgress(
                regionId = manifest.regionId,
                displayName = manifest.displayName,
                status = RegionDownloadStatus.PAUSED,
                downloadedBytes = store.stagedBytesFor(manifest),
                totalBytes = manifest.totalCompressedBytes,
                requiresWifi = true,
            )
        }

    private fun observeWorkManager(context: Context) {
        scope.launch {
            val workManager = try {
                WorkManager.getInstance(context)
            } catch (_: IllegalStateException) {
                // Headless Robolectric runs may construct AppContainer without initializing WorkManager.
                return@launch
            }
            workManager
                .getWorkInfosByTagFlow(RegionDownloadWorker.WORK_TAG)
                .collect { infos ->
                    reconcileWorkInfos(infos)
                }
        }
    }

    @Synchronized
    internal fun reconcileWorkInfos(infos: List<WorkInfo>) {
        // WorkManager can deliver a previous request's terminal state after a replacement was scheduled.
        for (info in infos.sortedBy { it.state.isFinished }) {
            val regionId = info.tags.firstOrNull { it.startsWith("ridehud_region:") }?.removePrefix("ridehud_region:") ?: continue
            val current = _downloads.value[regionId] ?: continue
            if (regionId in paused || info.state == WorkInfo.State.CANCELLED) continue
            if (workIds.getOrPut(regionId) { info.id } != info.id) continue
            val progress = current.copy(requiresWifi = info.constraints.requiredNetworkType == NetworkType.UNMETERED)
            val next = when (info.state) {
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> progress.copy(status = RegionDownloadStatus.QUEUED)
                WorkInfo.State.RUNNING -> {
                    val data = info.progress
                    val status = data.getString(RegionDownloadWorker.KEY_STATUS)
                    progress.copy(
                        status = RegionDownloadStatus.entries.find { it.name == status } ?: RegionDownloadStatus.DOWNLOADING,
                        downloadedBytes = data.getLong(RegionDownloadWorker.KEY_DOWNLOADED_BYTES, progress.downloadedBytes),
                        totalBytes = data.getLong(RegionDownloadWorker.KEY_TOTAL_BYTES, progress.totalBytes),
                        currentFile = data.getString(RegionDownloadWorker.KEY_CURRENT_FILE),
                        errorMessage = null,
                    )
                }
                WorkInfo.State.SUCCEEDED -> {
                    workIds.remove(regionId)
                    // First, so a reader that misses the download already finds it here.
                    _finishedIds.update { it + regionId }
                    _downloads.update { it - regionId }
                    _completedRegionIds.tryEmit(regionId)
                    continue
                }
                WorkInfo.State.FAILED -> {
                    if (current.status == RegionDownloadStatus.FAILED) continue
                    // Checksum cleanup can remove a complete partial after the last progress event.
                    progress.copy(
                        status = RegionDownloadStatus.FAILED,
                        downloadedBytes = store.retainedStagingBytes(regionId),
                        errorMessage = info.outputData.getString(RegionDownloadWorker.KEY_ERROR)
                            ?: localized()?.getString(R.string.region_download_failed)
                            ?: "Download failed",
                    )
                }
                WorkInfo.State.CANCELLED -> continue
            }
            _downloads.update { it + (regionId to next) }
        }
    }

    companion object {
        fun queryAllocatableBytes(context: Context): Long = runCatching {
            val filesDir: File = context.filesDir
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val storage = context.getSystemService(StorageManager::class.java)
                storage.getAllocatableBytes(storage.getUuidForPath(filesDir))
            } else {
                StatFs(filesDir.path).availableBytes
            }
        }.getOrDefault(0L)
    }
}
