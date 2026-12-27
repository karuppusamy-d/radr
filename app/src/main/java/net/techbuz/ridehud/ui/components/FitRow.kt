package net.techbuz.ridehud.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Narrower than Material's own, so that more languages fit side by side.
val FitButtonPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

// Equal widths side by side while every label fits on one line, otherwise one below the other, so no language has to cut or squeeze a label.
@Composable
fun FitRow(
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    // A row reads "Not now, Turn on", but a stack has its main action on top.
    mainActionLast: Boolean = false,
    // Keeps its own width: at the end of the row, or beside the last item of the stack.
    trailing: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Layout(contents = listOf(content, trailing), modifier = modifier) { (items, extras), constraints ->
        val gap = spacing.roundToPx()
        // A full touch target for every item, so a stack has no hidden padding that makes its gaps uneven.
        val target = 48.dp.roundToPx()
        val extra = extras.firstOrNull()?.measure(Constraints(maxWidth = constraints.maxWidth))
        val extraWidth = extra?.let { it.width + gap } ?: 0
        val widest = items.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0
        val gaps = gap * (items.size - 1).coerceAtLeast(0)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else widest * items.size + gaps + extraWidth
        val slot = (width - extraWidth - gaps) / items.size.coerceAtLeast(1)
        if (widest <= slot) {
            val placed = items.map { it.measure(Constraints(minWidth = slot, maxWidth = slot, minHeight = target)) }
            val height = maxOf(placed.maxOfOrNull { it.height } ?: 0, extra?.height ?: 0)
            layout(width, height) {
                placed.forEachIndexed { i, item -> item.placeRelative(i * (slot + gap), (height - item.height) / 2) }
                extra?.placeRelative(width - extra.width, (height - extra.height) / 2)
            }
        } else {
            val ordered: List<Measurable> = if (mainActionLast) items.reversed() else items
            val placed = ordered.mapIndexed { i, item ->
                val own = if (i == ordered.lastIndex) width - extraWidth else width
                item.measure(Constraints(minWidth = own, maxWidth = own, minHeight = target))
            }
            val lastRow = maxOf(placed.last().height, extra?.height ?: 0)
            val height = placed.dropLast(1).sumOf { it.height } + lastRow + gaps
            layout(width, height) {
                var y = 0
                placed.dropLast(1).forEach { item ->
                    item.placeRelative(0, y)
                    y += item.height + gap
                }
                placed.last().placeRelative(0, y + (lastRow - placed.last().height) / 2)
                extra?.placeRelative(width - extra.width, y + (lastRow - extra.height) / 2)
            }
        }
    }
}

// Tiles of one size in as many columns as their longest word allows, three at most.
@Composable
fun TileGrid(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { tiles, constraints ->
        val gap = 8.dp.roundToPx()
        val longestWord = tiles.maxOfOrNull { it.minIntrinsicWidth(Constraints.Infinity) } ?: 0
        val columns = (3 downTo 1).firstOrNull { (constraints.maxWidth - gap * (it - 1)) / it >= longestWord } ?: 1
        val width = (constraints.maxWidth - gap * (columns - 1)) / columns
        val tallest = tiles.maxOfOrNull { it.maxIntrinsicHeight(width) } ?: 0
        // Not a fixed height: a label that wraps once more than predicted makes its row taller instead of losing a line.
        val rows = tiles.map { it.measure(Constraints(minWidth = width, maxWidth = width, minHeight = tallest)) }.chunked(columns)
        val heights = rows.map { row -> row.maxOf { it.height } }
        layout(constraints.maxWidth, heights.sum() + gap * (rows.size - 1).coerceAtLeast(0)) {
            var y = 0
            rows.forEachIndexed { i, row ->
                row.forEachIndexed { column, tile -> tile.placeRelative(column * (width + gap), y) }
                y += heights[i] + gap
            }
        }
    }
}

// One choice out of a few. Border and fill both mark the chosen one, so it does not depend on seeing colour.
@Composable
fun <T> ChoiceGroup(
    options: List<T>,
    selected: T?,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ((T) -> ImageVector)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    FitRow(
        spacing = 4.dp,
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(scheme.surfaceContainerHighest)
            .padding(4.dp)
            .selectableGroup(),
    ) {
        options.forEach { option ->
            val chosen = option == selected
            Surface(
                selected = chosen,
                onClick = { onSelect(option) },
                enabled = enabled,
                shape = MaterialTheme.shapes.extraSmall,
                color = if (chosen) scheme.primaryContainer else Color.Transparent,
                contentColor = if (chosen) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                border = if (chosen) BorderStroke(2.dp, scheme.primary) else null,
                modifier = Modifier.semantics { role = Role.RadioButton },
            ) {
                Row(
                    modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (icon != null) Icon(icon(option), contentDescription = null, modifier = Modifier.size(20.dp))
                    // The same weight either way: a bolder choice is wider and could turn the row into a stack on tap.
                    Text(label(option), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
