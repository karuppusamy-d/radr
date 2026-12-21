package com.radr.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
        setContent {
            val settings by appViewModel.settings.collectAsStateWithLifecycle()
            var useDarkStatusBarIcons by remember { mutableStateOf(!settings.darkTheme) }
            // Status bar icon polarity tracks the visible Explore map brightness; nav bar follows app chrome.
            DisposableEffect(useDarkStatusBarIcons, settings.darkTheme) {
                val statusBarStyle = if (useDarkStatusBarIcons) {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                } else {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                }
                val navigationBarStyle = if (settings.darkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = statusBarStyle, navigationBarStyle = navigationBarStyle)
                onDispose {}
            }
            RadrAppTheme(dark = settings.darkTheme, seed = settings.seed) {
                RadrApp(
                    app = appViewModel,
                    library = libraryViewModel,
                    onStatusBarDarkIconsChanged = { useDarkStatusBarIcons = it },
                )
            }
        }
    }
}
