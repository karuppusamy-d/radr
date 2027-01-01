package net.techbuz.ridehud.data.settings

// How often this phone tells a group ride where it is, while it moves. The others choose for theirs.
enum class PositionRate(val seconds: Int) {
    EVERY_2_SECONDS(2),
    EVERY_5_SECONDS(5),
    EVERY_10_SECONDS(10),
    ;

    val everyMs: Long get() = seconds * 1_000L

    companion object {
        val DEFAULT = EVERY_2_SECONDS
    }
}

// How the other riders look on the map of this phone.
enum class RiderLook {
    // A green disc right on the route.
    ON_ROAD,

    // A disc beside the route, which leaves the road free.
    PIN,

    // As [ON_ROAD], with a tip that shows where they are heading.
    DIRECTION,

    // As [ON_ROAD], with a colour for each rider.
    COLORS,

    // Small and without an initial.
    DOT,
    ;

    companion object {
        val DEFAULT = ON_ROAD
    }
}
