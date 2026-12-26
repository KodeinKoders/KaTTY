package app.katty.platform.linux

import java.io.File
import java.util.concurrent.TimeUnit
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.junit.Assume.assumeTrue

/**
 * A D-Bus bus of a test's own (`dbus-daemon`), on which it puts the services of the desktop that it plays (a portal, a file manager), so that what
 * KaTTY asks the desktop is tested without the user's. A test that connects to it is skipped where there is no `dbus-daemon`. The bus has a
 * configuration of its own, with no services: the session's one starts the system's portal when its name is asked for, which is not what is tested.
 * [close] stops it and closes every connection that [connect] made.
 */
internal class TestBus : AutoCloseable {
    private val config: File = File.createTempFile("katty-dbus", ".conf").apply {
        deleteOnExit()
        writeText(
            """
            <!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-Bus Bus Configuration 1.0//EN"
              "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd">
            <busconfig>
              <type>session</type>
              <listen>unix:tmpdir=${System.getProperty("java.io.tmpdir")}</listen>
              <auth>EXTERNAL</auth>
              <policy context="default">
                <allow send_destination="*"/>
                <allow own="*"/>
                <allow receive_sender="*"/>
              </policy>
            </busconfig>
            """.trimIndent(),
        )
    }
    private val daemon: Process? = dbusDaemon()?.let { ProcessBuilder(it, "--config-file=${config.path}", "--nofork", "--print-address").start() }
    private val address: String? = daemon?.inputReader()?.readLine()
    private val connections = mutableListOf<DBusConnection>()

    /** A new connection to the bus, which [close] closes; the test is skipped when there is no bus, except on the CI of Linux, which has one. */
    fun connect(): DBusConnection {
        if (System.getenv("CI") != null && System.getProperty("os.name").startsWith("Linux")) check(address != null) { "No dbus-daemon on the CI" }
        assumeTrue("No dbus-daemon", address != null)
        return synchronized(connections) { DBusConnectionBuilder.forAddress(address).withShared(false).build().also { connections += it } }
    }

    /** A connection that owns [name], for a service of the test. */
    fun service(name: String): DBusConnection = connect().apply { requestBusName(name) }

    override fun close() {
        synchronized(connections) {
            for (connection in connections) {
                try {
                    connection.close()
                } catch (_: Exception) {
                    // Closed already, with its bus: what is left of it goes with the daemon.
                }
            }
        }
        daemon?.destroy()
        daemon?.waitFor(5, TimeUnit.SECONDS)
        config.delete()
    }

    private companion object {
        fun dbusDaemon(): String? = System.getenv("PATH").orEmpty().split(File.pathSeparator)
            .map { File(it, "dbus-daemon") }.firstOrNull { it.canExecute() }?.path
    }
}
