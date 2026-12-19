package com.radr.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.radr.app.ui.theme.RadrColorTheme
import com.radr.app.ui.theme.RadrTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var currentTheme by remember { mutableStateOf(RadrColorTheme.GREEN_CRT) }

            RadrTheme(themeStyle = currentTheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    ThemeSelectorScreen(
                        currentTheme = currentTheme,
                        onThemeSelected = { newTheme -> currentTheme = newTheme }
                    )
                }
            }
        }
    }
}

@Composable
fun ThemeSelectorScreen(
    currentTheme: RadrColorTheme,
    onThemeSelected: (RadrColorTheme) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "RADR NAVIGATION",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary
        )

        Spacer(modifier = Modifier.height(32.dp))

        Text(
            text = "Current Theme: ${currentTheme.name}",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSecondary
        )

        Spacer(modifier = Modifier.height(32.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            ThemeButton(
                text = "GREEN",
                onClick = { onThemeSelected(RadrColorTheme.GREEN_CRT) },
                color = com.radr.app.ui.theme.NeonGreenPrimary
            )
            ThemeButton(
                text = "BLUE",
                onClick = { onThemeSelected(RadrColorTheme.VECTOR) },
                color = com.radr.app.ui.theme.NeonBluePrimary
            )
            ThemeButton(
                text = "ORANGE",
                onClick = { onThemeSelected(RadrColorTheme.RACE_TRACK) },
                color = com.radr.app.ui.theme.NeonOrangePrimary
            )
        }
    }
}

@Composable
fun ThemeButton(text: String, onClick: () -> Unit, color: androidx.compose.ui.graphics.Color) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = com.radr.app.ui.theme.Black
        )
    ) {
        Text(text = text)
    }
}

@Preview(showBackground = true)
@Composable
fun ThemeSelectorPreview() {
    RadrTheme {
        ThemeSelectorScreen(
            currentTheme = RadrColorTheme.GREEN_CRT,
            onThemeSelected = {}
        )
    }
}