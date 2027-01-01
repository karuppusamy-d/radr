package net.techbuz.ridehud

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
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
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.settings.AppThemeMode
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.LibraryViewModel
import net.techbuz.ridehud.ui.RideHudApp
import net.techbuz.ridehud.ui.RideHudAppViewModel
import net.techbuz.ridehud.ui.group.GroupRideViewModel
import net.techbuz.ridehud.ui.group.GroupSeen
import net.techbuz.ridehud.ui.group.pins
import net.techbuz.ridehud.ui.group.sharedRouteId
import net.techbuz.ridehud.ui.readPhonePermissionState
import net.techbuz.ridehud.ui.ride.ActivityLockWindow
import net.techbuz.ridehud.ui.ride.BatterySaverPolicy
import net.techbuz.ridehud.ui.ride.BatterySaverTone
import net.techbuz.ridehud.ui.ride.BrightTurnLatch
import net.techbuz.ridehud.ui.ride.LockedRideScreen
import net.techbuz.ridehud.ui.ride.RideLockScreenController
import net.techbuz.ridehud.ui.ride.keepsScreenOn
import net.techbuz.ridehud.ui.ride.rememberDimViewBrightness
import net.techbuz.ridehud.ui.ride.rememberInTheOpen
import net.techbuz.ridehud.ui.ride.setSystemBarsHidden
import net.techbuz.ridehud.ui.theme.RideHudAppTheme
import net.techbuz.ridehud.ui.upgrade.rememberUpgradeUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val appViewModel: RideHudAppViewModel by viewModels()
    private val libraryViewModel: LibraryViewModel by viewModels()
    private val groupRideViewModel: GroupRideViewModel by viewModels { GroupRideViewModel.factory(appContainer, readPhonePermissionState(this).fineLocationGranted) }

    private lateinit var lockScreen: RideLockScreenController
    // Re-computed from fresh system brightness in onStart so screen-off/wake never applies a stale dim cap.
    private var lastSaverActive: Boolean = false
    private var lastSaverTone: BatterySaverTone = BatterySaverTone.DIMMED
    private var lastAmbientBrightness: Float? = null

    // Locking or unlocking an activity that is already in front does not restart it, so listen for it.
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // A late screen-off broadcast must not hide a screen that is already on again.
            val screenOn = context.getSystemService(PowerManager::class.java)?.isInteractive != false
            if (screenOn) lockScreen.onShown() else lockScreen.onScreenOff()
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocales.wrapContext(newBase))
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

            val riding by appViewModel.isNavigating.collectAsStateWithLifecycle()
            val liveTick by appViewModel.liveTick.collectAsStateWithLifecycle()
            val batterySaverActive by appViewModel.batterySaverActive.collectAsStateWithLifecycle()
            val locked = lockScreen.isLocked

            // Latch the maneuver and distance where pre-turn brightening started so braking never re-dims mid-approach.
            var brightLatch by remember { mutableStateOf(BrightTurnLatch()) }
            val batterySaverTone = remember(batterySaverActive, liveTick, settings.riderProfile) {
                if (!batterySaverActive) {
                    BatterySaverTone.DIMMED
                } else {
                    BatterySaverPolicy.resolveTone(liveTick, settings.riderProfile, brightLatch)
                }
            }
            LaunchedEffect(batterySaverActive, liveTick, batterySaverTone, settings.riderProfile) {
                brightLatch = BatterySaverPolicy.nextLatch(batterySaverActive, liveTick, batterySaverTone, settings.riderProfile, brightLatch)
            }

            var useDarkStatusBarIcons by remember { mutableStateOf(!isDarkTheme) }
            val effectiveDarkStatusBarIcons = if (batterySaverActive) false else useDarkStatusBarIcons
            val effectiveDarkNavBar = isDarkTheme || batterySaverActive
            // Status bar icon polarity tracks the visible Explore map brightness (or pure black in Battery Saver).
            DisposableEffect(effectiveDarkStatusBarIcons, effectiveDarkNavBar, batterySaverActive) {
                val statusBarStyle = if (effectiveDarkStatusBarIcons) {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                } else {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                }
                val navigationBarStyle = if (effectiveDarkNavBar) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = statusBarStyle, navigationBarStyle = navigationBarStyle)
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = effectiveDarkStatusBarIcons
                    isAppearanceLightNavigationBars = !effectiveDarkNavBar
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isNavigationBarContrastEnforced = false
                }
                // After enableEdgeToEdge, which sets the bars up afresh.
                window.setSystemBarsHidden(batterySaverActive)
                onDispose {}
            }

            val ambientBrightness = rememberDimViewBrightness(batterySaverActive)
            // Separate from the reset below, so following the light never flashes the full brightness.
            SideEffect {
                lastSaverActive = batterySaverActive
                lastSaverTone = batterySaverTone
                lastAmbientBrightness = ambientBrightness
                applyDimViewBrightness()
            }
            DisposableEffect(Unit) {
                onDispose {
                    lastSaverActive = false
                    lastSaverTone = BatterySaverTone.DIMMED
                    applyWindowBrightness(BatterySaverPolicy.SYSTEM_SCREEN_BRIGHTNESS)
                }
            }

            val inTheOpen = rememberInTheOpen(riding && settings.keepScreenOn && locked)
            val keepScreenOn = keepsScreenOn(riding, settings.keepScreenOn, locked, inTheOpen)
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
            RideHudAppTheme(dark = isDarkTheme, seed = settings.seed) {
                if (locked) {
                    val group by groupRideViewModel.ui.collectAsStateWithLifecycle()
                    val seen = groupRideViewModel.seen.collectAsStateWithLifecycle(GroupSeen())
                    val sharing by remember { derivedStateOf { seen.value.sharing } }
                    val inRide = group.ride as? GroupRideState.InRide
                    val riderPins = remember(inRide) { { inRide?.pins(seen.value.live, this@MainActivity).orEmpty() } }
                    LockedRideScreen(
                        app = appViewModel,
                        batterySaverActive = batterySaverActive,
                        batterySaverTone = batterySaverTone,
                        brightLatch = brightLatch,
                        onEnterBatterySaver = appViewModel::enterBatterySaver,
                        onExitBatterySaver = appViewModel::exitBatterySaver,
                        groupRouteId = inRide?.sharedRouteId,
                        sharing = sharing,
                        riderPins = riderPins,
                        onUnlock = lockScreen::requestUnlock,
                    )
                } else {
                    screens.SaveableStateProvider("app") {
                        RideHudApp(
                            app = appViewModel,
                            library = libraryViewModel,
                            group = groupRideViewModel,
                            upgrade = rememberUpgradeUiState(this@MainActivity, appContainer.entitlements, appContainer.proxySubject),
                            isDarkTheme = isDarkTheme,
                            systemDarkTheme = systemDark,
                            batterySaverActive = batterySaverActive,
                            batterySaverTone = batterySaverTone,
                            brightLatch = brightLatch,
                            onStatusBarDarkIconsChanged = { useDarkStatusBarIcons = it },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        AppLocales.syncFromSystem(this)
    }

    override fun onStart() {
        super.onStart()
        lockScreen.onShown()
        applyDimViewBrightness()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The unlock broadcast can come before the keyguard reports itself gone; focus returns after.
        if (hasFocus) lockScreen.refresh()
        // Waking above the lock screen can bring the bars back.
        if (hasFocus && lastSaverActive) window.setSystemBarsHidden(true)
    }

    override fun onStop() {
        applyWindowBrightness(BatterySaverPolicy.SYSTEM_SCREEN_BRIGHTNESS)
        lockScreen.onHidden()
        super.onStop()
    }

    private fun applyDimViewBrightness() = applyWindowBrightness(
        BatterySaverPolicy.windowBrightness(lastSaverActive, lastSaverTone, readManualBrightness(), lastAmbientBrightness),
    )

    // Null with adaptive brightness, where the stored value is only the phone's last automatic pick.
    private fun readManualBrightness(): Float? {
        val mode = runCatching { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) }.getOrNull()
        if (mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) return null
        val raw = runCatching { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1) }.getOrDefault(-1)
        return if (raw in 0..255) raw / 255f else null
    }

    private fun applyWindowBrightness(brightness: Float) {
        val params = window.attributes
        if (params.screenBrightness == brightness) return
        params.screenBrightness = brightness
        window.attributes = params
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
