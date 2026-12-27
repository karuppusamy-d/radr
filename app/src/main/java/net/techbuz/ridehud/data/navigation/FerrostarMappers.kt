package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SidecarJson
import com.stadiamaps.ferrostar.core.NavigationState
import uniffi.ferrostar.ManeuverModifier as FsManeuverModifier
import uniffi.ferrostar.ManeuverType as FsManeuverType
import uniffi.ferrostar.RouteDeviation
import uniffi.ferrostar.TripState
import kotlin.math.roundToInt

object FerrostarMappers {

    fun toValhallaCostingProfile(profile: RiderProfile): String = when (profile) {
        RiderProfile.BICYCLE -> "bicycle"
        RiderProfile.MOTORCYCLE, RiderProfile.UNKNOWN -> "motorcycle"
    }

    fun mapNavigationState(
        state: NavigationState,
        nowEpochSeconds: Long,
    ): NavigationProgress {
        return when (val trip = state.tripState) {
            is TripState.Idle -> NavigationProgress(state = SessionState.IDLE)
            is TripState.Complete -> NavigationProgress(
                state = SessionState.ARRIVED,
                maneuverId = "arrive",
                maneuverType = ManeuverType.ARRIVE,
                maneuverModifier = ManeuverModifier.NONE,
                distanceToManeuverMeters = 0,
                speedKmh = speedMpsToKmh(trip.userLocation.speed?.value),
                remainingDistanceMeters = 0,
                etaEpochSeconds = nowEpochSeconds,
            )
            is TripState.Navigating -> {
                val isOffRoute = trip.deviation is RouteDeviation.Deviation
                val sessionState = when {
                    state.isCalculatingNewRoute -> SessionState.REROUTING
                    isOffRoute -> SessionState.OFF_ROUTE
                    else -> SessionState.NAVIGATING
                }
                val primary = trip.visualInstruction?.primaryContent
                val stepIndex = trip.remainingSteps.size
                val maneuverId = "step-$stepIndex-${primary?.maneuverType?.name ?: "none"}"
                val remainingDurationSec = trip.progress.durationRemaining.roundToInt().coerceAtLeast(0)
                val roadName = SidecarJson.truncateRoadName(
                    primary?.text ?: trip.remainingSteps.firstOrNull()?.roadName
                )
                NavigationProgress(
                    state = sessionState,
                    maneuverId = maneuverId,
                    maneuverType = mapManeuverType(primary?.maneuverType, primary?.maneuverModifier),
                    maneuverModifier = mapManeuverModifier(primary?.maneuverModifier),
                    distanceToManeuverMeters = trip.progress.distanceToNextManeuver.roundToInt().coerceAtLeast(0),
                    roadName = roadName,
                    speedKmh = speedMpsToKmh(trip.userLocation.speed?.value),
                    remainingDistanceMeters = trip.progress.distanceRemaining.roundToInt().coerceAtLeast(0),
                    etaEpochSeconds = nowEpochSeconds + remainingDurationSec,
                    isOffRoute = isOffRoute,
                    isRerouting = state.isCalculatingNewRoute,
                    riderLocation = trip.snappedUserLocation.coordinates.let { GeoPoint(it.lat, it.lng) },
                    headingDegrees = trip.snappedUserLocation.courseOverGround?.degrees?.toDouble(),
                    legDistanceMeters = trip.remainingSteps.firstOrNull()?.distance?.roundToInt()?.takeIf { it > 0 },
                )
            }
        }
    }

    fun mapManeuverType(
        type: FsManeuverType?,
        modifier: FsManeuverModifier?,
    ): ManeuverType = when (type) {
        FsManeuverType.DEPART -> ManeuverType.DEPART
        FsManeuverType.ARRIVE -> ManeuverType.ARRIVE
        FsManeuverType.MERGE -> ManeuverType.MERGE
        FsManeuverType.FORK -> ManeuverType.FORK
        FsManeuverType.ROUNDABOUT, FsManeuverType.ROTARY, FsManeuverType.ROUNDABOUT_TURN -> ManeuverType.ROUNDABOUT
        FsManeuverType.EXIT_ROUNDABOUT, FsManeuverType.EXIT_ROTARY -> ManeuverType.EXIT_ROUNDABOUT
        FsManeuverType.CONTINUE, FsManeuverType.NEW_NAME, FsManeuverType.NOTIFICATION -> ManeuverType.STRAIGHT
        FsManeuverType.TURN, FsManeuverType.END_OF_ROAD, FsManeuverType.ON_RAMP, FsManeuverType.OFF_RAMP ->
            when (modifier) {
                FsManeuverModifier.U_TURN -> ManeuverType.UTURN
                FsManeuverModifier.SHARP_LEFT -> ManeuverType.SHARP_LEFT
                FsManeuverModifier.LEFT -> ManeuverType.TURN_LEFT
                FsManeuverModifier.SLIGHT_LEFT -> ManeuverType.SLIGHT_LEFT
                FsManeuverModifier.SHARP_RIGHT -> ManeuverType.SHARP_RIGHT
                FsManeuverModifier.RIGHT -> ManeuverType.TURN_RIGHT
                FsManeuverModifier.SLIGHT_RIGHT -> ManeuverType.SLIGHT_RIGHT
                FsManeuverModifier.STRAIGHT, null -> ManeuverType.STRAIGHT
            }
        null -> ManeuverType.UNKNOWN
    }

    fun mapManeuverModifier(modifier: FsManeuverModifier?): ManeuverModifier = when (modifier) {
        FsManeuverModifier.U_TURN -> ManeuverModifier.UTURN
        FsManeuverModifier.SHARP_RIGHT -> ManeuverModifier.SHARP_RIGHT
        FsManeuverModifier.RIGHT -> ManeuverModifier.RIGHT
        FsManeuverModifier.SLIGHT_RIGHT -> ManeuverModifier.SLIGHT_RIGHT
        FsManeuverModifier.STRAIGHT -> ManeuverModifier.STRAIGHT
        FsManeuverModifier.SLIGHT_LEFT -> ManeuverModifier.SLIGHT_LEFT
        FsManeuverModifier.LEFT -> ManeuverModifier.LEFT
        FsManeuverModifier.SHARP_LEFT -> ManeuverModifier.SHARP_LEFT
        null -> ManeuverModifier.NONE
    }

    private fun speedMpsToKmh(speedMps: Double?): Int {
        if (speedMps == null || speedMps <= 0.0 || speedMps.isNaN()) return 0
        return (speedMps * 3.6).roundToInt()
    }
}
