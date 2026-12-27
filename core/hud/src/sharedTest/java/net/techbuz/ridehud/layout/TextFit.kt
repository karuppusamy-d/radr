package net.techbuz.ridehud.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.text.MultiParagraphIntrinsics
import androidx.compose.ui.text.TextLayoutResult
import net.techbuz.ridehud.core.hud.brokenWord

// Every text on screen, dialogs included, that a reader cannot see in full.
internal fun ComposeTestRule.unreadableTexts(watchFace: Boolean = false, clock: Boolean = false): List<String> {
    val texts = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .mapNotNull { node -> (node.problem() ?: if (watchFace) node.faceProblem(clock) else null)?.let { "$it: ${node.layout()?.withLineBreaks()}" } }
    val lists = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .filter { it.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() > 0f && it.boundsInRoot.height < MIN_LIST_DP * density.density }
        .map { "no room to scroll: ${(it.boundsInRoot.height / density.density).toInt()} dp" }
    return (texts + lists).distinct()
}

private fun SemanticsNode.layout(): TextLayoutResult? {
    val results = mutableListOf<TextLayoutResult>()
    config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
    return results.firstOrNull()
}

// Shows where each line ends, which is what a fix has to change.
private fun TextLayoutResult.withLineBreaks() = (0 until lineCount).joinToString("|") { layoutInput.text.substring(getLineStart(it), getLineEnd(it)) }

private fun SemanticsNode.problem(): String? {
    val layout = layout() ?: return null
    // A rider scrolls through what they typed, so a long value in a field is no fault.
    if (layout.layoutInput.text.isBlank() || SemanticsActions.SetText in config) return null
    val lines = 0 until layout.lineCount
    // hasVisualOverflow is no use here: read through semantics it is true for every text narrower than its parent.
    return when {
        layout.multiParagraph.didExceedMaxLines || lines.any(layout::isLineEllipsized) -> "cut"
        layout.multiParagraph.height > size.height + 1 || lines.any { layout.getLineRight(it) - layout.getLineLeft(it) > size.width + 1 } -> "cropped"
        layout.brokenWord() != null -> "word split"
        // Inside a list the rider can scroll to it.
        isClipped() -> "off the screen"
        else -> null
    }
}

// Compares two boxes on the screen, because watch lists draw the rows near their ends smaller.
private fun SemanticsNode.isClipped(): Boolean {
    val here = layoutInfo.coordinates
    val whole = here.findRootCoordinates().localBoundingBoxOf(here, clipBounds = false)
    val seen = here.findRootCoordinates().localBoundingBoxOf(here, clipBounds = true)
    val scrollsDown = scrolls(SemanticsProperties.VerticalScrollAxisRange)
    val scrollsAcross = scrolls(SemanticsProperties.HorizontalScrollAxisRange)
    // What is scrolled out of view altogether has no box at all.
    if (seen.isEmpty) return !scrollsDown && !scrollsAcross
    return (seen.height < whole.height - 1 && !scrollsDown) || (seen.width < whole.width - 1 && !scrollsAcross)
}

private fun SemanticsNode.scrolls(axis: SemanticsPropertyKey<ScrollAxisRange>) = generateSequence(this) { it.parent }.any { axis in it.config }

private fun SemanticsNode.faceProblem(clock: Boolean): String? {
    val layout = layout() ?: return null
    if (layout.layoutInput.text.isBlank()) return null
    val density = layoutInfo.density
    return when {
        crossesBezel() -> "off the edge"
        // The north mark is one letter and part of the drawing.
        layout.layoutInput.text.length > 1 && layout.shownSize() < MIN_FACE_TEXT_DP * density.density -> "too small"
        clock && positionInRoot.y + layout.getLineBottom(0) / 4 < CLOCK_DP * density.density * density.fontScale -> "under the clock"
        else -> null
    }
}

// The size in pixels after shrinking to fit. The layout only reports the size it started from, so compare the widths.
private fun TextLayoutResult.shownSize(): Float = with(layoutInput) {
    val full = MultiParagraphIntrinsics(text, style, placeholders, density, fontFamilyResolver).maxIntrinsicWidth
    with(density) { style.fontSize.toPx() } * multiParagraph.maxIntrinsicWidth / full
}

// The smallest size that can be read on the wrist, the height of the clock at the top, and one row of a list.
private const val MIN_FACE_TEXT_DP = 9.5f
private const val CLOCK_DP = 21f
private const val MIN_LIST_DP = 96f

// Letters rarely fill the corners of their line, so only the middle half of its height counts.
private fun SemanticsNode.crossesBezel(): Boolean {
    val layout = layout() ?: return false
    val screen = topmost.boundsInRoot
    return (0 until layout.lineCount).any { line ->
        val quarter = (layout.getLineBottom(line) - layout.getLineTop(line)) / 4
        listOf(layout.getLineLeft(line), layout.getLineRight(line)).any { x ->
            listOf(layout.getLineTop(line) + quarter, layout.getLineBottom(line) - quarter).any { y ->
                (positionInRoot + Offset(x, y) - screen.center).getDistance() > screen.width / 2
            }
        }
    }
}

private val SemanticsNode.topmost: SemanticsNode get() = generateSequence(this) { it.parent }.last()
