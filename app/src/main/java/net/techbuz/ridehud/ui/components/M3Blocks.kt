package net.techbuz.ridehud.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import net.techbuz.ridehud.ui.theme.LocalRideHudColors
import net.techbuz.ridehud.core.hud.WholeWordSize

val ScreenPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)

@Composable
fun SectionHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp),
    )
}

// One tonal surface per group with hairline dividers, instead of nested cards (prototype rule).
@Composable
fun SurfaceGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(content = content)
    }
}

@Composable
fun GroupDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
}

@Composable
fun RideHudListItem(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leadingIcon: ImageVector? = null,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    val clickModifier = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(clickModifier)
            .heightIn(min = 56.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            leading != null -> leading()
            leadingIcon != null -> LeadingIcon(leadingIcon)
        }
        TextWithTrailing(trailing, Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (trailing == null && onClick != null) {
            Icon(RideHudIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

// The controls sit beside the text, and move below it when they would leave too little room to read.
@Composable
fun TextWithTrailing(trailing: (@Composable RowScope.() -> Unit)?, modifier: Modifier = Modifier, text: @Composable ColumnScope.() -> Unit) {
    if (trailing == null) {
        Column(modifier, TextGap, content = text)
        return
    }
    Layout(
        modifier = modifier,
        content = {
            Column(verticalArrangement = TextGap, content = text)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), content = trailing)
        },
    ) { (words, controls), constraints ->
        val gap = 12.dp.roundToPx()
        val controlsWidth = controls.maxIntrinsicWidth(Constraints.Infinity)
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth else words.maxIntrinsicWidth(Constraints.Infinity) + gap + controlsWidth
        val beside = room - controlsWidth - gap
        val fits = controlsWidth == 0 || (beside >= words.minIntrinsicWidth(Constraints.Infinity) && controlsWidth <= room * MAX_TRAILING_SHARE)
        val wordsPlaced = words.measure(Constraints.fixedWidth(if (!fits || controlsWidth == 0) room else beside))
        val controlsPlaced = controls.measure(Constraints(maxWidth = room))
        val height = if (fits) maxOf(wordsPlaced.height, controlsPlaced.height) else wordsPlaced.height + gap / 2 + controlsPlaced.height
        layout(room, height) {
            wordsPlaced.placeRelative(0, if (fits) (height - wordsPlaced.height) / 2 else 0)
            controlsPlaced.placeRelative(if (fits) room - controlsPlaced.width else 0, if (fits) (height - controlsPlaced.height) / 2 else height - controlsPlaced.height)
        }
    }
}

private const val MAX_TRAILING_SHARE = 0.55f
private val TextGap = Arrangement.spacedBy(2.dp)

// Scrolls, because a dialog on a short phone or with large text cuts what does not fit.
@Composable
fun DialogText(text: String) = Column(Modifier.verticalScroll(rememberScrollState())) { Text(text) }

// Centred, so a label that needs a second line still looks like a button.
@Composable
fun ButtonLabel(text: String, icon: ImageVector? = null) {
    if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
    Text(text, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
}

// For values read at a glance in a fixed space: shrinks to stay on one line instead of losing its end.
@Composable
fun GlanceText(
    text: String,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight = FontWeight.Bold,
    textAlign: TextAlign? = null,
) {
    Text(
        text = text,
        color = color,
        fontWeight = fontWeight,
        textAlign = textAlign,
        maxLines = 1,
        softWrap = false,
        // Relative to the text, because it changes size.
        lineHeight = 1.3.em,
        autoSize = WholeWordSize(fontSize),
        modifier = modifier,
    )
}

@Composable
fun LeadingIcon(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.primary) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(MaterialTheme.shapes.extraSmall)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
    }
}

enum class SyncTone { OK, QUEUED, GUEST }

@Composable
fun SyncBadge(text: String, tone: SyncTone, modifier: Modifier = Modifier) {
    val (bg, fg) = when (tone) {
        SyncTone.OK -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        SyncTone.QUEUED -> LocalRideHudColors.current.warnContainer to LocalRideHudColors.current.warn
        SyncTone.GUEST -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = text,
        color = fg,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 16.sp,
        textAlign = TextAlign.Center,
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = 9.dp, vertical = 3.dp),
    )
}

@Composable
fun AvatarBadge(initials: String?, modifier: Modifier = Modifier, size: Int = 34, dotColor: Color? = null) {
    val signedIn = initials != null
    Box(modifier = modifier.size(size.dp)) {
        Box(
            modifier = Modifier
                .size(size.dp)
                .clip(CircleShape)
                .background(if (signedIn) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials ?: "?",
                color = if (signedIn) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = (size * 0.36f).sp,
                fontWeight = FontWeight.Bold,
            )
        }
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(11.dp)
                    .clip(CircleShape)
                    .background(dotColor)
                    .border(2.dp, MaterialTheme.colorScheme.surfaceContainer, CircleShape),
            )
        }
    }
}

@Composable
fun SwatchDot(color: Color, size: Int = 10, selected: Boolean = false, onClick: (() -> Unit)? = null, contentDescription: String? = null) {
    val clickModifier = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier
    val semanticsModifier = if (contentDescription != null) {
        Modifier.semantics {
            this.contentDescription = contentDescription
            this.selected = selected
        }
    } else {
        Modifier
    }
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(color)
            .border(if (selected) 3.dp else 1.5.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
            .then(clickModifier)
            .then(semanticsModifier),
    )
}

@Composable
fun SheetHandle(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(width = 34.dp, height = 4.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.outlineVariant),
    )
}

@Composable
fun StatRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(1f, fill = false))
    }
}
