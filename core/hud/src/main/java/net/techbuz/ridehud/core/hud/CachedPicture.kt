package net.techbuz.ridehud.core.hud

import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val CACHE_BYTES = 16 * 1024 * 1024
private const val BYTES_PER_PIXEL = 4

private data class PictureSlot(val key: Any, val size: IntSize, val layoutDirection: LayoutDirection, val locales: LocaleList)

private val pictures = object : LruCache<PictureSlot, ImageBitmap>(CACHE_BYTES) {
    override fun sizeOf(key: PictureSlot, value: ImageBitmap): Int = value.width * value.height * BYTES_PER_PIXEL
}

// Draws once in the background and keeps the result, because a grid of maps is too much to draw again on every scroll. key must hold everything that changes the drawing.
@Composable
fun CachedPicture(key: Any, placeholder: Color, modifier: Modifier = Modifier, draw: DrawScope.(TextMeasurer) -> Unit) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val fonts = LocalFontFamilyResolver.current
    val layoutDirection = LocalLayoutDirection.current
    val locales = LocalLocaleList.current
    val slot = PictureSlot(key, size, layoutDirection, locales)
    var picture by remember(slot) { mutableStateOf(pictures.get(slot)) }
    val latestDraw by rememberUpdatedState(draw)
    LaunchedEffect(slot) {
        if (picture != null || size.width <= 0 || size.height <= 0) return@LaunchedEffect
        val drawing = latestDraw
        picture = withContext(Dispatchers.Default) {
            ImageBitmap(size.width, size.height).also { bitmap ->
                val text = TextMeasurer(
                    defaultFontFamilyResolver = fonts,
                    defaultDensity = density,
                    defaultLayoutDirection = layoutDirection,
                    defaultLocaleList = locales,
                )
                CanvasDrawScope().draw(density, layoutDirection, Canvas(bitmap), size.toSize()) { drawing(text) }
            }
        }.also { pictures.put(slot, it) }
    }
    Spacer(modifier.background(placeholder).onSizeChanged { size = it }.drawBehind { picture?.let { drawImage(it) } })
}
