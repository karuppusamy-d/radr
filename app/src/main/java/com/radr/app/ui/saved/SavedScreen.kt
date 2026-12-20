package com.radr.app.ui.saved

import android.content.Context
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.radr.app.data.entitlement.DistributionChannel
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.ProFeature
import com.radr.app.data.entitlement.RadrTier
import com.radr.app.data.map.InstalledRegion
import com.radr.app.data.map.RegionSource
import com.radr.app.data.map.catalog.RegionCatalog
import com.radr.app.data.map.catalog.RegionCatalogEntry
import com.radr.app.data.map.catalog.RegionDates
import com.radr.app.data.map.catalog.RegionDownloadGate
import com.radr.app.data.map.catalog.RegionEntitlementPolicy
import com.radr.app.data.map.catalog.RegionUpdateStatus
import com.radr.app.data.map.download.RegionDownloadProgress
import com.radr.app.data.map.download.RegionDownloadStatus
import com.radr.app.data.pins.SavedPin
import com.radr.app.data.ridelog.RideLogEntry
import com.radr.app.ui.RadrFormat
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SurfaceGroup
import com.radr.app.ui.components.SyncBadge
import com.radr.app.ui.components.SyncTone
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.UnitSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

enum class SavedTab(val title: String) { PINS("Saved Pins"), MAPS("Offline Maps"), RIDES("Ride Log") }

data class OfflineMapsUiState(
    val regions: List<InstalledRegion>,
    val activeRegionName: String?,
    val catalog: RegionCatalog = RegionCatalog(),
    val catalogLoading: Boolean = false,
    val downloads: Map<String, RegionDownloadProgress> = emptyMap(),
    val entitlement: EntitlementState = EntitlementState(
        tier = RadrTier.FREE,
        channel = DistributionChannel.FOSS,
        billingAvailable = false,
    ),
    val wifiOnlyDownloads: Boolean = true,
)

data class SavedActions(
    val onTab: (SavedTab) -> Unit,
    val onRouteToPin: (SavedPin) -> Unit,
    val onRemovePin: (String) -> Unit,
    val onDropPin: () -> Unit,
    val onImportGpx: () -> Unit,
    val onSelectRegion: (String) -> Unit,
    val onDeleteRegion: (String) -> Unit,
    val onImportRegion: () -> Unit,
    val onRefreshCatalog: () -> Unit = {},
    val onDownloadRegion: (RegionCatalogEntry) -> Unit = {},
    val onPauseDownload: (String) -> Unit = {},
    val onResumeDownload: (String, RegionCatalogEntry?) -> Unit = { _, _ -> },
    val onRetryDownload: (String, RegionCatalogEntry?) -> Unit = { _, _ -> },
    val onCancelDownload: (String) -> Unit = {},
    val onWifiOnlyDownloads: (Boolean) -> Unit = {},
    val onExportRide: (String) -> Unit,
    val onRemoveRide: (String) -> Unit,
    val onOpenAccount: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedScreen(
    tab: SavedTab,
    pins: List<SavedPin>,
    mapsState: OfflineMapsUiState,
    rides: List<RideLogEntry>,
    units: UnitSystem,
    syncLabel: String,
    actions: SavedActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var confirmDelete by remember { mutableStateOf<InstalledRegion?>(null) }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Saved & Maps", fontWeight = FontWeight.SemiBold) },
            actions = { TextButton(onClick = actions.onOpenAccount) { Text(syncLabel) } },
        )
        PrimaryTabRow(selectedTabIndex = tab.ordinal) {
            SavedTab.entries.forEach { t ->
                Tab(selected = t == tab, onClick = { actions.onTab(t) }, text = { Text(t.title) })
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (tab) {
                SavedTab.PINS -> PinsTab(pins, actions)
                SavedTab.MAPS -> MapsTab(mapsState, actions, onDelete = { confirmDelete = it })
                SavedTab.RIDES -> RidesTab(rides, units, actions)
            }
        }
    }

    confirmDelete?.let { region ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete ${region.displayName}?") },
            text = {
                Text(
                    if (region.source == RegionSource.CATALOG_PACK) {
                        "This removes the offline map, routing tiles, and places index for ${region.displayName}. You can download it again later."
                    } else {
                        "The offline map file is removed from this phone. You can import it again later."
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    actions.onDeleteRegion(region.fileName)
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EmptyText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(18.dp))
}

@Composable
private fun PinsTab(pins: List<SavedPin>, actions: SavedActions) {
    SurfaceGroup {
        if (pins.isEmpty()) {
            EmptyText("No saved pins yet. Long-press the Explore map, then tap the bookmark to save a destination.")
        }
        pins.forEachIndexed { index, pin ->
            if (index > 0) GroupDivider()
            val source = when (pin.source) {
                SavedPin.SOURCE_GPX -> "GPX"
                SavedPin.SOURCE_SEARCH -> "Search"
                else -> "Map pin"
            }
            RadrListItem(
                title = pin.label,
                subtitle = String.format(Locale.US, "%s | %.4f, %.4f", source, pin.latitude, pin.longitude),
                leadingIcon = RadrIcons.Bookmark,
                onClick = { actions.onRouteToPin(pin) },
                trailing = {
                    IconButton(onClick = { actions.onRemovePin(pin.id) }) {
                        Icon(RadrIcons.Trash, contentDescription = "Remove ${pin.label}", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )
        }
    }
    FilledTonalButton(onClick = actions.onDropPin, modifier = Modifier.fillMaxWidth()) { Text("Drop New Pin on Explore Map") }
    TextButton(onClick = actions.onImportGpx, modifier = Modifier.fillMaxWidth()) { Text("Import GPX Waypoints") }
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
private fun MapsTab(
    state: OfflineMapsUiState,
    actions: SavedActions,
    onDelete: (InstalledRegion) -> Unit,
) {
    val regions = state.regions
    val totalBytes = regions.sumOf { it.sizeBytes }
    val context = LocalContext.current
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
    )

    val activeDownloads = state.downloads.values.sortedBy { it.displayName.lowercase(Locale.US) }
    if (activeDownloads.isNotEmpty()) {
        SectionHeading("Active Downloads")
        SurfaceGroup {
            activeDownloads.forEachIndexed { index, download ->
                if (index > 0) GroupDivider()
                DownloadProgressRow(
                    progress = download,
                    entry = catalogById[download.regionId],
                    actions = actions,
                )
            }
        }
    }

    SectionHeading("Installed Regions")
    SurfaceGroup {
        if (regions.isEmpty()) EmptyText("No offline regions installed yet. Download a regional pack below or import a .pmtiles file.")
        regions.forEachIndexed { index, region ->
            if (index > 0) GroupDivider()
            val active = region.fileName == state.activeRegionName
            val catalogEntry = region.regionId?.let { catalogById[it] }
            val updateStatus = if (region.source == RegionSource.CATALOG_PACK && catalogEntry != null) {
                RegionEntitlementPolicy.evaluateUpdate(region.buildDate, catalogEntry.buildDate, state.entitlement)
            } else {
                RegionUpdateStatus.UpToDate
            }
            val subtitle = buildInstalledRegionSubtitle(region, updateStatus)
            RadrListItem(
                title = if (active) "${region.displayName} (Active)" else region.displayName,
                subtitle = subtitle,
                leadingIcon = if (region.source == RegionSource.CATALOG_PACK) RadrIcons.Database else RadrIcons.Map,
                titleColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                onClick = { actions.onSelectRegion(region.fileName) },
                trailing = {
                    if (catalogEntry != null && updateStatus is RegionUpdateStatus.UpdateAvailable) {
                        FilledTonalButton(
                            onClick = { actions.onDownloadRegion(catalogEntry) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) { Text("Update") }
                    } else if (catalogEntry != null && updateStatus is RegionUpdateStatus.ProMonthlyUpdateLocked) {
                        SyncBadge("Pro Update", SyncTone.QUEUED)
                    }
                    IconButton(onClick = { onDelete(region) }) {
                        Icon(RadrIcons.Trash, contentDescription = "Delete ${region.displayName}", tint = MaterialTheme.colorScheme.error)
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
        actions = actions,
    )

    Button(onClick = actions.onImportRegion, modifier = Modifier.fillMaxWidth()) { Text("Import .pmtiles Region") }
    Text(
        "Manual .pmtiles imports stay local and do not count toward the Free regional pack quota.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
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
) {
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Offline Storage", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (freeBytes > 0) "${RadrFormat.storage(totalBytes)} used, ${RadrFormat.storage(freeBytes)} free" else "${RadrFormat.storage(totalBytes)} used",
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
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (unlimitedDownloads) "Radr Pro: Unlimited regional packs" else "Free plan: $installedPackCount / $freeQuota regional packs",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
                SyncBadge(
                    text = if (monthlyUpdates) "Monthly Updates" else "Quarterly Updates",
                    tone = if (monthlyUpdates) SyncTone.OK else SyncTone.GUEST,
                )
            }
            Text(
                "Regional packs bundle vector maps, offline Valhalla routing, and local FTS5 place search for zero-signal riding.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        GroupDivider()
        RadrListItem(
            title = "Wi-Fi only downloads",
            subtitle = "Hold large pack transfers until connected to unmetered Wi-Fi",
            leadingIcon = RadrIcons.Cloud,
            trailing = {
                Switch(checked = wifiOnlyDownloads, onCheckedChange = onWifiOnlyDownloads)
            },
        )
    }
}

@Composable
private fun DownloadProgressRow(
    progress: RegionDownloadProgress,
    entry: RegionCatalogEntry?,
    actions: SavedActions,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(progress.displayName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    formatDownloadStatusLine(progress),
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
                            Icon(RadrIcons.Pause, contentDescription = "Pause ${progress.displayName}")
                        }
                    }

                    RegionDownloadStatus.PAUSED -> {
                        IconButton(onClick = { actions.onResumeDownload(progress.regionId, entry) }) {
                            Icon(RadrIcons.Play, contentDescription = "Resume ${progress.displayName}", tint = MaterialTheme.colorScheme.primary)
                        }
                    }

                    RegionDownloadStatus.FAILED -> {
                        IconButton(onClick = { actions.onRetryDownload(progress.regionId, entry) }) {
                            Icon(RadrIcons.Refresh, contentDescription = "Retry ${progress.displayName}", tint = MaterialTheme.colorScheme.primary)
                        }
                    }

                    RegionDownloadStatus.VERIFYING,
                    RegionDownloadStatus.EXTRACTING,
                    RegionDownloadStatus.COMPLETED,
                    RegionDownloadStatus.CANCELLED,
                    -> Unit
                }
                IconButton(onClick = { actions.onCancelDownload(progress.regionId) }) {
                    Icon(RadrIcons.Close, contentDescription = "Cancel ${progress.displayName}", tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                "${RadrFormat.storage(progress.downloadedBytes)} / ${RadrFormat.storage(progress.totalBytes)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "${(progress.progressFraction * 100).toInt()}%",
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
    actions: SavedActions,
) {
    var filterQuery by rememberSaveable { mutableStateOf("") }
    var selectedCountryCode by rememberSaveable { mutableStateOf<String?>(null) }
    val groups = remember(catalog) { catalog.groupedByCountry() }
    val filteredGroups = remember(groups, filterQuery, selectedCountryCode) {
        val query = filterQuery.trim().lowercase(Locale.US)
        groups
            .filter { selectedCountryCode == null || it.countryCode == selectedCountryCode }
            .mapNotNull { group ->
                val matchesCountry = query.isEmpty() || group.countryName.lowercase(Locale.US).contains(query) || group.countryCode.lowercase(Locale.US) == query
                val matchedRegions = if (matchesCountry) {
                    group.regions
                } else {
                    group.regions.filter {
                        it.displayName.lowercase(Locale.US).contains(query) ||
                            it.regionId.lowercase(Locale.US).contains(query)
                    }
                }
                if (matchedRegions.isEmpty()) null else group.copy(regions = matchedRegions)
            }
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        SectionHeading("Regional Catalog")
        IconButton(onClick = actions.onRefreshCatalog, enabled = !catalogLoading) {
            Icon(RadrIcons.Refresh, contentDescription = "Refresh regional catalog", modifier = Modifier.size(18.dp))
        }
    }

    OutlinedTextField(
        value = filterQuery,
        onValueChange = { filterQuery = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text("Filter countries or states") },
        leadingIcon = { Icon(RadrIcons.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
        trailingIcon = if (filterQuery.isNotEmpty()) {
            {
                IconButton(onClick = { filterQuery = "" }) {
                    Icon(RadrIcons.Close, contentDescription = "Clear filter", modifier = Modifier.size(16.dp))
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
                label = { Text("All") },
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
            EmptyText(if (catalogLoading) "Loading regional catalog..." else "No regions match \"$filterQuery\".")
        }
        return
    }

    filteredGroups.forEach { group ->
        Text(
            "${group.countryName} (${group.regions.size})",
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
                val baseSubtitle = "${RadrFormat.storage(entry.resolvedDownloadBytes)} download | ${RadrFormat.storage(entry.resolvedInstallBytes)} unpacked | Build $shortDate"
                val subtitle = when (updateStatus) {
                    is RegionUpdateStatus.ProMonthlyUpdateLocked -> "$baseSubtitle | Free update on ${updateStatus.nextFreeEligibleDate}"
                    else -> baseSubtitle
                }
                RadrListItem(
                    title = entry.displayName,
                    subtitle = subtitle,
                    leadingIcon = RadrIcons.Globe,
                    trailing = {
                        when {
                            download != null -> {
                                val badgeText = when (download.status) {
                                    RegionDownloadStatus.PAUSED -> "Paused"
                                    RegionDownloadStatus.FAILED -> "Failed"
                                    RegionDownloadStatus.VERIFYING -> "Verify"
                                    RegionDownloadStatus.EXTRACTING -> "Unpack"
                                    else -> "${(download.progressFraction * 100).toInt()}%"
                                }
                                SyncBadge(badgeText, SyncTone.QUEUED)
                            }

                            updateStatus is RegionUpdateStatus.UpToDate -> {
                                SyncBadge("Installed", SyncTone.OK)
                            }

                            updateStatus is RegionUpdateStatus.UpdateAvailable -> {
                                FilledTonalButton(
                                    onClick = { actions.onDownloadRegion(entry) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) { Text("Update") }
                            }

                            updateStatus is RegionUpdateStatus.ProMonthlyUpdateLocked -> {
                                TextButton(onClick = { actions.onDownloadRegion(entry) }) {
                                    SyncBadge("Pro", SyncTone.QUEUED)
                                }
                            }

                            gate is RegionDownloadGate.QuotaReached -> {
                                TextButton(onClick = { actions.onDownloadRegion(entry) }) {
                                    SyncBadge("Quota ${gate.usedSlots}/${gate.freeRegionQuota}", SyncTone.GUEST)
                                }
                            }

                            else -> {
                                IconButton(onClick = { actions.onDownloadRegion(entry) }) {
                                    Icon(
                                        RadrIcons.Download,
                                        contentDescription = "Download ${entry.displayName}",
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

private fun buildInstalledRegionSubtitle(region: InstalledRegion, updateStatus: RegionUpdateStatus): String {
    val size = RadrFormat.storage(region.sizeBytes)
    if (region.source != RegionSource.CATALOG_PACK) {
        return "$size | Manual .pmtiles import"
    }
    val build = region.buildDate?.let { "Build ${RegionDates.formatShortDate(it)}" } ?: "Pack verified"
    return when (updateStatus) {
        is RegionUpdateStatus.UpdateAvailable -> "$size | $build | Update ${RegionDates.formatShortDate(updateStatus.availableBuildDate)} ready"
        is RegionUpdateStatus.ProMonthlyUpdateLocked -> "$size | $build | Free update ${updateStatus.nextFreeEligibleDate}"
        else -> "$size | $build | Map + Valhalla + Search"
    }
}

private fun formatDownloadStatusLine(progress: RegionDownloadProgress): String = when (progress.status) {
    RegionDownloadStatus.QUEUED -> progress.errorMessage ?: if (progress.requiresWifi) "Queued (waiting for Wi-Fi)" else "Queued"
    RegionDownloadStatus.DOWNLOADING -> progress.currentFile?.let { "Downloading $it..." } ?: "Downloading..."
    RegionDownloadStatus.VERIFYING -> progress.currentFile?.let { "Verifying SHA-256 for $it..." } ?: "Verifying checksum..."
    RegionDownloadStatus.EXTRACTING -> "Extracting routing and search pack..."
    RegionDownloadStatus.PAUSED -> "Paused (partial download kept for resume)"
    RegionDownloadStatus.COMPLETED -> "Installed"
    RegionDownloadStatus.FAILED -> progress.errorMessage ?: "Download failed"
    RegionDownloadStatus.CANCELLED -> "Cancelled"
}

@Composable
private fun RidesTab(rides: List<RideLogEntry>, units: UnitSystem, actions: SavedActions) {
    SurfaceGroup {
        if (rides.isEmpty()) EmptyText("No rides yet. Rides started with Start GPS are recorded here on this phone; replays are not logged.")
        rides.forEachIndexed { index, ride ->
            if (index > 0) GroupDivider()
            val profile = if (ride.riderProfile == RiderProfile.BICYCLE) "Bike" else "Moto"
            RadrListItem(
                title = ride.destinationLabel.ifBlank { "Ride" },
                subtitle = "${RadrFormat.rideDate(ride.startedAtEpochMs)} | ${RadrFormat.distance(ride.distanceMeters, units)} | ${(ride.durationSeconds + 59) / 60} min | $profile",
                leadingIcon = RadrIcons.Clock,
                trailing = {
                    TextButton(onClick = { actions.onExportRide(ride.id) }) { Text("GPX") }
                    IconButton(onClick = { actions.onRemoveRide(ride.id) }) {
                        Icon(RadrIcons.Trash, contentDescription = "Delete ride", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )
        }
    }
}
