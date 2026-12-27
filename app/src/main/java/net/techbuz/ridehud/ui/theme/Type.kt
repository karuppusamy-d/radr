package net.techbuz.ridehud.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

// Hyphenation is the last resort for a word longer than its line, common in German, Dutch and Tamil.
private val LatinTypography = Typography().let { it.copy(titleLarge = it.titleLarge.copy(fontWeight = FontWeight.Bold)) }.mapStyles { it.copy(hyphens = Hyphens.Auto) }

// Material's spacing is drawn for Latin letters: tracking pulls joined scripts apart, and marks above and below the line need more height.
fun rideHudTypography(language: String): Typography = when (language) {
    "ta", "hi" -> LatinTypography.mapStyles { it.copy(letterSpacing = 0.sp, lineHeight = it.lineHeight.atLeast(it.fontSize * INDIC_LINE_HEIGHT)) }
    "ja", "ko" -> LatinTypography.mapStyles { it.copy(letterSpacing = 0.sp) }
    else -> LatinTypography
}

private const val INDIC_LINE_HEIGHT = 1.5f

private fun TextUnit.atLeast(other: TextUnit) = if (value >= other.value) this else other

private fun Typography.mapStyles(change: (TextStyle) -> TextStyle) = Typography(
    displayLarge = change(displayLarge),
    displayMedium = change(displayMedium),
    displaySmall = change(displaySmall),
    headlineLarge = change(headlineLarge),
    headlineMedium = change(headlineMedium),
    headlineSmall = change(headlineSmall),
    titleLarge = change(titleLarge),
    titleMedium = change(titleMedium),
    titleSmall = change(titleSmall),
    bodyLarge = change(bodyLarge),
    bodyMedium = change(bodyMedium),
    bodySmall = change(bodySmall),
    labelLarge = change(labelLarge),
    labelMedium = change(labelMedium),
    labelSmall = change(labelSmall),
)
