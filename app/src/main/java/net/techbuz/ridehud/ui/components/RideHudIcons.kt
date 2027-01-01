package net.techbuz.ridehud.ui.components

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color

// Stroke icons transcribed from the prototype's 24px line icons, so no icon library dependency is needed.
object RideHudIcons {
    private fun icon(name: String, vararg paths: String, autoMirror: Boolean = false): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f, autoMirror = autoMirror)
            .apply {
                paths.forEach { d ->
                    addPath(
                        pathData = addPathNodes(d),
                        fill = null,
                        stroke = SolidColor(Color.Black),
                        strokeLineWidth = 2f,
                        strokeLineCap = StrokeCap.Round,
                        strokeLineJoin = StrokeJoin.Round,
                    )
                }
            }
            .build()

    private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r},${cy}a$r,$r 0 1,0 ${2 * r},0a$r,$r 0 1,0 ${-2 * r},0"
    private fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float) = "M${cx - rx},${cy}a$rx,$ry 0 1,0 ${2 * rx},0a$rx,$ry 0 1,0 ${-2 * rx},0"
    private fun line(x1: Float, y1: Float, x2: Float, y2: Float) = "M$x1,${y1}L$x2,$y2"
    private fun poly(points: String, close: Boolean = false): String {
        val nums = points.trim().split(Regex("[\\s,]+")).map { it.toFloat() }
        val sb = StringBuilder("M${nums[0]},${nums[1]}")
        var i = 2
        while (i + 1 < nums.size) {
            sb.append("L${nums[i]},${nums[i + 1]}")
            i += 2
        }
        if (close) sb.append("Z")
        return sb.toString()
    }

    val Search by lazy { icon("search", circle(11f, 11f, 8f), line(21f, 21f, 16.65f, 16.65f)) }
    val Volume by lazy { icon("volume", poly("11 5 6 9 2 9 2 15 6 15 11 19 11 5", true), "M15.54 8.46a5 5 0 0 1 0 7.07") }
    val Layers by lazy { icon("layers", poly("12 2 2 7 12 12 22 7 12 2", true), poly("2 17 12 22 22 17"), poly("2 12 12 17 22 12")) }
    val Palette by lazy {
        icon(
            "palette",
            circle(13.5f, 6.5f, 1.5f), circle(17.5f, 10.5f, 1.5f), circle(8.5f, 7.5f, 1.5f), circle(6.5f, 12.5f, 1.5f),
            "M12 2C6.5 2 2 6.5 2 12s4.5 10 10 10c.9 0 1.6-.7 1.6-1.6 0-.4-.2-.8-.4-1.1-.3-.3-.4-.7-.4-1.1 0-.9.7-1.6 1.6-1.6H16c3.3 0 6-2.7 6-6 0-4.9-4.5-8.6-10-8.6z",
        )
    }
    val Navigation by lazy { icon("navigation", poly("3 11 22 2 13 21 11 13 3 11", true)) }
    val Bookmark by lazy { icon("bookmark", "M19 21l-7-5-7 5V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z") }
    val Close by lazy { icon("close", line(18f, 6f, 6f, 18f), line(6f, 6f, 18f, 18f)) }
    val Back by lazy { icon("back", line(19f, 12f, 5f, 12f), poly("12 19 5 12 12 5"), autoMirror = true) }
    val Map by lazy { icon("map", poly("1 6 1 22 8 18 16 22 23 18 23 2 16 6 8 2 1 6", true), line(8f, 2f, 8f, 18f), line(16f, 6f, 16f, 22f)) }
    val Settings by lazy {
        icon(
            "settings",
            circle(12f, 12f, 3f),
            "M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 0 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 0 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 0 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 0 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z",
        )
    }
    val Trash by lazy { icon("trash", poly("3 6 5 6 21 6"), "M19 6l-1 14H6L5 6", "M10 11v6", "M14 11v6", "M9 6V4h6v2") }
    val Clock by lazy { icon("clock", circle(12f, 12f, 10f), poly("12 6 12 12 16 14")) }
    val ChevronRight by lazy { icon("chevron", poly("9 18 15 12 9 6"), autoMirror = true) }
    val Upload by lazy { icon("upload", "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4", poly("17 8 12 3 7 8"), line(12f, 3f, 12f, 15f)) }
    val Download by lazy { icon("download", "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4", poly("7 10 12 15 17 10"), line(12f, 15f, 12f, 3f)) }
    val Database by lazy { icon("database", ellipse(12f, 5f, 9f, 3f), "M21 12c0 1.66-4 3-9 3s-9-1.34-9-3", "M3 5v14c0 1.66 4 3 9 3s9-1.34 9-3V5") }
    val Watch by lazy {
        icon(
            "watch",
            circle(12f, 12f, 7f),
            poly("12 9 12 12 13.5 13.5"),
            "M16.51 17.35l-.35 3.83a2 2 0 0 1-2 1.82H9.83a2 2 0 0 1-2-1.82l-.35-3.83m.01-10.7l.35-3.83A2 2 0 0 1 9.83 1h4.35a2 2 0 0 1 2 1.82l.35 3.83",
        )
    }
    val Activity by lazy { icon("activity", poly("22 12 18 12 15 21 9 3 6 12 2 12")) }
    val Plus by lazy { icon("plus", line(12f, 5f, 12f, 19f), line(5f, 12f, 19f, 12f)) }
    val Check by lazy { icon("check", poly("20 6 9 17 4 12")) }
    val Crosshair by lazy {
        icon("crosshair", circle(12f, 12f, 10f), line(22f, 12f, 18f, 12f), line(6f, 12f, 2f, 12f), line(12f, 6f, 12f, 2f), line(12f, 22f, 12f, 18f))
    }
    val Refresh by lazy {
        icon(
            "refresh",
            poly("23 4 23 10 17 10"),
            poly("1 20 1 14 7 14"),
            "M3.51 9a9 9 0 0 1 14.85-3.36L23 10M1 14l4.64 4.36A9 9 0 0 0 20.49 15",
        )
    }
    val User by lazy { icon("user", "M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2", circle(12f, 7f, 4f)) }
    val Shield by lazy { icon("shield", "M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z") }
    val Info by lazy { icon("info", circle(12f, 12f, 10f), line(12f, 16f, 12f, 12f), line(12f, 8f, 12.01f, 8f)) }
    val Alert by lazy {
        icon(
            "alert",
            "M10.29 3.86L1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0z",
            line(12f, 9f, 12f, 13f),
            line(12f, 17f, 12.01f, 17f),
        )
    }
    val Play by lazy { icon("play", poly("5 3 19 12 5 21 5 3", true)) }
    val Flag by lazy { icon("flag", "M5 4h13l-3 4.5 3 4.5H5z", line(5f, 21f, 5f, 3f)) }
    val Pin by lazy { icon("pin", "M21 10c0 7-9 13-9 13s-9-6-9-13a9 9 0 0 1 18 0z", circle(12f, 10f, 3f)) }
    val Key by lazy {
        icon("key", "M21 2l-2 2m-7.61 7.61a5.5 5.5 0 1 1-7.778 7.778 5.5 5.5 0 0 1 7.777-7.777zm0 0L15.5 7.5m0 0l3 3L22 7l-3-3m-3.5 3.5L19 4")
    }
    val Mail by lazy { icon("mail", "M4 4h16c1.1 0 2 .9 2 2v12c0 1.1-.9 2-2 2H4c-1.1 0-2-.9-2-2V6c0-1.1.9-2 2-2z", poly("22 6 12 13 2 6")) }
    val LogOut by lazy { icon("logout", "M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4", poly("16 17 21 12 16 7"), line(21f, 12f, 9f, 12f), autoMirror = true) }
    val Cloud by lazy { icon("cloud", "M18 10h-1.26A8 8 0 1 0 9 20h9a5 5 0 0 0 0-10z") }
    val Globe by lazy { icon("globe", circle(12f, 12f, 10f), line(2f, 12f, 22f, 12f), "M12 2a15.3 15.3 0 0 1 4 10 15.3 15.3 0 0 1-4 10 15.3 15.3 0 0 1-4-10 15.3 15.3 0 0 1 4-10z") }
    val Edit by lazy { icon("edit", "M12 20h9", "M16.5 3.5a2.121 2.121 0 0 1 3 3L7 19l-4 1 1-4L16.5 3.5z") }
    val Pause by lazy { icon("pause", line(6f, 4f, 6f, 20f), line(18f, 4f, 18f, 20f)) }
    val Home by lazy { icon("home", poly("3 9 12 2 21 9 21 20 3 20 3 9", true), poly("9 20 9 12 15 12 15 20")) }
    val Briefcase by lazy { icon("briefcase", "M2 7h20v13H2z", "M16 7V5a2 2 0 0 0-2-2h-4a2 2 0 0 0-2 2v2") }
    val Folder by lazy { icon("folder", "M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z") }
    val Code by lazy { icon("code", poly("16 18 22 12 16 6"), poly("8 6 2 12 8 18")) }
    val Star by lazy { icon("star", poly("12 2 15.09 8.26 22 9.27 17 14.14 18.18 21.02 12 17.77 5.82 21.02 7 14.14 2 9.27 8.91 8.26 12 2", true)) }
    val Eye by lazy {
        icon(
            "eye",
            "M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z",
            circle(12f, 12f, 3f),
        )
    }
    val EyeOff by lazy {
        icon(
            "eye_off",
            "M17.94 17.94A10.07 10.07 0 0 1 12 20c-7 0-11-8-11-8a18.45 18.45 0 0 1 5.06-5.94",
            "M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-2.16 3.19",
            "M14.12 14.12a3 3 0 1 1-4.24-4.24",
            line(1f, 1f, 23f, 23f),
        )
    }
    val Moon by lazy { icon("moon", "M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z") }
    val Share by lazy { icon("share", circle(18f, 5f, 3f), circle(6f, 12f, 3f), circle(18f, 19f, 3f), "M8.6 13.5l6.8 4", "M15.4 6.5l-6.8 4") }
    val Directions by lazy { icon("directions", "M12 2l10 10-10 10L2 12z", "M9 15v-3a1 1 0 0 1 1-1h5", "M13 8.5l2.5 2.5L13 13.5", autoMirror = true) }
    val Grip by lazy { icon("grip", line(5f, 9f, 19f, 9f), line(5f, 15f, 19f, 15f)) }
    val Options by lazy { icon("options", "M4 21v-7M4 10V3M12 21v-9M12 8V3M20 21v-5M20 12V3M1 14h6M9 8h6M17 16h6") }
    val Swap by lazy { icon("swap", "M7 21V3", "M3 7l4-4 4 4", "M17 3v18", "M13 17l4 4 4-4") }
    val Copy by lazy { icon("copy", "M9 9h12v12H9z", "M5 15H3V3h12v2") }
    val File by lazy { icon("file", "M14 2H6v20h12V6z", "M14 2v4h4") }
    val Send by lazy { icon("send", "M22 2L11 13", "M22 2l-7 20-4-9-9-4z", autoMirror = true) }
    val VolumeOff by lazy { icon("volume_off", poly("11 5 6 9 2 9 2 15 6 15 11 19 11 5", true), line(22f, 9f, 16f, 15f), line(16f, 9f, 22f, 15f)) }
    val Overview by lazy { icon("overview", circle(6f, 18.5f, 2.5f), circle(18f, 5.5f, 2.5f), "M8.5 18.5H15a3.5 3.5 0 0 0 0-7H9a3.5 3.5 0 0 1 0-7h6.5") }
    val Skip by lazy { icon("skip", poly("5 4 15 12 5 20 5 4", true), line(19f, 5f, 19f, 19f), autoMirror = true) }
    val ChevronUp by lazy { icon("chevron_up", poly("18 15 12 9 6 15")) }
    val ChevronDown by lazy { icon("chevron_down", poly("6 9 12 15 18 9")) }
    val Cube by lazy { icon("cube", "M12 2L3 7v10l9 5 9-5V7z", "M3 7l9 5 9-5", "M12 12v10") }
    val Names by lazy { icon("names", "M4 6V4h16v2", "M12 4v16", "M9 20h6") }
    val Hazard by lazy { icon("hazard", "M12 3L2 20h20z", "M12 10v4", "M12 17v.1") }
    val Frame by lazy { icon("frame", "M4 8V4h4", "M16 4h4v4", "M20 16v4h-4", "M8 20H4v-4") }
    val Motorcycle by lazy { icon("motorcycle", circle(5f, 15.5f, 3.5f), circle(19f, 15.5f, 3.5f), "M5 15.5h6l4-5H8", "M19 15.5L15 6h-3") }
    val Bicycle by lazy { icon("bicycle", circle(5.5f, 16.5f, 3.5f), circle(18.5f, 16.5f, 3.5f), "M5.5 16.5L9 9h6l3.5 7.5", "M9 9l3 7.500L15 9", "M8 6h3", "M15 9l-1-3h3") }
    val Fuel by lazy { icon("fuel", "M5 21V4h9v17", "M3 21h13", "M5 11h9", "M14 8l4 3v6a1.5 1.5 0 0 0 3 0V9l-3-3") }
    val Cup by lazy { icon("cup", "M4 9h13v7a4 4 0 0 1-4 4H8a4 4 0 0 1-4-4z", "M17 10h1a3 3 0 0 1 0 6h-1", "M8 3v3", "M13 3v3") }
    val Meal by lazy { icon("meal", "M4 3v6a3 3 0 0 0 6 0V3", "M7 3v18", "M20 21V3c-3 1-5 4-5 8v3h5") }
    val Lock by lazy { icon("lock", "M5 11h14v10H5z", "M7 11V7a5 5 0 0 1 10 0v4") }
}
