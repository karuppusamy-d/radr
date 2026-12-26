package com.radr.app.ui.studio

import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.graphics.Color
import com.radr.app.data.settings.ThemeTarget
import com.radr.core.protocol.LayerStyleToken
import com.radr.core.protocol.SidecarColors
import com.radr.core.protocol.SidecarJson
import com.radr.core.protocol.ThemeTokens
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

fun hexColor(hex: String, alpha: Float = 1f): Color = Color(SidecarColors.toArgb(hex, alpha))

enum class TokenField { HUD, BG, MAJOR, MEDIUM, MINOR, GLOW, ROUTE, WATER, BUILDINGS, LABELS, BIKE, HAZARDS }

data class SliderSpec(val isWidth: Boolean, val min: Float, val max: Float, val step: Float) {
    val label: String get() = if (isWidth) "Width" else "Opacity"

    fun snap(value: Float): Float = (((value - min) / step).roundToInt() * step + min).coerceIn(min, max)
}

data class TokenRowSpec(val field: TokenField, val label: String, val slider: SliderSpec? = null)

data class TokenGroup(val title: String, val rows: List<TokenRowSpec>)

private fun width(min: Float, max: Float, step: Float) = SliderSpec(true, min, max, step)
private fun opacity(min: Float) = SliderSpec(false, min, 1f, 0.1f)

private val TOKEN_GROUPS = listOf(
    TokenGroup("Route", listOf(TokenRowSpec(TokenField.GLOW, "Route glow", width(3.5f, 8.5f, 0.5f)), TokenRowSpec(TokenField.ROUTE, "Route line"))),
    TokenGroup(
        "Roads",
        listOf(
            TokenRowSpec(TokenField.MAJOR, "Highways", width(2f, 7.5f, 0.5f)),
            TokenRowSpec(TokenField.MEDIUM, "Main roads", width(1f, 5f, 0.4f)),
            TokenRowSpec(TokenField.MINOR, "Streets", opacity(0.1f)),
            TokenRowSpec(TokenField.BIKE, "Cycleways", width(1.5f, 5f, 0.5f)),
        ),
    ),
    TokenGroup(
        "Map",
        listOf(
            TokenRowSpec(TokenField.BG, "Background"),
            TokenRowSpec(TokenField.WATER, "Water", opacity(0.2f)),
            TokenRowSpec(TokenField.BUILDINGS, "Buildings", opacity(0.1f)),
            TokenRowSpec(TokenField.LABELS, "Names", opacity(0.2f)),
        ),
    ),
    TokenGroup("Rider and alerts", listOf(TokenRowSpec(TokenField.HUD, "Rider and accent"), TokenRowSpec(TokenField.HAZARDS, "Cameras and hazards"))),
)

// The watch radar draws no names, so there is nothing to colour.
fun tokenGroups(target: ThemeTarget): List<TokenGroup> = when (target) {
    ThemeTarget.PHONE -> TOKEN_GROUPS
    ThemeTarget.WATCH -> TOKEN_GROUPS.map { group -> group.copy(rows = group.rows.filterNot { it.field == TokenField.LABELS }) }
}

val QUICK_COLOURS = listOf("#39FF14" to "green", "#00F0FF" to "cyan", "#FF6B00" to "orange", "#FF2EDB" to "pink", "#FACC15" to "yellow", "#FFFFFF" to "white")

object TokenAccess {
    fun color(t: ThemeTokens, f: TokenField): String = when (f) {
        TokenField.HUD -> t.hudAccent
        TokenField.BG -> t.background
        else -> layer(t, f)!!.color
    }

    fun layer(t: ThemeTokens, f: TokenField): LayerStyleToken? = when (f) {
        TokenField.HUD, TokenField.BG -> null
        TokenField.MAJOR -> t.majorRoads
        TokenField.MEDIUM -> t.mediumRoads
        TokenField.MINOR -> t.minorRoads
        TokenField.GLOW -> t.routeGlow
        TokenField.ROUTE -> t.routeCore
        TokenField.WATER -> t.water
        TokenField.BUILDINGS -> t.buildings
        TokenField.LABELS -> t.labels
        TokenField.BIKE -> t.bikeLanes
        TokenField.HAZARDS -> t.hazards
    }

    fun withColor(t: ThemeTokens, f: TokenField, hex: String): ThemeTokens = when (f) {
        TokenField.HUD -> t.copy(hudAccent = hex)
        TokenField.BG -> t.copy(background = hex)
        else -> withLayer(t, f, layer(t, f)!!.copy(color = hex))
    }

    fun withLayer(t: ThemeTokens, f: TokenField, l: LayerStyleToken): ThemeTokens = when (f) {
        TokenField.HUD, TokenField.BG -> t
        TokenField.MAJOR -> t.copy(majorRoads = l)
        TokenField.MEDIUM -> t.copy(mediumRoads = l)
        TokenField.MINOR -> t.copy(minorRoads = l)
        TokenField.GLOW -> t.copy(routeGlow = l)
        TokenField.ROUTE -> t.copy(routeCore = l)
        TokenField.WATER -> t.copy(water = l)
        TokenField.BUILDINGS -> t.copy(buildings = l)
        TokenField.LABELS -> t.copy(labels = l)
        TokenField.BIKE -> t.copy(bikeLanes = l)
        TokenField.HAZARDS -> t.copy(hazards = l)
    }
}

// Colours being edited. Nothing reaches the map or the watch before they are saved.
data class StudioDraft(val target: ThemeTarget, val base: ThemeTokens, val tokens: ThemeTokens = base) {
    val isChanged: Boolean get() = tokens != base
    val isOwnTheme: Boolean get() = base.id.startsWith(ThemeTokens.CUSTOM_PREFIX)

    // The Atlas themes get park and building colours by their name, which a saved copy no longer has.
    val preview: ThemeTokens get() = if (isOwnTheme) tokens else tokens.copy(id = ThemeTokens.UNSAVED_CUSTOM_ID)

    companion object {
        val Saver: Saver<StudioDraft?, Any> = Saver(
            save = { draft -> draft?.let { arrayListOf(it.target.name, SidecarJson.encodeToString(it.base), SidecarJson.encodeToString(it.tokens)) } },
            restore = { saved ->
                val (target, base, tokens) = (saved as List<*>).map { it as String }
                StudioDraft(ThemeTarget.valueOf(target), SidecarJson.decodeFromString(base), SidecarJson.decodeFromString(tokens))
            },
        )
    }
}

// Hue 0 to 360, strength and brightness 0 to 1.
data class Hsv(val hue: Float, val strength: Float, val brightness: Float) {

    fun toHex(): String {
        fun channel(n: Int): Int {
            val k = (n + hue / 60f) % 6f
            return (255f * (brightness - brightness * strength * max(0f, min(min(k, 4f - k), 1f)))).roundToInt()
        }
        return listOf(5, 3, 1).joinToString("", prefix = "#") { channel(it).toString(16).padStart(2, '0').uppercase() }
    }

    companion object {
        fun of(hex: String): Hsv {
            val argb = SidecarColors.toArgb(hex)
            val r = (argb shr 16 and 0xFF) / 255f
            val g = (argb shr 8 and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            val top = max(r, max(g, b))
            val spread = top - min(r, min(g, b))
            val sixth = when {
                spread == 0f -> 0f
                top == r -> (g - b) / spread
                top == g -> (b - r) / spread + 2f
                else -> (r - g) / spread + 4f
            }
            return Hsv((sixth * 60f + 360f) % 360f, if (top == 0f) 0f else spread / top, top)
        }
    }
}

fun cleanColourCode(typed: String): String = typed.uppercase().filter { it == '#' || it.isDigit() || it in 'A'..'F' }.take(7)
