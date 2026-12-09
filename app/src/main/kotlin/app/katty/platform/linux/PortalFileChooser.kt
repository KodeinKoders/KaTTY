package app.katty.platform.linux

import java.awt.EventQueue
import java.awt.Toolkit
import java.net.URI
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.DBusSigHandler
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import org.slf4j.LoggerFactory

/** What the chooser of the desktop answered: [path] is the file or the folder chosen, `null` when the user cancelled. */
internal class PortalChoice(val path: String?)

/**
 * Asks for a folder ([save] `false`) or where a file is saved ([save] `true`, proposing [name]) with the file chooser of the desktop, through its
 * portal (`org.freedesktop.portal.FileChooser`: GNOME's or KDE's own dialog, the one that the other applications of the desktop show), opened on
 * [folder]. `null` when the desktop has no such portal (the call failed: no bus, no portal, one older than version 3 for a folder), and the caller asks
 * with its own dialog; a [PortalChoice] otherwise, whatever the user answered.
 *
 * The portal answers with a signal once the user has, so the call does not block the UI thread: on it, a secondary loop of AWT dispatches the events
 * meanwhile, as a modal dialog does, but the window is not blocked, so a second question while one is open is answered at once with a cancel. The
 * dialog is not attached to the window (no `parent_window`: the X11 id of the window is not exposed by AWT). A portal that never answers leaves the
 * caller waiting.
 */
internal fun choosePortalFile(
    title: String,
    folder: String?,
    save: Boolean = false,
    name: String? = null,
    connect: () -> DBusConnection = ::sessionBus,
): PortalChoice? {
    if (!asking.compareAndSet(false, true)) return PortalChoice(null)
    try {
        val answer = CompletableFuture<PortalChoice?>()
        Thread.ofPlatform().daemon().name("katty-file-chooser").start { answer.complete(ask(title, folder, save, name, connect)) }
        if (EventQueue.isDispatchThread()) {
            val loop = Toolkit.getDefaultToolkit().systemEventQueue.createSecondaryLoop()
            // Exited by an event of its own, which is dispatched once the loop has been entered, even when the answer came before.
            answer.whenComplete { _, _ -> EventQueue.invokeLater { loop.exit() } }
            loop.enter()
        }
        return answer.join()
    } finally {
        asking.set(false)
    }
}

private val asking = AtomicBoolean(false)

private fun ask(title: String, folder: String?, save: Boolean, name: String?, connect: () -> DBusConnection): PortalChoice? = try {
    connect().use { connection ->
        // The answers that come, by the path of their request: one may come before the call that made the request has returned.
        val responses = ConcurrentHashMap<String, CompletableFuture<PortalRequest.Response>>()
        fun response(path: String) = responses.computeIfAbsent(path) { CompletableFuture() }
        connection.addSigHandler(PortalRequest.Response::class.java, DBusSigHandler { response(it.path).complete(it) })

        val chooser = connection.getRemoteObject(PORTAL_BUS_NAME, PORTAL_PATH, PortalFileChooser::class.java)
        val options = buildMap<String, Variant<*>> {
            put("handle_token", Variant("katty_" + UUID.randomUUID().toString().replace("-", "")))
            put("modal", Variant(true))
            if (folder != null) put("current_folder", Variant((folder + "\u0000").toByteArray()))
            if (save) name?.let { put("current_name", Variant(it)) } else put("directory", Variant(true))
        }
        val request = if (save) chooser.SaveFile("", title, options) else chooser.OpenFile("", title, options)
        val answer = response(request.path).join()
        when (answer.response.toInt()) {
            0 -> PortalChoice(uris(answer.results["uris"]?.value).firstOrNull()?.let { Path.of(URI(it)).toString() })
            else -> PortalChoice(null)
        }
    }
} catch (e: Throwable) {
    logger.info("The file chooser of the desktop could not be asked ({})", e.toString())
    null
}

private fun uris(value: Any?): List<String> = when (value) {
    is Array<*> -> value.filterIsInstance<String>()
    is List<*> -> value.filterIsInstance<String>()
    else -> emptyList()
}

private val logger = LoggerFactory.getLogger("app.katty.platform.linux.PortalFileChooser")

/** The file chooser's portal, of which only what is called here; each call gives the path of a [PortalRequest], which answers it. */
@DBusInterfaceName("org.freedesktop.portal.FileChooser")
@Suppress("FunctionName") // D-Bus's names.
internal interface PortalFileChooser : DBusInterface {
    fun OpenFile(parentWindow: String, title: String, options: Map<String, @JvmSuppressWildcards Variant<*>>): DBusPath

    fun SaveFile(parentWindow: String, title: String, options: Map<String, @JvmSuppressWildcards Variant<*>>): DBusPath
}

/** A request of a portal, which answers once with [Response]: 0 when it was done, 1 when the user cancelled, 2 otherwise. */
@DBusInterfaceName("org.freedesktop.portal.Request")
internal interface PortalRequest : DBusInterface {
    class Response(path: String, val response: UInt32, val results: Map<String, @JvmSuppressWildcards Variant<*>>) :
        DBusSignal(path, response, results)
}
