package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.Geocoder
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

internal val RideStyle.requiresPro: Boolean
    get() = this == RideStyle.CURVY || this == RideStyle.SCENIC

internal fun RideStyle.forProfile(profile: RiderProfile): RideStyle =
    if (profile == RiderProfile.MOTORCYCLE) this else RideStyle.BALANCED

internal fun RideStyle.allowedFor(profile: RiderProfile, access: EntitlementState): RideStyle =
    if (requiresPro && !access.hasAccess(ProFeature.CURVY_SCENIC_ROUTING)) RideStyle.BALANCED else forProfile(profile)

// The hosted router takes four places from riders without a subscription: start, two stops and destination.
internal const val FREE_ONLINE_STOPS = 2

class FallbackRoutingProvider(
    private val online: RoutingProvider?,
    private val native: RoutingProvider,
    private val pmtiles: RoutingProvider,
    private val entitlement: () -> EntitlementState,
) : RoutingProvider {
    // The same choice of routers and ride styles, for a route that will be shared: hosted routes may not be passed on.
    fun onPhoneOnly(): RoutingProvider = FallbackRoutingProvider(online = null, native, pmtiles, entitlement)

    override suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
        originHeadingDegrees: Double?,
        rideStyle: RideStyle,
        stops: List<RouteStop>,
        avoid: RouteAvoid,
    ): Result<NavigationRoute> {
        val access = entitlement()
        val style = rideStyle.allowedFor(profile, access)
        // Lifetime only covers local presets. Standard routes retain the existing hosted trial and quota checks.
        val needsSubscription = style.requiresPro || stops.size > FREE_ONLINE_STOPS
        // The race has its own job, so it would still start for a caller that is already cancelled.
        currentCoroutineContext().ensureActive()
        // Not children of the caller: native code can be slow to stop, and would hold back an answer that is already here.
        val race = CoroutineScope(currentCoroutineContext() + SupervisorJob())
        try {
            val request = if (online != null && (!needsSubscription || access.hasAccess(ProFeature.ONLINE_STADIA_ROUTING))) {
                race.async {
                    online.computeRoute(origin, destination, destinationLabel, profile, originHeadingDegrees, style, stops, avoid).getOrNull()
                        ?.takeIf { !needsSubscription || entitlement().hasAccess(ProFeature.ONLINE_STADIA_ROUTING) }
                }
            } else {
                // Unnamed, null would pick the overload that takes a parent job and never completes.
                CompletableDeferred(value = null)
            }
            // The limit is on the wait, because a token refresh inside the request does not stop when it is cancelled.
            val remote = race.async { withTimeoutOrNull(ONLINE_LIMIT_MS) { request.await() }.also { request.cancel() } }
            val remoteBeforePmtiles = race.async { withTimeoutOrNull(PMTILES_AFTER_MS) { remote.await() } }
            withTimeoutOrNull(NATIVE_AFTER_MS) { remote.await() }?.let { return Result.success(it) }

            // Verification can change while either Valhalla request is suspended.
            val localStyle = style.allowedFor(profile, entitlement())
            val local = race.async {
                try {
                    native.computeRoute(origin, destination, destinationLabel, profile, originHeadingDegrees, localStyle, stops, avoid)
                        .takeIf { localStyle.allowedFor(profile, entitlement()) == localStyle }
                } catch (_: CancellationException) {
                    // The native router also reports this when it is closed while opening, which is a failed route and not a cancelled rider.
                    ensureActive()
                    null
                }
            }
            firstRoute(remote, local)?.let { return Result.success(it) }
            remoteBeforePmtiles.await()?.let { return Result.success(it) }

            val basic = race.async {
                pmtiles.computeRoute(origin, destination, destinationLabel, profile, originHeadingDegrees, stops = stops, avoid = avoid).map { route ->
                    val retry = localStyle.allowedFor(profile, entitlement()).takeUnless { it == RideStyle.BALANCED }
                    route.copy(fallbackFrom = retry)
                }
            }
            val route = firstRoute(remote, basic) ?: remote.await()
            return if (route != null) Result.success(route) else basic.await()
        } finally {
            race.cancel()
        }
    }

    // Null as soon as [local] has failed, even when [remote] is still running.
    private suspend fun firstRoute(remote: Deferred<NavigationRoute?>, local: Deferred<Result<NavigationRoute>?>): NavigationRoute? = select {
        remote.onAwait { it ?: local.await()?.getOrNull() }
        local.onAwait { it?.getOrNull() }
    }

    internal companion object {
        const val NATIVE_AFTER_MS = 3_000L
        const val PMTILES_AFTER_MS = 10_000L
        const val ONLINE_LIMIT_MS = 60_000L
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

// [failure] says why online places are missing, so offline results never pass for a complete answer.
data class OnlineSearch(val places: Result<List<SearchResult>>, val failure: Throwable? = null)

// Searches installed maps and bundled places. Online search is separate because each one uses up the monthly allowance.
class OfflineFirstGeocoder(
    private val online: Geocoder?,
    private val offline: Geocoder,
    private val bundled: Geocoder,
) : Geocoder {
    val hasOnline: Boolean get() = online != null

    override suspend fun search(query: String, focusPoint: GeoPoint?): Result<List<SearchResult>> {
        val local = offline.search(query, focusPoint)
        val extras = bundled.search(query, focusPoint).getOrDefault(emptyList())
        val merged = (local.getOrDefault(emptyList()) + extras).distinctBy { it.title.lowercase(Locale.ROOT) }
        // With no map installed, a rider who can search online needs that offer rather than an error on every typing pause.
        val onlineOnly = online != null && local.exceptionOrNull() is PlaceSearchException.NotInstalled
        return if (merged.isNotEmpty() || local.isSuccess || onlineOnly) Result.success(merged) else local
    }

    suspend fun searchOnline(query: String, focusPoint: GeoPoint?): OnlineSearch {
        val remote = online?.search(query, focusPoint) ?: return OnlineSearch(search(query, focusPoint))
        val found = remote.getOrDefault(emptyList())
        // An online result without coordinates needs a signal and another request to open, so it never hides an installed one.
        val titles = found.filter { it.point != null }.mapTo(HashSet()) { it.title.lowercase(Locale.ROOT) }
        val local = search(query, focusPoint).map { places -> found + places.filter { it.title.lowercase(Locale.ROOT) !in titles } }
        return OnlineSearch(if (remote.isSuccess && local.isFailure) remote else local, remote.exceptionOrNull())
    }

    override suspend fun locate(result: SearchResult): Result<GeoPoint> = (online ?: offline).locate(result)
}
