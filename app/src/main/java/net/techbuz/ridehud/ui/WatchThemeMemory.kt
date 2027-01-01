package net.techbuz.ridehud.ui

import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.core.protocol.ThemeTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

private const val SEND_TIME_MS = 1_500L

// Remembers what the watch shows for when it is away. The last link check can be seconds old, so a theme counts only once a new check, made after it was sent, still finds RideHud on the watch.
internal suspend fun rememberShownTheme(
    link: Flow<WatchLinkStatus>,
    studio: Flow<ThemeStudioState>,
    checkAgain: suspend () -> WatchLinkStatus,
    markShown: suspend (ThemeTokens) -> Unit,
) {
    combine(link, studio) { now, state -> state.activeTokens.takeIf { now.rideHudConfirmed && it != state.shownOnWatch } }
        .distinctUntilChanged()
        .collectLatest { sent ->
            if (sent == null) return@collectLatest
            delay(SEND_TIME_MS)
            if (checkAgain().rideHudConfirmed) markShown(sent)
        }
}
