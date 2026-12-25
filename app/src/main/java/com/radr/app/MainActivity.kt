package com.radr.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.radr.app.data.settings.AppThemeMode
import com.radr.app.ui.LibraryViewModel
import com.radr.app.ui.RadrApp
import com.radr.app.ui.RadrAppViewModel
import com.radr.app.ui.ride.ActivityLockWindow
import com.radr.app.ui.ride.LockedRideScreen
import com.radr.app.ui.ride.RideLockScreenController
import com.radr.app.ui.theme.RadrAppTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val appViewModel: RadrAppViewModel by viewModels()
    private val libraryViewModel: LibraryViewModel by viewModels()

    private lateinit var lockScreen: RideLockScreenController

    // Locking or unlocking an activity that is already in front does not restart it, so listen for it.
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // A late screen-off broadcast must not hide a screen that is already on again.
            val screenOn = context.getSystemService(PowerManager::class.java)?.isInteractive != false
            if (screenOn) lockScreen.onShown() else lockScreen.onScreenOff()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        lockScreen = RideLockScreenController(ActivityLockWindow(this))
        val screenEvents = IntentFilter(Intent.ACTION_USER_PRESENT).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(this, screenReceiver, screenEvents, ContextCompat.RECEIVER_NOT_EXPORTED)
        // Outside Compose, which pauses with the screen off, so a ride that ends then still gives up the lock screen.
        lifecycleScope.launch {
            combine(appViewModel.isNavigating, appViewModel.rideOnLockScreen) { riding, onLockScreen ->
                onLockScreen?.let { riding && it }
            }.filterNotNull().collect(lockScreen::setAllowed)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    if (lockScreen.needsChecking) lockScreen.refresh()
                    delay(LOCK_CHECK_MS)
                }
            }
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        if (savedInstanceState == null) {
            handleIncomingAuthIntent(intent)
        }
        setContent {
            val settings by appViewModel.settings.collectAsStateWithLifecycle()
            val settingsLoaded by appViewModel.settingsLoaded.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val isDarkTheme = settings.themeMode.isDark(systemDark)

            // Keep Atlas Day/Night map palette in sync when Auto theme follows a system dark-mode change.
            LaunchedEffect(settingsLoaded, settings.themeMode, isDarkTheme) {
                if (settingsLoaded && settings.themeMode == AppThemeMode.AUTO) {
                    appViewModel.syncResolvedDarkTheme(isDarkTheme)
                }
            }

            var useDarkStatusBarIcons by remember { mutableStateOf(!isDarkTheme) }
            // Status bar icon polarity tracks the visible Explore map brightness; nav bar follows app chrome.
            DisposableEffect(useDarkStatusBarIcons, isDarkTheme) {
                val statusBarStyle = if (useDarkStatusBarIcons) {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                } else {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                }
                val navigationBarStyle = if (isDarkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = statusBarStyle, navigationBarStyle = navigationBarStyle)
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = useDarkStatusBarIcons
                    isAppearanceLightNavigationBars = !isDarkTheme
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isNavigationBarContrastEnforced = false
                }
                onDispose {}
            }
            val riding by appViewModel.isNavigating.collectAsStateWithLifecycle()
            val locked = lockScreen.isLocked
            // Above the lock screen the normal timeout applies, so a phone woken in a pocket goes dark again.
            val keepScreenOn = riding && settings.keepScreenOn && !locked
            // Set on the window, because View.keepScreenOn stayed on after the ride ended.
            DisposableEffect(keepScreenOn) {
                if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
            val cover = lockScreen.coverGeneration
            LaunchedEffect(cover) {
                withFrameNanos {}
                lockScreen.uncoverAndWatch(cover)
            }

            // Keeps the open tab and search across a lock, while the full app is off screen entirely.
            val screens = rememberSaveableStateHolder()
            RadrAppTheme(dark = isDarkTheme, seed = settings.seed) {
                if (locked) {
                    LockedRideScreen(appViewModel, onUnlock = lockScreen::requestUnlock)
                } else {
                    screens.SaveableStateProvider("app") {
                        RadrApp(
                            app = appViewModel,
                            library = libraryViewModel,
                            isDarkTheme = isDarkTheme,
                            systemDarkTheme = systemDark,
                            onStatusBarDarkIconsChanged = { useDarkStatusBarIcons = it },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        lockScreen.onShown()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The unlock broadcast can come before the keyguard reports itself gone; focus returns after.
        if (hasFocus) lockScreen.refresh()
    }

    override fun onStop() {
        lockScreen.onHidden()
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(screenReceiver)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingAuthIntent(intent)
    }

    private fun handleIncomingAuthIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val rawUri = intent.dataString ?: return
        if (libraryViewModel.handleAuthActionUri(rawUri)) {
            // Clear the consumed action URI so rotation or activity recreation never replays a one-time oobCode.
            setIntent(Intent(this, MainActivity::class.java))
        }
    }

    private companion object {
        const val LOCK_CHECK_MS = 500L
    }
}
