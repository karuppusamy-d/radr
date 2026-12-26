package com.radr.app.ui.explore

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.radr.app.map.MapBearing
import com.radr.app.map.isTurned
import com.radr.app.ui.components.RadrListItem

internal val MAP_BUTTON = 48.dp

// Gloves and vibration need more room than a parked rider does.
internal val RIDE_BUTTON = 56.dp

@Composable
internal fun MapButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = MAP_BUTTON) {
    SmallFloatingActionButton(
        onClick = onClick,
        shape = CircleShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 3.dp),
        modifier = modifier.size(size),
    ) { Icon(icon, contentDescription = label, modifier = Modifier.size(size * 0.46f)) }
}

// Shown while riding, and otherwise only when the map is turned, because then north is not where it seems to be.
@Composable
internal fun CompassButton(bearing: MapBearing, label: String, onClick: () -> Unit, alwaysShown: Boolean = false, size: Dp = MAP_BUTTON) {
    val turned by remember(bearing) { derivedStateOf { isTurned(bearing.degrees) } }
    if (!turned && !alwaysShown) return
    val south = MaterialTheme.colorScheme.onSurfaceVariant
    SmallFloatingActionButton(
        onClick = onClick,
        shape = CircleShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 3.dp),
        modifier = Modifier.size(size).semantics { contentDescription = label },
    ) {
        Canvas(Modifier.size(size * 0.6f).graphicsLayer { rotationZ = -bearing.degrees }) {
            val w = this.size.width
            val h = this.size.height
            fun half(tip: Float) = Path().apply {
                moveTo(w / 2, tip)
                lineTo(w * 0.68f, h / 2)
                lineTo(w * 0.32f, h / 2)
                close()
            }
            drawPath(half(h * 0.06f), NORTH_RED)
            drawPath(half(h * 0.94f), south)
        }
    }
}

private val NORTH_RED = Color(0xFFEF4444)

@Composable
internal fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, subtitle: String? = null) {
    RadrListItem(
        title = title,
        subtitle = subtitle,
        // One target for TalkBack: the row is the switch and says whether it is on.
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        trailing = { Switch(checked = checked, onCheckedChange = null) },
    )
}

@Composable
internal fun MapCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 3.dp,
        modifier = modifier.fillMaxWidth().heightIn(min = MAP_BUTTON),
        content = content,
    )
}
