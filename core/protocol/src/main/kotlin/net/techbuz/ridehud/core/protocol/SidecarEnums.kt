package net.techbuz.ridehud.core.protocol

import kotlinx.serialization.Serializable

@Serializable(with = ThemeIdSerializer::class)
enum class ThemeId {
    ATLAS_DAY,
    ATLAS_NIGHT,
    PHOSPHOR,
    WIREFRAME,
    PIT_LANE,
    DUSK_SLATE,
    VOLTAGE,
    SYNTHWAVE,
    LAPIS,
    DEEP_SWEEP,
    WET_ASPHALT,
    MOONLESS,
    CUSTOM,
    UNKNOWN,
}

internal object ThemeIdSerializer :
    SafeEnumSerializer<ThemeId>("ThemeId", ThemeId.entries.toTypedArray(), ThemeId.UNKNOWN)

@Serializable(with = RiderProfileSerializer::class)
enum class RiderProfile {
    MOTORCYCLE,
    BICYCLE,
    UNKNOWN,
}

internal object RiderProfileSerializer :
    SafeEnumSerializer<RiderProfile>("RiderProfile", RiderProfile.entries.toTypedArray(), RiderProfile.UNKNOWN)

@Serializable(with = UnitSystemSerializer::class)
enum class UnitSystem {
    METRIC,
    IMPERIAL,
    UNKNOWN,
}

internal object UnitSystemSerializer :
    SafeEnumSerializer<UnitSystem>("UnitSystem", UnitSystem.entries.toTypedArray(), UnitSystem.UNKNOWN)

@Serializable(with = SessionStateSerializer::class)
enum class SessionState {
    IDLE,
    FREE_ROAM,
    NAVIGATING,
    OFF_ROUTE,
    REROUTING,
    ARRIVED,
    GPS_UNAVAILABLE,
    UNKNOWN;

    fun isActiveSession(): Boolean =
        this == FREE_ROAM || this == NAVIGATING || this == OFF_ROUTE || this == REROUTING || this == GPS_UNAVAILABLE

    fun isFreeRoam(): Boolean = this == FREE_ROAM
}

internal object SessionStateSerializer :
    SafeEnumSerializer<SessionState>("SessionState", SessionState.entries.toTypedArray(), SessionState.UNKNOWN)

@Serializable(with = ManeuverTypeSerializer::class)
enum class ManeuverType {
    DEPART,
    TURN_LEFT,
    TURN_RIGHT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    SHARP_LEFT,
    SHARP_RIGHT,
    STRAIGHT,
    UTURN,
    MERGE,
    FORK,
    ROUNDABOUT,
    EXIT_ROUNDABOUT,
    ARRIVE,
    UNKNOWN,
}

internal object ManeuverTypeSerializer :
    SafeEnumSerializer<ManeuverType>("ManeuverType", ManeuverType.entries.toTypedArray(), ManeuverType.UNKNOWN)

@Serializable(with = ManeuverModifierSerializer::class)
enum class ManeuverModifier {
    NONE,
    STRAIGHT,
    SLIGHT_LEFT,
    LEFT,
    SHARP_LEFT,
    SLIGHT_RIGHT,
    RIGHT,
    SHARP_RIGHT,
    UTURN,
    UNKNOWN,
}

internal object ManeuverModifierSerializer :
    SafeEnumSerializer<ManeuverModifier>("ManeuverModifier", ManeuverModifier.entries.toTypedArray(), ManeuverModifier.UNKNOWN)

@Serializable(with = HapticCueStageSerializer::class)
enum class HapticCueStage {
    NONE,
    ADVANCE,
    IMMINENT,
    OFF_ROUTE,
    ARRIVED,
    UNKNOWN,
}

internal object HapticCueStageSerializer :
    SafeEnumSerializer<HapticCueStage>("HapticCueStage", HapticCueStage.entries.toTypedArray(), HapticCueStage.UNKNOWN)

@Serializable(with = CommandTypeSerializer::class)
enum class CommandType {
    SET_THEME,
    STOP_NAV,
    REQUEST_SYNC,
    SET_HUD_STYLE,
    SET_PREFS,
    UNKNOWN,
}

internal object CommandTypeSerializer :
    SafeEnumSerializer<CommandType>("CommandType", CommandType.entries.toTypedArray(), CommandType.UNKNOWN)

@Serializable(with = WatchHudStyleSerializer::class)
enum class WatchHudStyle {
    CHASE_RADAR_2D,
    CHASE_RADAR_3D,
    TURN_ONLY,
    UNKNOWN,
}

internal object WatchHudStyleSerializer :
    SafeEnumSerializer<WatchHudStyle>("WatchHudStyle", WatchHudStyle.entries.toTypedArray(), WatchHudStyle.UNKNOWN)

@Serializable(with = CorridorRoadClassSerializer::class)
enum class CorridorRoadClass {
    MAJOR,
    MEDIUM,
    MINOR,
    PATH,
    UNKNOWN,
}

internal object CorridorRoadClassSerializer :
    SafeEnumSerializer<CorridorRoadClass>("CorridorRoadClass", CorridorRoadClass.entries.toTypedArray(), CorridorRoadClass.UNKNOWN)
