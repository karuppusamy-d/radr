package net.techbuz.ridehud.core.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale

@Serializable
data class LayerStyleToken(
    @SerialName("c") val color: String,
    @SerialName("w") val width: Float = 1f,
    @SerialName("o") val opacity: Float = 1f,
)

// Twelve per-layer style tokens: HUD accent, map background, and ten layer color/width/opacity tokens.
@Serializable
data class ThemeTokens(
    @SerialName("id") val id: String,
    @SerialName("label") val label: String,
    @SerialName("inspo") val inspiration: String = "",
    @SerialName("hud") val hudAccent: String,
    @SerialName("bg") val background: String,
    @SerialName("major") val majorRoads: LayerStyleToken,
    @SerialName("med") val mediumRoads: LayerStyleToken,
    @SerialName("minor") val minorRoads: LayerStyleToken,
    @SerialName("glow") val routeGlow: LayerStyleToken,
    @SerialName("route") val routeCore: LayerStyleToken,
    @SerialName("water") val water: LayerStyleToken,
    @SerialName("bldg") val buildings: LayerStyleToken,
    @SerialName("labels") val labels: LayerStyleToken,
    @SerialName("bike") val bikeLanes: LayerStyleToken,
    @SerialName("haz") val hazards: LayerStyleToken,
) {
    // Replaces malformed colors and out-of-range widths/opacities so a bad DataItem cannot crash a renderer.
    fun sanitized(fallback: ThemeTokens = ThemeCatalog.DEFAULT): ThemeTokens = copy(
        id = id.take(MAX_ID_CHARS).ifBlank { fallback.id },
        label = label.take(MAX_LABEL_CHARS).ifBlank { fallback.label },
        inspiration = inspiration.take(MAX_LABEL_CHARS),
        hudAccent = SidecarColors.normalize(hudAccent, fallback.hudAccent),
        background = SidecarColors.normalize(background, fallback.background),
        majorRoads = majorRoads.sanitized(fallback.majorRoads),
        mediumRoads = mediumRoads.sanitized(fallback.mediumRoads),
        minorRoads = minorRoads.sanitized(fallback.minorRoads),
        routeGlow = routeGlow.sanitized(fallback.routeGlow),
        routeCore = routeCore.sanitized(fallback.routeCore),
        water = water.sanitized(fallback.water),
        buildings = buildings.sanitized(fallback.buildings),
        labels = labels.sanitized(fallback.labels),
        bikeLanes = bikeLanes.sanitized(fallback.bikeLanes),
        hazards = hazards.sanitized(fallback.hazards),
    )

    companion object {
        const val MAX_ID_CHARS: Int = 40
        const val MAX_LABEL_CHARS: Int = 32
        const val CUSTOM_PREFIX: String = "CUSTOM_"
        const val UNSAVED_CUSTOM_ID: String = "CUSTOM"
    }
}

private fun LayerStyleToken.sanitized(fallback: LayerStyleToken): LayerStyleToken = LayerStyleToken(
    color = SidecarColors.normalize(color, fallback.color),
    width = if (width.isFinite()) width.coerceIn(0.1f, 12f) else fallback.width,
    opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else fallback.opacity,
)

object SidecarColors {
    private val HEX = Regex("^#[0-9A-Fa-f]{6}$")

    fun isValid(hex: String?): Boolean = hex != null && HEX.matches(hex)

    fun normalize(hex: String?, fallback: String): String =
        if (isValid(hex)) hex!!.uppercase(Locale.ROOT) else fallback.uppercase(Locale.ROOT)

    // Packs #RRGGBB into an opaque ARGB int for renderers without pulling Android Color into this module.
    fun toArgb(hex: String, alpha: Float = 1f): Int {
        val rgb = normalize(hex, "#FFFFFF").substring(1).toInt(16)
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        return (a shl 24) or rgb
    }
}

object ThemeCatalog {

    private fun token(color: String, width: Float = 1f, opacity: Float = 1f) = LayerStyleToken(color, width, opacity)

    private fun theme(
        id: ThemeId,
        label: String,
        inspiration: String,
        hud: String,
        bg: String,
        water: LayerStyleToken,
        major: LayerStyleToken,
        med: LayerStyleToken,
        minor: LayerStyleToken,
        buildings: LayerStyleToken,
        routeCore: String,
        routeGlow: String,
        routeWidth: Float,
        labels: LayerStyleToken,
        bike: LayerStyleToken,
        hazards: String,
    ) = ThemeTokens(
        id = id.name,
        label = label,
        inspiration = inspiration,
        hudAccent = hud,
        background = bg,
        majorRoads = major,
        mediumRoads = med,
        minorRoads = minor,
        routeGlow = token(routeGlow, routeWidth),
        routeCore = token(routeCore, (routeWidth * 0.78f).coerceAtLeast(3f)),
        water = water,
        buildings = buildings,
        labels = labels,
        bikeLanes = bike,
        hazards = token(hazards),
    )

    // Beginner-friendly cartographic themes tailored for the phone Explore map.
    val PHONE_BUILT_IN: List<ThemeTokens> = listOf(
        theme(
            ThemeId.ATLAS_DAY, "Atlas Day", "Clean Daylight Street Map", "#0A7A42", "#F4F2EC",
            water = token("#B7DCF4"), major = token("#FFFFFF", 5.2f), med = token("#E2E8F0", 2.9f),
            minor = token("#E6E4DD", 1.5f, 0.95f), buildings = token("#E6E2D8", opacity = 0.95f),
            routeCore = "#0A7A42", routeGlow = "#10B981", routeWidth = 6.4f,
            labels = token("#273142", opacity = 0.92f), bike = token("#0284C7", 2.4f), hazards = "#DC2626",
        ),
        theme(
            ThemeId.ATLAS_NIGHT, "Atlas Night", "Calm Night Street Map", "#38BDF8", "#151B24",
            water = token("#0E243B"), major = token("#5D7391", 5.0f), med = token("#334459", 2.8f, 0.95f),
            minor = token("#222D3C", 1.5f, 0.92f), buildings = token("#1D2634"),
            routeCore = "#38BDF8", routeGlow = "#0EA5E9", routeWidth = 6.4f,
            labels = token("#E2E8F0", opacity = 0.90f), bike = token("#2DD4BF", 2.4f), hazards = "#F97316",
        ),
    )

    // Order matches the approved prototype and is the watch NEXT THEME cycle order.
    val BUILT_IN: List<ThemeTokens> = listOf(
        theme(
            ThemeId.DUSK_SLATE, "Dusk Slate", "Classic City Street Map", "#C084FC", "#11151B",
            water = token("#0E2236"), major = token("#CBD5E1", 5.0f), med = token("#64748B", 2.8f, 0.95f),
            minor = token("#293240", 1.5f, 0.90f), buildings = token("#1C222B"),
            routeCore = "#F5D0FE", routeGlow = "#A855F7", routeWidth = 6.2f,
            labels = token("#F1F5F9", opacity = 0.85f), bike = token("#38BDF8", 2.4f), hazards = "#EF4444",
        ),
        theme(
            ThemeId.PHOSPHOR, "Phosphor", "Green CRT Terminal Glow", "#39FF14", "#000000",
            water = token("#03150B"), major = token("#39FF14", 4.5f), med = token("#15803D", 2.6f),
            minor = token("#0C2B17", 1.4f), buildings = token("#0B120E"),
            routeCore = "#FFFFFF", routeGlow = "#39FF14", routeWidth = 5.6f,
            labels = token("#D1FAE5", opacity = 0.80f), bike = token("#22D3EE", 2.4f), hazards = "#FF6B00",
        ),
        theme(
            ThemeId.VOLTAGE, "Voltage", "Electric Neon City", "#FCEE0A", "#05050A",
            water = token("#1A0714"), major = token("#FCEE0A", 4.6f), med = token("#B91C1C", 2.6f, 0.92f),
            minor = token("#2A121B", 1.4f, 0.92f), buildings = token("#130C18"),
            routeCore = "#FFFFFF", routeGlow = "#00F0FF", routeWidth = 5.8f,
            labels = token("#FEF08A", opacity = 0.85f), bike = token("#00F0FF", 2.5f), hazards = "#FF2E4C",
        ),
        theme(
            ThemeId.SYNTHWAVE, "Synthwave", "80s Neon Coastal Sunset", "#FF2EDB", "#080314",
            water = token("#121238"), major = token("#FF2EDB", 4.8f), med = token("#7C3AED", 2.6f, 0.95f),
            minor = token("#281347", 1.4f, 0.92f), buildings = token("#180C2E"),
            routeCore = "#FFFFFF", routeGlow = "#00F0FF", routeWidth = 5.8f,
            labels = token("#F5D0FE", opacity = 0.85f), bike = token("#00F0FF", 2.6f), hazards = "#FB923C",
        ),
        theme(
            ThemeId.WIREFRAME, "Wireframe", "Cyan Vector Hologram", "#00F0FF", "#000000",
            water = token("#011319"), major = token("#00F0FF", 4.5f), med = token("#007A85", 2.6f),
            minor = token("#052E34", 1.4f), buildings = token("#081217"),
            routeCore = "#FFFFFF", routeGlow = "#00F0FF", routeWidth = 5.6f,
            labels = token("#CFFAFE", opacity = 0.82f), bike = token("#34D399", 2.4f), hazards = "#FF6B00",
        ),
        theme(
            ThemeId.PIT_LANE, "Pit Lane", "Track Day Telemetry", "#FF6B00", "#08090C",
            water = token("#170B04"), major = token("#FF6B00", 4.6f), med = token("#9A4308", 2.6f),
            minor = token("#2E1A0C", 1.4f, 0.95f), buildings = token("#16110D"),
            routeCore = "#FFFFFF", routeGlow = "#FF6B00", routeWidth = 5.8f,
            labels = token("#FFEDD5", opacity = 0.84f), bike = token("#38BDF8", 2.4f), hazards = "#FF2E4C",
        ),
        theme(
            ThemeId.LAPIS, "Lapis", "Carved Stone Relic Map", "#38BDF8", "#0C1118",
            water = token("#082032"), major = token("#D4AF37", 4.2f), med = token("#786327", 2.4f, 0.95f),
            minor = token("#242B33", 1.3f, 0.90f), buildings = token("#161D26"),
            routeCore = "#E0F2FE", routeGlow = "#38BDF8", routeWidth = 5.6f,
            labels = token("#FDE68A", opacity = 0.82f), bike = token("#38BDF8", 2.4f), hazards = "#F97316",
        ),
        theme(
            ThemeId.DEEP_SWEEP, "Deep Sweep", "Emerald Sonar Scope", "#10B981", "#000504",
            water = token("#021A14"), major = token("#34D399", 4.0f), med = token("#047857", 2.3f, 0.95f),
            minor = token("#063327", 1.2f, 0.95f), buildings = token("#071C16"),
            routeCore = "#FFFFFF", routeGlow = "#10B981", routeWidth = 5.4f,
            labels = token("#A7F3D0", opacity = 0.82f), bike = token("#2DD4BF", 2.4f), hazards = "#EF4444",
        ),
        theme(
            ThemeId.WET_ASPHALT, "Wet Asphalt", "Rain-Wet Street Lights", "#3B82F6", "#050812",
            water = token("#07122B"), major = token("#60A5FA", 4.8f), med = token("#1D4ED8", 2.7f, 0.95f),
            minor = token("#131D38", 1.4f, 0.90f), buildings = token("#0D1426"),
            routeCore = "#FFFFFF", routeGlow = "#22D3EE", routeWidth = 6.0f,
            labels = token("#DBEAFE", opacity = 0.84f), bike = token("#22D3EE", 2.5f), hazards = "#F43F5E",
        ),
        theme(
            ThemeId.MOONLESS, "Moonless", "Night-Vision Optics", "#A3E635", "#070907",
            water = token("#0E150E"), major = token("#A3E635", 4.2f, 0.95f), med = token("#4D6B1A", 2.4f, 0.92f),
            minor = token("#1B2416", 1.3f, 0.90f), buildings = token("#121810"),
            routeCore = "#FEF08A", routeGlow = "#FACC15", routeWidth = 5.6f,
            labels = token("#D9F99D", opacity = 0.80f), bike = token("#84CC16", 2.4f), hazards = "#EF4444",
        ),
    )

    val ALL_BUILT_IN: List<ThemeTokens> = PHONE_BUILT_IN + BUILT_IN

    // Phosphor keeps the product-guideline OLED black and #39FF14 accent as the out-of-box watch theme.
    val DEFAULT: ThemeTokens = BUILT_IN.first { it.id == ThemeId.PHOSPHOR.name }

    // Phone defaults to beginner-friendly Atlas palettes so new riders see a familiar street map.
    val DEFAULT_PHONE_DARK: ThemeTokens = PHONE_BUILT_IN.first { it.id == ThemeId.ATLAS_NIGHT.name }
    val DEFAULT_PHONE_LIGHT: ThemeTokens = PHONE_BUILT_IN.first { it.id == ThemeId.ATLAS_DAY.name }

    private val byKey: Map<String, ThemeTokens> = ALL_BUILT_IN.associateBy { it.id }

    fun builtIn(key: String?): ThemeTokens? = key?.let { byKey[it] }

    fun forThemeId(themeId: ThemeId): ThemeTokens = byKey[themeId.name] ?: DEFAULT

    // Maps a profile key to the wire enum; custom keys become CUSTOM so older peers keep their theme.
    fun themeIdFor(key: String?): ThemeId {
        if (key == null) return ThemeId.UNKNOWN
        byKey[key]?.let { return ThemeId.valueOf(it.id) }
        return if (key.startsWith(ThemeTokens.UNSAVED_CUSTOM_ID)) ThemeId.CUSTOM else ThemeId.UNKNOWN
    }

    // Derives a stable CUSTOM_* key from a rider-entered name using Locale.ROOT so Turkish I does not collapse.
    fun customKeyFor(name: String): String {
        val slug = name.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9]+"), "_").trim('_').take(24)
        return ThemeTokens.CUSTOM_PREFIX + slug.ifEmpty { "THEME" }
    }
}
