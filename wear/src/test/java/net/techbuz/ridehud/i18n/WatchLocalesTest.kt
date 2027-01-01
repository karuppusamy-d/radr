package net.techbuz.ridehud.i18n

import net.techbuz.ridehud.R
import net.techbuz.ridehud.presentation.HudFormatters
import net.techbuz.ridehud.presentation.ThemeButton
import net.techbuz.ridehud.sidecar.OngoingStatusSpec
import net.techbuz.ridehud.sidecar.WatchHudUiState
import net.techbuz.ridehud.sidecar.WatchNavigationService
import net.techbuz.ridehud.sidecar.WatchScreenMode
import net.techbuz.ridehud.core.protocol.FreshnessState
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class WatchLocalesTest {

    @Test
    fun normalizeTagMapsSupportedLanguagesAndRejectsOthers() {
        assertNull(WatchLocales.normalizeTag(null))
        assertNull(WatchLocales.normalizeTag(""))
        assertNull(WatchLocales.normalizeTag("   "))
        assertNull(WatchLocales.normalizeTag("pt-BR"))
        assertNull(WatchLocales.normalizeTag("ar"))
        assertNull(WatchLocales.normalizeTag("ru-RU"))

        assertEquals("en", WatchLocales.normalizeTag("en"))
        assertEquals("en", WatchLocales.normalizeTag("en-US"))
        assertEquals("de", WatchLocales.normalizeTag("de-DE"))
        assertEquals("de", WatchLocales.normalizeTag(" DE-at "))
        assertEquals("fr", WatchLocales.normalizeTag("fr-FR"))
        assertEquals("fr", WatchLocales.normalizeTag("Fr-CA"))
        assertEquals("es", WatchLocales.normalizeTag("es-ES"))
        assertEquals("it", WatchLocales.normalizeTag("it-IT"))
        assertEquals("nl", WatchLocales.normalizeTag("nl-NL"))
        assertEquals("ja", WatchLocales.normalizeTag("ja-JP"))
        assertEquals("ko", WatchLocales.normalizeTag("ko-KR"))
        assertEquals("ta", WatchLocales.normalizeTag("ta-IN"))
        assertEquals("hi", WatchLocales.normalizeTag("hi-IN"))
    }

    @Test
    fun maneuverLabelResMapsAllTypesAndModifiers() {
        assertEquals(R.string.maneuver_left, HudFormatters.maneuverLabelRes(ManeuverType.TURN_LEFT, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_right, HudFormatters.maneuverLabelRes(ManeuverType.TURN_RIGHT, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_slight_left, HudFormatters.maneuverLabelRes(ManeuverType.SLIGHT_LEFT, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_slight_right, HudFormatters.maneuverLabelRes(ManeuverType.SLIGHT_RIGHT, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_sharp_left, HudFormatters.maneuverLabelRes(ManeuverType.SHARP_LEFT, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_sharp_right, HudFormatters.maneuverLabelRes(ManeuverType.SHARP_RIGHT, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_straight, HudFormatters.maneuverLabelRes(ManeuverType.STRAIGHT, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_uturn, HudFormatters.maneuverLabelRes(ManeuverType.UTURN, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_roundabout, HudFormatters.maneuverLabelRes(ManeuverType.ROUNDABOUT, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_exit, HudFormatters.maneuverLabelRes(ManeuverType.EXIT_ROUNDABOUT, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_merge_left, HudFormatters.maneuverLabelRes(ManeuverType.MERGE, ManeuverModifier.SLIGHT_LEFT, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_merge_right, HudFormatters.maneuverLabelRes(ManeuverType.MERGE, ManeuverModifier.SLIGHT_RIGHT, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_merge, HudFormatters.maneuverLabelRes(ManeuverType.MERGE, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_keep_left, HudFormatters.maneuverLabelRes(ManeuverType.FORK, ManeuverModifier.SLIGHT_LEFT, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_keep_right, HudFormatters.maneuverLabelRes(ManeuverType.FORK, ManeuverModifier.SLIGHT_RIGHT, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_fork, HudFormatters.maneuverLabelRes(ManeuverType.FORK, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_depart, HudFormatters.maneuverLabelRes(ManeuverType.DEPART, ManeuverModifier.NONE, SessionState.NAVIGATING))
        assertEquals(R.string.maneuver_dest, HudFormatters.maneuverLabelRes(ManeuverType.ARRIVE, ManeuverModifier.NONE, SessionState.NAVIGATING, isStop = false))
        assertEquals(R.string.maneuver_stop, HudFormatters.maneuverLabelRes(ManeuverType.ARRIVE, ManeuverModifier.NONE, SessionState.NAVIGATING, isStop = true))
        assertEquals(R.string.maneuver_arrived, HudFormatters.maneuverLabelRes(ManeuverType.ARRIVE, ManeuverModifier.NONE, SessionState.ARRIVED, isStop = true))
        assertEquals(R.string.maneuver_route, HudFormatters.maneuverLabelRes(ManeuverType.UNKNOWN, ManeuverModifier.NONE, SessionState.NAVIGATING))
    }

    @Test
    fun hudStyleAndProfileResMapAllEnumValues() {
        assertEquals(R.string.hud_style_chase_radar_3d, HudFormatters.hudStyleRes(WatchHudStyle.CHASE_RADAR_3D))
        assertEquals(R.string.hud_style_chase_radar_2d, HudFormatters.hudStyleRes(WatchHudStyle.CHASE_RADAR_2D))
        assertEquals(R.string.hud_style_turn_only, HudFormatters.hudStyleRes(WatchHudStyle.TURN_ONLY))
        assertEquals(R.string.hud_style_chase_radar_3d, HudFormatters.hudStyleRes(WatchHudStyle.UNKNOWN))

        assertEquals(R.string.profile_bike, HudFormatters.profileRes(RiderProfile.BICYCLE))
        assertEquals(R.string.profile_moto, HudFormatters.profileRes(RiderProfile.MOTORCYCLE))
        assertEquals(R.string.profile_moto, HudFormatters.profileRes(RiderProfile.UNKNOWN))
    }

    @Test
    fun distanceMeasurementAndFormattingRespectUnitsAndLocale() {
        val shortMetric = HudFormatters.measureDistance(250, UnitSystem.METRIC)
        assertEquals(HudFormatters.DistanceUnit.M, shortMetric.unit)
        assertEquals(R.string.unit_m, shortMetric.unit.unitRes)
        assertEquals(R.string.distance_m, shortMetric.unit.formatRes)
        assertEquals("250", HudFormatters.formatDistanceValue(shortMetric, Locale.US))
        assertEquals("250", HudFormatters.formatDistanceValue(shortMetric, Locale.GERMAN))

        val longMetric = HudFormatters.measureDistance(1500, UnitSystem.METRIC)
        assertEquals(HudFormatters.DistanceUnit.KM, longMetric.unit)
        assertEquals(R.string.unit_km, longMetric.unit.unitRes)
        assertEquals(R.string.distance_km, longMetric.unit.formatRes)
        assertEquals("1.5", HudFormatters.formatDistanceValue(longMetric, Locale.US))
        assertEquals("1,5", HudFormatters.formatDistanceValue(longMetric, Locale.GERMAN))
        assertEquals("1,5", HudFormatters.formatDistanceValue(longMetric, Locale.FRENCH))

        val unknownMetric = HudFormatters.measureDistance(1200, UnitSystem.UNKNOWN)
        assertEquals(HudFormatters.DistanceUnit.KM, unknownMetric.unit)
        assertEquals("1.2", HudFormatters.formatDistanceValue(unknownMetric, Locale.US))

        val shortImperial = HudFormatters.measureDistance(100, UnitSystem.IMPERIAL)
        assertEquals(HudFormatters.DistanceUnit.FT, shortImperial.unit)
        assertEquals(R.string.unit_ft, shortImperial.unit.unitRes)
        assertEquals(R.string.distance_ft, shortImperial.unit.formatRes)
        assertEquals("328", HudFormatters.formatDistanceValue(shortImperial, Locale.US))

        val longImperial = HudFormatters.measureDistance(2414, UnitSystem.IMPERIAL)
        assertEquals(HudFormatters.DistanceUnit.MI, longImperial.unit)
        assertEquals(R.string.unit_mi, longImperial.unit.unitRes)
        assertEquals(R.string.distance_mi, longImperial.unit.formatRes)
        assertEquals("1.5", HudFormatters.formatDistanceValue(longImperial, Locale.US))
        assertEquals("1,5", HudFormatters.formatDistanceValue(longImperial, Locale.GERMAN))
    }

    @Test
    fun speedMeasurementRespectsUnits() {
        val metric = HudFormatters.measureSpeed(42, UnitSystem.METRIC)
        assertEquals(42, metric.value)
        assertEquals(R.string.speed_kmh, metric.unit.formatRes)

        val unknown = HudFormatters.measureSpeed(55, UnitSystem.UNKNOWN)
        assertEquals(55, unknown.value)
        assertEquals(R.string.speed_kmh, unknown.unit.formatRes)

        val imperial = HudFormatters.measureSpeed(100, UnitSystem.IMPERIAL)
        assertEquals(62, imperial.value)
        assertEquals(R.string.speed_mph, imperial.unit.formatRes)
    }

    @Test
    fun screenModeAndThemeButtonExposeResourceIds() {
        assertEquals(R.string.screen_mode_always_on, WatchScreenMode.ALWAYS_ON.labelRes)
        assertEquals(R.string.screen_mode_wake_for_turns, WatchScreenMode.WAKE_FOR_TURNS.labelRes)
        assertEquals(R.string.screen_mode_watch_decides, WatchScreenMode.WATCH_DECIDES.labelRes)

        assertEquals(R.string.theme_button_use, ThemeButton.USE.labelRes)
        assertEquals(R.string.theme_button_current, ThemeButton.CURRENT.labelRes)
        assertEquals(R.string.theme_button_sending, ThemeButton.SENDING.labelRes)
        assertEquals(R.string.theme_button_offline, ThemeButton.OFFLINE.labelRes)
        assertEquals(R.string.theme_button_retry, ThemeButton.RETRY.labelRes)
    }

    @Test
    fun ongoingStatusKeyTracksUnitAndLocaleChangesAndStopArrival() {
        val base = WatchHudUiState(
            sessionState = SessionState.NAVIGATING,
            freshness = FreshnessState.LIVE,
            maneuverType = ManeuverType.TURN_RIGHT,
            maneuverId = "m-1",
            distanceToManeuverMeters = 150,
            unitSystem = UnitSystem.METRIC,
        )
        assertNotEquals(
            WatchNavigationService.ongoingStatusStructuralKey(base, localeTag = "en"),
            WatchNavigationService.ongoingStatusStructuralKey(base, localeTag = "de"),
        )
        assertNotEquals(
            WatchNavigationService.ongoingStatusStructuralKey(base, localeTag = "en"),
            WatchNavigationService.ongoingStatusStructuralKey(base.copy(unitSystem = UnitSystem.IMPERIAL), localeTag = "en"),
        )

        val stopSpec = WatchNavigationService.ongoingStatusSpec(
            base.copy(maneuverType = ManeuverType.ARRIVE, distanceToManeuverMeters = 100, remainingDistanceMeters = 500),
        )
        assertEquals(OngoingStatusSpec.Maneuver(R.string.maneuver_stop, 100, UnitSystem.METRIC), stopSpec)

        val destSpec = WatchNavigationService.ongoingStatusSpec(
            base.copy(maneuverType = ManeuverType.ARRIVE, distanceToManeuverMeters = 100, remainingDistanceMeters = 100),
        )
        assertEquals(OngoingStatusSpec.Maneuver(R.string.maneuver_dest, 100, UnitSystem.METRIC), destSpec)
    }
}
