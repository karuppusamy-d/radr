package net.techbuz.ridehud.core.hud

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

// The largest size at which all of the text is visible and no word is broken in two. Compose's own sizing accepts broken words.
data class WholeWordSize(private val largest: TextUnit, private val smallestShare: Float = 0.5f) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        val smallest = largest.value * smallestShare
        var size = largest.value
        while (size > smallest) {
            val layout = performLayout(constraints, text, size.sp)
            if (!layout.hasVisualOverflow && layout.brokenWord() == null) return size.sp
            size -= STEP
        }
        return smallest.sp
    }
}

private const val STEP = 0.5f

// Where a line ends in the middle of a word, if it does. Japanese, Chinese and Korean may break between any two characters.
fun TextLayoutResult.brokenWord(): Int? {
    val text = layoutInput.text.text
    return (0 until lineCount - 1).map { getLineEnd(it) }
        .firstOrNull { it in 1 until text.length && text[it - 1].joinsWord() && text[it].joinsWord() }
}

private fun Char.joinsWord(): Boolean = when (Character.UnicodeScript.of(code)) {
    Character.UnicodeScript.LATIN, Character.UnicodeScript.TAMIL, Character.UnicodeScript.DEVANAGARI, Character.UnicodeScript.INHERITED -> true
    else -> false
}
