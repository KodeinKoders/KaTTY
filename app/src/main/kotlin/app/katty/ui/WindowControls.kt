package app.katty.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** A button of a window, as the desktop of Linux names them in its layout (`button-layout` of GNOME). */
enum class WindowButton { MINIMIZE, MAXIMIZE, CLOSE }

/** The buttons of a window on each side of its title bar, in their order from left to right. */
data class WindowButtonLayout(val start: List<WindowButton>, val end: List<WindowButton>) {
    companion object {
        /** What a desktop that says nothing has: the three buttons on the right, as Ubuntu and most desktops put them. */
        val DEFAULT = WindowButtonLayout(emptyList(), listOf(WindowButton.MINIMIZE, WindowButton.MAXIMIZE, WindowButton.CLOSE))
    }
}

/**
 * The layout that [text] says, as `gsettings get org.gnome.desktop.wm.preferences button-layout` gives it (in quotes or not): the buttons before the
 * colon are on the left, the ones after it on the right, and a layout with no colon is all on the left, as GTK reads it. What is no button of a window
 * (`appmenu`, `icon`, `spacer`, a name that is not known) is left out, and so is a button that is there already. An empty layout has no button, as in
 * GNOME.
 */
fun parseButtonLayout(text: String): WindowButtonLayout {
    val layout = text.trim().removeSurrounding("'").removeSurrounding("\"")
    val seen = HashSet<WindowButton>()
    fun side(part: String): List<WindowButton> = part.split(',').mapNotNull { name ->
        when (name.trim()) {
            "minimize" -> WindowButton.MINIMIZE
            "maximize" -> WindowButton.MAXIMIZE
            "close" -> WindowButton.CLOSE
            else -> null
        }?.takeIf(seen::add)
    }
    val colon = layout.indexOf(':')
    return if (colon < 0) WindowButtonLayout(side(layout), emptyList()) else WindowButtonLayout(side(layout.substring(0, colon)), side(layout.substring(colon + 1)))
}

/**
 * This layout with the three buttons, which KaTTY always shows (the user's choice: GNOME shows only the close button by default): the ones it lacks
 * are added on the side of the close button (the right when it has none), the minimize and maximize buttons before it on the right and after it on
 * the left, and the ones it has stay where they are.
 */
fun WindowButtonLayout.withAllButtons(): WindowButtonLayout {
    val missing = WindowButton.entries.filter { it !in start && it !in end }
    if (missing.isEmpty()) return this
    val left = WindowButton.CLOSE in start || WindowButton.CLOSE !in end && start.isNotEmpty() && end.isEmpty()
    return if (left) {
        copy(start = start + missing.sortedBy { if (it == WindowButton.CLOSE) -1 else it.ordinal })
    } else {
        val (close, others) = missing.partition { it == WindowButton.CLOSE }
        copy(end = others + end + close)
    }
}

// What a button takes in the title bar, and the round pastille in its middle, as Ubuntu's Yaru draws them (a 16 px symbolic icon with 4 px around
// it, as Adwaita's too).
private val BUTTON_SIZE = 34.dp
private val PASTILLE_SIZE = 24.dp
private val GLYPH_SIZE = 16.dp

// The pastille is the color of the title bar's text, this much of it at rest, under the pointer and pressed: Yaru's.
private const val REST_ALPHA = 0.10f
private const val HOVER_ALPHA = 0.15f
private const val PRESSED_ALPHA = 0.25f

// A window that is not the active one has its buttons dimmed.
private const val INACTIVE_ALPHA = 0.5f

/**
 * The [buttons] of a window as Ubuntu draws them (Yaru, the user's choice: Adwaita's glyphs, of strokes of 2 px, were too heavy for the rest of
 * KaTTY): round pastilles of the color of the title bar's text ([color]), with the thin symbolic glyph of each in the middle. The maximize button is left out of a window that cannot be resized, and is the restore button of a [maximized] one.
 */
@Composable
fun WindowControls(
    buttons: List<WindowButton>,
    color: Color,
    active: Boolean,
    maximized: Boolean,
    resizable: Boolean,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.alpha(if (active) 1f else INACTIVE_ALPHA), verticalAlignment = Alignment.CenterVertically) {
        for (button in buttons) {
            when (button) {
                WindowButton.MINIMIZE -> WindowControl("Minimize", color, onMinimize) { minimizeGlyph(it) }
                WindowButton.MAXIMIZE -> if (resizable) {
                    if (maximized) WindowControl("Restore", color, onToggleMaximize) { restoreGlyph(it) }
                    else WindowControl("Maximize", color, onToggleMaximize) { maximizeGlyph(it) }
                }
                WindowButton.CLOSE -> WindowControl("Close", color, onClose) { closeGlyph(it) }
            }
        }
    }
}

@Composable
private fun WindowControl(description: String, color: Color, onClick: () -> Unit, glyph: DrawScope.(Color) -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    val pressed by interactions.collectIsPressedAsState()
    val alpha = when {
        pressed -> PRESSED_ALPHA
        hovered -> HOVER_ALPHA
        else -> REST_ALPHA
    }
    Box(
        Modifier.size(BUTTON_SIZE)
            .hoverable(interactions)
            .clickable(interactions, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(PASTILLE_SIZE).background(color.copy(alpha = color.alpha * alpha), CircleShape), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(GLYPH_SIZE)) { glyph(color) }
        }
    }
}

// The glyphs are on a grid of 16, as Yaru's `window-*-symbolic` icons are drawn (their shapes, measured; not their files): lines of 1.
private fun DrawScope.unit(): Float = size.width / 16f

private fun DrawScope.minimizeGlyph(color: Color) {
    val u = unit()
    drawRect(color, Offset(4 * u, 10 * u), Size(8 * u, u))
}

private fun DrawScope.maximizeGlyph(color: Color) {
    val u = unit()
    // A square from 4 to 12 with a side of 1: a stroke of 1 along the square from 4.5 to 11.5.
    drawRect(color, Offset(4.5f * u, 4.5f * u), Size(7 * u, 7 * u), style = Stroke(u))
}

private fun DrawScope.restoreGlyph(color: Color) {
    val u = unit()
    // The window in front, a square of 6 at the bottom left, and the corner of the one behind it, at half its color.
    drawRect(color, Offset(4.5f * u, 6.5f * u), Size(5 * u, 5 * u), style = Stroke(u))
    val behind = Path().apply {
        moveTo(6 * u, 4 * u)
        lineTo(12 * u, 4 * u)
        lineTo(12 * u, 10 * u)
        lineTo(11 * u, 10 * u)
        lineTo(11 * u, 5 * u)
        lineTo(6 * u, 5 * u)
        close()
    }
    drawPath(behind, color.copy(alpha = color.alpha * 0.5f))
}

private fun DrawScope.closeGlyph(color: Color) {
    val u = unit()
    // Two strokes of 1.25 from corner to corner of the square from 4 to 12, cut square at their ends.
    val stroke = 1.25f * u
    val inset = 4.354f * u
    val far = 16 * u - inset
    drawLine(color, Offset(inset, inset), Offset(far, far), stroke, StrokeCap.Butt)
    drawLine(color, Offset(far, inset), Offset(inset, far), stroke, StrokeCap.Butt)
}

/** The padding between the buttons on a side of the title bar and the edge of the window, as libadwaita's header bar has. */
fun Modifier.windowControlsEdge(start: Boolean): Modifier = if (start) padding(start = 4.dp) else padding(end = 4.dp)
