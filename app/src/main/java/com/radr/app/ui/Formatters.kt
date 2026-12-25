package com.radr.app.ui

import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.SidecarJson
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.WatchHudStyle
import com.radr.core.protocol.withSide
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

object RadrFormat {
    private const val METERS_PER_MILE = 1609.344
    private const val FEET_PER_METER = 3.28084

    fun distance(meters: Int?, units: UnitSystem): String {
        if (meters == null) return "--"
        return if (units == UnitSystem.IMPERIAL) {
            val miles = meters / METERS_PER_MILE
            if (miles < 0.1) "${(meters * FEET_PER_METER / 10).roundToInt() * 10} ft" else String.format(Locale.US, "%.1f mi", miles)
        } else {
            if (meters < 1000) "${(meters / 10.0).roundToInt() * 10} m" else String.format(Locale.US, "%.1f km", meters / 1000.0)
        }
    }

    fun speed(kmh: Int, units: UnitSystem): String =
        if (units == UnitSystem.IMPERIAL) "${(kmh / 1.609344).roundToInt()} mph" else "$kmh km/h"

    // Prototype preview heuristic: average urban speed per profile, rounded up to a whole minute.
    fun previewMinutes(meters: Int, profile: RiderProfile): Int {
        val kmh = if (profile == RiderProfile.BICYCLE) 18.0 else 42.0
        return ((meters / 1000.0) / kmh * 60.0).roundToInt().coerceAtLeast(1)
    }

    fun duration(minutes: Int): String = when {
        minutes < 60 -> "$minutes min"
        minutes % 60 == 0 -> "${minutes / 60} hr"
        else -> "${minutes / 60} hr ${minutes % 60} min"
    }

    fun clock(epochMs: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))

    fun rideDate(epochMs: Long): String = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(epochMs))

    fun profile(profile: RiderProfile): String = when (profile) {
        RiderProfile.BICYCLE -> "Bicycle"
        else -> "Motorcycle"
    }

    fun hudStyle(style: WatchHudStyle): String = when (style) {
        WatchHudStyle.CHASE_RADAR_2D -> "Chase Radar 2D"
        WatchHudStyle.TURN_ONLY -> "Turn HUD"
        else -> "Chase Radar 3D"
    }

    fun megabytes(bytes: Long): String = String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)

    fun storage(bytes: Long): String =
        if (bytes >= 1_073_741_824L) String.format(Locale.US, "%.1f GB", bytes / 1_073_741_824.0) else megabytes(bytes)

    fun maneuver(type: ManeuverType, modifier: ManeuverModifier): String = when (type) {
        ManeuverType.DEPART -> "Start"
        ManeuverType.TURN_LEFT -> "Turn left"
        ManeuverType.TURN_RIGHT -> "Turn right"
        ManeuverType.SLIGHT_LEFT -> "Slight left"
        ManeuverType.SLIGHT_RIGHT -> "Slight right"
        ManeuverType.SHARP_LEFT -> "Sharp left"
        ManeuverType.SHARP_RIGHT -> "Sharp right"
        ManeuverType.UTURN -> "U-turn"
        ManeuverType.MERGE -> when (type.withSide(modifier)) {
            ManeuverType.SLIGHT_LEFT -> "Merge left"
            ManeuverType.SLIGHT_RIGHT -> "Merge right"
            else -> "Merge"
        }
        ManeuverType.FORK -> when (type.withSide(modifier)) {
            ManeuverType.SLIGHT_LEFT -> "Keep left"
            ManeuverType.SLIGHT_RIGHT -> "Keep right"
            else -> "Fork"
        }
        ManeuverType.ROUNDABOUT -> "Enter roundabout"
        ManeuverType.EXIT_ROUNDABOUT -> "Exit roundabout"
        ManeuverType.ARRIVE -> "Arrive"
        else -> "Continue"
    }

    fun instruction(type: ManeuverType, modifier: ManeuverModifier, roadName: String?): String {
        val action = maneuver(type, modifier)
        val name = roadName?.takeIf { it.isNotBlank() } ?: return action
        return when {
            type == ManeuverType.ARRIVE -> "$action at $name"
            // The road the rider wants comes at the exit, not on the way in.
            type == ManeuverType.ROUNDABOUT -> action
            // Offline preview routes name their legs "Towards <label>", which reads badly after "onto".
            name.startsWith(TOWARDS_PREFIX, ignoreCase = true) -> "$action towards ${name.substring(TOWARDS_PREFIX.length)}"
            type == ManeuverType.DEPART -> "$action on $name"
            else -> "$action onto $name"
        }
    }

    // Arrival legs and unnamed roads carry the destination's name, which must stay off the lock screen.
    fun publicRoadName(type: ManeuverType, roadName: String?, destination: String?): String? = roadName?.takeIf {
        val named = listOfNotNull(destination?.trim(), SidecarJson.truncateRoadName(destination))
        it.isNotBlank() && type != ManeuverType.ARRIVE && !it.startsWith(TOWARDS_PREFIX, ignoreCase = true) &&
            named.none { name -> name.equals(it.trim(), ignoreCase = true) }
    }

    private const val TOWARDS_PREFIX = "Towards "
}
