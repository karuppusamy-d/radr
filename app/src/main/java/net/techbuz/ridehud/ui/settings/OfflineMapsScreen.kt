package net.techbuz.ridehud.ui.settings

import android.content.Context
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.map.InstalledRegion
import net.techbuz.ridehud.data.map.RegionSource
import net.techbuz.ridehud.data.map.catalog.RegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.catalog.RegionDates
import net.techbuz.ridehud.data.map.catalog.RegionDownloadGate
import net.techbuz.ridehud.data.map.catalog.RegionEntitlementPolicy
import net.techbuz.ridehud.data.map.catalog.RegionUpdateStatus
import net.techbuz.ridehud.data.map.download.RegionDownloadProgress
import net.techbuz.ridehud.data.map.download.RegionDownloadStatus
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.ButtonLabel
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SectionHeading
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.components.SyncBadge
import net.techbuz.ridehud.ui.components.SyncTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import java.util.Locale

data class OfflineMapsUiState(
    val regions: List<InstalledRegion>,
    val catalog: RegionCatalog = RegionCatalog(),
    val catalogLoading: Boolean = false,
    val downloads: Map<String, RegionDownloadProgress> = emptyMap(),
    val entitlement: EntitlementState = EntitlementState(
        tier = RideHudTier.FREE,
        channel = DistributionChannel.FOSS,
        billingAvailable = false,
    ),
    val wifiOnlyDownloads: Boolean = true,
    val suggestMaps: Boolean = true,
    val mapPromptSnoozedUntilMs: Long = 0L,
)

data class OfflineMapsActions(
    val onDeleteRegion: (String) -> Unit,
    val onOpenPlans: (() -> Unit)? = null,
    val onImportRegion: () -> Unit,
    val onRefreshCatalog: () -> Unit = {},
    val onDownloadRegion: (RegionCatalogEntry) -> Unit = {},
    val onPauseDownload: (String) -> Unit = {},
    val onResumeDownload: (String, RegionCatalogEntry?) -> Unit = { _, _ -> },
    val onRetryDownload: (String, RegionCatalogEntry?) -> Unit = { _, _ -> },
    val onCancelDownload: (String) -> Unit = {},
    val onWifiOnlyDownloads: (Boolean) -> Unit = {},
    val onSuggestMaps: (Boolean) -> Unit = {},
)

internal fun suggestMapsSubtitle(context: Context, enabled: Boolean, snoozedUntilMs: Long, nowMs: Long): String {
    val locale = AppLocales.effectiveLocale(context)
    return when {
        !enabled -> context.getString(R.string.offline_suggest_off)
        snoozedUntilMs > nowMs -> context.getString(
            R.string.offline_suggest_next_reminder,
            DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(snoozedUntilMs)),
        )
        else -> context.getString(R.string.offline_suggest_ask)
    }
}

// Counts cache the system may clear for us, which plain usable space leaves out.
private fun allocatableBytes(context: Context): Long = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val storage = context.getSystemService(StorageManager::class.java)
        storage.getAllocatableBytes(storage.getUuidForPath(context.filesDir))
    } else {
        StatFs(context.filesDir.path).availableBytes
    }
}.getOrDefault(0L)

@Composable
fun OfflineMapsContent(
    state: OfflineMapsUiState,
    actions: OfflineMapsActions,
) {
    var confirmDelete by remember { mutableStateOf<InstalledRegion?>(null) }
    val regions = state.regions
    val totalBytes = regions.sumOf { it.sizeBytes }
    val context = LocalContext.current
    val effectiveLocale = AppLocales.effectiveLocale(context)
    val percentFormat = remember(effectiveLocale) {
        NumberFormat.getPercentInstance(effectiveLocale).apply { maximumFractionDigits = 0 }
    }
    val freeBytes by produceState(initialValue = 0L, regions) {
        value = withContext(Dispatchers.IO) { allocatableBytes(context) }
    }
    val catalogById = remember(state.catalog) { state.catalog.regions.associateBy { it.regionId } }
    val installedPackBuildDates = remember(regions) {
        regions.mapNotNull { r ->
            val id = r.regionId
            val date = r.buildDate
            if (r.source == RegionSource.CATALOG_PACK && id != null && date != null) id to date else null
        }.toMap()
    }
    val activeNewDownloadIds = remember(state.downloads, installedPackBuildDates) {
        state.downloads.values
            .filter { (it.isActive || it.status == RegionDownloadStatus.PAUSED) && it.regionId !in installedPackBuildDates }
            .map { it.regionId }
            .toSet()
    }
    val unlimitedDownloads = state.entitlement.hasAccess(ProFeature.UNLIMITED_REGION_DOWNLOADS)
    val monthlyUpdates = state.entitlement.hasAccess(ProFeature.MONTHLY_MAP_UPDATES)

    StorageAndPlanCard(
        totalBytes = totalBytes,
        freeBytes = freeBytes,
        installedPackCount = installedPackBuildDates.size,
        freeQuota = state.entitlement.freeRegionQuota,
        unlimitedDownloads = unlimitedDownloads,
        monthlyUpdates = monthlyUpdates,
        wifiOnlyDownloads = state.wifiOnlyDownloads,
        onWifiOnlyDownloads = actions.onWifiOnlyDownloads,
        suggestMaps = state.suggestMaps,
        suggestMapsSubtitle = suggestMapsSubtitle(context, state.suggestMaps, state.mapPromptSnoozedUntilMs, System.currentTimeMillis()),
        onSuggestMaps = actions.onSuggestMaps,
    )

    if (!unlimitedDownloads && actions.onOpenPlans != null) {
        FilledTonalButton(onClick = actions.onOpenPlans) { ButtonLabel(stringResource(R.string.offline_compare_pro_plans)) }
    }

    val activeDownloads = state.downloads.values.sortedBy { it.displayName.lowercase(effectiveLocale) }
    if (activeDownloads.isNotEmpty()) {
        SectionHeading(stringResource(R.string.offline_section_active_downloads))
        SurfaceGroup {
            activeDownloads.forEachIndexed { index, download ->
                if (index > 0) GroupDivider()
                DownloadProgressRow(
                    progress = download,
                    entry = catalogById[download.regionId],
                    percentFormat = percentFormat,
                    actions = actions,
                )
            }
        }
    }

    SectionHeading(stringResource(R.string.offline_section_downloaded_regions))
    if (regions.isNotEmpty()) {
        Text(
            stringResource(R.string.offline_downloaded_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    SurfaceGroup {
        if (regions.isEmpty()) {
            Text(
                stringResource(R.string.offline_empty_state),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(18.dp),
            )
        }
        regions.forEachIndexed { index, region ->
            if (index > 0) GroupDivider()
            val catalogEntry = region.regionId?.let { catalogById[it] }
            val updateStatus = if (region.source == RegionSource.CATALOG_PACK && catalogEntry != null) {
                RegionEntitlementPolicy.evaluateUpdate(region.buildDate, catalogEntry.buildDate, state.entitlement)
            } else {
                RegionUpdateStatus.UpToDate
            }
            val subtitle = buildInstalledRegionSubtitle(context, region, updateStatus)
            RideHudListItem(
                title = region.displayName,
                subtitle = subtitle,
                leadingIcon = if (region.source == RegionSource.CATALOG_PACK) RideHudIcons.Database else RideHudIcons.Map,
                trailing = {
                    if (catalogEntry != null && updateStatus is RegionUpdateStatus.UpdateAvailable) {
                        FilledTonalButton(
                            onClick = { actions.onDownloadRegion(catalogEntry) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) { Text(stringResource(R.string.common_update)) }
                    } else if (catalogEntry != null && updateStatus is RegionUpdateStatus.ProMonthlyUpdateLocked) {
                        SyncBadge(stringResource(R.string.offline_badge_pro_update), SyncTone.QUEUED)
                    }
                    IconButton(onClick = { confirmDelete = region }) {
                        Icon(
                            RideHudIcons.Trash,
                            contentDescription = stringResource(R.string.offline_delete_cd, region.displayName),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                },
            )
        }
    }

    RegionalCatalogSection(
        catalog = state.catalog,
        catalogLoading = state.catalogLoading,
        entitlement = state.entitlement,
        installedPackBuildDates = installedPackBuildDates,
        activeNewDownloadIds = activeNewDownloadIds,
        downloads = state.downloads,
        effectiveLocale = effectiveLocale,
        percentFormat = percentFormat,
        actions = actions,
    )

    Button(onClick = actions.onImportRegion, modifier = Modifier.fillMaxWidth()) {
        ButtonLabel(stringResource(R.string.offline_import_button))
    }
    Text(
        stringResource(R.string.offline_import_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    confirmDelete?.let { region ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.offline_delete_dialog_title, region.displayName)) },
            text = {
                Text(
                    if (region.source == RegionSource.CATALOG_PACK) {
                        stringResource(R.string.offline_delete_dialog_catalog_body, region.displayName)
                    } else {
                        stringResource(R.string.offline_delete_dialog_manual_body)
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    actions.onDeleteRegion(region.fileName)
                }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

@Composable
private fun StorageAndPlanCard(
    totalBytes: Long,
    freeBytes: Long,
    installedPackCount: Int,
    freeQuota: Int,
    unlimitedDownloads: Boolean,
    monthlyUpdates: Boolean,
    wifiOnlyDownloads: Boolean,
    onWifiOnlyDownloads: (Boolean) -> Unit,
    suggestMaps: Boolean,
    suggestMapsSubtitle: String,
    onSuggestMaps: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.offline_storage_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (freeBytes > 0) {
                        stringResource(
                            R.string.offline_storage_used_and_free,
                            RideHudFormat.storage(context, totalBytes),
                            RideHudFormat.storage(context, freeBytes),
                        )
                    } else {
                        stringResource(R.string.offline_storage_used, RideHudFormat.storage(context, totalBytes))
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            LinearProgressIndicator(
                progress = { if (totalBytes + freeBytes > 0) (totalBytes.toFloat() / (totalBytes + freeBytes)).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                drawStopIndicator = {},
            )
            FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (unlimitedDownloads) {
                        stringResource(R.string.offline_quota_unlimited)
                    } else {
                        stringResource(R.string.offline_quota_free, installedPackCount, freeQuota)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
                SyncBadge(
                    text = stringResource(if (monthlyUpdates) R.string.offline_badge_monthly_updates else R.string.offline_badge_quarterly_updates),
                    tone = if (monthlyUpdates) SyncTone.OK else SyncTone.GUEST,
                )
            }
            Text(
                stringResource(R.string.offline_storage_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        GroupDivider()
        RideHudListItem(
            title = stringResource(R.string.offline_wifi_only_title),
            subtitle = stringResource(R.string.offline_wifi_only_subtitle),
            leadingIcon = RideHudIcons.Cloud,
            trailing = {
                Switch(checked = wifiOnlyDownloads, onCheckedChange = onWifiOnlyDownloads)
            },
        )
        GroupDivider()
        RideHudListItem(
            title = stringResource(R.string.offline_suggest_maps_title),
            subtitle = suggestMapsSubtitle,
            leadingIcon = RideHudIcons.Download,
            trailing = {
                Switch(checked = suggestMaps, onCheckedChange = onSuggestMaps)
            },
        )
    }
}

@Composable
private fun DownloadProgressRow(
    progress: RegionDownloadProgress,
    entry: RegionCatalogEntry?,
    percentFormat: NumberFormat,
    actions: OfflineMapsActions,
) {
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(progress.displayName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    formatDownloadStatusLine(context, progress),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (progress.status == RegionDownloadStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                when (progress.status) {
                    RegionDownloadStatus.QUEUED,
                    RegionDownloadStatus.DOWNLOADING,
                    -> {
                        IconButton(onClick = { actions.onPauseDownload(progress.regionId) }) {
                            Icon(RideHudIcons.Pause, contentDescription = stringResource(R.string.offline_pause_cd, progress.displayName))
                        }
                    }

                    RegionDownloadStatus.PAUSED -> {
                        IconButton(onClick = { actions.onResumeDownload(progress.regionId, entry) }) {
                            Icon(
                                RideHudIcons.Play,
                                contentDescription = stringResource(R.string.offline_resume_cd, progress.displayName),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }

                    RegionDownloadStatus.FAILED -> {
                        IconButton(onClick = { actions.onRetryDownload(progress.regionId, entry) }) {
                            Icon(
                                RideHudIcons.Refresh,
                                contentDescription = stringResource(R.string.offline_retry_cd, progress.displayName),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }

                    RegionDownloadStatus.VERIFYING,
                    RegionDownloadStatus.EXTRACTING,
                    RegionDownloadStatus.COMPLETED,
                    RegionDownloadStatus.CANCELLED,
                    -> Unit
                }
                IconButton(onClick = { actions.onCancelDownload(progress.regionId) }) {
                    Icon(
                        RideHudIcons.Close,
                        contentDescription = stringResource(R.string.offline_cancel_cd, progress.displayName),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        when (progress.status) {
            RegionDownloadStatus.VERIFYING,
            RegionDownloadStatus.EXTRACTING,
            -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape))

            else -> LinearProgressIndicator(
                progress = { progress.progressFraction },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                drawStopIndicator = {},
            )
        }
        FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                stringResource(
                    R.string.offline_bytes_progress,
                    RideHudFormat.storage(context, progress.downloadedBytes),
                    RideHudFormat.storage(context, progress.totalBytes),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                percentFormat.format(progress.progressFraction.coerceIn(0f, 1f)),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun RegionalCatalogSection(
    catalog: RegionCatalog,
    catalogLoading: Boolean,
    entitlement: EntitlementState,
    installedPackBuildDates: Map<String, String>,
    activeNewDownloadIds: Set<String>,
    downloads: Map<String, RegionDownloadProgress>,
    effectiveLocale: Locale,
    percentFormat: NumberFormat,
    actions: OfflineMapsActions,
) {
    val context = LocalContext.current
    var filterQuery by rememberSaveable { mutableStateOf("") }
    var selectedCountryCode by rememberSaveable { mutableStateOf<String?>(null) }
    val groups = remember(catalog, effectiveLocale) {
        catalog.groupedByCountry().map { group ->
            val localizedCountry = group.regions.firstOrNull()?.countryName?.trim()?.takeIf { it.isNotEmpty() }
                ?: Locale.Builder().setRegion(group.countryCode.uppercase(Locale.ROOT)).build()
                    .getDisplayCountry(effectiveLocale)
                    .ifBlank { group.countryCode }
            group.copy(
                countryName = localizedCountry,
                regions = group.regions.sortedBy { it.displayName.lowercase(effectiveLocale) },
            )
        }.sortedBy { it.countryName.lowercase(effectiveLocale) }
    }
    val filteredGroups = remember(groups, filterQuery, selectedCountryCode, effectiveLocale) {
        val query = filterQuery.trim().lowercase(effectiveLocale)
        val wireQuery = filterQuery.trim().lowercase(Locale.ROOT)
        groups
            .filter { selectedCountryCode == null || it.countryCode == selectedCountryCode }
            .mapNotNull { group ->
                val matchesCountry = query.isEmpty() ||
                    group.countryName.lowercase(effectiveLocale).contains(query) ||
                    group.countryCode.lowercase(Locale.ROOT) == wireQuery
                val matchedRegions = if (matchesCountry) {
                    group.regions
                } else {
                    group.regions.filter {
                        it.displayName.lowercase(effectiveLocale).contains(query) ||
                            it.regionId.lowercase(Locale.ROOT).contains(wireQuery)
                    }
                }
                if (matchedRegions.isEmpty()) null else group.copy(regions = matchedRegions)
            }
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        SectionHeading(stringResource(R.string.offline_section_catalog), Modifier.weight(1f))
        IconButton(onClick = actions.onRefreshCatalog, enabled = !catalogLoading) {
            Icon(
                RideHudIcons.Refresh,
                contentDescription = stringResource(R.string.offline_refresh_catalog_cd),
                modifier = Modifier.size(18.dp),
            )
        }
    }

    OutlinedTextField(
        value = filterQuery,
        onValueChange = { filterQuery = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text(stringResource(R.string.offline_filter_placeholder)) },
        leadingIcon = { Icon(RideHudIcons.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
        trailingIcon = if (filterQuery.isNotEmpty()) {
            {
                IconButton(onClick = { filterQuery = "" }) {
                    Icon(
                        RideHudIcons.Close,
                        contentDescription = stringResource(R.string.offline_clear_filter_cd),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        } else {
            null
        },
    )

    if (groups.size > 1) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = selectedCountryCode == null,
                onClick = { selectedCountryCode = null },
                label = { Text(stringResource(R.string.common_all)) },
            )
            groups.forEach { group ->
                FilterChip(
                    selected = selectedCountryCode == group.countryCode,
                    onClick = { selectedCountryCode = if (selectedCountryCode == group.countryCode) null else group.countryCode },
                    label = { Text(group.countryName) },
                )
            }
        }
    }

    if (filteredGroups.isEmpty()) {
        SurfaceGroup {
            Text(
                if (catalogLoading) {
                    stringResource(R.string.offline_catalog_loading)
                } else {
                    stringResource(R.string.offline_catalog_empty, filterQuery)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(18.dp),
            )
        }
        return
    }

    filteredGroups.forEach { group ->
        Text(
            stringResource(R.string.offline_country_header, group.countryName, group.regions.size),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
        )
        SurfaceGroup {
            group.regions.forEachIndexed { index, entry ->
                if (index > 0) GroupDivider()
                val download = downloads[entry.regionId]
                val installedBuild = installedPackBuildDates[entry.regionId]
                val updateStatus = RegionEntitlementPolicy.evaluateUpdate(installedBuild, entry.buildDate, entitlement)
                val gate = RegionEntitlementPolicy.evaluateDownload(
                    regionId = entry.regionId,
                    availableBuildDate = entry.buildDate,
                    installedPackBuildDates = installedPackBuildDates,
                    activeNewDownloadIds = activeNewDownloadIds,
                    entitlement = entitlement,
                )
                val shortDate = RegionDates.formatShortDate(entry.buildDate)
                val baseSubtitle = stringResource(
                    R.string.offline_catalog_entry_subtitle,
                    RideHudFormat.storage(context, entry.resolvedDownloadBytes),
                    RideHudFormat.storage(context, entry.resolvedInstallBytes),
                    shortDate,
                )
                val subtitle = when (updateStatus) {
                    is RegionUpdateStatus.ProMonthlyUpdateLocked -> stringResource(
                        R.string.offline_catalog_entry_pro_update_subtitle,
                        baseSubtitle,
                        updateStatus.nextFreeEligibleDate,
                    )
                    else -> baseSubtitle
                }
                RideHudListItem(
                    title = entry.displayName,
                    subtitle = subtitle,
                    leadingIcon = RideHudIcons.Globe,
                    trailing = {
                        when {
                            download != null -> {
                                val badgeText = when (download.status) {
                                    RegionDownloadStatus.PAUSED -> stringResource(R.string.offline_status_paused_short)
                                    RegionDownloadStatus.FAILED -> stringResource(R.string.offline_status_failed_short)
                                    RegionDownloadStatus.VERIFYING -> stringResource(R.string.offline_status_verify_short)
                                    RegionDownloadStatus.EXTRACTING -> stringResource(R.string.offline_status_unpack_short)
                                    else -> percentFormat.format(download.progressFraction.coerceIn(0f, 1f))
                                }
                                SyncBadge(badgeText, SyncTone.QUEUED)
                            }

                            updateStatus is RegionUpdateStatus.UpToDate -> {
                                SyncBadge(stringResource(R.string.offline_status_installed), SyncTone.OK)
                            }

                            updateStatus is RegionUpdateStatus.UpdateAvailable -> {
                                FilledTonalButton(
                                    onClick = { actions.onDownloadRegion(entry) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) { Text(stringResource(R.string.common_update)) }
                            }

                            updateStatus is RegionUpdateStatus.ProMonthlyUpdateLocked -> {
                                TextButton(onClick = { actions.onDownloadRegion(entry) }) {
                                    SyncBadge(stringResource(R.string.badge_pro), SyncTone.QUEUED)
                                }
                            }

                            gate is RegionDownloadGate.QuotaReached -> {
                                TextButton(onClick = { actions.onDownloadRegion(entry) }) {
                                    SyncBadge(
                                        stringResource(R.string.offline_badge_quota, gate.usedSlots, gate.freeRegionQuota),
                                        SyncTone.GUEST,
                                    )
                                }
                            }

                            else -> {
                                IconButton(onClick = { actions.onDownloadRegion(entry) }) {
                                    Icon(
                                        RideHudIcons.Download,
                                        contentDescription = stringResource(R.string.offline_download_cd, entry.displayName),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

private fun buildInstalledRegionSubtitle(context: Context, region: InstalledRegion, updateStatus: RegionUpdateStatus): String {
    val size = RideHudFormat.storage(context, region.sizeBytes)
    if (region.source != RegionSource.CATALOG_PACK) {
        return context.getString(R.string.offline_installed_manual_subtitle, size)
    }
    val build = region.buildDate?.let {
        context.getString(R.string.offline_installed_build, RegionDates.formatShortDate(it))
    } ?: context.getString(R.string.offline_installed_verified)
    return when (updateStatus) {
        is RegionUpdateStatus.UpdateAvailable -> context.getString(
            R.string.offline_installed_update_ready,
            size,
            build,
            RegionDates.formatShortDate(updateStatus.availableBuildDate),
        )
        is RegionUpdateStatus.ProMonthlyUpdateLocked -> context.getString(
            R.string.offline_installed_pro_update,
            size,
            build,
            updateStatus.nextFreeEligibleDate,
        )
        else -> context.getString(R.string.offline_installed_complete, size, build)
    }
}

private fun formatDownloadStatusLine(context: Context, progress: RegionDownloadProgress): String = when (progress.status) {
    RegionDownloadStatus.QUEUED -> progress.errorMessage ?: context.getString(
        if (progress.requiresWifi) R.string.offline_download_queued_wifi else R.string.offline_download_queued,
    )
    RegionDownloadStatus.DOWNLOADING -> progress.currentFile?.let {
        context.getString(R.string.offline_download_downloading_file, it)
    } ?: context.getString(R.string.offline_download_downloading)
    RegionDownloadStatus.VERIFYING -> progress.currentFile?.let {
        context.getString(R.string.offline_download_verifying_file, it)
    } ?: context.getString(R.string.offline_download_verifying)
    RegionDownloadStatus.EXTRACTING -> context.getString(R.string.offline_download_extracting)
    RegionDownloadStatus.PAUSED -> context.getString(R.string.offline_download_paused)
    RegionDownloadStatus.COMPLETED -> context.getString(R.string.offline_status_installed)
    RegionDownloadStatus.FAILED -> progress.errorMessage ?: context.getString(R.string.offline_download_failed)
    RegionDownloadStatus.CANCELLED -> context.getString(R.string.offline_download_canceled)
}
