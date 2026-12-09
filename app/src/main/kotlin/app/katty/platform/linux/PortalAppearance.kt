package app.katty.platform.linux

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.Variant
import org.slf4j.LoggerFactory

/**
 * Whether the desktop is dark, as the settings portal of freedesktop says it (`org.freedesktop.appearance` `color-scheme`: 1 is dark, 2 light, 0 no
 * preference, which is light), and again whenever it changes (its signal `SettingChanged`). GNOME, KDE and the other desktops that have the portal
 * say it there, and Skiko reads nothing on Linux.
 *
 * The flow ends without a value when the portal cannot be asked (no session bus, no portal, one too old to have the setting), and the caller then
 * reads the appearance another way. [connect] gives the connection to the bus, the session's by default, which the flow closes.
 */
internal fun portalDarkAppearance(
    connect: () -> DBusConnection = { DBusConnectionBuilder.forSessionBus().withShared(false).build() },
): Flow<Boolean> = callbackFlow {
    val connection = try {
        connect()
    } catch (e: Exception) {
        logger.info("No session bus: the theme of the system is not followed ({})", e.toString())
        close()
        return@callbackFlow
    }
    try {
        val handler = connection.addSigHandler(PortalSettings.SettingChanged::class.java) { signal ->
            if (signal.namespace == APPEARANCE && signal.key == COLOR_SCHEME) colorScheme(signal.value)?.let { trySend(it == DARK) }
        }
        val settings = connection.getRemoteObject(PORTAL_BUS_NAME, PORTAL_PATH, PortalSettings::class.java)
        val scheme = colorScheme(settings.ReadOne(APPEARANCE, COLOR_SCHEME))
        if (scheme == null) {
            handler.close()
            close()
        } else {
            trySend(scheme == DARK)
        }
    } catch (e: Exception) {
        logger.info("The settings portal does not say the color scheme: the theme of the system is not followed ({})", e.toString())
        close()
    }
    awaitClose { connection.close() }
}.distinctUntilChanged()

// The value of the setting, which is a uint32 in a variant (`ReadOne`, and the signal); a portal of version 1 has only `Read`, which wraps it in a
// second variant, and is not asked: it is older than the setting itself.
private fun colorScheme(value: Any?): Int? {
    val inner = (value as? Variant<*>)?.value ?: value
    return (inner as? Number)?.toInt()
}

/** The settings portal, of which only what is read here. */
@DBusInterfaceName("org.freedesktop.portal.Settings")
@Suppress("FunctionName") // D-Bus's names.
internal interface PortalSettings : DBusInterface {
    fun ReadOne(namespace: String, key: String): Variant<*>

    /** A setting that changed, with its new value. */
    class SettingChanged(path: String, val namespace: String, val key: String, val value: Variant<*>) : DBusSignal(path, namespace, key, value)
}

private val logger = LoggerFactory.getLogger("app.katty.platform.linux.PortalAppearance")

internal const val PORTAL_BUS_NAME = "org.freedesktop.portal.Desktop"
internal const val PORTAL_PATH = "/org/freedesktop/portal/desktop"
internal const val APPEARANCE = "org.freedesktop.appearance"
internal const val COLOR_SCHEME = "color-scheme"
private const val DARK = 1
