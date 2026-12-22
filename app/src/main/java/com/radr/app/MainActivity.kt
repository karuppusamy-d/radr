package com.radr.app

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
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
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radr.app.data.settings.AppThemeMode
import com.radr.app.ui.LibraryViewModel
import com.radr.app.ui.RadrApp
import com.radr.app.ui.RadrAppViewModel
import com.radr.app.ui.theme.RadrAppTheme

class MainActivity : ComponentActivity() {

    private val appViewModel: RadrAppViewModel by viewModels()
    private val libraryViewModel: LibraryViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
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
            RadrAppTheme(dark = isDarkTheme, seed = settings.seed) {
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
}
