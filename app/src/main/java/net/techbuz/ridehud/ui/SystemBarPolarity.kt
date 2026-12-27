package net.techbuz.ridehud.ui

import net.techbuz.ridehud.data.settings.BasemapSourceType
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.core.protocol.SidecarColors

// Known daytime public tile presets whose rendered imagery is light regardless of offline vector tokens.
private val LIGHT_TILE_URL_MARKERS = listOf(
    "tiles.openfreemap.org/styles/liberty",
    "tile.openstreetmap.org",
    "tile.opentopomap.org",
)

// Resolves whether Android status-bar icons should be dark (light backdrop) or light (dark backdrop).
internal fun shouldUseDarkStatusBarIcons(
    onExploreMapSurface: Boolean,
    appDarkTheme: Boolean,
    mapSpec: MapRenderSpec,
): Boolean {
    if (!onExploreMapSurface) return !appDarkTheme
    return isLightMapSurface(mapSpec)
}

internal fun isLightMapSurface(mapSpec: MapRenderSpec): Boolean {
    if (mapSpec.basemap.sourceType == BasemapSourceType.TILE_SERVER) {
        val url = mapSpec.basemap.tileServerUrl.trim().lowercase()
        if (LIGHT_TILE_URL_MARKERS.any { url.contains(it) }) return true
    }
    return isLightHexColor(mapSpec.effectiveTokens.background)
}

internal fun isLightHexColor(hex: String): Boolean {
    val argb = SidecarColors.toArgb(hex)
    val r = ((argb ushr 16) and 0xFF) / 255.0
    val g = ((argb ushr 8) and 0xFF) / 255.0
    val b = (argb and 0xFF) / 255.0
    val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
    return luminance >= 0.5
}
