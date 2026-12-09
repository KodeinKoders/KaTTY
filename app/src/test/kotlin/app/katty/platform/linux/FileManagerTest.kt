package app.katty.platform.linux

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The file manager of the desktop, on a bus of the test's own with a file manager of the test's own. */
class FileManagerTest {
    private val bus = TestBus()
    private val directory = Files.createTempDirectory("katty file manager").toRealPath()

    @AfterTest
    fun stop() {
        bus.close()
        directory.toFile().deleteRecursively()
    }

    private class Manager : FileManager1 {
        val calls = mutableListOf<String>()

        override fun ShowItems(uris: Array<String>, startupId: String) {
            calls += "items " + uris.joinToString()
        }

        override fun ShowFolders(uris: Array<String>, startupId: String) {
            calls += "folders " + uris.joinToString()
        }

        override fun getObjectPath(): String = FILE_MANAGER_PATH
    }

    @Test
    fun aFileIsShownSelectedAndAFolderOpenedByTheirAddresses() {
        val manager = Manager()
        bus.service(FILE_MANAGER_BUS_NAME).exportObject(FILE_MANAGER_PATH, manager)
        val file = directory.resolve("a file.txt").also { Files.writeString(it, "x") }

        assertTrue(showInFileManager(file.toString(), connect = bus::connect))
        assertTrue(showInFileManager(directory.toString(), open = true, connect = bus::connect))

        // The addresses are escaped: a space is %20.
        val address = "file://" + directory.toString().replace(" ", "%20")
        assertEquals(listOf("items $address/a%20file.txt", "folders $address/"), manager.calls)
    }

    @Test
    fun aBusWithNoFileManagerSaysSo() {
        bus.connect()
        assertFalse(showInFileManager(directory.toString(), connect = bus::connect))
    }

    @Test
    fun noBusSaysSo() {
        assertFalse(showInFileManager(directory.toString()) { error("No bus") })
    }
}
