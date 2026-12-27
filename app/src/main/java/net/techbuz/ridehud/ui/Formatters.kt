package net.techbuz.ridehud.ui

import android.content.Context
import android.text.format.DateFormat
import net.techbuz.ridehud.R
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import net.techbuz.ridehud.core.protocol.withSide
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class SpeedDisplay(val value: String, val unit: String)

object RideHudFormat {
    private const val METERS_PER_MILE = 1609.344
    private const val FEET_PER_METER = 3.28084
    private const val TOWARDS_PREFIX = "Towards "

    fun distance(context: Context, meters: Int?, units: UnitSystem): String {
        val localized = AppLocales.localizedContext(context)
        if (meters == null) return localized.getString(R.string.unit_unknown_value)
        val locale = AppLocales.effectiveLocale(localized)
        return if (units == UnitSystem.IMPERIAL) {
            val miles = meters / METERS_PER_MILE
            if (miles < 0.1) {
                val feet = (meters * FEET_PER_METER / 10).roundToInt() * 10
                localized.getString(R.string.unit_feet_short, formatInt(feet, locale))
            } else {
                localized.getString(R.string.unit_miles_short, formatOneDecimal(miles, locale))
            }
        } else {
            if (meters < 1000) {
                val rounded = (meters / 10.0).roundToInt() * 10
                localized.getString(R.string.unit_meters_short, formatInt(rounded, locale))
            } else {
                localized.getString(R.string.unit_kilometers_short, formatOneDecimal(meters / 1000.0, locale))
            }
        }
    }

    fun speedParts(context: Context, kmh: Int, units: UnitSystem): SpeedDisplay {
        val localized = AppLocales.localizedContext(context)
        val locale = AppLocales.effectiveLocale(localized)
        return if (units == UnitSystem.IMPERIAL) {
            val value = (kmh / 1.609344).roundToInt()
            SpeedDisplay(formatInt(value, locale), localized.getString(R.string.unit_mph_label))
        } else {
            SpeedDisplay(formatInt(kmh, locale), localized.getString(R.string.unit_kmh_label))
        }
    }

    fun speed(context: Context, kmh: Int, units: UnitSystem): String {
        val localized = AppLocales.localizedContext(context)
        val parts = speedParts(localized, kmh, units)
        return localized.getString(R.string.unit_speed_value, parts.value, parts.unit)
    }

    fun duration(context: Context, minutes: Int): String {
        val localized = AppLocales.localizedContext(context)
        val locale = AppLocales.effectiveLocale(localized)
        return when {
            minutes < 60 -> localized.getString(R.string.unit_min_short, formatInt(minutes, locale))
            minutes % 60 == 0 -> localized.getString(R.string.unit_hr_short, formatInt(minutes / 60, locale))
            else -> localized.getString(R.string.unit_hr_min_short, formatInt(minutes / 60, locale), formatInt(minutes % 60, locale))
        }
    }

    fun clock(context: Context, epochMs: Long): String {
        val localized = AppLocales.localizedContext(context)
        return DateFormat.getTimeFormat(localized).format(Date(epochMs))
    }

    fun rideDate(context: Context, epochMs: Long): String {
        val localized = AppLocales.localizedContext(context)
        val locale = AppLocales.effectiveLocale(localized)
        val skeleton = if (DateFormat.is24HourFormat(localized)) "dMMMHm" else "dMMMhm"
        val pattern = DateFormat.getBestDateTimePattern(locale, skeleton)
        return SimpleDateFormat(pattern, locale).format(Date(epochMs))
    }

    fun month(context: Context, month: YearMonth): String {
        val locale = AppLocales.effectiveLocale(AppLocales.localizedContext(context))
        return month.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMMMyyyy"), locale))
    }

    fun profile(context: Context, profile: RiderProfile): String {
        val localized = AppLocales.localizedContext(context)
        return localized.getString(if (profile == RiderProfile.BICYCLE) R.string.nav_profile_bicycle else R.string.nav_profile_motorcycle)
    }

    fun hudStyle(context: Context, style: WatchHudStyle): String {
        val localized = AppLocales.localizedContext(context)
        val resId = when (style) {
            WatchHudStyle.CHASE_RADAR_2D -> R.string.nav_hud_style_chase_2d
            WatchHudStyle.TURN_ONLY -> R.string.nav_hud_style_turn_only
            else -> R.string.nav_hud_style_chase_3d
        }
        return localized.getString(resId)
    }

    fun megabytes(context: Context, bytes: Long): String {
        val localized = AppLocales.localizedContext(context)
        val locale = AppLocales.effectiveLocale(localized)
        return localized.getString(R.string.unit_mb, formatOneDecimal(bytes / 1_048_576.0, locale))
    }

    fun storage(context: Context, bytes: Long): String {
        val localized = AppLocales.localizedContext(context)
        val locale = AppLocales.effectiveLocale(localized)
        return if (bytes >= 1_073_741_824L) {
            localized.getString(R.string.unit_gb, formatOneDecimal(bytes / 1_073_741_824.0, locale))
        } else {
            megabytes(localized, bytes)
        }
    }

    fun maneuver(context: Context, type: ManeuverType, modifier: ManeuverModifier): String {
        val localized = AppLocales.localizedContext(context)
        val resId = maneuverResId(type, modifier)
        return localized.getString(resId)
    }

    fun instruction(context: Context, type: ManeuverType, modifier: ManeuverModifier, roadName: String?): String {
        val localized = AppLocales.localizedContext(context)
        val action = maneuver(localized, type, modifier)
        val name = roadName?.takeIf { it.isNotBlank() } ?: return action
        return when {
            type == ManeuverType.ARRIVE -> localized.getString(R.string.nav_instruction_at, action, name)
            // The road the rider wants comes at the exit, not on the way in.
            type == ManeuverType.ROUNDABOUT -> action
            // Offline preview routes name their legs "Towards <label>", which reads badly after "onto".
            name.startsWith(TOWARDS_PREFIX, ignoreCase = true) -> localized.getString(R.string.nav_instruction_towards, action, name.substring(TOWARDS_PREFIX.length))
            type == ManeuverType.DEPART -> localized.getString(R.string.nav_instruction_on, action, name)
            else -> localized.getString(R.string.nav_instruction_onto, action, name)
        }
    }

    internal fun formatInt(value: Int, locale: Locale, grouping: Boolean = false): String =
        NumberFormat.getIntegerInstance(locale).apply { isGroupingUsed = grouping }.format(value)

    internal fun formatOneDecimal(value: Double, locale: Locale, grouping: Boolean = false): String =
        NumberFormat.getNumberInstance(locale).apply {
            isGroupingUsed = grouping
            minimumFractionDigits = 1
            maximumFractionDigits = 1
        }.format(value)

    internal fun maneuverResId(type: ManeuverType, modifier: ManeuverModifier): Int = when (type) {
        ManeuverType.DEPART -> R.string.maneuver_start
        ManeuverType.TURN_LEFT -> R.string.maneuver_turn_left
        ManeuverType.TURN_RIGHT -> R.string.maneuver_turn_right
        ManeuverType.SLIGHT_LEFT -> R.string.maneuver_slight_left
        ManeuverType.SLIGHT_RIGHT -> R.string.maneuver_slight_right
        ManeuverType.SHARP_LEFT -> R.string.maneuver_sharp_left
        ManeuverType.SHARP_RIGHT -> R.string.maneuver_sharp_right
        ManeuverType.UTURN -> R.string.maneuver_uturn
        ManeuverType.MERGE -> when (type.withSide(modifier)) {
            ManeuverType.SLIGHT_LEFT -> R.string.maneuver_merge_left
            ManeuverType.SLIGHT_RIGHT -> R.string.maneuver_merge_right
            else -> R.string.maneuver_merge
        }
        ManeuverType.FORK -> when (type.withSide(modifier)) {
            ManeuverType.SLIGHT_LEFT -> R.string.maneuver_keep_left
            ManeuverType.SLIGHT_RIGHT -> R.string.maneuver_keep_right
            else -> R.string.maneuver_fork
        }
        ManeuverType.ROUNDABOUT -> R.string.maneuver_enter_roundabout
        ManeuverType.EXIT_ROUNDABOUT -> R.string.maneuver_exit_roundabout
        ManeuverType.ARRIVE -> R.string.maneuver_arrive
        else -> R.string.maneuver_continue
    }

    @Deprecated("Use Context overload for localized formatting")
    fun distance(meters: Int?, units: UnitSystem): String {
        if (meters == null) return "--"
        return if (units == UnitSystem.IMPERIAL) {
            val miles = meters / METERS_PER_MILE
            if (miles < 0.1) "${(meters * FEET_PER_METER / 10).roundToInt() * 10} ft" else String.format(Locale.US, "%.1f mi", miles)
        } else {
            if (meters < 1000) "${(meters / 10.0).roundToInt() * 10} m" else String.format(Locale.US, "%.1f km", meters / 1000.0)
        }
    }

    @Deprecated("Use Context overload for localized formatting")
    fun speed(kmh: Int, units: UnitSystem): String =
        if (units == UnitSystem.IMPERIAL) "${(kmh / 1.609344).roundToInt()} mph" else "$kmh km/h"

    // Prototype preview heuristic: average urban speed per profile, rounded up to a whole minute.
    fun previewMinutes(meters: Int, profile: RiderProfile): Int {
        val kmh = if (profile == RiderProfile.BICYCLE) 18.0 else 42.0
        return ((meters / 1000.0) / kmh * 60.0).roundToInt().coerceAtLeast(1)
    }

    @Deprecated("Use Context overload for localized formatting")
    fun duration(minutes: Int): String = when {
        minutes < 60 -> "$minutes min"
        minutes % 60 == 0 -> "${minutes / 60} hr"
        else -> "${minutes / 60} hr ${minutes % 60} min"
    }

    @Deprecated("Use Context overload for localized formatting")
    fun clock(epochMs: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))

    @Deprecated("Use Context overload for localized formatting")
    fun rideDate(epochMs: Long): String = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(epochMs))

    @Deprecated("Use Context overload for localized formatting")
    fun profile(profile: RiderProfile): String = when (profile) {
        RiderProfile.BICYCLE -> "Bicycle"
        else -> "Motorcycle"
    }

    @Deprecated("Use Context overload for localized formatting")
    fun hudStyle(style: WatchHudStyle): String = when (style) {
        WatchHudStyle.CHASE_RADAR_2D -> "Chase Radar 2D"
        WatchHudStyle.TURN_ONLY -> "Turn HUD"
        else -> "Chase Radar 3D"
    }

    @Deprecated("Use Context overload for localized formatting")
    fun megabytes(bytes: Long): String = String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)

    @Deprecated("Use Context overload for localized formatting")
    fun storage(bytes: Long): String =
        if (bytes >= 1_073_741_824L) String.format(Locale.US, "%.1f GB", bytes / 1_073_741_824.0) else megabytes(bytes)

    @Deprecated("Use Context overload for localized formatting")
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

    @Deprecated("Use Context overload for localized formatting")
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
}
