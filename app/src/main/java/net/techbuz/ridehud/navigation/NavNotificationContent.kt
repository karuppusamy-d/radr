package net.techbuz.ridehud.navigation

import android.content.Context
import androidx.annotation.DrawableRes
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.RideSharing
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.arrivesAtStop
import net.techbuz.ridehud.core.protocol.withSide
import kotlin.math.roundToInt

enum class NavIcon(@DrawableRes val drawable: Int) {
    APP(R.drawable.ic_ridehud_status),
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
    // The lines below the title when it is opened. Only while the group gets to know where the rider is, and then there is a button to leave it.
    val groupLines: List<String>? = null,
)

object NavNotificationFormatter {
    fun starting(context: Context): NavNotificationContent {
        val localized = AppLocales.localizedContext(context)
        return NavNotificationContent(title = localized.getString(R.string.notif_starting_navigation), stageKey = "starting")
    }

    fun freeRoam(context: Context): NavNotificationContent {
        val localized = AppLocales.localizedContext(context)
        return NavNotificationContent(
            title = localized.getString(R.string.notif_free_roam_title),
            text = localized.getString(R.string.notif_free_roam_text),
            stageKey = "free-roam",
            isFreeRoam = true,
        )
    }

    // Says that the group sees where the rider is, from the first moment in which it can until it no longer does, also while there is no connection. No names, places or distances of others.
    internal fun withSharing(context: Context, content: NavNotificationContent, sharing: RideSharing?, hasArrived: Boolean): NavNotificationContent {
        if (sharing == null || content.isFreeRoam) return content
        val localized = AppLocales.localizedContext(context)
        val text = when {
            !sharing.isConnected -> localized.getString(R.string.group_sharing_no_connection)
            sharing.isSending -> localized.resources.getQuantityString(R.plurals.group_sharing_with, sharing.riders, sharing.riders)
            else -> localized.getString(R.string.group_sharing_on)
        }
        // At the destination End ride counts as arrived.
        val end = if (hasArrived) null else localized.getString(R.string.group_end_ride_leaves)
        return content.copy(
            subText = text,
            stageKey = "${content.stageKey}:shared",
            // The header cuts long texts, so the opened notification begins with the whole sentence. The last lines are lost first when Android gives it little room.
            groupLines = listOfNotNull(text, content.text, end, content.subText),
        )
    }

    // The lock screen shows this to anyone, so it never names the destination.
    fun ride(
        context: Context,
        tick: NavTickPayload,
        totalMeters: Int,
        destination: String,
        offRouteNote: String?,
    ): NavNotificationContent {
        val localized = AppLocales.localizedContext(context)
        val locale = AppLocales.effectiveLocale(localized)
        val units = tick.unitSystem
        val base = NavNotificationContent(
            title = localized.getString(R.string.notif_navigating),
            subText = tripSummary(localized, tick),
            progressPercent = progress(tick.remainingDistanceMeters, totalMeters),
            stageKey = "${tick.routeRevision}:${tick.state}:${tick.maneuverId}",
        )
        return when (tick.state) {
            SessionState.OFF_ROUTE, SessionState.REROUTING -> base.copy(
                title = localized.getString(R.string.notif_off_route),
                text = offRouteNote?.replaceFirstChar { it.titlecase(locale) } ?: localized.getString(R.string.notif_looking_for_route),
                progressPercent = null,
                subText = null,
            )
            SessionState.GPS_UNAVAILABLE -> base.copy(
                title = localized.getString(R.string.notif_gps_lost_title),
                text = localized.getString(R.string.notif_gps_lost_text),
                progressPercent = null,
                subText = null,
            )
            SessionState.ARRIVED -> base.copy(
                title = localized.getString(R.string.notif_arrived),
                icon = NavIcon.ARRIVE,
                progressPercent = 100,
                subText = null,
            )
            else -> {
                val meters = tick.distanceToManeuverMeters ?: return base.copy(
                    title = localized.getString(R.string.notif_waiting_for_gps_title),
                    text = localized.getString(R.string.notif_waiting_for_gps_text),
                    progressPercent = null,
                    subText = null,
                )
                val shown = steady(meters, units)
                val action = if (tick.arrivesAtStop) {
                    localized.getString(R.string.maneuver_arrive_at_stop)
                } else {
                    RideHudFormat.maneuver(localized, tick.maneuverType, tick.maneuverModifier)
                }
                base.copy(
                    title = localized.getString(R.string.notif_distance_maneuver, RideHudFormat.distance(localized, shown, units), action),
                    text = RideHudFormat.publicRoadName(tick.maneuverType, tick.roadName, destination),
                    chip = chip(localized, shown, units),
                    icon = NavIcon.of(tick.maneuverType, tick.maneuverModifier),
                )
            }
        }
    }

    private fun tripSummary(context: Context, tick: NavTickPayload): String? {
        val left = tick.remainingDistanceMeters?.let {
            context.getString(R.string.notif_remaining_left, RideHudFormat.distance(context, steady(it, tick.unitSystem), tick.unitSystem))
        }
        val eta = tick.etaEpochSeconds?.let { RideHudFormat.clock(context, it * 1000) }
        return when {
            left != null && eta != null -> context.getString(R.string.notif_summary_pair, left, eta)
            else -> left ?: eta
        }
    }

    private fun chip(context: Context, meters: Int, units: UnitSystem): String {
        val locale = AppLocales.effectiveLocale(context)
        val perUnit = if (units == UnitSystem.IMPERIAL) 1609.344 else 1000.0
        val whole = meters / perUnit
        // Android 16+ Live Updates truncate chips of 7+ characters, so keep compact values without grouping separators.
        val formatted = if (whole >= 9.95) {
            val resId = if (units == UnitSystem.IMPERIAL) R.string.unit_miles_short else R.string.unit_kilometers_short
            context.getString(resId, RideHudFormat.formatInt(whole.roundToInt(), locale, grouping = false))
        } else {
            RideHudFormat.distance(context, meters, units)
        }
        return formatted
    }

    @Deprecated("Use Context overload for localized notifications")
    fun starting(): NavNotificationContent = NavNotificationContent(title = "Starting navigation", stageKey = "starting")

    @Deprecated("Use Context overload for localized notifications")
    fun freeRoam(): NavNotificationContent =
        NavNotificationContent(title = "Watch map is on", text = "Sending the map around you to your watch", stageKey = "free-roam", isFreeRoam = true)

    // The lock screen shows this to anyone, so it never names the destination.
    @Deprecated("Use Context overload for localized notifications")
    @Suppress("DEPRECATION")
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
                    title = "${RideHudFormat.distance(shown, units)} - ${if (tick.arrivesAtStop) "Arrive at stop" else RideHudFormat.maneuver(tick.maneuverType, tick.maneuverModifier)}",
                    text = RideHudFormat.publicRoadName(tick.maneuverType, tick.roadName, destination),
                    chip = chip(shown, units),
                    icon = NavIcon.of(tick.maneuverType, tick.maneuverModifier),
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun tripSummary(tick: NavTickPayload): String? {
        val left = tick.remainingDistanceMeters?.let { "${RideHudFormat.distance(steady(it, tick.unitSystem), tick.unitSystem)} left" }
        val eta = tick.etaEpochSeconds?.let { RideHudFormat.clock(it * 1000) }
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

    @Suppress("DEPRECATION")
    private fun chip(meters: Int, units: UnitSystem): String {
        val perUnit = if (units == UnitSystem.IMPERIAL) 1609.344 else 1000.0
        val whole = meters / perUnit
        return if (whole >= 9.95) "${whole.roundToInt()} ${if (units == UnitSystem.IMPERIAL) "mi" else "km"}" else RideHudFormat.distance(meters, units)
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
