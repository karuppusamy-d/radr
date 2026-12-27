package net.techbuz.ridehud.ui.studio

import android.content.Context
import androidx.annotation.StringRes
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.data.settings.ThemeTarget
import net.techbuz.ridehud.ui.WatchLinkStatus
import net.techbuz.ridehud.ui.i18n.localizedInspiration
import net.techbuz.ridehud.core.protocol.ThemeTokens

enum class WatchPresence {
    // No watch has ever been connected.
    NEVER,
    AWAY,
    CONNECTED,
    ;

    companion object {
        fun of(link: WatchLinkStatus, studio: ThemeStudioState): WatchPresence = when {
            // A paired watch without RideHud is connected too, but has no theme to show.
            link.rideHudConfirmed -> CONNECTED
            studio.shownOnWatch == null -> NEVER
            // A watch that was here before counts as here until the check says otherwise.
            !link.checked -> CONNECTED
            else -> AWAY
        }
    }
}

// Null when a quick preset draws the phone map in other colors than the chosen theme's.
fun ThemeStudioState.keyInUse(target: ThemeTarget, baseStyle: MapBaseStyle): String? =
    activeKeyFor(target).takeUnless { target == ThemeTarget.PHONE && baseStyle != MapBaseStyle.OLED_STEALTH }

fun ThemeStudioState.isWaitingForWatch(watch: WatchPresence): Boolean = watch == WatchPresence.AWAY && shownOnWatch != activeTokens

@StringRes
fun ThemeStudioState.watchStatusRes(watch: WatchPresence): Int = when {
    watch == WatchPresence.NEVER -> R.string.studio_no_watch_yet
    isWaitingForWatch(watch) -> R.string.studio_waiting_for_watch
    watch == WatchPresence.AWAY -> R.string.studio_watch_out_of_range
    else -> R.string.studio_on_watch_now
}

// Kept temporarily for callers outside ui/studio until they switch to watchStatusRes.
@Deprecated("Use watchStatusRes(watch) with stringResource().")
fun ThemeStudioState.watchStatus(watch: WatchPresence): String = when {
    watch == WatchPresence.NEVER -> "No watch connected yet"
    isWaitingForWatch(watch) -> "Waiting for your watch"
    watch == WatchPresence.AWAY -> "Watch out of range"
    else -> "On your watch now"
}

// What Theme Studio says and offers for the theme being looked at.
data class GalleryView(
    @StringRes val statusRes: Int?,
    @StringRes val useLabelRes: Int,
    val canUse: Boolean,
    val canCompare: Boolean,
) {
    fun statusText(context: Context, shown: ThemeTokens): String =
        statusRes?.let(context::getString) ?: shown.localizedInspiration(context)

    companion object {
        fun of(studio: ThemeStudioState, target: ThemeTarget, shown: ThemeTokens, watch: WatchPresence, baseStyle: MapBaseStyle): GalleryView {
            val current = shown.id == studio.keyInUse(target, baseStyle)
            val noWatch = target == ThemeTarget.WATCH && watch == WatchPresence.NEVER
            val waiting = target == ThemeTarget.WATCH && studio.isWaitingForWatch(watch)
            return GalleryView(
                statusRes = when {
                    noWatch -> R.string.studio_no_watch_yet
                    !current && shown.id == studio.activeKeyFor(target) -> R.string.studio_preset_changed_colors
                    !current -> null
                    target == ThemeTarget.PHONE -> R.string.studio_on_phone_now
                    else -> studio.watchStatusRes(watch)
                },
                useLabelRes = when {
                    !current && target == ThemeTarget.PHONE -> R.string.studio_use_on_phone
                    !current && target == ThemeTarget.WATCH -> R.string.studio_use_on_watch
                    noWatch -> R.string.studio_chosen
                    waiting -> R.string.studio_waiting
                    else -> R.string.studio_in_use
                },
                canUse = !current,
                canCompare = !noWatch && (!current || waiting),
            )
        }
    }
}
