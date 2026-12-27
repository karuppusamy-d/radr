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
        if (online != null && (!needsSubscription || access.hasAccess(ProFeature.ONLINE_STADIA_ROUTING))) {
            val remote = online.computeRoute(origin, destination, destinationLabel, profile, originHeadingDegrees, style, stops, avoid)
            if (remote.isSuccess && (!needsSubscription || entitlement().hasAccess(ProFeature.ONLINE_STADIA_ROUTING))) {
                return remote
            }
        }
        // Verification can change while either Valhalla request is suspended.
        val localStyle = style.allowedFor(profile, entitlement())
        val local = native.computeRoute(origin, destination, destinationLabel, profile, originHeadingDegrees, localStyle, stops, avoid)
        if (local.isSuccess && localStyle.allowedFor(profile, entitlement()) == localStyle) return local
        return pmtiles.computeRoute(origin, destination, destinationLabel, profile, originHeadingDegrees, stops = stops, avoid = avoid).map { route ->
            val retry = localStyle.allowedFor(profile, entitlement()).takeUnless { it == RideStyle.BALANCED }
            route.copy(fallbackFrom = retry)
        }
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
