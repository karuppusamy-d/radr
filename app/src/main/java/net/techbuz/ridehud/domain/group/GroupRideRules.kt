package net.techbuz.ridehud.domain.group

import kotlin.math.abs
import kotlin.math.roundToInt

// How long ago the phone of a rider was last heard. That says nothing about why.
internal enum class Freshness { LIVE, NO_UPDATE, LOST_CONTACT }

// Every number of live positions, to be tuned in one place. docs/group-rides-positions.md gives the reasons.
internal object GroupRideRules {
    const val LIVE_MS = 45_000L
    const val NO_UPDATE_MS = 180_000L

    // Enough of the past to compare with a position that is still live.
    const val TRACK_MS = 60_000L

    // Riders with more than this between them are not together.
    const val LARGE_GAP_METERS = 500.0

    // While moving it is the rider's choice, [PositionRate]. Whoever stops or sets off does not wait for that.
    const val SEND_CHANGE_MS = 2_000L
    const val SEND_RESTING_MS = 30_000L

    // Fixes come about every second, and one that is a little early must not wait for the next.
    const val SEND_EARLY_MS = 300L

    // Worse than this, or older, is no GPS.
    const val MAX_ACCURACY_METERS = 50.0
    const val FIX_LOST_MS = 10_000L

    // A rider stands after some seconds at almost no speed, and rides on with any real one. The radius catches a phone that reports no speed.
    const val STANDING_KMH = 2
    const val STANDING_AFTER_MS = 5_000L
    const val STANDING_RADIUS_METERS = 25.0

    // A pin is drawn where its rider should be by now, but never further from the last fix than this. Away from the line nobody knows the road.
    const val AHEAD_ON_LINE_MS = 4_000L
    const val AHEAD_OFF_LINE_MS = 2_500L

    // The direction of somebody slower than this is mostly noise.
    const val AHEAD_OFF_LINE_KMH = 10

    // Riding along the line, or back along it. Anything between has turned off, and where to is not known.
    const val ALONG_LINE_DEGREES = 60.0

    // How long a pin takes to its next place. So that place is where the rider should be after this time.
    const val GLIDE_MS = 1_000L

    // Without a connection of its own this phone hears nobody, so it cannot say that somebody is lost.
    fun freshness(ageMs: Long, isConnected: Boolean): Freshness = when {
        ageMs <= LIVE_MS -> Freshness.LIVE
        ageMs <= NO_UPDATE_MS || !isConnected -> Freshness.NO_UPDATE
        else -> Freshness.LOST_CONTACT
    }

    // As far as positions of phones allow: 50 m steps below 1 km and 100 m above.
    fun rounded(meters: Double): Int {
        val near = (meters / 50).roundToInt() * 50
        return if (abs(near) < 1_000) near else (meters / 100).roundToInt() * 100
    }
}
