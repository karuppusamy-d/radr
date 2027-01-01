package net.techbuz.ridehud.core.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class NavTickPayload(
    @SerialName("v") val protocolVersion: Int = SidecarConstants.PROTOCOL_VERSION,
    @SerialName("sid") val sessionId: String,
    @SerialName("rev") val routeRevision: Int,
    @SerialName("seq") val sequenceNumber: Long,
    @SerialName("ts") val timestampMs: Long,
    @SerialName("state") val state: SessionState,
    @SerialName("mid") val maneuverId: String? = null,
    @SerialName("mtype") val maneuverType: ManeuverType = ManeuverType.UNKNOWN,
    @SerialName("mmod") val maneuverModifier: ManeuverModifier = ManeuverModifier.NONE,
    @SerialName("distM") val distanceToManeuverMeters: Int? = null,
    @SerialName("road") val roadName: String? = null,
    @SerialName("spdKmh") val speedKmh: Int = 0,
    @SerialName("remM") val remainingDistanceMeters: Int? = null,
    @SerialName("etaSec") val etaEpochSeconds: Long? = null,
    @SerialName("cue") val hapticCue: HapticCueStage = HapticCueStage.NONE,
    @SerialName("theme") val themeId: ThemeId = ThemeId.PHOSPHOR,
    @SerialName("units") val unitSystem: UnitSystem = UnitSystem.METRIC,
    // Rider pose and current step length drive the watch Chase Radar; absent on v1.0 phones.
    @SerialName("lat") val latitude: Double? = null,
    @SerialName("lon") val longitude: Double? = null,
    @SerialName("hdg") val headingDeg: Int? = null,
    @SerialName("legM") val legDistanceMeters: Int? = null,
)

@Serializable
data class RouteMetadataPayload(
    @SerialName("v") val protocolVersion: Int = SidecarConstants.PROTOCOL_VERSION,
    @SerialName("sid") val sessionId: String,
    @SerialName("routeId") val routeId: String,
    @SerialName("rev") val routeRevision: Int,
    @SerialName("dest") val destinationLabel: String,
    @SerialName("profile") val riderProfile: RiderProfile,
    @SerialName("totalM") val totalDistanceMeters: Int,
    @SerialName("ts") val timestampMs: Long,
    // Google encoded polyline (precision 5) of the simplified route; see SidecarPolyline.
    @SerialName("poly") val encodedPolyline: String? = null,
)

@Serializable
data class SessionStatePayload(
    @SerialName("v") val protocolVersion: Int = SidecarConstants.PROTOCOL_VERSION,
    @SerialName("sid") val sessionId: String,
    @SerialName("rev") val routeRevision: Int,
    @SerialName("state") val state: SessionState,
    @SerialName("profile") val riderProfile: RiderProfile = RiderProfile.MOTORCYCLE,
    @SerialName("ts") val timestampMs: Long,
)

@Serializable
data class SettingsPayload(
    @SerialName("v") val protocolVersion: Int = SidecarConstants.PROTOCOL_VERSION,
    @SerialName("theme") val themeId: ThemeId = ThemeId.PHOSPHOR,
    @SerialName("units") val unitSystem: UnitSystem = UnitSystem.METRIC,
    @SerialName("haptics") val hapticsEnabled: Boolean = true,
    @SerialName("profile") val riderProfile: RiderProfile = RiderProfile.MOTORCYCLE,
    @SerialName("ts") val timestampMs: Long,
    @SerialName("hud") val hudStyle: WatchHudStyle = WatchHudStyle.CHASE_RADAR_3D,
    @SerialName("hazards") val mirrorHazards: Boolean = true,
    @SerialName("bldg") val showBuildings: Boolean = true,
    @SerialName("freeRoam") val freeRoamMap: Boolean = false,
    // BCP-47 per-app language override from the phone; null follows the watch system locale.
    @SerialName("lang") val languageTag: String? = null,
)

@Serializable
data class WatchCommandPayload(
    @SerialName("v") val protocolVersion: Int = SidecarConstants.PROTOCOL_VERSION,
    @SerialName("cid") val commandId: String,
    @SerialName("type") val type: CommandType,
    @SerialName("sid") val sessionId: String? = null,
    @SerialName("rev") val knownRevision: Int? = null,
    @SerialName("theme") val themeId: ThemeId? = null,
    @SerialName("ts") val timestampMs: Long,
    // Theme profile key (built-in name or CUSTOM_*) so watches can select saved custom themes.
    @SerialName("tid") val themeKey: String? = null,
    @SerialName("hud") val hudStyle: WatchHudStyle? = null,
    // Optional preference fields carried by SET_PREFS so the watch can toggle shared rider settings.
    @SerialName("units") val unitSystem: UnitSystem? = null,
    @SerialName("haptics") val hapticsEnabled: Boolean? = null,
    @SerialName("hazards") val mirrorHazards: Boolean? = null,
    @SerialName("freeRoam") val freeRoamMap: Boolean? = null,
)

// The other riders of a group ride, for the radar. Only ever a message and never a data item, so that no place is stored or comes late. An empty list takes them away.
@Serializable
data class RidersPayload(
    @SerialName("v") val protocolVersion: Int = SidecarConstants.PROTOCOL_VERSION,
    @SerialName("sid") val sessionId: String,
    @SerialName("seq") val sequenceNumber: Long,
    // One color for each rider, by [WatchRider.number].
    @SerialName("col") val inColors: Boolean = false,
    @SerialName("r") val riders: List<WatchRider> = emptyList(),
) {
    override fun toString(): String = "RidersPayload"
}

@Serializable
data class WatchRider(
    @SerialName("n") val number: Int,
    @SerialName("lat") val latitude: Double,
    @SerialName("lon") val longitude: Double,
    // An initial and never a name. Null for a dot.
    @SerialName("m") val mark: String? = null,
    // Only when the direction is to be shown and is known.
    @SerialName("hdg") val headingDeg: Int? = null,
    @SerialName("old") val isOld: Boolean = false,
) {
    // Where somebody is must not end up in a log.
    override fun toString(): String = "WatchRider"
}

@Serializable
data class CommandAckPayload(
    @SerialName("v") val protocolVersion: Int = SidecarConstants.PROTOCOL_VERSION,
    @SerialName("cid") val commandId: String,
    @SerialName("accepted") val accepted: Boolean,
    @SerialName("reason") val reason: String? = null,
    @SerialName("ts") val timestampMs: Long,
)

@Serializable
data class SyncSnapshotPayload(
    @SerialName("v") val protocolVersion: Int = SidecarConstants.PROTOCOL_VERSION,
    @SerialName("session") val session: SessionStatePayload,
    @SerialName("route") val route: RouteMetadataPayload? = null,
    @SerialName("nav") val nav: NavTickPayload? = null,
    @SerialName("settings") val settings: SettingsPayload? = null,
    @SerialName("ts") val timestampMs: Long,
    @SerialName("tokens") val themeTokens: ThemeTokensPayload? = null,
    @SerialName("corridor") val corridor: CorridorPayload? = null,
)

// Nearby road, water, building, and hazard geometry around the rider, in integer meters east/north of the origin.
@Serializable
data class CorridorPayload(
    @SerialName("v") val protocolVersion: Int = SidecarConstants.PROTOCOL_VERSION,
    @SerialName("sid") val sessionId: String,
    @SerialName("seq") val corridorSequence: Long,
    @SerialName("lat") val originLatitude: Double,
    @SerialName("lon") val originLongitude: Double,
    @SerialName("r") val radiusMeters: Int = SidecarConstants.CORRIDOR_RADIUS_M,
    @SerialName("roads") val roads: List<CorridorLine> = emptyList(),
    @SerialName("water") val water: List<String> = emptyList(),
    @SerialName("bldg") val buildings: List<CorridorBuilding> = emptyList(),
    @SerialName("haz") val hazards: String? = null,
    @SerialName("ts") val timestampMs: Long,
)

@Serializable
data class CorridorLine(
    @SerialName("c") val roadClass: CorridorRoadClass,
    @SerialName("p") val points: String,
)

@Serializable
data class CorridorBuilding(
    @SerialName("p") val ring: String,
    @SerialName("h") val heightMeters: Int = CorridorDefaults.BUILDING_HEIGHT_M,
)

object CorridorDefaults {
    const val BUILDING_HEIGHT_M: Int = 8
}

@Serializable
data class ThemeTokensPayload(
    @SerialName("v") val protocolVersion: Int = SidecarConstants.PROTOCOL_VERSION,
    @SerialName("active") val activeThemeKey: String,
    @SerialName("tokens") val activeTokens: ThemeTokens,
    // Full selectable catalog (10 built-ins then saved custom themes) in watch cycle order.
    @SerialName("themes") val themes: List<ThemeTokens> = emptyList(),
    @SerialName("ts") val timestampMs: Long,
)
