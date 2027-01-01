package net.techbuz.ridehud.sidecar

import android.content.Context
import androidx.annotation.StringRes
import net.techbuz.ridehud.R

// What the watch screen does during a ride.
enum class WatchScreenMode(@StringRes val labelRes: Int) {
    ALWAYS_ON(R.string.screen_mode_always_on),
    WAKE_FOR_TURNS(R.string.screen_mode_wake_for_turns),
    WATCH_DECIDES(R.string.screen_mode_watch_decides);

    fun label(context: Context): String = context.getString(labelRes)

    fun next(): WatchScreenMode = entries[(ordinal + 1) % entries.size]

    companion object {
        // Riders who had "Keep screen on" switched off keep that behaviour.
        fun fromStored(name: String?, legacyKeepScreenOn: Boolean?): WatchScreenMode =
            entries.firstOrNull { it.name == name } ?: if (legacyKeepScreenOn == false) WATCH_DECIDES else ALWAYS_ON
    }
}
