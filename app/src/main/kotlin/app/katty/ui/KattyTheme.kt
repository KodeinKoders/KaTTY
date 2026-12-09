package app.katty.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.intui.standalone.theme.darkThemeDefinition
import org.jetbrains.jewel.intui.standalone.theme.default
import org.jetbrains.jewel.intui.standalone.styling.dark
import org.jetbrains.jewel.intui.standalone.styling.defaults
import org.jetbrains.jewel.intui.standalone.styling.light
import org.jetbrains.jewel.intui.standalone.theme.lightThemeDefinition
import org.jetbrains.jewel.intui.window.decoratedWindow
import org.jetbrains.jewel.intui.window.styling.dark
import org.jetbrains.jewel.intui.window.styling.defaults
import org.jetbrains.jewel.window.styling.DecoratedWindowColors
import org.jetbrains.jewel.window.styling.DecoratedWindowMetrics
import org.jetbrains.jewel.window.styling.DecoratedWindowStyle
import org.jetbrains.jewel.intui.window.styling.lightWithLightHeader
import org.jetbrains.jewel.ui.ComponentStyling
import org.jetbrains.jewel.ui.component.styling.LocalMenuStyle
import org.jetbrains.jewel.ui.component.styling.MenuIcons
import org.jetbrains.jewel.ui.component.styling.MenuStyle
import org.jetbrains.jewel.ui.icon.PathIconKey
import org.jetbrains.jewel.window.styling.TitleBarStyle

/**
 * Jewel's Int UI theme, light or dark, with the colors of the design next to it.
 *
 * The title bar's style is Jewel's, which the decorated window reads: the light one has a light header, as the design draws it. The window's
 * style is the border that Jewel draws around a window that is not maximized on Linux, where the window has no decoration: the color of the design's
 * lines ([windowStyle]).
 */
@Composable
fun KattyTheme(dark: Boolean, reducedMotion: Boolean = false, content: @Composable () -> Unit) {
    IntUiTheme(
        theme = if (dark) JewelTheme.darkThemeDefinition() else JewelTheme.lightThemeDefinition(),
        styling = ComponentStyling.default()
            .decoratedWindow(windowStyle = windowStyle(dark), titleBarStyle = if (dark) TitleBarStyle.dark() else TitleBarStyle.lightWithLightHeader())
            .provide(LocalMenuStyle provides menuStyle(dark)),
    ) {
        CompositionLocalProvider(
            LocalKattyColors provides if (dark) KattyColors.Dark else KattyColors.Light,
            LocalReducedMotion provides reducedMotion,
            content = content,
        )
    }
}

// The arrow of an item that opens a submenu. Jewel's menus name an icon of IntelliJ for it (`AllIconsKeys.General.ChevronRight`), which is in
// IntelliJ's own jar of icons and in none that Jewel brings: Jewel drew a gray square instead. It is the chevron of the design, which Jewel tints
// in the color of the item, so one file is enough for both themes.
private val SubmenuChevron = PathIconKey("app/katty/icons/chevron-right.svg", KattyIcon::class.java)

// Jewel's border of the window on Linux is a dark gray, #5A5D6B, which no window of GNOME has: those have a shadow and no border. KaTTY's window
// cannot have that shadow (an undecorated X11 window, which GNOME does not draw one for), so the border stays, as faint as the lines of the design.
private fun windowStyle(dark: Boolean): DecoratedWindowStyle {
    val line = if (dark) KattyColors.Dark.line else KattyColors.Light.line
    return DecoratedWindowStyle(DecoratedWindowColors(line, line), DecoratedWindowMetrics.defaults())
}

/** Jewel's style of the menus, with the arrow of a submenu that the application has ([SubmenuChevron]). */
private fun menuStyle(dark: Boolean): MenuStyle {
    val icons = MenuIcons.defaults(submenuChevron = SubmenuChevron)
    return if (dark) MenuStyle.dark(icons = icons) else MenuStyle.light(icons = icons)
}

