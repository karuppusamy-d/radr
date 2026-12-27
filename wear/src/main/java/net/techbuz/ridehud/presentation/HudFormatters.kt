package net.techbuz.ridehud.presentation

import android.content.Context
import android.text.format.DateFormat
import androidx.annotation.StringRes
import net.techbuz.ridehud.R
import net.techbuz.ridehud.i18n.WatchLocales
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import net.techbuz.ridehud.core.protocol.withSide
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class DistanceDisplay(
    val value: String,
    val unit: String,
)

object HudFormatters {
    private val DAY_PERIOD = Regex("\\s*[abB]+\\s*")

    internal enum class DistanceUnit(
        @StringRes val formatRes: Int,
        @StringRes val unitRes: Int,
        val isDecimal: Boolean,
    ) {
        M(R.string.distance_m, R.string.unit_m, isDecimal = false),
        KM(R.string.distance_km, R.string.unit_km, isDecimal = true),
        FT(R.string.distance_ft, R.string.unit_ft, isDecimal = false),
        MI(R.string.distance_mi, R.string.unit_mi, isDecimal = true),
    }

    internal data class DistanceMeasurement(
        val value: Double,
        val unit: DistanceUnit,
    )

    internal enum class SpeedUnit(@StringRes val formatRes: Int) {
        KMH(R.string.speed_kmh),
        MPH(R.string.speed_mph),
    }

    internal data class SpeedMeasurement(
        val value: Int,
        val unit: SpeedUnit,
    )

    @StringRes
    fun maneuverLabelRes(
        type: ManeuverType,
        modifier: ManeuverModifier,
        sessionState: SessionState,
        isStop: Boolean = false,
    ): Int = when (type) {
        ManeuverType.TURN_LEFT -> R.string.maneuver_left
        ManeuverType.TURN_RIGHT -> R.string.maneuver_right
        ManeuverType.SLIGHT_LEFT -> R.string.maneuver_slight_left
        ManeuverType.SLIGHT_RIGHT -> R.string.maneuver_slight_right
        ManeuverType.SHARP_LEFT -> R.string.maneuver_sharp_left
        ManeuverType.SHARP_RIGHT -> R.string.maneuver_sharp_right
        ManeuverType.STRAIGHT -> R.string.maneuver_straight
        ManeuverType.UTURN -> R.string.maneuver_uturn
        ManeuverType.ROUNDABOUT -> R.string.maneuver_roundabout
        ManeuverType.EXIT_ROUNDABOUT -> R.string.maneuver_exit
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
        ManeuverType.DEPART -> R.string.maneuver_depart
        ManeuverType.ARRIVE -> when {
            sessionState == SessionState.ARRIVED -> R.string.maneuver_arrived
            isStop -> R.string.maneuver_stop
            else -> R.string.maneuver_dest
        }
        ManeuverType.UNKNOWN -> R.string.maneuver_route
    }

    fun maneuverLabel(
        context: Context,
        type: ManeuverType,
        modifier: ManeuverModifier,
        sessionState: SessionState,
        isStop: Boolean = false,
    ): String = context.getString(maneuverLabelRes(type, modifier, sessionState, isStop))

    internal fun measureDistance(meters: Int, unitSystem: UnitSystem): DistanceMeasurement = when (unitSystem) {
        UnitSystem.IMPERIAL -> {
            val feet = (meters * 3.28084).toInt()
            if (feet >= 1000) {
                DistanceMeasurement(meters / 1609.34, DistanceUnit.MI)
            } else {
                DistanceMeasurement(feet.toDouble(), DistanceUnit.FT)
            }
        }
        UnitSystem.METRIC, UnitSystem.UNKNOWN -> {
            if (meters >= 1000) {
                DistanceMeasurement(meters / 1000.0, DistanceUnit.KM)
            } else {
                DistanceMeasurement(meters.toDouble(), DistanceUnit.M)
            }
        }
    }

    internal fun formatDistanceValue(measurement: DistanceMeasurement, locale: Locale): String =
        if (measurement.unit.isDecimal) {
            formatOneDecimal(measurement.value, locale)
        } else {
            formatInteger(measurement.value.toInt(), locale)
        }

    fun distanceParts(context: Context, meters: Int, unitSystem: UnitSystem): DistanceDisplay {
        val measurement = measureDistance(meters, unitSystem)
        val value = formatDistanceValue(measurement, WatchLocales.effectiveLocale(context))
        return DistanceDisplay(value = value, unit = context.getString(measurement.unit.unitRes))
    }

    fun distance(context: Context, meters: Int, unitSystem: UnitSystem): String {
        val measurement = measureDistance(meters, unitSystem)
        val value = formatDistanceValue(measurement, WatchLocales.effectiveLocale(context))
        return context.getString(measurement.unit.formatRes, value)
    }

    internal fun measureSpeed(speedKmh: Int, unitSystem: UnitSystem): SpeedMeasurement = when (unitSystem) {
        UnitSystem.IMPERIAL -> SpeedMeasurement((speedKmh * 0.621371).roundToInt(), SpeedUnit.MPH)
        UnitSystem.METRIC, UnitSystem.UNKNOWN -> SpeedMeasurement(speedKmh, SpeedUnit.KMH)
    }

    fun speed(context: Context, speedKmh: Int, unitSystem: UnitSystem): String {
        val measurement = measureSpeed(speedKmh, unitSystem)
        val value = formatInteger(measurement.value, WatchLocales.effectiveLocale(context))
        return context.getString(measurement.unit.formatRes, value)
    }

    // Without AM or PM: an arrival is hours away at most, and some languages spell the marker out in a long word.
    fun eta(context: Context, etaEpochSeconds: Long): String {
        val locale = WatchLocales.effectiveLocale(context)
        val pattern = DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "Hm" else "hm")
        return SimpleDateFormat(pattern.replace(DAY_PERIOD, ""), locale).format(Date(etaEpochSeconds * 1_000L))
    }

    fun telemetry(context: Context, speedKmh: Int, unitSystem: UnitSystem, etaEpochSeconds: Long?): String {
        val speedText = speed(context, speedKmh, unitSystem)
        return etaEpochSeconds?.let { context.getString(R.string.hud_telemetry_with_eta, speedText, eta(context, it)) } ?: speedText
    }

    @StringRes
    fun hudStyleRes(style: WatchHudStyle): Int = when (style) {
        WatchHudStyle.CHASE_RADAR_3D -> R.string.hud_style_chase_radar_3d
        WatchHudStyle.CHASE_RADAR_2D -> R.string.hud_style_chase_radar_2d
        WatchHudStyle.TURN_ONLY -> R.string.hud_style_turn_only
        WatchHudStyle.UNKNOWN -> R.string.hud_style_chase_radar_3d
    }

    fun hudStyle(context: Context, style: WatchHudStyle): String = context.getString(hudStyleRes(style))

    @StringRes
    fun profileRes(profile: RiderProfile): Int = when (profile) {
        RiderProfile.BICYCLE -> R.string.profile_bike
        RiderProfile.MOTORCYCLE, RiderProfile.UNKNOWN -> R.string.profile_moto
    }

    fun profile(context: Context, profile: RiderProfile): String = context.getString(profileRes(profile))

    fun nextHudStyle(style: WatchHudStyle): WatchHudStyle = when (style) {
        WatchHudStyle.CHASE_RADAR_3D -> WatchHudStyle.CHASE_RADAR_2D
        WatchHudStyle.CHASE_RADAR_2D -> WatchHudStyle.TURN_ONLY
        WatchHudStyle.TURN_ONLY, WatchHudStyle.UNKNOWN -> WatchHudStyle.CHASE_RADAR_3D
    }

    private fun formatOneDecimal(value: Double, locale: Locale): String =
        NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = 1
            maximumFractionDigits = 1
        }.format(value)

    private fun formatInteger(value: Int, locale: Locale): String =
        NumberFormat.getIntegerInstance(locale).format(value)
}
