package app.katty.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import app.katty.platform.desktopIntegration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skiko.SystemTheme
import org.jetbrains.skiko.currentSystemTheme
import org.slf4j.LoggerFactory

// How often the appearance of the system is read again where Skiko reads it: what Compose does in its windows.
private const val SYSTEM_THEME_POLL_MS = 1_000L

// How long the start waits for the desktop to say whether it is dark, before the first window is drawn.
private const val FIRST_READING_TIMEOUT_MS = 1_000L

/**
 * Whether the system is dark now, for the first window: read before it is drawn, so that a dark desktop does not show it light for a moment. It
 * waits for the desktop (a second at most) where the desktop says it itself (on Linux, through D-Bus): not for the UI thread.
 */
fun readSystemDark(): Boolean {
    val desktop = desktopAppearance() ?: return currentSystemTheme == SystemTheme.DARK
    return runBlocking { withTimeoutOrNull(FIRST_READING_TIMEOUT_MS) { runCatching { desktop.first() }.getOrNull() } } ?: false
}

// What the desktop says, as [rememberSystemDark] and [readSystemDark] read it: a desktop that cannot even be asked (a class that the runtime of the
// package lacks) is one that says nothing, and Skiko is read.
private fun desktopAppearance(): Flow<Boolean>? = try {
    desktopIntegration.darkAppearance()?.catch { LoggerFactory.getLogger("app.katty.ui.SystemTheme").info("The desktop's appearance failed", it) }
} catch (e: Throwable) {
    LoggerFactory.getLogger("app.katty.ui.SystemTheme").info("The desktop's appearance cannot be read", e)
    null
}

/**
 * Whether the system is dark, followed while [follow] is true, so that the application follows the system when its appearance changes: what the
 * desktop says when it says it itself (on Linux, the settings portal and its signal), else Skiko's reading, again every second. [initial] is the
 * value until the first reading ([readSystemDark]).
 *
 * Compose's `isSystemInDarkTheme()` reads Skiko only inside a window (it is given there by the window's scene), and the theme of the application is
 * decided outside them, where it read the appearance once and kept it; and Skiko knows nothing of the desktop of Linux.
 */
@Composable
fun rememberSystemDark(follow: Boolean, initial: Boolean): State<Boolean> = produceState(initial, follow) {
    if (!follow) return@produceState
    // A desktop that could not be asked ends its flow: Skiko is read then.
    desktopAppearance()?.flowOn(Dispatchers.IO)?.collect { dark -> value = dark }
    while (true) {
        value = withContext(Dispatchers.IO) { currentSystemTheme == SystemTheme.DARK }
        delay(SYSTEM_THEME_POLL_MS)
    }
}
