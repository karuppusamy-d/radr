package com.radr.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.radr.app.map.MapLibreHudView
import com.radr.app.map.OfflineMapStyleBuilder
import com.radr.app.navigation.NavigationService
import com.radr.app.ui.theme.Black
import com.radr.app.ui.theme.NeonBluePrimary
import com.radr.app.ui.theme.NeonGreenPrimary
import com.radr.app.ui.theme.NeonOrangePrimary
import com.radr.app.ui.theme.RadrColorTheme
import com.radr.app.ui.theme.RadrTheme
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.ThemeId
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var currentTheme by remember { mutableStateOf(RadrColorTheme.GREEN_CRT) }
            var riderProfile by remember { mutableStateOf(RiderProfile.MOTORCYCLE) }
            var permissionHint by remember { mutableStateOf<String?>(null) }

            val context = LocalContext.current
            val isRunning by NavigationService.isRunning.collectAsState()
            val statusSummary by NavigationService.statusSummary.collectAsState()
            val activePmtiles = remember {
                OfflineMapStyleBuilder.findActivePmtilesFile(File(context.filesDir, "maps"))
            }

            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions()
            ) { results ->
                val fineGranted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true
                if (fineGranted) {
                    permissionHint = null
                    NavigationService.startReplay(context, riderProfile, currentTheme.toProtocolTheme())
                } else {
                    permissionHint = "Precise (fine) location is required before starting turn-by-turn navigation."
                }
            }

            RadrTheme(themeStyle = currentTheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    RadrSpikeScreen(
                        currentTheme = currentTheme,
                        riderProfile = riderProfile,
                        isNavigating = isRunning,
                        statusSummary = permissionHint ?: statusSummary,
                        pmtilesFile = activePmtiles,
                        onThemeSelected = { newTheme -> currentTheme = newTheme },
                        onProfileSelected = { newProfile -> riderProfile = newProfile },
                        onToggleNavigation = {
                            if (isRunning) {
                                NavigationService.stop(context)
                            } else {
                                val fineGranted = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (fineGranted) {
                                    permissionHint = null
                                    NavigationService.startReplay(
                                        context,
                                        riderProfile,
                                        currentTheme.toProtocolTheme(),
                                    )
                                } else {
                                    val needed = buildList {
                                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                                        add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            add(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    }.toTypedArray()
                                    permissionLauncher.launch(needed)
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

private fun RadrColorTheme.toProtocolTheme(): ThemeId = when (this) {
    RadrColorTheme.GREEN_CRT -> ThemeId.GREEN_CRT
    RadrColorTheme.VECTOR -> ThemeId.VECTOR
    RadrColorTheme.RACE_TRACK -> ThemeId.RACE_TRACK
}

@Composable
fun RadrSpikeScreen(
    currentTheme: RadrColorTheme,
    riderProfile: RiderProfile,
    isNavigating: Boolean,
    statusSummary: String,
    pmtilesFile: File?,
    onThemeSelected: (RadrColorTheme) -> Unit,
    onProfileSelected: (RiderProfile) -> Unit,
    onToggleNavigation: () -> Unit,
    showMap: Boolean = true,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "RADR SIDECAR M0",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = statusSummary,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondary
        )

        Spacer(modifier = Modifier.height(12.dp))

        if (showMap) {
            MapLibreHudView(
                themeId = currentTheme.toProtocolTheme(),
                pmtilesFile = pmtilesFile,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            ProfileToggleButton(
                label = "MOTO",
                selected = riderProfile == RiderProfile.MOTORCYCLE,
                onClick = { onProfileSelected(RiderProfile.MOTORCYCLE) },
            )
            ProfileToggleButton(
                label = "BIKE",
                selected = riderProfile == RiderProfile.BICYCLE,
                onClick = { onProfileSelected(RiderProfile.BICYCLE) },
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            ThemeButton(
                text = "GREEN",
                onClick = { onThemeSelected(RadrColorTheme.GREEN_CRT) },
                color = NeonGreenPrimary
            )
            ThemeButton(
                text = "BLUE",
                onClick = { onThemeSelected(RadrColorTheme.VECTOR) },
                color = NeonBluePrimary
            )
            ThemeButton(
                text = "ORANGE",
                onClick = { onThemeSelected(RadrColorTheme.RACE_TRACK) },
                color = NeonOrangePrimary
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Button(
            onClick = onToggleNavigation,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isNavigating) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                contentColor = Black,
            ),
        ) {
            Text(text = if (isNavigating) "STOP NAVIGATION" else "START REPLAY NAVIGATION")
        }
    }
}

@Composable
private fun ProfileToggleButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    if (selected) {
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = Black,
            ),
        ) {
            Text(text = label)
        }
    } else {
        OutlinedButton(onClick = onClick) {
            Text(text = label, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun ThemeButton(text: String, onClick: () -> Unit, color: Color) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = Black
        )
    ) {
        Text(text = text)
    }
}

@Preview(showBackground = true)
@Composable
fun ThemeSelectorPreview() {
    RadrTheme {
        RadrSpikeScreen(
            currentTheme = RadrColorTheme.GREEN_CRT,
            riderProfile = RiderProfile.MOTORCYCLE,
            isNavigating = false,
            statusSummary = "Idle",
            pmtilesFile = null,
            onThemeSelected = {},
            onProfileSelected = {},
            onToggleNavigation = {},
            showMap = false,
        )
    }
}
