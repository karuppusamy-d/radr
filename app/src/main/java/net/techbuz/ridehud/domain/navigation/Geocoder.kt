package net.techbuz.ridehud.domain.navigation

import net.techbuz.ridehud.core.protocol.SidecarConstants
import kotlin.math.roundToInt

data class SearchResult(
    val id: String,
    val title: String,
    val subtitle: String,
    // Null for online suggestions, which carry no coordinates until Geocoder.locate looks them up.
    val point: GeoPoint?,
    val isOffline: Boolean = false,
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
    const val FIX_MAX_AGE_MS = 30_000L

    // Speed at or above which distracting phone controls lock during navigation.
    const val MOTION_LOCKOUT_SPEED_KMH: Int = SidecarConstants.MOTION_LOCK_SPEED_KMH

    fun isTextEntryLockedOut(currentSpeedKmh: Int): Boolean =
        currentSpeedKmh >= MOTION_LOCKOUT_SPEED_KMH

    fun isRideLocked(navigating: Boolean, currentSpeedKmh: Int, lockoutEnabled: Boolean, passengerUnlocked: Boolean): Boolean =
        navigating && lockoutEnabled && !passengerUnlocked && isTextEntryLockedOut(currentSpeedKmh)

    // An old fix says nothing about now: a bike parked under cover keeps the speed it arrived with.
    fun isMoving(fix: LocationFix?, nowEpochMs: Long): Boolean =
        fix != null && isTextEntryLockedOut(currentSpeedKmh((fix.speedMetersPerSecond * 3.6).roundToInt(), fix.timestampEpochMs, nowEpochMs))

    fun currentSpeedKmh(speedKmh: Int, fixAtEpochMs: Long, nowEpochMs: Long): Int =
        if (nowEpochMs - fixAtEpochMs <= FIX_MAX_AGE_MS) speedKmh else 0
}
