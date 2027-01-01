package net.techbuz.ridehud.data.trips

import android.content.Context
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.navigation.allowedFor
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.data.storage.JsonFileStore
import net.techbuz.ridehud.data.storage.cleanLine
import net.techbuz.ridehud.data.storage.cutTo
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@Serializable
data class TemplatePlace(
    val lat: Double,
    val lon: Double,
    val label: String? = null,
    // Where the rider was when they planned the trip, and not a place they picked. Often their home.
    val wasPosition: Boolean = false,
) {
    val point: GeoPoint get() = GeoPoint(lat, lon)
    internal val isValid: Boolean get() = lat in -90.0..90.0 && lon in -180.0..180.0

    companion object {
        fun of(point: GeoPoint, label: String?, wasPosition: Boolean = false) = TemplatePlace(point.latitude, point.longitude, label, wasPosition)
    }
}

// What the rider asked for, never the route itself, because roads, maps and plans change.
@Serializable
data class TripTemplate(
    val id: String,
    val name: String,
    val destination: TemplatePlace,
    // Null starts from wherever the rider is when they open it.
    val start: TemplatePlace? = null,
    val stops: List<TemplatePlace> = emptyList(),
    // Names instead of enums, so a value from another version cannot make the whole file unreadable.
    val profile: String = RiderProfile.MOTORCYCLE.name,
    val style: String = RideStyle.BALANCED.name,
    val avoidHighways: Boolean = false,
    val avoidTolls: Boolean = false,
    val avoidFerries: Boolean = false,
) {
    val riderProfile: RiderProfile? get() = RiderProfile.entries.firstOrNull { it.name == profile }
    val rideStyle: RideStyle? get() = RideStyle.entries.firstOrNull { it.name == style }
    val avoid: RouteAvoid get() = RouteAvoid(avoidHighways, avoidTolls, avoidFerries)
}

// A template turned into a request for a route, with everything that had to change on the way.
data class TemplateRequest(
    val destination: SharedPoint,
    val start: SharedPoint?,
    val stops: List<RouteStop>,
    val profile: RiderProfile,
    val style: RideStyle,
    val avoid: RouteAvoid,
    // The saved style when the current plan does not include it.
    val unavailableStyle: RideStyle? = null,
    val hasUnknownOption: Boolean = false,
    val ownPositions: Set<GeoPoint> = emptySet(),
)

internal fun TripTemplate.request(access: EntitlementState, fallbackProfile: RiderProfile, coordinates: (GeoPoint) -> String): TemplateRequest {
    val vehicle = riderProfile ?: fallbackProfile
    val wanted = rideStyle ?: RideStyle.BALANCED
    val allowed = wanted.allowedFor(vehicle, access)
    return TemplateRequest(
        destination = SharedPoint(destination.point, destination.label),
        start = start?.let { SharedPoint(it.point, it.label) },
        stops = stops.map { RouteStop(it.point, it.label ?: coordinates(it.point)) },
        profile = vehicle,
        style = allowed,
        avoid = avoid,
        unavailableStyle = wanted.takeIf { it != allowed },
        hasUnknownOption = riderProfile == null || rideStyle == null,
        ownPositions = (listOfNotNull(start) + stops + destination).filter { it.wasPosition }.mapTo(HashSet()) { it.point },
    )
}

@Serializable
data class TripTemplates(val version: Int = 1, val templates: List<TripTemplate> = emptyList())

sealed interface TemplateResult {
    data class Saved(val template: TripTemplate) : TemplateResult
    data class Full(val count: Int) : TemplateResult
    data object NeedsPro : TemplateResult

    // Deleted in the meantime, or without a name.
    data object Invalid : TemplateResult
}

// Pro lifts the free number of templates. Reading, renaming and deleting stay open, so a rider who leaves Pro keeps what they made.
class TripTemplateStore(
    file: File,
    private val access: () -> EntitlementState,
    io: CoroutineDispatcher = Dispatchers.IO,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    constructor(context: Context, access: () -> EntitlementState) : this(File(context.applicationContext.filesDir, FILE_NAME), access)

    private val store = JsonFileStore(file, TripTemplates.serializer(), TripTemplates(), io) { read ->
        read.copy(
            templates = read.templates
                .filter { it.name.isNotBlank() && it.destination.isValid && it.start?.isValid != false && it.stops.all(TemplatePlace::isValid) }
                .distinctBy { it.id }
                .take(MAX_TEMPLATES)
                .map { it.copy(stops = it.stops.take(MAX_STOPS)) },
        )
    }

    val templates: StateFlow<TripTemplates> get() = store.value

    suspend fun load() = store.load()

    // The id of [draft] is replaced by a new one.
    suspend fun add(draft: TripTemplate): TemplateResult = create { draft }

    suspend fun duplicate(id: String): TemplateResult = create { all ->
        all.firstOrNull { it.id == id }?.let { it.copy(name = copyName(it.name, all.mapTo(HashSet()) { other -> other.name })) }
    }

    suspend fun rename(id: String, name: String) {
        val clean = cleanName(name)
        if (clean.isNotEmpty()) edit { all -> all.map { if (it.id == id) it.copy(name = clean) else it } }
    }

    suspend fun remove(id: String) = edit { all -> all.filterNot { it.id == id } }

    private suspend fun create(source: (List<TripTemplate>) -> TripTemplate?): TemplateResult {
        var result: TemplateResult = TemplateResult.Invalid
        edit { all ->
            val new = source(all)?.let { it.copy(id = idGenerator(), name = cleanName(it.name)) }
            when {
                new == null || new.name.isEmpty() -> all
                !access().mayAddTemplate(all.size) -> all.also { result = if (access().channel == DistributionChannel.PLAY) TemplateResult.NeedsPro else TemplateResult.Full(all.size) }
                all.size >= MAX_TEMPLATES -> all.also { result = TemplateResult.Full(all.size) }
                else -> (listOf(new) + all).also { result = TemplateResult.Saved(new) }
            }
        }
        return result
    }

    private suspend fun edit(change: (List<TripTemplate>) -> List<TripTemplate>) = store.update { it.copy(templates = change(it.templates)) }

    companion object {
        const val MAX_TEMPLATES = 100
        const val MAX_NAME_CHARS = 60
        private const val FILE_NAME = "trip_templates.json"
        private val COPY_NUMBER = Regex(" \\((\\d+)\\)$")

        fun cleanName(name: String): String = name.cleanLine(MAX_NAME_CHARS)

        // "Coast" becomes "Coast (2)", which needs no translation.
        internal fun copyName(name: String, taken: Set<String>): String {
            val base = name.replace(COPY_NUMBER, "")
            return generateSequence(2) { it + 1 }
                .map { " ($it)" }
                .map { base.cutTo(MAX_NAME_CHARS - it.length).trimEnd() + it }
                .first { it !in taken }
        }
    }
}
