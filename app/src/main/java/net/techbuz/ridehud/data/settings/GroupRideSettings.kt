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
