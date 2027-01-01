package net.techbuz.ridehud.data.navigation

import android.annotation.SuppressLint
import android.content.Context
import android.os.Looper
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.LocationProvider
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

internal data class LocationRequestConfig(
    val priority: Int,
    val intervalMs: Long,
    val minUpdateIntervalMs: Long,
    val maxUpdateDelayMs: Long,
    val waitForAccurateLocation: Boolean,
    val minUpdateDistanceMeters: Float,
)

// Disables batching and accuracy stalls so screen-off navigation keeps streaming live GPS fixes.
internal fun locationRequestConfig(intervalMs: Long): LocationRequestConfig = LocationRequestConfig(
    priority = Priority.PRIORITY_HIGH_ACCURACY,
    intervalMs = intervalMs,
    minUpdateIntervalMs = (intervalMs / 2).coerceAtLeast(500L),
    maxUpdateDelayMs = 0L,
    waitForAccurateLocation = false,
    minUpdateDistanceMeters = 0f,
)

internal fun buildLocationRequest(intervalMs: Long): LocationRequest {
    val config = locationRequestConfig(intervalMs)
    return LocationRequest.Builder(config.priority, config.intervalMs)
        .setMinUpdateIntervalMillis(config.minUpdateIntervalMs)
        .setMaxUpdateDelayMillis(config.maxUpdateDelayMs)
        .setWaitForAccurateLocation(config.waitForAccurateLocation)
        .setMinUpdateDistanceMeters(config.minUpdateDistanceMeters)
        .build()
}

class FusedLocationProviderAdapter(
    context: Context,
    private val client: FusedLocationProviderClient = LocationServices.getFusedLocationProviderClient(context),
) : LocationProvider {

    @SuppressLint("MissingPermission")
    override suspend fun lastKnownLocation(): LocationFix? {
        val loc = runCatching { client.lastLocation.await() }.getOrNull() ?: return null
        return loc.toLocationFix()
    }

    @SuppressLint("MissingPermission")
    override suspend fun currentLocation(): LocationFix? {
        val token = CancellationTokenSource()
        val fresh = try {
            withTimeoutOrNull(CURRENT_FIX_TIMEOUT_MS) {
                runCatching { client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, token.token).await() }.getOrNull()
            }
        } finally {
            token.cancel()
        }
        return fresh?.toLocationFix() ?: lastKnownLocation()
    }

    @SuppressLint("MissingPermission")
    override fun locationUpdates(intervalMs: Long): Flow<LocationFix> = callbackFlow {
        val request = buildLocationRequest(intervalMs)

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val loc = result.lastLocation ?: return
                trySend(loc.toLocationFix())
            }
        }

        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
        awaitClose { client.removeLocationUpdates(callback) }
    }

    private companion object {
        const val CURRENT_FIX_TIMEOUT_MS = 6_000L
    }

    private fun android.location.Location.toLocationFix(): LocationFix = LocationFix(
        point = GeoPoint(latitude = latitude, longitude = longitude),
        horizontalAccuracyMeters = accuracy.toDouble(),
        speedMetersPerSecond = speed.toDouble(),
        bearingDegrees = if (hasBearing()) bearing.toDouble() else null,
        timestampEpochMs = time,
        elapsedMs = elapsedRealtimeNanos / 1_000_000,
    )
}

// Emits a deterministic sequence of GPS fixes for offline route-progression tests and M0 hardware demos.
class ReplayLocationProvider(
    private val fixes: List<LocationFix>,
    private val emitDelayMs: Long = 1_000L,
) : LocationProvider {

    override suspend fun lastKnownLocation(): LocationFix? = fixes.firstOrNull()

    override fun locationUpdates(intervalMs: Long): Flow<LocationFix> = flow {
        val cadenceMs = if (emitDelayMs >= 0L) emitDelayMs else intervalMs
        for ((index, fix) in fixes.withIndex()) {
            if (index > 0 && cadenceMs > 0L) {
                delay(cadenceMs)
            }
            emit(fix)
        }
    }
}
