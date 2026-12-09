package app.katty.platform.linux

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopEntriesTest {
    private val root = Files.createTempDirectory("katty-desktop-entries")

    @AfterTest
    fun delete() {
        root.toFile().deleteRecursively()
    }

    private fun entry(folder: String, path: String, text: String) {
        val file = root.resolve(folder).resolve("applications").resolve(path)
        file.parent.createDirectories()
        file.writeText("[Desktop Entry]\n$text\n")
    }

    @Test
    fun theFirstFolderHidesTheEntriesOfTheSameIdAndTheIdsOfSubfoldersHaveDashes() {
        entry("user", "code.desktop", "Name=Mine\nHidden=true")
        entry("system", "code.desktop", "Name=Visual Studio Code\nExec=code %F")
        entry("system", "kde/kate.desktop", "Name=Kate\nExec=kate")
        entry("system", "notes.txt", "Name=Not an entry")

        val entries = desktopEntries(listOf(root.resolve("user").toString(), root.resolve("none").toString(), root.resolve("system").toString()))

        assertEquals(listOf("code" to false, "kde-kate" to true), entries.map { it.id to it.shown })
        assertEquals("Mine", entries.first().name)
    }

    @Test
    fun aFolderWithNoApplicationsGivesNothing() {
        assertEquals(emptyList(), desktopEntries(listOf(Path.of(root.toString(), "nothing").toString())))
    }
}
