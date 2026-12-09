package app.katty.platform.linux

import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder

/**
 * A connection of its own to the session bus of the user, which is where the desktop's services are (its portals, its file manager): the caller
 * closes it. It throws when there is no bus, and a `LinkageError` when a packaged runtime lacks a module of dbus-java: a caller catches `Throwable`.
 */
internal fun sessionBus(): DBusConnection = DBusConnectionBuilder.forSessionBus().withShared(false).build()
