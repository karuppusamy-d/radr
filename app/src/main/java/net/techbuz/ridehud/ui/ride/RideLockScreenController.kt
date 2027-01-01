package net.techbuz.ridehud.ui.ride

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.os.Build
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

// The parts of the activity window the lock screen rules act on.
interface LockWindow {
    val isKeyguardLocked: Boolean
    fun setShowWhenLocked(show: Boolean)
    fun setContentHidden(hidden: Boolean)
    fun requestUnlock(onUnlocked: () -> Unit)
    fun clearUnlockRequest()
}

// Lets a running ride show above the lock screen, and makes sure nothing but the ride shows there.
class RideLockScreenController(private val window: LockWindow) {
    // Null until the setting is known: Android keeps an earlier permission through a crash or rotation, so assume it may still apply.
    private var allowed: Boolean? = null
    private var covered = false

    // Null while the screen is off, when no frame may lift the cover.
    private var liftedBy: Int? = 0

    // Compose shows only LockedRideScreen while this is true.
    var isLocked by mutableStateOf(window.isKeyguardLocked)
        private set

    // Bumped whenever the content is hidden for a redraw; the new frame lifts the cover.
    var coverGeneration by mutableIntStateOf(0)
        private set

    // Android can lock or unlock without telling an activity that is already in front, so such a screen has to check.
    val needsChecking: Boolean get() = allowed != false || isLocked

    fun setAllowed(allow: Boolean) {
        if (allow == allowed) return
        allowed = allow
        // Swap the full app out before the window may show above the lock screen, not after.
        refresh()
        window.setShowWhenLocked(allow)
    }

    fun refresh() {
        // Stays true after the ride ends, so the full app cannot appear before the keyguard returns.
        val locked = needsChecking && window.isKeyguardLocked
        if (locked && !isLocked) hideUntilRedrawn()
        if (!locked && isLocked) restoreShowWhenLocked()
        isLocked = locked
        if (!locked) window.clearUnlockRequest()
    }

    // Compose cannot redraw while the screen is off, so the last frame of the full app is hidden before it can wake.
    fun onHidden() {
        if (!needsChecking) return
        covered = true
        liftedBy = null
        window.setContentHidden(true)
        window.clearUnlockRequest()
    }

    fun onScreenOff() {
        onHidden()
        restoreShowWhenLocked()
    }

    // Asking for the PIN on Android 7 gives up the place above the lock screen.
    private fun restoreShowWhenLocked() {
        if (allowed == true) window.setShowWhenLocked(true)
    }

    fun onShown() {
        refresh()
        if (covered) hideUntilRedrawn()
    }

    // A frame requested before the latest cover may still show the old content.
    fun uncover(generation: Int) {
        if (generation != liftedBy) return
        // The phone may have locked since the cover came down, which needs a new cover and a new frame.
        refresh()
        if (generation != liftedBy) return
        covered = false
        window.setContentHidden(false)
    }

    // Some phones report their lock only after the screen is back on, so the first second is checked more closely.
    suspend fun uncoverAndWatch(generation: Int) {
        uncover(generation)
        repeat(LATE_LOCK_CHECKS) {
            delay(LATE_LOCK_CHECK_MS)
            refresh()
        }
    }

    fun requestUnlock() = window.requestUnlock(::refresh)

    private fun hideUntilRedrawn() {
        covered = true
        window.setContentHidden(true)
        coverGeneration += 1
        liftedBy = coverGeneration
    }

    private companion object {
        const val LATE_LOCK_CHECKS = 20
        const val LATE_LOCK_CHECK_MS = 50L
    }
}

class ActivityLockWindow(private val activity: Activity) : LockWindow {
    private val keyguard = activity.getSystemService(KeyguardManager::class.java)
    private var hiddenDialogs = emptyList<View>()

    override val isKeyguardLocked: Boolean get() = keyguard?.isKeyguardLocked == true

    override fun setShowWhenLocked(show: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            activity.setShowWhenLocked(show)
        } else {
            @Suppress("DEPRECATION")
            val flag = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
            if (show) activity.window.addFlags(flag) else activity.window.clearFlags(flag)
        }
    }

    override fun setContentHidden(hidden: Boolean) {
        activity.findViewById<View>(android.R.id.content)?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        if (hidden) {
            val open = openDialogs().filter { it.visibility == View.VISIBLE }
            open.forEach { it.visibility = View.INVISIBLE }
            hiddenDialogs += open
        } else {
            hiddenDialogs.forEach { it.visibility = View.VISIBLE }
            hiddenDialogs = emptyList()
        }
    }

    // Dialogs, sheets and menus are windows of their own, so hiding the activity's content does not hide them.
    private fun openDialogs(): List<View> {
        val main = activity.window.decorView
        val owners = listOfNotNull(main.windowParams?.token, main.windowToken)
        return allWindows().filter { it !== main && it.windowParams?.token in owners }
    }

    private val View.windowParams get() = layoutParams as? WindowManager.LayoutParams

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun allWindows(): List<View> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return WindowInspector.getGlobalWindowViews()
        // Android 9 and older have no public way to list windows; without one, only the main content is hidden.
        return runCatching {
            val global = Class.forName("android.view.WindowManagerGlobal")
            val views = global.getDeclaredField("mViews").apply { isAccessible = true }.get(global.getMethod("getInstance").invoke(null))
            (views as List<*>).filterIsInstance<View>()
        }.getOrDefault(emptyList())
    }

    override fun requestUnlock(onUnlocked: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            keyguard?.requestDismissKeyguard(
                activity,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = onUnlocked()
                },
            )
        } else {
            // Android acts only when the flag is newly set, so a second tap has to clear it first.
            clearUnlockRequest()
            // Above a PIN lock Android 7 ignores the request, so step below the lock screen first.
            if (keyguard?.isKeyguardSecure == true) setShowWhenLocked(false)
            @Suppress("DEPRECATION")
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
        }
    }

    override fun clearUnlockRequest() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) return
        @Suppress("DEPRECATION")
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
    }
}
