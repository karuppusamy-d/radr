package net.techbuz.ridehud.data.settings

enum class BatterySaverDelay(val label: String, val timeoutMs: Long?) {
    OFF("Off", null),
    SECONDS_15("15 s", 15_000L),
    SECONDS_30("30 s", 30_000L),
    SECONDS_60("60 s", 60_000L),
}

enum class BatterySaverLayout(val title: String, val shortLabel: String) {
    WIREFRAME_MAP("Wireframe Map", "Wireframe"),
    TURN_ONLY("Turn-Only Minimal", "Turn-Only"),
    CORRIDOR_STRIP("Corridor Strip", "Corridor"),
}

// How the dim map moves between turns: fewer redraws let the screen slow down and save battery.
enum class DimMapMotion(val label: String) {
    SMOOTH("Smooth"),
    TEN_PER_SECOND("10 a second"),
    ONCE_PER_SECOND("Once a second"),
}
