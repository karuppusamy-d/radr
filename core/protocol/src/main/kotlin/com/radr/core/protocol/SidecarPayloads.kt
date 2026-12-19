package com.radr.core.protocol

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
    @SerialName("theme") val themeId: ThemeId = ThemeId.GREEN_CRT,
    @SerialName("units") val unitSystem: UnitSystem = UnitSystem.METRIC,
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
    @SerialName("theme") val themeId: ThemeId = ThemeId.GREEN_CRT,
    @SerialName("units") val unitSystem: UnitSystem = UnitSystem.METRIC,
    @SerialName("haptics") val hapticsEnabled: Boolean = true,
    @SerialName("profile") val riderProfile: RiderProfile = RiderProfile.MOTORCYCLE,
    @SerialName("ts") val timestampMs: Long,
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
)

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
)
