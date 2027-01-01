package net.techbuz.ridehud.ui.ride

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.util.Locale
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.RideSharing
import net.techbuz.ridehud.data.settings.BatterySaverDelay
import net.techbuz.ridehud.data.settings.BatterySaverLayout
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.map.RideHudMapLayers
import net.techbuz.ridehud.map.RiderMarker
import net.techbuz.ridehud.map.RiderPin
import net.techbuz.ridehud.map.RiderPinBitmaps
import net.techbuz.ridehud.map.RiderPinStyle
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.ButtonLabel
import net.techbuz.ridehud.ui.components.ChoiceGroup
import net.techbuz.ridehud.ui.components.FitButtonPadding
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.GlanceText
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.TileGrid
import net.techbuz.ridehud.ui.group.GroupLine
import net.techbuz.ridehud.ui.group.SharingSign
import net.techbuz.ridehud.ui.group.text
import net.techbuz.ridehud.ui.i18n.shortLabelRes
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SidecarColors
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.arrivesAtStop
import net.techbuz.ridehud.core.protocol.withSide
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin

// Plain mutable holder avoids recomposing the entire ride screen on every touch-move event.
internal class IdleTouchClock(var lastTouchElapsedMs: Long = android.os.SystemClock.elapsedRealtime()) {
    fun markTouched() {
        lastTouchElapsedMs = android.os.SystemClock.elapsedRealtime()
    }
}

private data class SaverColors(
    val primaryText: Color,
    val secondaryText: Color,
    val accent: Color,
    val labelText: Color,
    val divider: Color,
    val unlockBorder: Color,
    val hintText: Color,
    val creditText: Color,
    val progressTrack: Color,
    val unchosenBranch: Color,
)

private fun saverColors(tone: BatterySaverTone, accentHex: String): SaverColors {
    val brightAccent = Color(SidecarColors.toArgb(SidecarColors.normalize(accentHex, "#39FF14")))
    val dimAccent = Color(SidecarColors.toArgb(BatterySaverPolicy.scaleHex(accentHex, 0.56f)))
    return when (tone) {
        BatterySaverTone.DIMMED -> SaverColors(
            primaryText = Color(0xFF8C9891),
            secondaryText = Color(0xFF67726C),
            accent = dimAccent,
            labelText = Color(0xFF4A534E),
            divider = Color(0xFF161B18),
            unlockBorder = Color(0xFF353F39),
            hintText = Color(0xFF3D4641),
            creditText = Color(0xFF56605A),
            progressTrack = Color(0xFF161B18),
            unchosenBranch = Color(0xFF2E3632),
        )
        BatterySaverTone.BRIGHT_TURN -> SaverColors(
            primaryText = Color.White,
            secondaryText = Color(0xFFDCE7DF),
            accent = brightAccent,
            labelText = Color(0xFF8B9890),
            divider = Color(0xFF26312A),
            unlockBorder = Color(0xFF6F7E75),
            hintText = Color(0xFF69776F),
            creditText = Color(0xFF8C9791),
            progressTrack = Color(0xFF1B241E),
            unchosenBranch = Color(0xFF4D5953),
        )
        BatterySaverTone.ALERT_REROUTING -> SaverColors(
            primaryText = Color(0xFFFF6B4A),
            secondaryText = Color(0xFFFFB3A1),
            accent = Color(0xFFFF6B4A),
            labelText = Color(0xFF7E858C),
            divider = Color(0xFF381B15),
            unlockBorder = Color(0xFF7A4B42),
            hintText = Color(0xFF70554F),
            creditText = Color(0xFF7E858C),
            progressTrack = Color(0xFF2A1510),
            unchosenBranch = Color(0xFF5E4640),
        )
        BatterySaverTone.WARN_GPS_LOST -> SaverColors(
            primaryText = Color(0xFFFFB77C),
            secondaryText = Color(0xFFE2CAA9),
            accent = Color(0xFFFFB77C),
            labelText = Color(0xFF80868B),
            divider = Color(0xFF382716),
            unlockBorder = Color(0xFF7A5D3E),
            hintText = Color(0xFF70604E),
            creditText = Color(0xFF80868B),
            progressTrack = Color(0xFF291D10),
            unchosenBranch = Color(0xFF5B4935),
        )
    }
}

internal data class SaverCopy(
    val headline: String,
    val compactHeadline: Boolean,
    val instruction: String,
    val shortAction: String,
    val streetLine: String,
    val speedValue: String,
    val speedNumber: String,
    val speedUnit: String,
    val remainingValue: String,
    val remainingLabel: String,
    val etaValue: String,
    val tapHint: String,
)

// File-local mapper avoids symbol collisions with SettingsLabels in the shared i18n package.
@StringRes
private fun BatterySaverDelay.localLabelRes(): Int = when (this) {
    BatterySaverDelay.OFF -> R.string.ride_saver_delay_off
    BatterySaverDelay.SECONDS_15 -> R.string.ride_saver_delay_15s
    BatterySaverDelay.SECONDS_30 -> R.string.ride_saver_delay_30s
    BatterySaverDelay.SECONDS_60 -> R.string.ride_saver_delay_60s
}

internal fun buildSaverCopy(
    context: Context,
    tick: NavTickPayload?,
    settings: RideHudSettings,
    hiddenDestination: String?,
    locked: Boolean,
): SaverCopy {
    val units = settings.unitSystem
    val rawSpeed = tick?.takeIf { it.state != SessionState.GPS_UNAVAILABLE }?.speedKmh
    val speedParts = RideHudFormat.speedParts(context, rawSpeed ?: 0, units)
    val speedUnit = speedParts.unit
    val state = tick?.state
    val headline = when (state) {
        null -> context.getString(R.string.ride_state_starting)
        SessionState.GPS_UNAVAILABLE -> context.getString(R.string.ride_state_gps_lost)
        SessionState.OFF_ROUTE -> context.getString(R.string.ride_state_off_route)
        SessionState.REROUTING -> context.getString(R.string.ride_state_rerouting)
        SessionState.ARRIVED -> context.getString(R.string.ride_state_arrived)
        else -> RideHudFormat.distance(context, tick.distanceToManeuverMeters, units)
    }
    val compactHeadline = state == null || state == SessionState.GPS_UNAVAILABLE ||
        state == SessionState.OFF_ROUTE || state == SessionState.REROUTING
    val safeRoad = tick?.let {
        if (hiddenDestination != null) RideHudFormat.publicRoadName(it.maneuverType, it.roadName, hiddenDestination) else it.roadName
    }
    val shortAction = when (state) {
        SessionState.OFF_ROUTE, SessionState.REROUTING -> context.getString(R.string.ride_state_off_route)
        SessionState.GPS_UNAVAILABLE -> context.getString(R.string.ride_saver_short_no_gps)
        null -> context.getString(R.string.ride_saver_short_starting)
        else -> if (tick.arrivesAtStop) context.getString(R.string.ride_arrive_at_stop) else RideHudFormat.maneuver(context, tick.maneuverType, tick.maneuverModifier)
    }
    val instruction = when {
        tick == null -> context.getString(R.string.ride_waiting_for_fix)
        state == SessionState.REROUTING -> context.getString(R.string.ride_saver_rerouting_detail)
        state == SessionState.OFF_ROUTE -> context.getString(R.string.ride_saver_off_route_detail)
        safeRoad == null && tick.arrivesAtStop -> context.getString(R.string.ride_arrive_at_stop)
        else -> RideHudFormat.instruction(context, tick.maneuverType, tick.maneuverModifier, safeRoad)
    }
    val streetLine = safeRoad?.takeIf { it.isNotBlank() } ?: instruction
    val speedNumber = if (rawSpeed != null) speedParts.value else context.getString(R.string.ride_value_placeholder)
    val speedValue = if (rawSpeed != null) RideHudFormat.speed(context, rawSpeed, units) else context.getString(R.string.ride_saver_speed_placeholder, speedUnit)
    val remainingValue = if (state == SessionState.REROUTING || state == SessionState.OFF_ROUTE) {
        context.getString(R.string.ride_value_placeholder)
    } else {
        RideHudFormat.distance(context, tick?.remainingDistanceMeters, units)
    }
    val remainingLabel = context.getString(if (state == SessionState.GPS_UNAVAILABLE) R.string.ride_saver_last_remaining else R.string.ride_label_remaining)
    val etaValue = if (state == SessionState.REROUTING || state == SessionState.OFF_ROUTE) {
        context.getString(R.string.ride_time_placeholder)
    } else {
        tick?.etaEpochSeconds?.let { RideHudFormat.clock(context, it * 1000) } ?: context.getString(R.string.ride_time_placeholder)
    }
    val tapHint = context.getString(
        when {
            locked -> R.string.ride_saver_hint_locked
            state == SessionState.GPS_UNAVAILABLE -> R.string.ride_saver_hint_gps_lost
            else -> R.string.ride_saver_hint_tap
        },
    )
    return SaverCopy(
        headline = headline,
        compactHeadline = compactHeadline,
        instruction = instruction,
        shortAction = shortAction,
        streetLine = streetLine,
        speedValue = speedValue,
        speedNumber = speedNumber,
        speedUnit = speedUnit,
        remainingValue = remainingValue,
        remainingLabel = remainingLabel,
        etaValue = etaValue,
        tapHint = tapHint,
    )
}

@Composable
fun BatterySaverRideOverlay(
    tick: NavTickPayload?,
    settings: RideHudSettings,
    tone: BatterySaverTone,
    brightLatch: BrightTurnLatch = BrightTurnLatch(),
    accentHex: String,
    attributionLabel: String,
    useRouteOnlyCanvas: Boolean,
    routeGeometry: List<GeoPoint>,
    rider: RiderMarker?,
    // Read only while drawing. The turn-only layout has no map, so it shows nobody.
    riderPins: () -> List<RiderPin> = { emptyList() },
    riderPinStyle: RiderPinStyle = RiderPinStyle(),
    locked: Boolean,
    hiddenDestination: String?,
    onWake: () -> Unit,
    onUnlock: (() -> Unit)? = null,
    // Can have a place in it, so a locked phone never shows it.
    groupLine: GroupLine? = null,
    sharing: RideSharing? = null,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onWake)

    var shiftStep by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(BatterySaverPolicy.BURN_IN_SHIFT_INTERVAL_MS)
            shiftStep += 1
        }
    }
    val (targetX, targetY) = BatterySaverPolicy.burnInOffsetDp(shiftStep)
    val shiftX by animateDpAsState(targetValue = targetX.dp, label = "burnInX")
    val shiftY by animateDpAsState(targetValue = targetY.dp, label = "burnInY")

    val context = LocalContext.current
    val colors = remember(tone, accentHex) { saverColors(tone, accentHex) }
    val copy = remember(context, tick, settings.unitSystem, hiddenDestination, locked) {
        buildSaverCopy(context, tick, settings, hiddenDestination, locked)
    }
    val progress = remember(tick, settings.riderProfile, tone, brightLatch) {
        BatterySaverPolicy.turnProgress(tick, settings.riderProfile, tone, brightLatch)
    }
    val groupText = groupLine?.takeUnless { locked }?.text(settings.unitSystem)
    val wakeInteraction = remember { MutableInteractionSource() }

    // Full-screen tap target wakes the ride view; the Unlock button sits inside the layout above the footer so it never overlaps at large font scales.
    Box(
        modifier = modifier
            .fillMaxSize()
            .ignoreBarSwipes()
            .clickable(
                interactionSource = wakeInteraction,
                indication = null,
                role = Role.Button,
                onClickLabel = stringResource(if (locked) R.string.ride_saver_cd_wake_locked else R.string.ride_saver_cd_wake),
                onClick = onWake,
            ),
    ) {
        when (settings.batterySaverLayout) {
            BatterySaverLayout.WIREFRAME_MAP -> WireframeMapLayout(
                tick = tick,
                tone = tone,
                colors = colors,
                copy = copy,
                progress = progress,
                attributionLabel = attributionLabel,
                useRouteOnlyCanvas = useRouteOnlyCanvas,
                routeGeometry = routeGeometry,
                rider = rider,
                riderPins = riderPins,
                riderPinStyle = riderPinStyle,
                locked = locked,
                onUnlock = onUnlock,
                shiftX = shiftX,
                shiftY = shiftY,
                groupText = groupText,
                sharing = sharing,
            )
            BatterySaverLayout.TURN_ONLY -> TurnOnlyLayout(
                tick = tick,
                tone = tone,
                colors = colors,
                copy = copy,
                locked = locked,
                onUnlock = onUnlock,
                shiftX = shiftX,
                shiftY = shiftY,
                groupText = groupText,
                sharing = sharing,
            )
            BatterySaverLayout.CORRIDOR_STRIP -> CorridorStripLayout(
                tick = tick,
                tone = tone,
                colors = colors,
                copy = copy,
                attributionLabel = attributionLabel,
                useRouteOnlyCanvas = useRouteOnlyCanvas,
                routeGeometry = routeGeometry,
                rider = rider,
                riderPins = riderPins,
                riderPinStyle = riderPinStyle,
                locked = locked,
                onUnlock = onUnlock,
                shiftX = shiftX,
                shiftY = shiftY,
                groupText = groupText,
                sharing = sharing,
            )
        }
    }
}

@Composable
private fun WireframeMapLayout(
    tick: NavTickPayload?,
    tone: BatterySaverTone,
    colors: SaverColors,
    copy: SaverCopy,
    progress: Float?,
    attributionLabel: String,
    useRouteOnlyCanvas: Boolean,
    routeGeometry: List<GeoPoint>,
    rider: RiderMarker?,
    riderPins: () -> List<RiderPin>,
    riderPinStyle: RiderPinStyle,
    locked: Boolean,
    onUnlock: (() -> Unit)?,
    shiftX: Dp,
    shiftY: Dp,
    groupText: String?,
    sharing: RideSharing?,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black)
                .hiddenStatusBarPadding()
                .offset(x = shiftX, y = shiftY)
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(modifier = Modifier.size(58.dp).padding(top = 2.dp), contentAlignment = Alignment.Center) {
                    BatterySaverManeuverGlyph(
                        state = tick?.state,
                        type = tick?.maneuverType ?: ManeuverType.STRAIGHT,
                        side = tick?.maneuverModifier ?: ManeuverModifier.NONE,
                        accent = colors.accent,
                        unchosenBranch = colors.unchosenBranch,
                        modifier = Modifier.size(52.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                    GlanceText(copy.headline, color = colors.primaryText, fontSize = if (copy.compactHeadline) 30.sp else 40.sp, fontWeight = FontWeight.ExtraBold)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = copy.instruction,
                        color = colors.secondaryText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (progress != null) {
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.progressTrack),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progress)
                            .background(colors.accent),
                    )
                }
            }
            if (groupText != null) SaverGroupLine(groupText, Modifier.padding(top = 10.dp))
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (useRouteOnlyCanvas) {
                PureBlackRouteCanvas(
                    routeGeometry = routeGeometry,
                    rider = rider,
                    riderPins = riderPins,
                    riderPinStyle = riderPinStyle,
                    accent = colors.accent,
                    tone = tone,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            SaverSigns(locked, sharing, colors, Modifier.align(Alignment.TopEnd).offset(x = shiftX, y = shiftY).padding(top = 8.dp, end = 18.dp))
        }

        // Kept outside the weighted map area so short landscape or large font scales never clip credit or Unlock.
        MapCreditAndUnlockRow(
            attributionLabel = attributionLabel,
            colors = colors,
            locked = locked,
            onUnlock = onUnlock,
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black)
                .offset(x = shiftX, y = shiftY)
                .padding(horizontal = 18.dp, vertical = 8.dp),
        )

        SaverFooter(copy = copy, colors = colors, shiftX = shiftX, shiftY = shiftY)
    }
}

@Composable
private fun TurnOnlyLayout(
    tick: NavTickPayload?,
    tone: BatterySaverTone,
    colors: SaverColors,
    copy: SaverCopy,
    locked: Boolean,
    onUnlock: (() -> Unit)?,
    shiftX: Dp,
    shiftY: Dp,
    groupText: String?,
    sharing: RideSharing?,
) {
    Column(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .hiddenStatusBarPadding()
                .offset(x = shiftX, y = shiftY)
                .padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            SaverSigns(locked, sharing, colors, Modifier.align(Alignment.CenterEnd))
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .offset(x = shiftX, y = shiftY)
                .padding(horizontal = 28.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            BatterySaverManeuverGlyph(
                state = tick?.state,
                type = tick?.maneuverType ?: ManeuverType.STRAIGHT,
                side = tick?.maneuverModifier ?: ManeuverModifier.NONE,
                accent = colors.accent,
                unchosenBranch = colors.unchosenBranch,
                modifier = Modifier.size(116.dp),
            )
            Spacer(Modifier.height(18.dp))
            GlanceText(copy.headline, color = colors.primaryText, fontSize = if (copy.compactHeadline) 36.sp else 58.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(
                text = copy.shortAction,
                color = if (tone == BatterySaverTone.BRIGHT_TURN) colors.accent else colors.secondaryText,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            if (copy.streetLine.isNotBlank() && !copy.streetLine.equals(copy.shortAction, ignoreCase = true)) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = copy.streetLine,
                    color = colors.labelText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (groupText != null) SaverGroupLine(groupText, Modifier.padding(top = 18.dp), TextAlign.Center)
        }
        if (locked && onUnlock != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset(x = shiftX, y = shiftY)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                SaverUnlockButton(colors = colors, onUnlock = onUnlock)
            }
        }
        SaverFooter(copy = copy, colors = colors, shiftX = shiftX, shiftY = shiftY)
    }
}

@Composable
private fun CorridorStripLayout(
    tick: NavTickPayload?,
    tone: BatterySaverTone,
    colors: SaverColors,
    copy: SaverCopy,
    attributionLabel: String,
    useRouteOnlyCanvas: Boolean,
    routeGeometry: List<GeoPoint>,
    rider: RiderMarker?,
    riderPins: () -> List<RiderPin>,
    riderPinStyle: RiderPinStyle,
    locked: Boolean,
    onUnlock: (() -> Unit)?,
    shiftX: Dp,
    shiftY: Dp,
    groupText: String?,
    sharing: RideSharing?,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black)
                .hiddenStatusBarPadding()
                .offset(x = shiftX, y = shiftY),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    BatterySaverManeuverGlyph(
                        state = tick?.state,
                        type = tick?.maneuverType ?: ManeuverType.STRAIGHT,
                        side = tick?.maneuverModifier ?: ManeuverModifier.NONE,
                        accent = colors.accent,
                        unchosenBranch = colors.unchosenBranch,
                        modifier = Modifier.size(42.dp),
                    )
                    Column {
                        GlanceText(copy.headline, color = colors.primaryText, fontSize = if (copy.compactHeadline) 24.sp else 34.sp, fontWeight = FontWeight.ExtraBold)
                        Text(
                            text = copy.shortAction,
                            color = colors.secondaryText,
                            fontSize = 14.sp,
                            lineHeight = 21.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    GlanceText(copy.speedNumber, color = colors.accent, fontSize = 38.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        text = copy.speedUnit,
                        color = colors.labelText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            HorizontalDivider(color = colors.divider, thickness = 1.dp)
            Text(
                text = copy.streetLine,
                color = colors.secondaryText,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            )
            if (groupText != null) SaverGroupLine(groupText, Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp), TextAlign.Center)
        }

        // Pure black side masks frame a narrow center strip over the live wireframe map so outer pixels stay off.
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (useRouteOnlyCanvas) {
                PureBlackRouteCanvas(
                    routeGeometry = routeGeometry,
                    rider = rider,
                    riderPins = riderPins,
                    riderPinStyle = riderPinStyle,
                    accent = colors.accent,
                    tone = tone,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Row(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.weight(0.22f).fillMaxHeight().background(Color.Black))
                Box(modifier = Modifier.weight(0.56f).fillMaxHeight()) {
                    Canvas(modifier = Modifier.fillMaxSize().offset(x = shiftX, y = shiftY)) {
                        val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
                        val lineColor = colors.divider
                        drawLine(lineColor, Offset(0f, 0f), Offset(0f, size.height), strokeWidth = 2f, pathEffect = dash)
                        drawLine(lineColor, Offset(size.width, 0f), Offset(size.width, size.height), strokeWidth = 2f, pathEffect = dash)
                    }
                }
                Box(modifier = Modifier.weight(0.22f).fillMaxHeight().background(Color.Black))
            }
            SaverSigns(locked, sharing, colors, Modifier.align(Alignment.TopEnd).offset(x = shiftX, y = shiftY).padding(top = 6.dp, end = 14.dp))
        }

        MapCreditAndUnlockRow(
            attributionLabel = attributionLabel,
            colors = colors,
            locked = locked,
            onUnlock = onUnlock,
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black)
                .offset(x = shiftX, y = shiftY)
                .padding(horizontal = 18.dp, vertical = 6.dp),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black)
                .hiddenNavigationBarPadding()
                .offset(x = shiftX, y = shiftY)
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                Column(modifier = Modifier.weight(1f)) {
                    GlanceText(copy.remainingValue, color = colors.primaryText, fontSize = 21.sp)
                    SaverLabel(copy.remainingLabel, colors)
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    GlanceText(copy.etaValue, color = colors.primaryText, fontSize = 21.sp)
                    SaverLabel(stringResource(R.string.ride_label_eta), colors, TextAlign.End)
                }
            }
            Text(
                text = copy.tapHint,
                color = colors.hintText,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun MapCreditAndUnlockRow(
    attributionLabel: String,
    colors: SaverColors,
    locked: Boolean,
    onUnlock: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Wrap up to 2 lines so OpenStreetMap attribution stays intact even alongside Unlock.
        Text(
            text = attributionLabel,
            color = colors.creditText,
            fontSize = 10.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (locked && onUnlock != null) {
            SaverUnlockButton(colors = colors, onUnlock = onUnlock)
        }
    }
}

@Composable
private fun SaverUnlockButton(colors: SaverColors, onUnlock: () -> Unit) {
    OutlinedButton(
        onClick = onUnlock,
        shape = CircleShape,
        border = BorderStroke(1.dp, colors.unlockBorder),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.ride_action_unlock), color = colors.primaryText, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SaverLabel(text: String, colors: SaverColors, textAlign: TextAlign? = null) {
    Text(text, color = colors.labelText, fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = textAlign)
}

@Composable
private fun SaverFooter(copy: SaverCopy, colors: SaverColors, shiftX: Dp, shiftY: Dp) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black)
            .hiddenNavigationBarPadding(),
    ) {
        HorizontalDivider(color = colors.divider, thickness = 1.dp, modifier = Modifier.offset(x = shiftX, y = shiftY))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .offset(x = shiftX, y = shiftY)
                .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                    GlanceText(copy.speedValue, color = colors.accent, fontSize = 21.sp)
                    SaverLabel(stringResource(R.string.ride_label_speed), colors)
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    GlanceText(copy.remainingValue, color = colors.primaryText, fontSize = 21.sp)
                    SaverLabel(copy.remainingLabel, colors, TextAlign.Center)
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    GlanceText(copy.etaValue, color = colors.primaryText, fontSize = 21.sp)
                    SaverLabel(stringResource(R.string.ride_label_eta), colors, TextAlign.End)
                }
            }
            Text(
                text = copy.tapHint,
                color = colors.hintText,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// Amber in every tone, because the turn above it uses the accent.
@Composable
private fun SaverGroupLine(text: String, modifier: Modifier, textAlign: TextAlign = TextAlign.Start) =
    Text(text, modifier, color = Color(SidecarColors.toArgb(BatterySaverPolicy.WARN_COLOR_HEX)), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = textAlign)

@Composable
private fun SaverSigns(locked: Boolean, sharing: RideSharing?, colors: SaverColors, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (sharing != null) SharingSign(sharing, color = colors.accent, ink = Color.Black)
        if (locked) LockedPill(color = colors.labelText, borderColor = colors.divider)
    }
}

@Composable
private fun LockedPill(color: Color, borderColor: Color, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = modifier
            .clip(CircleShape)
            .background(Color.Black)
            .border(1.dp, borderColor, CircleShape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Icon(RideHudIcons.Lock, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
        Text(stringResource(R.string.ride_saver_pill_locked), color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

// Fallback route canvas used only when a raster or external style basemap cannot be recolored to #000000.
@Composable
private fun PureBlackRouteCanvas(
    routeGeometry: List<GeoPoint>,
    rider: RiderMarker?,
    riderPins: () -> List<RiderPin>,
    riderPinStyle: RiderPinStyle,
    accent: Color,
    tone: BatterySaverTone,
    modifier: Modifier = Modifier,
) {
    val onBlack = remember(accent) { ThemeCatalog.DEFAULT_PHONE_DARK.copy(background = "#000000", hudAccent = "#%06X".format(Locale.ROOT, accent.toArgb() and 0xFFFFFF)) }
    val pinImages = remember(riderPinStyle, onBlack) { HashMap<String, ImageBitmap>() }
    val anchor = rider?.point ?: routeGeometry.firstOrNull()
    val runs = remember(routeGeometry, anchor) {
        if (anchor != null) BatterySaverPolicy.clipRouteNearAnchor(routeGeometry, anchor) else emptyList()
    }
    // clipToBounds prevents heading-up route lines from painting upward over the maneuver header.
    Canvas(modifier = modifier.clipToBounds().background(Color.Black)) {
        if (anchor == null) return@Canvas
        val headingRad = Math.toRadians(rider?.headingDegrees ?: 0.0)
        val cosH = cos(headingRad)
        val sinH = sin(headingRad)
        val metersPerDegLat = 111_320.0
        val metersPerDegLon = metersPerDegLat * cos(Math.toRadians(anchor.latitude)).coerceAtLeast(0.1)
        val pixelsPerMeter = (size.minDimension / 520f).coerceAtLeast(0.3f)
        val cx = size.width * 0.5f
        val cy = size.height * 0.72f

        val dash = if (tone == BatterySaverTone.ALERT_REROUTING) PathEffect.dashPathEffect(floatArrayOf(18f, 14f)) else null
        val routeStroke = Stroke(
            width = if (tone == BatterySaverTone.BRIGHT_TURN) 12f else 8f,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = dash,
        )
        for (run in runs) {
            val path = Path()
            for ((index, pt) in run.withIndex()) {
                val eastM = (pt.longitude - anchor.longitude) * metersPerDegLon
                val northM = (pt.latitude - anchor.latitude) * metersPerDegLat
                val rx = eastM * cosH - northM * sinH
                val ry = eastM * sinH + northM * cosH
                val sx = (cx + rx * pixelsPerMeter).toFloat()
                val sy = (cy - ry * pixelsPerMeter).toFloat()
                if (index == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
            }
            drawPath(path = path, color = accent, style = routeStroke)
        }
        drawRiderPins(riderPins(), riderPinStyle, onBlack, pinImages, headingDegrees = rider?.headingDegrees ?: 0.0) { place ->
            val eastM = (place.longitude - anchor.longitude) * metersPerDegLon
            val northM = (place.latitude - anchor.latitude) * metersPerDegLat
            Offset((cx + (eastM * cosH - northM * sinH) * pixelsPerMeter).toFloat(), (cy - (eastM * sinH + northM * cosH) * pixelsPerMeter).toFloat())
        }
        // Only draw the rider chevron once a real position fix exists so we never fabricate position at route start.
        if (rider != null) {
            val chevron = Path().apply {
                moveTo(cx, cy - 22f)
                lineTo(cx + 14f, cy + 12f)
                lineTo(cx, cy + 4f)
                lineTo(cx - 14f, cy + 12f)
                close()
            }
            if (tone == BatterySaverTone.BRIGHT_TURN || tone == BatterySaverTone.ALERT_REROUTING) {
                drawPath(chevron, color = accent)
                drawPath(chevron, color = Color.White, style = Stroke(width = 2.5f, join = StrokeJoin.Round))
            } else {
                drawPath(chevron, color = Color.Black)
                drawPath(chevron, color = accent, style = Stroke(width = 3.5f, join = StrokeJoin.Round))
            }
        }
    }
}

// The same images as on the map. [images] keeps them, because the places change much more often than the looks.
private fun DrawScope.drawRiderPins(pins: List<RiderPin>, style: RiderPinStyle, tokens: ThemeTokens, images: MutableMap<String, ImageBitmap>, headingDegrees: Double, onScreen: (GeoPoint) -> Offset) {
    val looks = pins.associateBy { RiderPinBitmaps.image(it, style.look) }
    // An age changes every minute, so the old ones would pile up on a long ride.
    images.keys.retainAll(looks.keys + RideHudMapLayers.IMAGE_RIDER_HEADING)
    val anchor = RiderPinBitmaps.placeDp(style.look) * density
    for (pin in pins) {
        val at = onScreen(pin.point)
        if (at.x !in -size.width..2 * size.width || at.y !in -size.height..2 * size.height) continue
        val tip = pin.heading?.takeIf { style.look == RiderLook.DIRECTION }
        if (tip != null) {
            val image = images.getOrPut(RideHudMapLayers.IMAGE_RIDER_HEADING) { RiderPinBitmaps.drawHeading(style, density).asImageBitmap() }
            rotate((tip - headingDegrees).toFloat(), at) { drawImage(image, Offset(at.x - image.width / 2f, at.y - image.height / 2f)) }
        }
        val image = images.getOrPut(RiderPinBitmaps.image(pin, style.look)) { RiderPinBitmaps.draw(pin, style, tokens, density).asImageBitmap() }
        drawImage(image, Offset(at.x - anchor, at.y + anchor - image.height))
    }
}

@Composable
internal fun BatterySaverManeuverGlyph(
    state: SessionState?,
    type: ManeuverType,
    side: ManeuverModifier,
    accent: Color,
    unchosenBranch: Color,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val description = when (state) {
        SessionState.OFF_ROUTE, SessionState.REROUTING -> stringResource(R.string.ride_saver_cd_rerouting)
        SessionState.GPS_UNAVAILABLE -> stringResource(R.string.ride_state_gps_lost)
        else -> RideHudFormat.maneuver(context, type, side)
    }
    Canvas(modifier = modifier.semantics { contentDescription = description }) {
        val w = size.width
        val h = size.height
        val strokeWidth = (w * 0.1f).coerceAtLeast(4f)
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val glyphType = BatterySaverPolicy.resolveGlyphType(type, side)
        val isLeftSide = side == ManeuverModifier.LEFT || side == ManeuverModifier.SLIGHT_LEFT || side == ManeuverModifier.SHARP_LEFT
        val isRightSide = side == ManeuverModifier.RIGHT || side == ManeuverModifier.SLIGHT_RIGHT || side == ManeuverModifier.SHARP_RIGHT

        when {
            state == SessionState.OFF_ROUTE || state == SessionState.REROUTING -> {
                val r = w * 0.28f
                drawArc(
                    color = accent,
                    startAngle = -55f,
                    sweepAngle = 295f,
                    useCenter = false,
                    topLeft = Offset(w / 2f - r, h / 2f - r),
                    size = Size(r * 2f, r * 2f),
                    style = stroke,
                )
                val head = Path().apply {
                    moveTo(w * 0.56f, h * 0.14f)
                    lineTo(w * 0.68f, h * 0.28f)
                    lineTo(w * 0.50f, h * 0.32f)
                }
                drawPath(head, accent, style = stroke)
            }
            state == SessionState.GPS_UNAVAILABLE -> {
                val r = w * 0.28f
                drawCircle(
                    color = accent,
                    radius = r,
                    style = Stroke(width = strokeWidth * 0.85f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f))),
                )
                drawCircle(accent, radius = w * 0.07f)
                drawLine(accent, Offset(w * 0.2f, h * 0.8f), Offset(w * 0.8f, h * 0.2f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
            }
            glyphType == ManeuverType.ARRIVE -> {
                drawCircle(accent, radius = w * 0.32f, style = stroke)
                drawCircle(accent, radius = w * 0.11f)
            }
            glyphType == ManeuverType.ROUNDABOUT || glyphType == ManeuverType.EXIT_ROUNDABOUT -> {
                val r = w * 0.18f
                val cy = h * 0.44f
                drawCircle(accent, radius = r, center = Offset(w * 0.5f, cy), style = stroke)
                drawLine(accent, Offset(w * 0.5f, h * 0.86f), Offset(w * 0.5f, cy + r), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                // Draw a directional exit spike only when the modifier specifies left or right; otherwise show a neutral roundabout.
                if (isLeftSide) {
                    drawLine(accent, Offset(w * 0.5f - r, cy), Offset(w * 0.16f, cy), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                    val head = Path().apply {
                        moveTo(w * 0.28f, cy - h * 0.12f)
                        lineTo(w * 0.15f, cy)
                        lineTo(w * 0.28f, cy + h * 0.12f)
                    }
                    drawPath(head, accent, style = stroke)
                } else if (isRightSide) {
                    drawLine(accent, Offset(w * 0.5f + r, cy), Offset(w * 0.84f, cy), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                    val head = Path().apply {
                        moveTo(w * 0.72f, cy - h * 0.12f)
                        lineTo(w * 0.85f, cy)
                        lineTo(w * 0.72f, cy + h * 0.12f)
                    }
                    drawPath(head, accent, style = stroke)
                } else {
                    drawLine(accent, Offset(w * 0.5f, cy - r), Offset(w * 0.5f, h * 0.14f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                    val head = Path().apply {
                        moveTo(w * 0.38f, h * 0.24f)
                        lineTo(w * 0.5f, h * 0.13f)
                        lineTo(w * 0.62f, h * 0.24f)
                    }
                    drawPath(head, accent, style = stroke)
                }
            }
            glyphType == ManeuverType.FORK -> {
                val resolved = glyphType.withSide(side)
                val highlightLeft = resolved == ManeuverType.SLIGHT_LEFT || resolved == ManeuverType.FORK
                val highlightRight = resolved == ManeuverType.SLIGHT_RIGHT || resolved == ManeuverType.FORK
                val leftColor = if (highlightLeft) accent else unchosenBranch
                val rightColor = if (highlightRight) accent else unchosenBranch
                drawLine(accent, Offset(w * 0.5f, h * 0.86f), Offset(w * 0.5f, h * 0.56f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                drawLine(leftColor, Offset(w * 0.5f, h * 0.56f), Offset(w * 0.24f, h * 0.24f), strokeWidth = if (highlightLeft) strokeWidth else strokeWidth * 0.85f, cap = StrokeCap.Round)
                drawLine(rightColor, Offset(w * 0.5f, h * 0.56f), Offset(w * 0.76f, h * 0.24f), strokeWidth = if (highlightRight) strokeWidth else strokeWidth * 0.85f, cap = StrokeCap.Round)
                if (highlightLeft) {
                    val head = Path().apply {
                        moveTo(w * 0.20f, h * 0.46f)
                        lineTo(w * 0.23f, h * 0.22f)
                        lineTo(w * 0.46f, h * 0.28f)
                    }
                    drawPath(head, accent, style = stroke)
                }
                if (highlightRight) {
                    val head = Path().apply {
                        moveTo(w * 0.80f, h * 0.46f)
                        lineTo(w * 0.77f, h * 0.22f)
                        lineTo(w * 0.54f, h * 0.28f)
                    }
                    drawPath(head, accent, style = stroke)
                }
            }
            glyphType == ManeuverType.TURN_LEFT || glyphType == ManeuverType.SHARP_LEFT -> {
                val path = Path().apply {
                    moveTo(w * 0.64f, h * 0.86f)
                    lineTo(w * 0.64f, h * 0.34f)
                    quadraticTo(w * 0.64f, h * 0.26f, w * 0.54f, h * 0.26f)
                    lineTo(w * 0.20f, h * 0.26f)
                }
                drawPath(path, accent, style = stroke)
                val head = Path().apply {
                    moveTo(w * 0.38f, h * 0.11f)
                    lineTo(w * 0.18f, h * 0.26f)
                    lineTo(w * 0.38f, h * 0.41f)
                }
                drawPath(head, accent, style = stroke)
            }
            glyphType == ManeuverType.TURN_RIGHT || glyphType == ManeuverType.SHARP_RIGHT -> {
                val path = Path().apply {
                    moveTo(w * 0.36f, h * 0.86f)
                    lineTo(w * 0.36f, h * 0.34f)
                    quadraticTo(w * 0.36f, h * 0.26f, w * 0.46f, h * 0.26f)
                    lineTo(w * 0.80f, h * 0.26f)
                }
                drawPath(path, accent, style = stroke)
                val head = Path().apply {
                    moveTo(w * 0.62f, h * 0.11f)
                    lineTo(w * 0.82f, h * 0.26f)
                    lineTo(w * 0.62f, h * 0.41f)
                }
                drawPath(head, accent, style = stroke)
            }
            glyphType == ManeuverType.SLIGHT_LEFT -> {
                val path = Path().apply {
                    moveTo(w * 0.58f, h * 0.86f)
                    lineTo(w * 0.58f, h * 0.52f)
                    lineTo(w * 0.26f, h * 0.22f)
                }
                drawPath(path, accent, style = stroke)
                val head = Path().apply {
                    moveTo(w * 0.24f, h * 0.44f)
                    lineTo(w * 0.25f, h * 0.20f)
                    lineTo(w * 0.48f, h * 0.24f)
                }
                drawPath(head, accent, style = stroke)
            }
            glyphType == ManeuverType.SLIGHT_RIGHT -> {
                val path = Path().apply {
                    moveTo(w * 0.42f, h * 0.86f)
                    lineTo(w * 0.42f, h * 0.52f)
                    lineTo(w * 0.74f, h * 0.22f)
                }
                drawPath(path, accent, style = stroke)
                val head = Path().apply {
                    moveTo(w * 0.76f, h * 0.44f)
                    lineTo(w * 0.75f, h * 0.20f)
                    lineTo(w * 0.52f, h * 0.24f)
                }
                drawPath(head, accent, style = stroke)
            }
            glyphType == ManeuverType.UTURN -> {
                val startX = if (isRightSide) w * 0.34f else w * 0.66f
                val endX = if (isRightSide) w * 0.66f else w * 0.34f
                val path = Path().apply {
                    moveTo(startX, h * 0.86f)
                    lineTo(startX, h * 0.36f)
                    cubicTo(startX, h * 0.14f, endX, h * 0.14f, endX, h * 0.36f)
                    lineTo(endX, h * 0.64f)
                }
                drawPath(path, accent, style = stroke)
                val head = Path().apply {
                    moveTo(endX - w * 0.14f, h * 0.52f)
                    lineTo(endX, h * 0.68f)
                    lineTo(endX + w * 0.14f, h * 0.52f)
                }
                drawPath(head, accent, style = stroke)
            }
            else -> {
                drawLine(accent, Offset(w * 0.5f, h * 0.86f), Offset(w * 0.5f, h * 0.18f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                val head = Path().apply {
                    moveTo(w * 0.26f, h * 0.40f)
                    lineTo(w * 0.5f, h * 0.16f)
                    lineTo(w * 0.74f, h * 0.40f)
                }
                drawPath(head, accent, style = stroke)
            }
        }
    }
}

// Shown once on first ride on all devices (Option B), letting the rider pick a layout and delay or skip.
@Composable
fun BatterySaverPromptDialog(
    initialLayout: BatterySaverLayout,
    onTurnOn: (BatterySaverDelay, BatterySaverLayout) -> Unit,
    onNotNow: () -> Unit,
) {
    var chosenLayout by rememberSaveable { mutableStateOf(initialLayout) }
    var chosenDelay by rememberSaveable { mutableStateOf(BatterySaverDelay.SECONDS_30) }
    val delayOptions = listOf(BatterySaverDelay.SECONDS_15, BatterySaverDelay.SECONDS_30, BatterySaverDelay.SECONDS_60)

    Dialog(
        onDismissRequest = onNotNow,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 6.dp,
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(
                    modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.ride_saver_setup_eyebrow),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.ride_saver_setup_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(R.string.ride_saver_setup_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.ride_saver_setup_choose_layout),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TileGrid(Modifier.fillMaxWidth().selectableGroup()) {
                            BatterySaverLayout.entries.forEach { layout ->
                                val selected = chosenLayout == layout
                                LayoutPreviewOption(
                                    layout = layout,
                                    selected = selected,
                                    onClick = { chosenLayout = layout },
                                )
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.ride_saver_setup_auto_dim),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ChoiceGroup(delayOptions, chosenDelay, { chosenDelay = it }, label = { stringResource(it.localLabelRes()) })
                    }

                    Text(
                        text = stringResource(R.string.ride_saver_setup_footer),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                FitRow(mainActionLast = true) {
                    OutlinedButton(onClick = onNotNow, contentPadding = FitButtonPadding) {
                        ButtonLabel(stringResource(R.string.map_prompt_action_not_now))
                    }
                    Button(onClick = { onTurnOn(chosenDelay, chosenLayout) }, contentPadding = FitButtonPadding) {
                        ButtonLabel(stringResource(R.string.ride_saver_setup_turn_on))
                    }
                }
            }
        }
    }
}

@Composable
private fun LayoutPreviewOption(
    layout: BatterySaverLayout,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    val bgColor = if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceContainerLow
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bgColor)
            .border(if (selected) 2.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
    ) {
        LayoutMiniCanvas(layout = layout, modifier = Modifier.width(52.dp).height(84.dp))
        Text(
            text = stringResource(layout.shortLabelRes()),
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Bold,
            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LayoutMiniCanvas(layout: BatterySaverLayout, modifier: Modifier = Modifier) {
    val accent = Color(0xFF39FF14)
    val dimAccent = Color(0xFF2AA318)
    val road = Color(0xFF283035)
    val muted = Color(0xFF8C9891)
    val subtle = Color(0xFF4D5752)
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black)
            .border(1.dp, Color(0xFF252C28), RoundedCornerShape(10.dp)),
    ) {
        val w = size.width
        val h = size.height
        when (layout) {
            BatterySaverLayout.WIREFRAME_MAP -> {
                drawLine(accent, Offset(w * 0.22f, h * 0.2f), Offset(w * 0.22f, h * 0.12f), strokeWidth = 3f, cap = StrokeCap.Round)
                drawLine(accent, Offset(w * 0.22f, h * 0.12f), Offset(w * 0.12f, h * 0.12f), strokeWidth = 3f, cap = StrokeCap.Round)
                drawLine(muted, Offset(w * 0.34f, h * 0.13f), Offset(w * 0.74f, h * 0.13f), strokeWidth = 6f, cap = StrokeCap.Round)
                drawLine(subtle, Offset(w * 0.34f, h * 0.20f), Offset(w * 0.86f, h * 0.20f), strokeWidth = 3.5f, cap = StrokeCap.Round)
                drawLine(road, Offset(0f, h * 0.45f), Offset(w, h * 0.45f), strokeWidth = 2f)
                drawLine(road, Offset(w * 0.5f, h * 0.26f), Offset(w * 0.5f, h * 0.8f), strokeWidth = 2f)
                val route = Path().apply {
                    moveTo(w * 0.5f, h * 0.72f)
                    lineTo(w * 0.5f, h * 0.45f)
                    lineTo(w * 0.12f, h * 0.45f)
                }
                drawPath(route, dimAccent, style = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawCircle(accent, radius = 3.5f, center = Offset(w * 0.5f, h * 0.72f))
            }
            BatterySaverLayout.TURN_ONLY -> {
                val arrow = Path().apply {
                    moveTo(w * 0.58f, h * 0.44f)
                    lineTo(w * 0.58f, h * 0.26f)
                    lineTo(w * 0.30f, h * 0.26f)
                }
                drawPath(arrow, accent, style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawLine(muted, Offset(w * 0.22f, h * 0.56f), Offset(w * 0.78f, h * 0.56f), strokeWidth = 9f, cap = StrokeCap.Round)
                drawLine(subtle, Offset(w * 0.30f, h * 0.67f), Offset(w * 0.70f, h * 0.67f), strokeWidth = 4.5f, cap = StrokeCap.Round)
            }
            BatterySaverLayout.CORRIDOR_STRIP -> {
                drawLine(muted, Offset(w * 0.22f, h * 0.14f), Offset(w * 0.54f, h * 0.14f), strokeWidth = 6f, cap = StrokeCap.Round)
                drawLine(dimAccent, Offset(w * 0.68f, h * 0.14f), Offset(w * 0.88f, h * 0.14f), strokeWidth = 8f, cap = StrokeCap.Round)
                val dash = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
                drawLine(road, Offset(w * 0.24f, h * 0.26f), Offset(w * 0.24f, h * 0.80f), strokeWidth = 1.5f, pathEffect = dash)
                drawLine(road, Offset(w * 0.76f, h * 0.26f), Offset(w * 0.76f, h * 0.80f), strokeWidth = 1.5f, pathEffect = dash)
                drawLine(road, Offset(w * 0.24f, h * 0.46f), Offset(w * 0.76f, h * 0.46f), strokeWidth = 2f)
                val route = Path().apply {
                    moveTo(w * 0.5f, h * 0.72f)
                    lineTo(w * 0.5f, h * 0.46f)
                    lineTo(w * 0.28f, h * 0.46f)
                }
                drawPath(route, dimAccent, style = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        drawLine(Color(0xFF1C221F), Offset(w * 0.1f, h * 0.84f), Offset(w * 0.9f, h * 0.84f), strokeWidth = 1.5f)
        drawLine(dimAccent, Offset(w * 0.12f, h * 0.91f), Offset(w * 0.34f, h * 0.91f), strokeWidth = 4.5f, cap = StrokeCap.Round)
        drawLine(muted, Offset(w * 0.42f, h * 0.91f), Offset(w * 0.60f, h * 0.91f), strokeWidth = 4.5f, cap = StrokeCap.Round)
        drawLine(muted, Offset(w * 0.70f, h * 0.91f), Offset(w * 0.88f, h * 0.91f), strokeWidth = 4.5f, cap = StrokeCap.Round)
    }
}
