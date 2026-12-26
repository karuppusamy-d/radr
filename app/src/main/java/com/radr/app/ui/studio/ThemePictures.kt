package com.radr.app.ui.studio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.radr.app.data.settings.ThemeStudioReducer
import com.radr.app.data.settings.ThemeStudioState
import com.radr.app.data.settings.ThemeTarget
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.SectionHeading
import com.radr.core.hud.HudPicture
import com.radr.core.hud.HudPictureDetail
import com.radr.core.hud.SampleRide
import com.radr.core.hud.drawHudPicture
import com.radr.core.protocol.ThemeTokens
import com.radr.core.protocol.WatchHudStyle

const val THEME_COLUMNS = 3

// The large picture above the themes and the colour rows. It is drawn afresh each time, so it follows a slider without delay.
@Composable
fun ThemeSample(target: ThemeTarget, tokens: ThemeTokens, hudStyle: WatchHudStyle, tag: String?, modifier: Modifier = Modifier) {
    val text = rememberTextMeasurer()
    val scheme = MaterialTheme.colorScheme
    // Large text needs the room more than the picture does.
    val height = (200f / LocalDensity.current.fontScale).coerceIn(140f, 200f).dp
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(MaterialTheme.shapes.medium)
            .background(scheme.surfaceContainerLowest)
            .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.medium)
            .semantics { contentDescription = "${target.label} preview of ${tokens.label}: a right turn onto ${SampleRide.ROAD_NAME}" },
        contentAlignment = Alignment.Center,
    ) {
        when (target) {
            ThemeTarget.PHONE -> Canvas(Modifier.fillMaxSize()) { drawPhoneMap(tokens, text, LargePhoneMapView) }
            // Wear OS watches that run Radr are round, and the watch does not tell the phone its shape.
            ThemeTarget.WATCH -> Canvas(Modifier.size(height - 8.dp).clip(CircleShape)) { drawHudPicture(tokens, hudStyle, isRound = true, HudPictureDetail.FULL, text) }
        }
        if (tag != null) {
            Text(
                tag,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier.align(Alignment.TopStart).padding(10.dp).background(Color.Black.copy(alpha = 0.72f), CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

// selected is the theme being looked at, inUse the one the device shows. They differ only in Theme Studio, where a tap just previews.
@Composable
fun ThemeTile(target: ThemeTarget, theme: ThemeTokens, hudStyle: WatchHudStyle, selected: Boolean, inUse: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val shape = if (target == ThemeTarget.WATCH) CircleShape else MaterialTheme.shapes.extraSmall
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { if (inUse) stateDescription = "In use" }
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            val frame = Modifier
                .fillMaxWidth()
                .aspectRatio(if (target == ThemeTarget.WATCH) 1f else PHONE_TILE_RATIO)
                .border(if (selected) 3.dp else 1.dp, if (selected) scheme.primary else scheme.outlineVariant, shape)
                .padding(if (selected) 5.dp else 1.dp)
            when (target) {
                ThemeTarget.PHONE -> PhoneMapPicture(theme, frame.clip(shape))
                ThemeTarget.WATCH -> HudPicture(theme, hudStyle, isRound = true, HudPictureDetail.SMALL, frame)
            }
            if (inUse) {
                Icon(
                    RadrIcons.Check,
                    contentDescription = null,
                    tint = scheme.onPrimary,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).size(22.dp).background(scheme.primary, CircleShape).padding(4.dp),
                )
            }
        }
        Text(
            theme.label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun ThemeGrid(
    target: ThemeTarget,
    studio: ThemeStudioState,
    hudStyle: WatchHudStyle,
    selectedKey: String?,
    inUseKey: String?,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val own = studio.customThemes
    val builtIn = studio.themesFor(target).filterNot { it in own }
    // Opens with the chosen theme in view. My themes start after the built-in ones and their own heading.
    val start = remember(target) {
        val i = builtIn.indexOfFirst { it.id == selectedKey }
        val mine = own.indexOfFirst { it.id == selectedKey }
        if (mine >= 0) builtIn.size + 1 + mine else i
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(THEME_COLUMNS),
        state = rememberLazyGridState(initialFirstVisibleItemIndex = (start - THEME_COLUMNS).coerceAtLeast(0)),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.selectableGroup().semantics { contentDescription = "${target.label} themes" },
    ) {
        items(builtIn, key = { it.id }) { theme ->
            ThemeTile(target, theme, hudStyle, theme.id == selectedKey, theme.id == inUseKey, { onPick(theme.id) })
        }
        if (own.isNotEmpty()) {
            item(key = "my-themes", span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionHeading("My themes", Modifier.weight(1f))
                    Text(
                        "${own.size} of ${ThemeStudioReducer.MAX_CUSTOM_THEMES}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(own, key = { it.id }) { theme ->
                ThemeTile(target, theme, hudStyle, theme.id == selectedKey, theme.id == inUseKey, { onPick(theme.id) })
            }
        }
    }
}

private const val PHONE_TILE_RATIO = 1.38f

// Two buttons side by side have to keep their words whole when the text is large, so they give up their icon and most of their side padding.
@Composable
internal fun ButtonLabel(text: String, icon: ImageVector? = null) {
    if (icon != null && LocalDensity.current.fontScale <= 1.15f) Icon(icon, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
    Text(text, textAlign = TextAlign.Center)
}

internal val PAIRED_BUTTON_PADDING = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
