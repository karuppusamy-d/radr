package com.radr.app.ui.studio

import com.radr.app.data.settings.ThemeStudioState
import com.radr.app.data.settings.ThemeTarget
import com.radr.app.ui.WatchLinkStatus
import com.radr.core.protocol.ThemeTokens

enum class WatchPresence {
    // No watch has ever been connected.
    NEVER,
    AWAY,
    CONNECTED,
    ;

    companion object {
        fun of(link: WatchLinkStatus, studio: ThemeStudioState): WatchPresence = when {
            link.connected -> CONNECTED
            studio.shownOnWatch == null -> NEVER
            // A watch that was here before counts as here until the check says otherwise.
            !link.checked -> CONNECTED
            else -> AWAY
        }
    }
}

val ThemeTarget.device: String get() = if (this == ThemeTarget.PHONE) "phone" else "watch"

fun ThemeStudioState.isWaitingForWatch(watch: WatchPresence): Boolean = watch == WatchPresence.AWAY && shownOnWatch != activeTokens

fun ThemeStudioState.watchStatus(watch: WatchPresence): String = when {
    watch == WatchPresence.NEVER -> "No watch connected yet"
    isWaitingForWatch(watch) -> "Waiting for your watch"
    watch == WatchPresence.AWAY -> "Watch out of range"
    else -> "On your watch now"
}

// What Theme Studio says and offers for the theme being looked at.
data class GalleryView(val status: String, val useLabel: String, val canUse: Boolean, val canCompare: Boolean) {
    companion object {
        fun of(studio: ThemeStudioState, target: ThemeTarget, shown: ThemeTokens, watch: WatchPresence): GalleryView {
            val current = shown.id == studio.activeKeyFor(target)
            val noWatch = target == ThemeTarget.WATCH && watch == WatchPresence.NEVER
            val waiting = target == ThemeTarget.WATCH && studio.isWaitingForWatch(watch)
            return GalleryView(
                status = when {
                    noWatch -> "No watch connected yet"
                    !current -> shown.inspiration.ifBlank { "Saved by you" }
                    target == ThemeTarget.PHONE -> "On your phone now"
                    else -> studio.watchStatus(watch)
                },
                useLabel = when {
                    !current || noWatch -> "Use on ${target.device}"
                    waiting -> "Waiting"
                    else -> "In use"
                },
                canUse = !current && !noWatch,
                canCompare = !noWatch && (!current || waiting),
            )
        }
    }
}
