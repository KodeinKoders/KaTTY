package app.katty

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import app.katty.core.isLinux
import app.katty.platform.desktopIntegration
import app.katty.ui.KattyIcon
import app.katty.ui.WindowButtonLayout
import app.katty.ui.WindowControls
import app.katty.ui.windowControlsEdge
import app.katty.ui.withAllButtons
import java.awt.Frame
import java.awt.event.WindowEvent
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.window.styling.defaults
import org.jetbrains.jewel.ui.icon.PathIconKey
import org.jetbrains.jewel.window.DecoratedWindowScope
import org.jetbrains.jewel.window.DecoratedWindowState
import org.jetbrains.jewel.window.TitleBar
import org.jetbrains.jewel.window.TitleBarScope
import org.jetbrains.jewel.window.defaultTitleBarStyle
import org.jetbrains.jewel.window.styling.LocalTitleBarStyle
import org.jetbrains.jewel.window.styling.TitleBarIcons
import org.jetbrains.jewel.window.styling.TitleBarMetrics
import org.jetbrains.jewel.window.styling.TitleBarStyle

/** The buttons of the windows, on the side where the desktop puts them, all three of them: what Linux's title bars draw ([KattyTitleBar]). */
internal object WindowButtons {
    /** The layout in use, [WindowButtonLayout.DEFAULT] until the desktop has been asked. */
    var layout: WindowButtonLayout by mutableStateOf(WindowButtonLayout.DEFAULT)
        private set

    /** Asks the desktop again, for a setting that changed: it may start a program, not on the UI thread. The three buttons are always there. */
    fun refresh() {
        layout = desktopIntegration.windowButtonLayout().withAllButtons()
    }
}

// What Jewel's own buttons show on Linux: nothing. Given no size, they still painted their icons beside it (seen in the VM).
private val NoIcon = PathIconKey("app/katty/icons/none.svg", KattyIcon::class.java)

/**
 * Jewel's title bar, with the buttons of the window that the system has. Jewel draws them itself on Linux, where the window has no decoration,
 * and draws Windows' there: on Linux its own are given no size and no icon (they are still composed, take no room, get no click and show nothing)
 * and the buttons of GNOME ([WindowControls]) are put first on their side, where the desktop puts them ([WindowButtons]), which Jewel's layout of a
 * title bar puts at the edge.
 */
@Composable
internal fun DecoratedWindowScope.KattyTitleBar(
    style: TitleBarStyle = JewelTheme.defaultTitleBarStyle,
    content: @Composable TitleBarScope.(DecoratedWindowState) -> Unit,
) {
    if (!isLinux) {
        TitleBar(style = style, content = content)
        return
    }
    val bare = remember(style) {
        val metrics = style.metrics
        TitleBarStyle(
            style.colors, TitleBarMetrics.defaults(metrics.height, metrics.gradientStartX, metrics.gradientEndX, titlePaneButtonSize = DpSize.Zero),
            TitleBarIcons(NoIcon, NoIcon, NoIcon, NoIcon), style.dropdownStyle, style.iconButtonStyle, style.paneButtonStyle, style.paneCloseButtonStyle,
        )
    }
    val layout = WindowButtons.layout
    val window = window
    // Jewel gives this style to its close button only: the others read the theme's, which is this one too, so that none of them takes room. The
    // content of the bar gets the theme's back.
    CompositionLocalProvider(LocalTitleBarStyle provides bare) {
        TitleBar(style = bare) { state ->
            for ((buttons, start) in listOf(layout.start to true, layout.end to false)) {
                if (buttons.isEmpty()) continue
                WindowControls(
                    buttons, style.colors.content, active = state.isActive, maximized = state.isMaximized, resizable = window.isResizable,
                    onMinimize = { window.extendedState = Frame.ICONIFIED },
                    onToggleMaximize = { window.extendedState = if (state.isMaximized) Frame.NORMAL else Frame.MAXIMIZED_BOTH },
                    // As Jewel's: the window's own handler decides (the question of quitting, the board's geometry).
                    onClose = { window.dispatchEvent(WindowEvent(window, WindowEvent.WINDOW_CLOSING)) },
                    modifier = Modifier.align(if (start) Alignment.Start else Alignment.End).windowControlsEdge(start),
                )
            }
            CompositionLocalProvider(LocalTitleBarStyle provides style) { content(state) }
        }
    }
}
