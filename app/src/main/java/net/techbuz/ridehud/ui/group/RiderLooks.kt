package net.techbuz.ridehud.ui.group

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.data.settings.BatterySaverLayout
import net.techbuz.ridehud.data.settings.PositionRate
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.map.RiderPin
import net.techbuz.ridehud.map.RiderPinBitmaps
import net.techbuz.ridehud.map.RiderPinStyle
import net.techbuz.ridehud.ui.components.ChoiceGroup
import net.techbuz.ridehud.ui.i18n.labelRes
import net.techbuz.ridehud.ui.i18n.shortLabelRes
import kotlin.math.atan2

// The two choices about the others on the map, for the settings and for the page of the ride.

@Composable
internal fun ChoiceTitle(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)

@Composable
internal fun RiderLookChoice(chosen: RiderLook, onChoose: (RiderLook) -> Unit) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RiderLook.entries.chunked(LOOKS_PER_ROW).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { look -> LookTile(look, look == chosen, Modifier.weight(1f)) { onChoose(look) } }
                repeat(LOOKS_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    ChoiceNote(stringResource(R.string.settings_rider_look_note, stringResource(BatterySaverLayout.TURN_ONLY.shortLabelRes())))
}

@Composable
internal fun PositionRateChoice(chosen: PositionRate, onChoose: (PositionRate) -> Unit) {
    ChoiceTitle(stringResource(R.string.settings_position_rate_title))
    ChoiceGroup(PositionRate.entries, chosen, onChoose, label = { stringResource(it.labelRes()) })
    ChoiceNote(stringResource(R.string.settings_position_rate_note))
}

@Composable
private fun ChoiceNote(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

private const val LOOKS_PER_ROW = 3

@Composable
private fun LookTile(look: RiderLook, isChosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .clip(shape)
            .background(if (isChosen) scheme.primaryContainer else scheme.surfaceContainerHighest)
            .border(if (isChosen) 2.dp else 1.dp, if (isChosen) scheme.primary else scheme.outlineVariant, shape)
            .selectable(isChosen, role = Role.RadioButton, onClick = onClick)
            .padding(6.dp),
    ) {
        Spacer(Modifier.fillMaxWidth().height(84.dp).clip(MaterialTheme.shapes.small).background(Color(0xFF161B22)).clipToBounds().drawWithCache { sample(look) })
        Text(
            stringResource(look.labelRes()), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
            color = if (isChosen) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
        )
    }
}

// Two riders on a piece of route, drawn with the images of the map. Letters that are names of nobody.
private fun CacheDrawScope.sample(look: RiderLook): DrawResult {
    val (from, to) = Offset(size.width * 0.3f, size.height * 1.1f) to Offset(size.width * 0.6f, -size.height * 0.1f)
    val style = RiderPinStyle(look)
    val heading = Math.toDegrees(atan2((to.x - from.x).toDouble(), (from.y - to.y).toDouble()))
    // A pin stands above its place, so its two places are lower.
    val shares = if (look == RiderLook.PIN) listOf(0.1f, 0.5f) else listOf(0.28f, 0.68f)
    val tip = if (look == RiderLook.DIRECTION) RiderPinBitmaps.drawHeading(style, density).asImageBitmap() else null
    val images = listOf("J", "M").mapIndexed { rider, mark -> RiderPinBitmaps.draw(RiderPin(rider, GeoPoint(0.0, 0.0), mark), style, ThemeCatalog.DEFAULT_PHONE_DARK, density).asImageBitmap() }
    val anchor = RiderPinBitmaps.placeDp(look) * density
    return onDrawBehind {
        drawLine(Color(0xFF5BB4F5), from, to, strokeWidth = 7.dp.toPx(), cap = StrokeCap.Round)
        for ((image, share) in images.zip(shares)) {
            val at = from + (to - from) * share
            if (tip != null) rotate(heading.toFloat(), at) { drawImage(tip, Offset(at.x - tip.width / 2f, at.y - tip.height / 2f)) }
            drawImage(image, Offset(at.x - anchor, at.y + anchor - image.height))
        }
    }
}
