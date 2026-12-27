package net.techbuz.ridehud.presentation

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.AmbientTickEffect
import androidx.wear.compose.foundation.LocalAmbientModeManager
import androidx.wear.compose.foundation.rememberAmbientModeManager
import net.techbuz.ridehud.i18n.WatchLocales
import net.techbuz.ridehud.sidecar.WatchNavigationService
import net.techbuz.ridehud.sidecar.WatchScreenMode
import net.techbuz.ridehud.sidecar.WatchSidecarRuntime
import net.techbuz.ridehud.sidecar.hideBridgedRideNotifications
import net.techbuz.ridehud.core.protocol.SidecarConstants
import net.techbuz.ridehud.core.protocol.UnitSystem
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

internal fun shouldAutoPromptNotifications(
    sdkInt: Int,
    granted: Boolean,
    alreadyPrompted: Boolean,
    isActiveSession: Boolean,
): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU && !granted && !alreadyPrompted && !isActiveSession

internal fun shouldOpenNotificationSettings(
    sdkInt: Int,
    granted: Boolean,
    alreadyPrompted: Boolean,
    shouldShowRationale: Boolean,
): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU && !granted && alreadyPrompted && !shouldShowRationale

class MainActivity : ComponentActivity() {

    private var legacyAmbientManager: LegacyAmbientModeManager? = null
    private var notificationsGranted by mutableStateOf(true)
    private var isActivityResumed by mutableStateOf(false)
    private var resumeGeneration by mutableIntStateOf(0)
    private var startCount by mutableIntStateOf(0)
    private val keepScreenOnController by lazy {
        WatchKeepScreenOnController(
            addFlag = { window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) },
            clearFlag = {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                window.decorView.keepScreenOn = false
            },
        )
    }

    private val hudPresence = HudPresence()
    private val turnScreenLock by lazy {
        TurnScreenLock.create(this) {
            lifecycleScope.launch {
                delay(HUD_RETURN_MS)
                hudPresence.onLit(isScreenOn())
            }
        }
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notificationsGranted = granted || hasNotificationPermission()
            if (notificationsGranted && WatchSidecarRuntime.store.uiState.value.sessionState.isActiveSession()) {
                WatchNavigationService.ensureStarted(applicationContext)
            }
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(WatchLocales.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // The first ride can reach the watch as a phone notification before the ride service has ever run here.
        hideBridgedRideNotifications(applicationContext)

        // Register before setContent so AmbientLifecycleObserver enables ambient takeover when the platform manager is unavailable.
        val usePlatform = usePlatformAmbientModeManager(
            hasPlatformAmbientManager = isPlatformAmbientManagerAvailable(this),
        )
        if (!usePlatform) {
            val manager = LegacyAmbientModeManager()
            legacyAmbientManager = manager
            runCatching {
                lifecycle.addObserver(
                    AmbientLifecycleObserver(this, ContextCompat.getMainExecutor(this), manager.callback),
                )
            }.onFailure { Log.w(TAG, "Failed to attach AmbientLifecycleObserver", it) }
        }

        notificationsGranted = hasNotificationPermission()
        WatchLocales.syncFromSystem(this)
        WatchSidecarRuntime.advertiseWatchCapability(applicationContext)
        WatchSidecarRuntime.loadPersistedSettings(applicationContext)
        lifecycleScope.launch { wakeForTurns() }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val startSignal = WatchLocales.recreateSignal.value
            lifecycleScope.launch {
                WatchLocales.recreateSignal.collect { signal ->
                    if (signal != startSignal) recreate()
                }
            }
        }

        setContent {
            // Provided exactly once at the root; screens read LocalAmbientModeManager.current.
            val ambientManager = legacyAmbientManager ?: rememberAmbientModeManager()
            CompositionLocalProvider(LocalAmbientModeManager provides ambientManager) {
                RideHudWearRoot(
                    notificationsGranted = notificationsGranted,
                    isActivityResumed = isActivityResumed,
                    resumeGeneration = resumeGeneration,
                    startCount = startCount,
                    onUpdateKeepScreenOn = keepScreenOnController::update,
                    onClearKeepScreenOn = keepScreenOnController::clear,
                    onRequestNotifications = ::requestNotificationPermission,
                    onEnableNotifications = ::enableNotifications,
                    onResumeService = { WatchNavigationService.ensureStarted(applicationContext) },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hudPresence.onStart()
        startCount += 1
        WatchSidecarRuntime.requestStartupSync(applicationContext)
    }

    override fun onResume() {
        super.onResume()
        WatchLocales.syncFromSystem(this)
        resumeGeneration += 1
        isActivityResumed = true
        notificationsGranted = hasNotificationPermission()
    }

    override fun onPause() {
        isActivityResumed = false
        keepScreenOnController.clear()
        super.onPause()
    }

    override fun onStop() {
        hudPresence.onStop(isScreenOn())
        super.onStop()
    }

    override fun onDestroy() {
        turnScreenLock.release()
        keepScreenOnController.clear()
        super.onDestroy()
    }

    // Runs outside composition, which may stand still while the screen is in always-on.
    private suspend fun wakeForTurns() {
        val turnWake = WatchTurnWake()
        combine(WatchSidecarRuntime.store.uiState, hudPresence.inFront, ::Pair).collectLatest { (state, inFront) ->
            if (!inFront || state.screenMode != WatchScreenMode.WAKE_FOR_TURNS) {
                turnWake.reset()
                turnScreenLock.release()
                return@collectLatest
            }
            while (true) {
                val restInMs = turnWake.restInMs(state, SystemClock.elapsedRealtime())
                if (restInMs <= 0L) {
                    turnScreenLock.release()
                    break
                }
                turnScreenLock.hold(turnWake.nearTurn, isMoving = state.speedKmh >= SidecarConstants.MOTION_LOCK_SPEED_KMH)
                delay(restInMs)
            }
        }
    }

    private fun isScreenOn(): Boolean = getSystemService(PowerManager::class.java)?.isInteractive != false

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || hasNotificationPermission()) return
        WatchSidecarRuntime.markNotificationPrompted(applicationContext)
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun enableNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || hasNotificationPermission()) return
        val alreadyPrompted = WatchSidecarRuntime.store.uiState.value.notificationPrompted
        val shouldShowRationale = shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        if (shouldOpenNotificationSettings(Build.VERSION.SDK_INT, false, alreadyPrompted, shouldShowRationale)) {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            )
            runCatching { startActivity(intent) }.onFailure { Log.w(TAG, "Failed to open app settings", it) }
        } else {
            requestNotificationPermission()
        }
    }

    private companion object {
        const val TAG = "RideHudWearMain"
        // Time for the HUD to come back once the screen is lit.
        const val HUD_RETURN_MS = 2_000L
    }
}

private const val AUTO_PROMPT_SYNC_GRACE_MS = 2_000L

@Composable
private fun RideHudWearRoot(
    notificationsGranted: Boolean,
    isActivityResumed: Boolean,
    resumeGeneration: Int,
    startCount: Int,
    onUpdateKeepScreenOn: (Boolean) -> Unit,
    onClearKeepScreenOn: () -> Unit,
    onRequestNotifications: () -> Unit,
    onEnableNotifications: () -> Unit,
    onResumeService: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val state by WatchSidecarRuntime.store.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val ambientManager = LocalAmbientModeManager.current
    val isAmbient = ambientManager?.currentAmbientMode is AmbientMode.Ambient
    val isActiveSession = state.sessionState.isActiveSession()
    val keepScreenOnActive = shouldKeepScreenOn(state = state, isAmbient = isAmbient, isResumed = isActivityResumed)

    DisposableEffect(Unit) {
        onDispose { onClearKeepScreenOn() }
    }
    val keepScreenOnSync = keepScreenOnSyncKey(keepScreenOnActive, resumeGeneration)
    // SideEffect reconciles synchronously on commit; reading resumeGeneration restores the flag after rapid pause/resume coalescing.
    SideEffect {
        onUpdateKeepScreenOn(keepScreenOnSync.active)
    }

    // Single service start/refresh path keyed on session activity and foreground returns.
    LaunchedEffect(isActiveSession, startCount) {
        if (isActiveSession) WatchNavigationService.ensureStarted(context)
    }

    LaunchedEffect(state.settingsLoaded, state.notificationPrompted, notificationsGranted, isActiveSession) {
        if (!state.settingsLoaded || isActiveSession) return@LaunchedEffect
        if (!shouldAutoPromptNotifications(Build.VERSION.SDK_INT, notificationsGranted, state.notificationPrompted, isActiveSession)) {
            return@LaunchedEffect
        }
        // Give cold-start REQUEST_SYNC a short window so an already-active phone ride is not interrupted.
        delay(AUTO_PROMPT_SYNC_GRACE_MS)
        val latest = WatchSidecarRuntime.store.uiState.value
        if (shouldAutoPromptNotifications(Build.VERSION.SDK_INT, notificationsGranted, latest.notificationPrompted, latest.sessionState.isActiveSession())) {
            onRequestNotifications()
        }
    }

    // Ambient ticks (about once a minute) and a 1 s interactive loop both re-run the monotonic watchdog.
    ambientManager?.AmbientTickEffect { WatchSidecarRuntime.store.evaluateFreshness() }
    LaunchedEffect(isAmbient) {
        while (!isAmbient) {
            delay(1_000L)
            WatchSidecarRuntime.store.evaluateFreshness()
        }
    }

    WatchHudApp(
        state = state,
        isAmbient = isAmbient,
        isRound = LocalConfiguration.current.isScreenRound,
        notificationsGranted = notificationsGranted,
        actions = WatchHudActions(
            // Runs here, so riding off while the phone is asked does not lose the choice.
            onUseTheme = { theme -> scope.async { WatchSidecarRuntime.requestTheme(context, theme) } },
            onCycleHudStyle = {
                val next = HudFormatters.nextHudStyle(WatchSidecarRuntime.store.uiState.value.hudStyle)
                scope.launch { WatchSidecarRuntime.sendHudStyleCommand(context, next) }
            },
            onNextScreenMode = {
                val next = WatchSidecarRuntime.store.uiState.value.screenMode.next()
                scope.launch { WatchSidecarRuntime.setScreenMode(context, next) }
            },
            onToggleFreeRoam = { enabled ->
                scope.launch { WatchSidecarRuntime.sendPrefsCommand(context, freeRoamMap = enabled) }
            },
            onToggleHaptics = { enabled ->
                scope.launch { WatchSidecarRuntime.sendPrefsCommand(context, hapticsEnabled = enabled) }
            },
            onToggleUnits = {
                val next = if (WatchSidecarRuntime.store.uiState.value.unitSystem == UnitSystem.IMPERIAL) {
                    UnitSystem.METRIC
                } else {
                    UnitSystem.IMPERIAL
                }
                scope.launch { WatchSidecarRuntime.sendPrefsCommand(context, unitSystem = next) }
            },
            onToggleMirrorHazards = { enabled ->
                scope.launch { WatchSidecarRuntime.sendPrefsCommand(context, mirrorHazards = enabled) }
            },
            onConfirmStop = { sid ->
                scope.launch { WatchSidecarRuntime.sendStopNavCommand(context, sid) }
            },
            onEnableNotifications = onEnableNotifications,
            onResumeService = onResumeService,
        ),
    )
}
