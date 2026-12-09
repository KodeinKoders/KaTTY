package app.katty.platform.linux

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant

/** The file chooser of the desktop, on a bus of the test's own with a portal of the test's own. */
class PortalFileChooserTest {
    private val bus = TestBus()

    @AfterTest
    fun stop() = bus.close()

    /** A portal that answers each request at once with [response] and [uri], before it returns the request's path, as a fast portal may. */
    private class Chooser(private val response: Int, private val uri: String?) : PortalFileChooser {
        lateinit var connection: DBusConnection
        val asked = mutableListOf<String>()

        private fun answer(kind: String, title: String, options: Map<String, Variant<*>>): DBusPath {
            // dbus-java gives an `ay` of a variant as a list or an array of bytes.
            val folder = when (val bytes = options["current_folder"]?.value) {
                is ByteArray -> String(bytes)
                is Array<*> -> String(bytes.map { it as Byte }.toByteArray())
                is List<*> -> String(bytes.map { it as Byte }.toByteArray())
                null -> null
                else -> "unexpected ${options["current_folder"]?.sig} ${bytes::class}"
            }
            asked += listOf(kind, title, folder, options["directory"]?.value, options["current_name"]?.value).joinToString("|")
            val path = "/org/freedesktop/portal/desktop/request/test/${options["handle_token"]!!.value}"
            val results = if (uri == null) emptyMap() else mapOf("uris" to Variant(arrayOf(uri)))
            connection.sendMessage(PortalRequest.Response(path, UInt32(response.toLong()), results))
            return DBusPath(path)
        }

        override fun OpenFile(parentWindow: String, title: String, options: Map<String, Variant<*>>) = answer("open", title, options)

        override fun SaveFile(parentWindow: String, title: String, options: Map<String, Variant<*>>) = answer("save", title, options)

        override fun getObjectPath(): String = PORTAL_PATH
    }

    private fun startChooser(response: Int, uri: String?): Chooser = Chooser(response, uri).apply {
        connection = bus.service(PORTAL_BUS_NAME)
        connection.exportObject(PORTAL_PATH, this)
    }

    @Test
    fun aFolderIsChosenAndItsPathGivenBack() {
        val chooser = startChooser(0, "file:///home/me/a%20project")
        val choice = assertNotNull(choosePortalFile("Add project folder", "/home/me", connect = bus::connect))
        assertEquals("/home/me/a project", choice.path)
        // The folder ends with NUL, as the portal wants it.
        assertEquals(listOf("open|Add project folder|/home/me\u0000|true|null"), chooser.asked)
    }

    @Test
    fun aFileToSaveIsAskedWithItsName() {
        val chooser = startChooser(0, "file:///home/me/Downloads/history.html")
        val choice = assertNotNull(choosePortalFile("Export", "/home/me/Downloads", save = true, name = "history.html", connect = bus::connect))
        assertEquals("/home/me/Downloads/history.html", choice.path)
        assertEquals(listOf("save|Export|/home/me/Downloads\u0000|null|history.html"), chooser.asked)
    }

    @Test
    fun aCancelIsAnAnswerAndNoOtherDialog() {
        startChooser(1, null)
        val choice = assertNotNull(choosePortalFile("Add project folder", null, connect = bus::connect))
        assertNull(choice.path)
    }

    @Test
    fun noPortalLetsTheCallerAsk() {
        bus.connect()
        assertNull(choosePortalFile("Add project folder", null, connect = bus::connect))
        assertNull(choosePortalFile("Add project folder", null) { error("No bus") })
    }
}
