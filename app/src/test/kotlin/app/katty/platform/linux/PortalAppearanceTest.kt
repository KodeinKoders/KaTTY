package app.katty.platform.linux

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant

/** The settings portal, on a bus of the test's own with a portal of the test's own. */
class PortalAppearanceTest {
    private val bus = TestBus()

    @AfterTest
    fun stop() = bus.close()

    private fun connect(): DBusConnection = bus.connect()

    private class Portal(var scheme: Int) : PortalSettings {
        override fun ReadOne(namespace: String, key: String): Variant<*> =
            if (namespace == APPEARANCE && key == COLOR_SCHEME) Variant(UInt32(scheme.toLong())) else error("Not a setting: $namespace $key")

        override fun getObjectPath(): String = PORTAL_PATH
    }

    private fun startPortal(scheme: Int): DBusConnection = bus.service(PORTAL_BUS_NAME).apply { exportObject(PORTAL_PATH, Portal(scheme)) }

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
    }
}
