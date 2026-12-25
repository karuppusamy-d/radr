package com.radr.app.navigation

import androidx.annotation.DrawableRes
import com.radr.app.R
import com.radr.app.ui.RadrFormat
import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.arrivesAtStop
import com.radr.core.protocol.withSide
import kotlin.math.roundToInt

enum class NavIcon(@DrawableRes val drawable: Int) {
    APP(R.drawable.ic_radr_status),
    STRAIGHT(R.drawable.ic_nav_straight),
    LEFT(R.drawable.ic_nav_left),
    RIGHT(R.drawable.ic_nav_right),
    SLIGHT_LEFT(R.drawable.ic_nav_slight_left),
    SLIGHT_RIGHT(R.drawable.ic_nav_slight_right),
    SHARP_LEFT(R.drawable.ic_nav_sharp_left),
    SHARP_RIGHT(R.drawable.ic_nav_sharp_right),
    UTURN(R.drawable.ic_nav_uturn),
    ROUNDABOUT(R.drawable.ic_nav_roundabout),
    ARRIVE(R.drawable.ic_nav_arrive),
    ;

    companion object {
        fun of(type: ManeuverType, modifier: ManeuverModifier): NavIcon = when (type.withSide(modifier)) {
            ManeuverType.TURN_LEFT -> LEFT
            ManeuverType.TURN_RIGHT -> RIGHT
            ManeuverType.SLIGHT_LEFT -> SLIGHT_LEFT
            ManeuverType.SLIGHT_RIGHT -> SLIGHT_RIGHT
            ManeuverType.SHARP_LEFT -> SHARP_LEFT
            ManeuverType.SHARP_RIGHT -> SHARP_RIGHT
            ManeuverType.UTURN -> UTURN
            ManeuverType.ROUNDABOUT, ManeuverType.EXIT_ROUNDABOUT -> ROUNDABOUT
            ManeuverType.ARRIVE -> ARRIVE
            else -> STRAIGHT
        }
    }
}

// Everything the ride notification shows, so equal content means there is nothing new to post.
data class NavNotificationContent(
    val title: String,
    val text: String? = null,
    val subText: String? = null,
    // Status bar chip on Android 16+; only text under 7 characters is always shown whole.
    val chip: String? = null,
    val icon: NavIcon = NavIcon.APP,
    val progressPercent: Int? = null,
    // Changes with the next turn or ride state, which is when a dismissed notification may return.
    val stageKey: String,
    val isFreeRoam: Boolean = false,
)

object NavNotificationFormatter {
    fun starting(): NavNotificationContent = NavNotificationContent(title = "Starting navigation", stageKey = "starting")

    fun freeRoam(): NavNotificationContent =
        NavNotificationContent(title = "Watch map is on", text = "Sending the map around you to your watch", stageKey = "free-roam", isFreeRoam = true)

    // The lock screen shows this to anyone, so it never names the destination.
    fun ride(tick: NavTickPayload, totalMeters: Int, destination: String, offRouteNote: String?): NavNotificationContent {
        val units = tick.unitSystem
        val base = NavNotificationContent(
            title = "Navigating",
            subText = tripSummary(tick),
            progressPercent = progress(tick.remainingDistanceMeters, totalMeters),
            stageKey = "${tick.routeRevision}:${tick.state}:${tick.maneuverId}",
        )
        return when (tick.state) {
            SessionState.OFF_ROUTE, SessionState.REROUTING ->
                base.copy(title = "Off route", text = offRouteNote?.replaceFirstChar(Char::uppercase) ?: "Looking for a new route", progressPercent = null, subText = null)
            SessionState.GPS_UNAVAILABLE ->
                base.copy(title = "GPS signal lost", text = "Directions return with the signal", progressPercent = null, subText = null)
            SessionState.ARRIVED -> base.copy(title = "You have arrived", icon = NavIcon.ARRIVE, progressPercent = 100, subText = null)
            else -> {
                val meters = tick.distanceToManeuverMeters
                    ?: return base.copy(title = "Waiting for GPS", text = "Directions start with the first fix", progressPercent = null, subText = null)
                val shown = steady(meters, units)
                base.copy(
                    title = "${RadrFormat.distance(shown, units)} - ${if (tick.arrivesAtStop) "Arrive at stop" else RadrFormat.maneuver(tick.maneuverType, tick.maneuverModifier)}",
                    text = RadrFormat.publicRoadName(tick.maneuverType, tick.roadName, destination),
                    chip = chip(shown, units),
                    icon = NavIcon.of(tick.maneuverType, tick.maneuverModifier),
                )
            }
        }
    }

    private fun tripSummary(tick: NavTickPayload): String? {
        val left = tick.remainingDistanceMeters?.let { "${RadrFormat.distance(steady(it, tick.unitSystem), tick.unitSystem)} left" }
        val eta = tick.etaEpochSeconds?.let { RadrFormat.clock(it * 1000) }
        return listOfNotNull(left, eta).joinToString(", ").ifEmpty { null }
    }

    // Reroutes change the total, so the bar measures the line being ridden now.
    private fun progress(remaining: Int?, total: Int): Int? {
        if (remaining == null || total <= 0) return null
        return ((total - remaining) * 100.0 / total).roundToInt().coerceIn(0, 100)
    }

    // Far from a turn, 10 m steps would repost every second without helping the rider.
    private fun steady(meters: Int, units: UnitSystem): Int =
        if (units != UnitSystem.IMPERIAL && meters in 300 until 1000) (meters / 50.0).roundToInt() * 50 else meters

    private fun chip(meters: Int, units: UnitSystem): String {
        val perUnit = if (units == UnitSystem.IMPERIAL) 1609.344 else 1000.0
        val whole = meters / perUnit
        return if (whole >= 9.95) "${whole.roundToInt()} ${if (units == UnitSystem.IMPERIAL) "mi" else "km"}" else RadrFormat.distance(meters, units)
    }
}

// Decides when to post: only on change, and after a swipe not again until the next turn or state.
class NavNotificationGate {
    private var last: NavNotificationContent? = null
    private var dismissedStage: String? = null

    // Google asks apps not to promote a Live Update again once the rider has dismissed it.
    var mayPromote: Boolean = true
        private set

    @Synchronized
    fun shouldPost(content: NavNotificationContent): Boolean {
        if (content.stageKey == dismissedStage || content == last) return false
        dismissedStage = null
        last = content
        return true
    }

    @Synchronized
    fun onDismissed() {
        dismissedStage = last?.stageKey
        mayPromote = false
    }

    @Synchronized
    fun reset() {
        last = null
        dismissedStage = null
        mayPromote = true
    }
}
