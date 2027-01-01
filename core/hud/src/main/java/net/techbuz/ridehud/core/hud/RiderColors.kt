package net.techbuz.ridehud.core.hud

// How another rider of a group ride looks on the phone and on the watch. Not from the theme, or a disc would vanish on a route of the same colour.
object RiderColors {
    const val DISC = "#255430"
    const val RIM = "#8CE6A0"
    const val INK = "#DDF7E3"
    const val WHITE = "#FFFFFF"

    // Dark enough for a white initial, and neither red nor amber, which mean a warning.
    val EACH = listOf("#2F6FED", "#8E44EC", "#0B7F7F", "#C2338B", "#5E7A12", "#8A5A3B", "#2B3A8C", "#5A6775")

    fun indexOf(rider: Int): Int = rider.mod(EACH.size)
}
