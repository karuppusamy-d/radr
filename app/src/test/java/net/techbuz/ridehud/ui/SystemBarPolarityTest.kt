package net.techbuz.ridehud.ui

import net.techbuz.ridehud.data.settings.BasemapSourceType
import net.techbuz.ridehud.data.settings.CURATED_TILE_SERVER_PRESETS
import net.techbuz.ridehud.data.settings.CustomBasemapConfig
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemBarPolarityTest {

    private fun spec(
        themeId: ThemeId,
        baseStyle: MapBaseStyle = MapBaseStyle.OLED_STEALTH,
        basemap: CustomBasemapConfig = CustomBasemapConfig(),
    ) = MapRenderSpec(
        tokens = ThemeCatalog.forThemeId(themeId),
        overlays = emptySet(),
        baseStyle = baseStyle,
        camera3d = true,
        basemap = basemap,
    )

    @Test
    fun exploreAtlasDayUsesDarkStatusBarIconsEvenInDarkAppTheme() {
        assertTrue(
            shouldUseDarkStatusBarIcons(
                onExploreMapSurface = true,
                appDarkTheme = true,
                mapSpec = spec(ThemeId.ATLAS_DAY),
            ),
        )
    }

    @Test
    fun exploreDayContrastBaseStyleUsesDarkStatusBarIconsInDarkAppTheme() {
        assertTrue(
            shouldUseDarkStatusBarIcons(
                onExploreMapSurface = true,
                appDarkTheme = true,
                mapSpec = spec(ThemeId.PHOSPHOR, baseStyle = MapBaseStyle.DAY_CONTRAST),
            ),
        )
    }

    @Test
    fun exploreDarkMapThemesUseLightStatusBarIconsEvenInLightAppTheme() {
        assertFalse(
            shouldUseDarkStatusBarIcons(
                onExploreMapSurface = true,
                appDarkTheme = false,
                mapSpec = spec(ThemeId.ATLAS_NIGHT),
            ),
        )
        assertFalse(
            shouldUseDarkStatusBarIcons(
                onExploreMapSurface = true,
                appDarkTheme = false,
                mapSpec = spec(ThemeId.PHOSPHOR),
            ),
        )
    }

    @Test
    fun exploreCuratedLightTileServerUsesDarkStatusBarIcons() {
        val liberty = CURATED_TILE_SERVER_PRESETS.first { it.id == "openfreemap_liberty" }
        assertTrue(
            shouldUseDarkStatusBarIcons(
                onExploreMapSurface = true,
                appDarkTheme = true,
                mapSpec = spec(
                    themeId = ThemeId.ATLAS_NIGHT,
                    basemap = CustomBasemapConfig(
                        sourceType = BasemapSourceType.TILE_SERVER,
                        tileServerKind = liberty.kind,
                        tileServerUrl = liberty.url,
                    ),
                ),
            ),
        )
    }

    @Test
    fun nonExploreScreensFollowAppThemeRegardlessOfMapTheme() {
        assertFalse(
            shouldUseDarkStatusBarIcons(
                onExploreMapSurface = false,
                appDarkTheme = true,
                mapSpec = spec(ThemeId.ATLAS_DAY),
            ),
        )
        assertTrue(
            shouldUseDarkStatusBarIcons(
                onExploreMapSurface = false,
                appDarkTheme = false,
                mapSpec = spec(ThemeId.ATLAS_NIGHT),
            ),
        )
    }
}
