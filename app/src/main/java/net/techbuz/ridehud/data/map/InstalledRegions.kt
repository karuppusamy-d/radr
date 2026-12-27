package net.techbuz.ridehud.data.map

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

// The downloaded regions every map, routing, search and watch feature uses together. Null until the first disk read.
class InstalledRegions(private val store: OfflineRegionStore) {
    private val _regions = MutableStateFlow<List<InstalledRegion>?>(null)
    val regions: StateFlow<List<InstalledRegion>?> = _regions.asStateFlow()

    // Blocking on the first call only.
    fun current(): List<InstalledRegion> = _regions.value ?: refresh()

    fun files(): List<File> = current().map { it.file }

    @Synchronized
    fun refresh(): List<InstalledRegion> = store.listRegions().also { _regions.value = it }
}
