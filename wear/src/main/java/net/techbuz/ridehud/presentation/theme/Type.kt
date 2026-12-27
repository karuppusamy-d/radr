package net.techbuz.ridehud.presentation.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Typography

// Material's spacing is drawn for Latin letters: tracking pulls joined scripts apart, and marks above and below the line need more height.
fun rideHudWearTypography(language: String): Typography {
    // Hyphenation is the last resort for a word longer than its line.
    val base = Typography().mapStyles { it.copy(hyphens = Hyphens.Auto) }
    return when (language) {
        "ta", "hi" -> base.mapStyles { style ->
            val roomy = style.fontSize * INDIC_LINE_HEIGHT
            style.copy(letterSpacing = 0.sp, lineHeight = if (style.lineHeight.value >= roomy.value) style.lineHeight else roomy)
        }
        "ja", "ko" -> base.mapStyles { it.copy(letterSpacing = 0.sp) }
        else -> base
    }
}

private const val INDIC_LINE_HEIGHT = 1.4f

private fun Typography.mapStyles(change: (TextStyle) -> TextStyle) = copy(
    displayLarge = change(displayLarge),
    displayMedium = change(displayMedium),
    displaySmall = change(displaySmall),
    titleLarge = change(titleLarge),
    titleMedium = change(titleMedium),
    titleSmall = change(titleSmall),
    labelLarge = change(labelLarge),
    labelMedium = change(labelMedium),
    labelSmall = change(labelSmall),
    bodyLarge = change(bodyLarge),
    bodyMedium = change(bodyMedium),
    bodySmall = change(bodySmall),
    bodyExtraSmall = change(bodyExtraSmall),
)
