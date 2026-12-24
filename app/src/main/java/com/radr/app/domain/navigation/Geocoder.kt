package com.radr.app.domain.navigation

data class SearchResult(
    val id: String,
    val title: String,
    val subtitle: String,
    // Null for online suggestions, which carry no coordinates until Geocoder.locate looks them up.
    val point: GeoPoint?,
)

interface Geocoder {
    suspend fun search(
        query: String,
        focusPoint: GeoPoint? = null,
    ): Result<List<SearchResult>>

    suspend fun locate(result: SearchResult): Result<GeoPoint> =
        result.point?.let { Result.success(it) } ?: Result.failure(IllegalStateException("This place has no coordinates"))
}

object RiderSafetyPolicy {
    // Blocks free-text search entry while the rider is moving (>= 8 km/h).
    const val MOTION_LOCKOUT_SPEED_KMH: Int = 8

    fun isTextEntryLockedOut(currentSpeedKmh: Int): Boolean =
        currentSpeedKmh >= MOTION_LOCKOUT_SPEED_KMH
}
