package net.techbuz.ridehud.presentation

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.em
import androidx.wear.compose.material3.LocalContentColor
import androidx.wear.compose.material3.LocalTextStyle
import net.techbuz.ridehud.core.hud.WholeWordSize

// A watch face cannot scroll or grow, so words too long for it get smaller instead of losing their end.
@Composable
fun GlanceText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign = TextAlign.Center,
    maxLines: Int = 1,
    lineHeight: Float = FACE_LINE_HEIGHT,
) {
    val ink = color.takeOrElse { style.color.takeOrElse { LocalContentColor.current } }
    BasicText(
        text = text,
        modifier = modifier,
        // The line height is relative because the size changes.
        style = style.merge(TextStyle(color = ink, fontWeight = fontWeight, textAlign = textAlign, lineHeight = lineHeight.em)),
        overflow = TextOverflow.Ellipsis,
        softWrap = maxLines > 1,
        maxLines = maxLines,
        autoSize = WholeWordSize(style.fontSize),
    )
}

// List rows grow with their text. Only a word longer than its row gets smaller.
@Composable
fun RowText(text: String, textAlign: TextAlign = TextAlign.Start) {
    val style = LocalTextStyle.current
    // The theme gives Tamil and Hindi taller lines, which a list has the room for and a face has not.
    val lineHeight = if (style.lineHeight.isSp && style.fontSize.isSp) style.lineHeight.value / style.fontSize.value else FACE_LINE_HEIGHT
    GlanceText(text, textAlign = textAlign, maxLines = Int.MAX_VALUE, lineHeight = lineHeight)
}

private const val FACE_LINE_HEIGHT = 1.25f
