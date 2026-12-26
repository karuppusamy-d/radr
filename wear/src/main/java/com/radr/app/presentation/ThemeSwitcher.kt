package com.radr.app.presentation

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.RadioButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.radr.app.R
import com.radr.app.presentation.radar.HudTone
import com.radr.app.presentation.radar.StatusPill
import com.radr.app.sidecar.WatchHudUiState
import com.radr.core.hud.Black
import com.radr.core.hud.HudPicture
import com.radr.core.hud.HudPictureDetail
import com.radr.core.hud.HudSampleLabels
import com.radr.core.hud.SampleRide
import com.radr.core.hud.White
import com.radr.core.hud.tokenColor
import com.radr.core.protocol.ThemeTokens
import com.radr.core.protocol.UnitSystem
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

// The parts of the face that stay clear above and below the picture for its name and the button.
private val FACE_TOP = 49.dp
private val FACE_ROOM = 102.dp
private val FACE_GAP = 18.dp
private const val NOTICE_MS = 2_000L
private const val SAMPLE_ETA_HOUR = 18
private const val SAMPLE_ETA_MINUTE = 24
// Derived from SampleRide because SampleRide does not expose DISTANCE_METERS yet.
private val SAMPLE_DISTANCE_METERS = (-SampleRide.RIDER_Y).toInt()

// Longer words are cut off on the smallest watch with large text.
internal enum class ThemeButton(@StringRes val labelRes: Int, val enabled: Boolean) {
    USE(R.string.theme_button_use, true),
    CURRENT(R.string.theme_button_current, false),
    SENDING(R.string.theme_button_sending, false),
    OFFLINE(R.string.theme_button_offline, false),
    RETRY(R.string.theme_button_retry, true),
}

internal fun themeButton(isCurrent: Boolean, sending: Boolean, phoneReachable: Boolean, unanswered: Boolean): ThemeButton = when {
    sending -> ThemeButton.SENDING
    isCurrent -> ThemeButton.CURRENT
    !phoneReachable -> ThemeButton.OFFLINE
    unanswered -> ThemeButton.RETRY
    else -> ThemeButton.USE
}

// Colours edited on an older phone app have no saved name, and still have to be where the switcher opens.
internal fun switcherThemes(state: WatchHudUiState): List<ThemeTokens> =
    if (state.themeChoices.any { it.id == state.themeKey }) state.themeChoices else listOf(state.themeTokens) + state.themeChoices

// Works like choosing a watch face: swipe or turn the crown to look, tap to use. The phone owns the theme, so nothing changes until it answers.
@Composable
internal fun ThemeSwitcherScreen(
    state: WatchHudUiState,
    isRound: Boolean,
    listOpen: Boolean,
    onListOpen: (Boolean) -> Unit,
    onUse: (ThemeTokens) -> Deferred<Boolean>,
    onDone: () -> Unit,
) {
    val themes = switcherThemes(state)
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var unanswered by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf(false) }
    val pager = rememberPagerState(initialPage = themes.indexOfFirst { it.id == state.themeKey }.coerceAtLeast(0)) { themes.size }
    val shown = themes[pager.currentPage.coerceIn(themes.indices)]
    val sampleLabels = rememberHudSampleLabels(state.unitSystem)

    LaunchedEffect(notice) {
        if (notice) delay(NOTICE_MS)
        notice = false
    }

    fun use(theme: ThemeTokens) {
        if (sending) return
        if (theme.id == state.themeKey) return onDone()
        if (!state.isPhoneReachable) return
        sending = true
        unanswered = null
        scope.launch {
            val answered = onUse(theme).await()
            sending = false
            if (answered) {
                onDone()
            } else {
                unanswered = theme.id
                notice = true
            }
        }
    }

    if (listOpen) {
        ThemeList(themes, state, isRound) { index ->
            unanswered = null
            onListOpen(false)
            scope.launch { pager.scrollToPage(index) }
        }
        return
    }

    val button = themeButton(shown.id == state.themeKey, sending, state.isPhoneReachable, unanswered == shown.id)
    ScreenScaffold(timeText = {}) { _ ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val face = min(maxWidth, maxHeight) - FACE_ROOM
            HorizontalPager(
                state = pager,
                contentPadding = PaddingValues(horizontal = (maxWidth - face - FACE_GAP) / 2),
                beyondViewportPageCount = 1,
                userScrollEnabled = !sending,
                key = { themes[it].id },
                rotaryScrollableBehavior = RotaryScrollableDefaults.snapBehavior(pager),
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val theme = themes[page]
                val centred = page == pager.currentPage
                val shape = if (isRound) CircleShape else RoundedCornerShape(percent = 17)
                val label = when {
                    page < pager.currentPage -> stringResource(R.string.theme_cd_previous, theme.label)
                    page > pager.currentPage -> stringResource(R.string.theme_cd_next, theme.label)
                    theme.id == state.themeKey -> stringResource(R.string.theme_cd_current, theme.label)
                    else -> stringResource(R.string.theme_cd_use, theme.label)
                }
                fun tap() {
                    if (centred) use(theme) else scope.launch { pager.animateScrollToPage(page) }
                }
                Box(Modifier.fillMaxSize().padding(top = FACE_TOP), contentAlignment = Alignment.TopCenter) {
                    HudPicture(
                        theme,
                        state.hudStyle,
                        isRound,
                        HudPictureDetail.FULL,
                        Modifier
                            .size(face)
                            .alpha(if (centred) 1f else 0.5f)
                            .border(2.dp, if (centred) tokenColor(theme.hudAccent) else Color.Transparent, shape)
                            .padding(3.dp)
                            .clip(shape)
                            .clickable(enabled = !sending) { tap() }
                            .clearAndSetSemantics {
                                contentDescription = label
                                role = Role.Button
                                onClick {
                                    tap()
                                    true
                                }
                            },
                        labels = sampleLabels,
                    )
                }
            }
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .height(FACE_TOP)
                    .widthIn(min = 48.dp, max = maxWidth * 0.72f)
                    .clip(MaterialTheme.shapes.medium)
                    .clickable(enabled = !sending, onClickLabel = stringResource(R.string.theme_action_show_all)) { onListOpen(true) }
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                Text(
                    stringResource(R.string.theme_page_count, pager.currentPage + 1, themes.size),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        shown.label,
                        color = White,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    DownArrow(Modifier.padding(start = 4.dp).size(10.dp))
                }
            }
            val accent = tokenColor(shown.hudAccent)
            EdgeButton(
                onClick = { use(shown) },
                enabled = button.enabled,
                buttonSize = EdgeButtonSize.ExtraSmall,
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = if (accent.luminance() > 0.2f) Black else White),
                modifier = Modifier.align(Alignment.BottomCenter).semantics { liveRegion = LiveRegionMode.Polite },
            ) { Text(stringResource(button.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            if (notice) StatusPill(stringResource(R.string.theme_phone_no_reply), HudTone.WARN, modifier = Modifier.align(Alignment.Center))
        }
    }
}

@Composable
private fun DownArrow(modifier: Modifier) {
    Canvas(modifier) {
        val stroke = size.width * 0.18f
        val y = size.height * 0.35f
        val tip = Offset(center.x, size.height * 0.75f)
        listOf(size.width * 0.1f, size.width * 0.9f).forEach { x ->
            drawLine(White, Offset(x, y), tip, stroke, StrokeCap.Round)
        }
    }
}

@Composable
private fun ThemeList(themes: List<ThemeTokens>, state: WatchHudUiState, isRound: Boolean, onPick: (Int) -> Unit) {
    val current = themes.indexOfFirst { it.id == state.themeKey }
    // The heading is item 0.
    val listState = rememberTransformingLazyColumnState(initialAnchorItemIndex = current + 1)
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = listState, timeText = {}) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(modifier = Modifier.transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.theme_list_title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            items(themes, key = { it.id }) { theme ->
                RadioButton(
                    selected = theme.id == state.themeKey,
                    onSelect = { onPick(themes.indexOf(theme)) },
                    icon = { ThemeIcon(theme, state, isRound) },
                    label = { Text(theme.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier.transformedHeight(this, spec).fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
internal fun ThemeIcon(theme: ThemeTokens, state: WatchHudUiState, isRound: Boolean) {
    val sampleLabels = rememberHudSampleLabels(state.unitSystem)
    HudPicture(theme, state.hudStyle, isRound, HudPictureDetail.SMALL, Modifier.size(32.dp), labels = sampleLabels)
}

@Composable
internal fun rememberHudSampleLabels(unitSystem: UnitSystem): HudSampleLabels {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val north = stringResource(R.string.hud_north)
    val is24Hour = DateFormat.is24HourFormat(context)
    return remember(north, unitSystem, configuration, is24Hour) {
        val sampleEtaEpochSeconds = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, SAMPLE_ETA_HOUR)
            set(Calendar.MINUTE, SAMPLE_ETA_MINUTE)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis / 1_000L
        HudSampleLabels(
            north = north,
            distance = HudFormatters.distance(context, SAMPLE_DISTANCE_METERS, unitSystem),
            roadName = SampleRide.ROAD_NAME,
            telemetry = HudFormatters.telemetry(context, SampleRide.SPEED_KMH, unitSystem, sampleEtaEpochSeconds),
        )
    }
}
