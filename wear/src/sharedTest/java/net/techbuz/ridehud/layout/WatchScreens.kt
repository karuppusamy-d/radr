package net.techbuz.ridehud.layout

import androidx.compose.runtime.Composable
import net.techbuz.ridehud.presentation.HudControlsScreen
import net.techbuz.ridehud.presentation.PreviewFixtures
import net.techbuz.ridehud.presentation.StopDialog
import net.techbuz.ridehud.presentation.ThemeSwitcherScreen
import net.techbuz.ridehud.presentation.WatchHudActions
import net.techbuz.ridehud.presentation.WatchHudApp
import net.techbuz.ridehud.presentation.WatchPreferencesScreen
import net.techbuz.ridehud.presentation.theme.RideHudWearTheme
import net.techbuz.ridehud.sidecar.WatchHudUiState
import net.techbuz.ridehud.sidecar.WatchScreenMode
import net.techbuz.ridehud.sidecar.WatchServiceDegradedReason
import net.techbuz.ridehud.core.protocol.FreshnessState
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import androidx.wear.compose.material3.AppScaffold
import kotlinx.coroutines.CompletableDeferred

internal class WatchScreen(val name: String, val clock: Boolean = false, val content: @Composable (isRound: Boolean) -> Unit)

private fun hud(name: String, state: WatchHudUiState, ambient: Boolean = false, notifications: Boolean = true) =
    // The same rule as in HudScreen: during a ride the clock shows only on the always-on face without a map.
    WatchScreen(name, clock = !state.sessionState.isActiveSession() || (ambient && state.hudStyle == WatchHudStyle.TURN_ONLY)) { round -> WatchHudApp(state, ambient, round, WatchHudActions(), notifications) }

private val turnOnly = PreviewFixtures.navigating(WatchHudStyle.TURN_ONLY)
private val radar = PreviewFixtures.navigating(WatchHudStyle.CHASE_RADAR_3D)
private val freeRoam = turnOnly.copy(sessionState = SessionState.FREE_ROAM, distanceToManeuverMeters = null, roadName = null, etaEpochSeconds = null)

// Everything that fits on one watch face, in the state that needs the most words.
internal val WATCH_FACES: List<WatchScreen> = buildList {
    add(hud("idle", WatchHudUiState()))
    add(hud("idle, notifications off", WatchHudUiState(), notifications = false))
    add(hud("idle, always on", WatchHudUiState(), ambient = true))
    add(hud("arrived", turnOnly.copy(sessionState = SessionState.ARRIVED)))
    add(hud("arrived, always on", turnOnly.copy(sessionState = SessionState.ARRIVED), ambient = true))
    add(hud("signal lost", turnOnly.copy(clearGuidance = true)))
    add(hud("signal lost, always on", turnOnly.copy(clearGuidance = true), ambient = true))
    add(hud("free roam", freeRoam))
    add(hud("free roam, waiting", freeRoam.copy(hudStyle = WatchHudStyle.CHASE_RADAR_3D, riderLatitude = null)))
    add(hud("free roam, reconnecting", freeRoam.copy(freshness = FreshnessState.DISCONNECTED)))
    add(hud("free roam, always on", freeRoam, ambient = true))
    add(hud("free roam radar", radar.copy(sessionState = SessionState.FREE_ROAM)))
    add(hud("free roam radar, always on", radar.copy(sessionState = SessionState.FREE_ROAM), ambient = true))
    for ((label, base) in listOf("turn" to turnOnly, "radar" to radar)) {
        for (ambient in listOf(false, true)) {
            val suffix = if (ambient) ", always on" else ""
            add(hud("$label$suffix", base, ambient))
            add(hud("$label, gps lost$suffix", base.copy(freshness = FreshnessState.GPS_UNAVAILABLE), ambient))
            add(hud("$label, reconnecting$suffix", base.copy(freshness = FreshnessState.DISCONNECTED), ambient))
            add(hud("$label, off route$suffix", base.copy(sessionState = SessionState.OFF_ROUTE), ambient))
            add(hud("$label, rerouting$suffix", base.copy(sessionState = SessionState.REROUTING), ambient))
            add(hud("$label, delayed$suffix", base.copy(freshness = FreshnessState.DELAYED), ambient))
        }
    }
    // Below the speed that locks the controls, a face has more buttons.
    val stopped = turnOnly.copy(speedKmh = 0)
    add(hud("stopped", stopped))
    add(hud("stopped, off route", stopped.copy(sessionState = SessionState.OFF_ROUTE)))
    add(hud("stopped, reconnecting", stopped.copy(freshness = FreshnessState.DISCONNECTED)))
    add(hud("stopped, HUD paused", stopped.copy(serviceDegradedReason = WatchServiceDegradedReason.entries.first())))
    add(hud("stopped radar, HUD paused", radar.copy(speedKmh = 0, serviceDegradedReason = WatchServiceDegradedReason.entries.first())))
    add(hud("stopped free roam", freeRoam.copy(speedKmh = 0)))
    add(hud("stopped free roam, reconnecting", freeRoam.copy(speedKmh = 0, freshness = FreshnessState.DISCONNECTED)))
    // Without a distance the turn itself is written out.
    for (type in ManeuverType.entries) {
        add(hud("turn in words: $type", turnOnly.copy(maneuverType = type, maneuverModifier = ManeuverModifier.LEFT, distanceToManeuverMeters = null), ambient = true))
        add(hud("radar in words: $type", radar.copy(maneuverType = type, maneuverModifier = ManeuverModifier.LEFT, distanceToManeuverMeters = null)))
    }
    add(WatchScreen("themes") { round -> Themed { ThemeSwitcherScreen(radar, round, false, {}, { CompletableDeferred(true) }, {}) } })
    add(WatchScreen("themes, phone away") { round ->
        Themed { ThemeSwitcherScreen(radar.copy(isPhoneReachable = false, themeKey = "VOLTAGE", themeChoices = radar.themeChoices.take(1)), round, false, {}, { CompletableDeferred(true) }, {}) }
    })
}

// Lists scroll, so they are drawn on a screen tall enough to hold every row.
internal val WATCH_LISTS: List<WatchScreen> = buildList {
    for (mode in WatchScreenMode.entries) {
        val on = radar.copy(screenMode = mode)
        val off = freeRoam.copy(screenMode = mode, freeRoamMap = true, hapticsEnabled = false, mirrorHazards = false)
        for ((label, state) in listOf("on" to on, "off" to off)) {
            add(WatchScreen("controls $label $mode") { round -> Themed { HudControlsScreen(state, false, round, {}, {}, {}, {}, {}, {}, {}) } })
            add(WatchScreen("preferences $label $mode") { round -> Themed { WatchPreferencesScreen(state, false, WatchHudActions(), round, {}, {}) } })
        }
    }
    for (freeRoam in listOf(false, true)) add(WatchScreen("stop dialog, free roam $freeRoam") { Themed { StopDialog(true, freeRoam, {}, {}) } })
    add(WatchScreen("theme list") { round -> Themed { ThemeSwitcherScreen(radar, round, true, {}, { CompletableDeferred(true) }, {}) } })
}

@Composable
private fun Themed(content: @Composable () -> Unit) = RideHudWearTheme(radar.themeTokens, ambient = false) { AppScaffold { content() } }
