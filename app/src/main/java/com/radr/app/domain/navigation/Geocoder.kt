package com.radr.app.domain.navigation

data class SearchResult(
    val id: String,
    val title: String,
    val subtitle: String,
    val point: GeoPoint,
)

interface Geocoder {
    suspend fun search(
        query: String,
        focusPoint: GeoPoint? = null,
    ): Result<List<SearchResult>>
}

object RiderSafetyPolicy {
    // Blocks free-text search entry while the rider is moving (>= 8 km/h).
    const val MOTION_LOCKOUT_SPEED_KMH: Int = 8

    fun isTextEntryLockedOut(currentSpeedKmh: Int): Boolean =
        currentSpeedKmh >= MOTION_LOCKOUT_SPEED_KMH
}
