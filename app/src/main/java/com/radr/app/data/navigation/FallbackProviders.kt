package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.Geocoder
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.app.domain.navigation.SearchResult
import com.radr.core.protocol.RiderProfile

// Hosted routing when a key is configured, the on-device PMTiles router otherwise or when the network call fails.
class FallbackRoutingProvider(
    private val online: RoutingProvider?,
    private val offline: RoutingProvider,
) : RoutingProvider {
    override suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
        originHeadingDegrees: Double?,
    ): Result<NavigationRoute> {
        val first = online?.computeRoute(origin, destination, destinationLabel, profile, originHeadingDegrees)
        if (first != null && first.isSuccess) return first
        // If both fail, the offline reason (outside map, too far) is the one the rider can act on.
        return offline.computeRoute(origin, destination, destinationLabel, profile, originHeadingDegrees)
    }
}

// Prefers installed SQLite FTS5 place search and falls back to PMTiles labels when no pack DB is installed or SQLite fails/returns empty.
class ChainedOfflineGeocoder(
    private val primary: Geocoder,
    private val fallback: Geocoder,
) : Geocoder {
    override suspend fun search(query: String, focusPoint: GeoPoint?): Result<List<SearchResult>> {
        val first = primary.search(query, focusPoint)
        if (first.isSuccess && first.getOrThrow().isNotEmpty()) return first
        val second = fallback.search(query, focusPoint)
        return if (second.isSuccess) second else first
    }
}

// Merges offline map places with the online or bundled geocoder so place names work with no key or no signal.
class OfflineFirstGeocoder(
    private val online: Geocoder?,
    private val offline: Geocoder,
    private val bundled: Geocoder,
) : Geocoder {
    override suspend fun search(query: String, focusPoint: GeoPoint?): Result<List<SearchResult>> {
        val remote = online?.search(query, focusPoint)
        if (remote != null && remote.isSuccess && remote.getOrThrow().isNotEmpty()) return remote
        val local = offline.search(query, focusPoint)
        val extras = bundled.search(query, focusPoint).getOrDefault(emptyList())
        val merged = (local.getOrDefault(emptyList()) + extras).distinctBy { it.title.lowercase() }
        if (merged.isNotEmpty() || local.isSuccess) return Result.success(merged)
        return remote ?: local
    }
}
