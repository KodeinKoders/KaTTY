package app.katty.platform.linux

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import org.junit.Assume.assumeTrue

/**
 * The settings portal, on a bus of the test's own (`dbus-daemon`, skipped where there is none) with a portal of the test's own. The bus has a
 * configuration of its own, with no services: the session's one starts the system's portal when its name is asked for, which is not what is tested.
 */
class PortalAppearanceTest {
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

    @AfterTest
    fun stop() {
        connections.forEach { runCatching { it.close() } }
        daemon?.destroy()
        daemon?.waitFor(5, TimeUnit.SECONDS)
        config.delete()
    }

    private fun connect(): DBusConnection {
        assumeTrue("No dbus-daemon", address != null)
        return DBusConnectionBuilder.forAddress(address).withShared(false).build().also { connections += it }
    }

    private class Portal(var scheme: Int) : PortalSettings {
        override fun ReadOne(namespace: String, key: String): Variant<*> =
            if (namespace == APPEARANCE && key == COLOR_SCHEME) Variant(UInt32(scheme.toLong())) else error("Not a setting: $namespace $key")

        override fun getObjectPath(): String = PORTAL_PATH
    }

    private fun startPortal(scheme: Int): DBusConnection = connect().apply {
        requestBusName(PORTAL_BUS_NAME)
        exportObject(PORTAL_PATH, Portal(scheme))
    }

    @Test
    fun theColorSchemeOfThePortalIsReadThenFollowed() = runBlocking {
        val portal = startPortal(scheme = 1)
        val values = Channel<Boolean>(Channel.UNLIMITED)
        val follower = launch { portalDarkAppearance(::connect).collect { values.send(it) } }
        withTimeout(TIMEOUT_MS) {
            assertEquals(true, values.receive())
            portal.sendMessage(PortalSettings.SettingChanged(PORTAL_PATH, APPEARANCE, COLOR_SCHEME, Variant(UInt32(2))))
            assertEquals(false, values.receive())
            // Another setting of the portal says nothing of the theme; no preference (0) is light, which it already is.
            portal.sendMessage(PortalSettings.SettingChanged(PORTAL_PATH, APPEARANCE, "accent-color", Variant(UInt32(1))))
            portal.sendMessage(PortalSettings.SettingChanged(PORTAL_PATH, APPEARANCE, COLOR_SCHEME, Variant(UInt32(0))))
            portal.sendMessage(PortalSettings.SettingChanged(PORTAL_PATH, APPEARANCE, COLOR_SCHEME, Variant(UInt32(1))))
            assertEquals(true, values.receive())
        }
        follower.cancel()
    }

    @Test
    fun aBusWithNoPortalEndsTheFlowWithNoValue() = runBlocking {
        connect()
        assertEquals(emptyList(), withTimeout(TIMEOUT_MS) { portalDarkAppearance(::connect).toList() })
    }

    @Test
    fun noBusEndsTheFlowWithNoValue() = runBlocking {
        val values = withTimeout(TIMEOUT_MS) { portalDarkAppearance { error("No bus") }.toList() }
        assertEquals(emptyList(), values)
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L

        fun dbusDaemon(): String? = System.getenv("PATH").orEmpty().split(File.pathSeparator)
            .map { File(it, "dbus-daemon") }.firstOrNull { it.canExecute() }?.path
    }
}
