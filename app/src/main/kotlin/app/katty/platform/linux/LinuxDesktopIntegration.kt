package app.katty.platform.linux

import app.katty.core.ProcessCommandRunner
import app.katty.platform.DesktopIntegration
import app.katty.platform.UnknownDesktopIntegration
import app.katty.ui.WindowButtonLayout
import app.katty.ui.parseButtonLayout
import java.nio.file.Path
import kotlinx.coroutines.flow.Flow
import org.slf4j.LoggerFactory

/**
 * Linux: what the system has no implementation of yet is [UnknownDesktopIntegration]'s, and the buttons of a window are where GNOME's setting puts
 * them (`button-layout`, read with `gsettings`). A desktop without it (KDE, no `gsettings`) has [WindowButtonLayout.DEFAULT]. Whether the desktop is
 * dark is the settings portal's ([portalDarkAppearance]).
 */
internal object LinuxDesktopIntegration : DesktopIntegration by UnknownDesktopIntegration {
    private val logger = LoggerFactory.getLogger(LinuxDesktopIntegration::class.java)

    override fun windowButtonLayout(): WindowButtonLayout {
        val command = listOf("gsettings", "get", "org.gnome.desktop.wm.preferences", "button-layout")
        val result = ProcessCommandRunner.run(command, Path.of(System.getProperty("user.home")), GSETTINGS_TIMEOUT_MS)
        if (result == null || result.exitCode != 0) {
            logger.debug("No button layout from gsettings: the buttons of the windows are on the right")
            return WindowButtonLayout.DEFAULT
        }
        return parseButtonLayout(result.output)
    }

    override fun darkAppearance(): Flow<Boolean> = portalDarkAppearance()

    private const val GSETTINGS_TIMEOUT_MS = 2_000L
}
