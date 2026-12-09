package app.katty.platform.linux

import java.nio.file.Path
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.interfaces.DBusInterface
import org.slf4j.LoggerFactory

/**
 * Shows [path] in the file manager of the desktop, through its D-Bus interface (`org.freedesktop.FileManager1`, which GNOME's Files, KDE's Dolphin
 * and the others have): a file or a folder selected in its folder (`ShowItems`), or, for [open], the folder itself opened (`ShowFolders`). Nothing
 * is run. Whether the desktop took it: `false` when there is no bus or no file manager on it, and the caller does something else.
 */
internal fun showInFileManager(path: String, open: Boolean = false, connect: () -> DBusConnection = ::sessionBus): Boolean = try {
    connect().use { connection ->
        val manager = connection.getRemoteObject(FILE_MANAGER_BUS_NAME, FILE_MANAGER_PATH, FileManager1::class.java)
        val uris = arrayOf(Path.of(path).toAbsolutePath().toUri().toASCIIString())
        if (open) manager.ShowFolders(uris, "") else manager.ShowItems(uris, "")
        true
    }
} catch (e: Throwable) {
    logger.info("The file manager of the desktop could not show {} ({})", path, e.toString())
    false
}

/** The file manager's interface, of which only what is called here. The second argument is a startup notification id, which KaTTY has none of. */
@DBusInterfaceName("org.freedesktop.FileManager1")
@Suppress("FunctionName") // D-Bus's names.
internal interface FileManager1 : DBusInterface {
    fun ShowItems(uris: Array<String>, startupId: String)

    fun ShowFolders(uris: Array<String>, startupId: String)
}

private val logger = LoggerFactory.getLogger("app.katty.platform.linux.FileManager")

internal const val FILE_MANAGER_BUS_NAME = "org.freedesktop.FileManager1"
internal const val FILE_MANAGER_PATH = "/org/freedesktop/FileManager1"
