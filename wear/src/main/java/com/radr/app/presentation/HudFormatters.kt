package com.radr.app.presentation

import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.WatchHudStyle
import com.radr.core.protocol.withSide
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

object HudFormatters {

    fun maneuverLabel(type: ManeuverType, modifier: ManeuverModifier, sessionState: SessionState, isStop: Boolean = false): String = when (type) {
        ManeuverType.TURN_LEFT -> "LEFT"
        ManeuverType.TURN_RIGHT -> "RIGHT"
        ManeuverType.SLIGHT_LEFT -> "SLIGHT L"
        ManeuverType.SLIGHT_RIGHT -> "SLIGHT R"
        ManeuverType.SHARP_LEFT -> "SHARP L"
        ManeuverType.SHARP_RIGHT -> "SHARP R"
        ManeuverType.STRAIGHT -> "STRAIGHT"
        ManeuverType.UTURN -> "U-TURN"
        ManeuverType.ROUNDABOUT -> "ROUNDABOUT"
        ManeuverType.EXIT_ROUNDABOUT -> "EXIT"
        ManeuverType.MERGE -> when (type.withSide(modifier)) {
            ManeuverType.SLIGHT_LEFT -> "MERGE L"
            ManeuverType.SLIGHT_RIGHT -> "MERGE R"
            else -> "MERGE"
        }
        ManeuverType.FORK -> when (type.withSide(modifier)) {
            ManeuverType.SLIGHT_LEFT -> "KEEP L"
            ManeuverType.SLIGHT_RIGHT -> "KEEP R"
            else -> "FORK"
        }
        ManeuverType.DEPART -> "DEPART"
        ManeuverType.ARRIVE -> when {
            sessionState == SessionState.ARRIVED -> "ARRIVED"
            isStop -> "STOP"
            else -> "DEST"
        }
        ManeuverType.UNKNOWN -> "ROUTE"
    }

    fun distance(meters: Int, unitSystem: UnitSystem): String = when (unitSystem) {
        UnitSystem.IMPERIAL -> {
            val feet = (meters * 3.28084).toInt()
            if (feet >= 1000) String.format(Locale.getDefault(), "%.1f mi", meters / 1609.34) else "$feet ft"
        }
        UnitSystem.METRIC, UnitSystem.UNKNOWN -> {
            if (meters >= 1000) String.format(Locale.getDefault(), "%.1f km", meters / 1000.0) else "$meters m"
        }
    }

    fun speed(speedKmh: Int, unitSystem: UnitSystem): String = when (unitSystem) {
        UnitSystem.IMPERIAL -> "${(speedKmh * 0.621371).roundToInt()} mph"
        UnitSystem.METRIC, UnitSystem.UNKNOWN -> "$speedKmh km/h"
    }

    fun eta(etaEpochSeconds: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(etaEpochSeconds * 1_000L))

    fun telemetry(speedKmh: Int, unitSystem: UnitSystem, etaEpochSeconds: Long?): String {
        val speedText = speed(speedKmh, unitSystem)
        return etaEpochSeconds?.let { "$speedText | ${eta(it)}" } ?: speedText
    }

    fun hudStyle(style: WatchHudStyle): String = when (style) {
        WatchHudStyle.CHASE_RADAR_3D -> "Chase Radar 3D"
        WatchHudStyle.CHASE_RADAR_2D -> "Chase Radar 2D"
        WatchHudStyle.TURN_ONLY -> "Turn HUD"
        WatchHudStyle.UNKNOWN -> "Chase Radar 3D"
    }

    fun profile(profile: RiderProfile): String = when (profile) {
        RiderProfile.BICYCLE -> "Bike"
        RiderProfile.MOTORCYCLE, RiderProfile.UNKNOWN -> "Moto"
    }

    fun nextHudStyle(style: WatchHudStyle): WatchHudStyle = when (style) {
        WatchHudStyle.CHASE_RADAR_3D -> WatchHudStyle.CHASE_RADAR_2D
        WatchHudStyle.CHASE_RADAR_2D -> WatchHudStyle.TURN_ONLY
        WatchHudStyle.TURN_ONLY, WatchHudStyle.UNKNOWN -> WatchHudStyle.CHASE_RADAR_3D
    }
}
