package app.katty.terminal.compose

import java.io.File
import java.net.URI
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class LinkActionTest {
    private val directory = Files.createTempDirectory("katty-links").toFile()

    @AfterTest
    fun cleanUp() {
        directory.deleteRecursively()
    }

    private fun file(name: String, folder: Boolean = false) = directory.resolve(name).also { if (folder) it.mkdirs() else it.writeText("x") }

    @Test
    fun addressesOfTheWebAndMailAreOpenedByTheSystem() {
        for (url in listOf("https://example.com/a?b=c", "http://example.com", "ftp://example.com/f", "mailto:me@example.com")) {
            assertEquals(LinkAction.Browse(URI(url)), linkAction(url))
        }
    }

    @Test
    fun aFileIsShownInItsFolderOrItsFolderIsOpenedAndTheFileNever() {
        val script = file("deploy.sh")
        val all = { _: java.awt.Desktop.Action -> true }
        assertEquals(RevealRoute.Explorer, revealRoute(script, windows = true, supports = all))
        assertEquals(RevealRoute.BrowseFileDirectory, revealRoute(script, windows = false, supports = all))
        // Linux: AWT cannot select a file in its folder, and the folder is opened.
        val noSelection = { action: java.awt.Desktop.Action -> action != java.awt.Desktop.Action.BROWSE_FILE_DIR }
        assertEquals(RevealRoute.OpenFolder(directory.absoluteFile), revealRoute(script, windows = false, supports = noSelection))
        assertEquals(RevealRoute.None, revealRoute(script, windows = false, supports = { false }))
    }

    // The path of [file] in a `file://` address, as a program writes it: on Windows its drive after a slash, and slashes (`/C:/Users/me`).
    private fun addressPath(file: File): String = if (isWindows) "/" + file.path.replace('\\', '/') else file.path

    @Test
    fun aFileIsShownInTheFinderAndNeverOpened() {
        // An application, a script that the Finder would run, and a plain file: none is opened.
        val application = file("Tool.app", folder = true)
        val script = file("run.command")
        val text = file("notes.txt")

        assertEquals(LinkAction.Reveal(application), linkAction(application.toURI().toString()))
        assertEquals(LinkAction.Reveal(script), linkAction(script.toURI().toString()))
        assertEquals(LinkAction.Reveal(text), linkAction("file://localhost${addressPath(text)}"))
    }

    @Test
    fun aWebPageIsOpenedInTheBrowser() {
        val page = file("index.html")
        val short = file("old.HTM")

        assertEquals(LinkAction.BrowsePage(page), linkAction(page.toURI().toString()))
        assertEquals(LinkAction.BrowsePage(short), linkAction("file://localhost${addressPath(short)}"))
    }

    @Test
    fun aFolderThatLooksLikeAWebPageIsStillOnlyShown() {
        val folder = file("docs.html", folder = true)

        assertEquals(LinkAction.Reveal(folder), linkAction(folder.toURI().toString()))
    }

    @Test
    fun aWebPageThatCannotBeShownIsRefused() {
        assertIs<LinkAction.Refuse>(linkAction("file://${File(directory, "missing.html").path}"))
        assertIs<LinkAction.Refuse>(linkAction("file://other-host${directory.path}/index.html"))
    }

    @Test
    fun aFolderIsOpenedInTheFinder() {
        val folder = file("project", folder = true)

        assertEquals(LinkAction.OpenFolder(folder), linkAction(folder.toURI().toString()))
        // Its name is percent-encoded in the address.
        val spaced = file("my project", folder = true)
        assertEquals(LinkAction.OpenFolder(spaced), linkAction("file://${addressPath(spaced).replace(" ", "%20")}"))
    }

    @Test
    fun whatCannotBeShownIsRefused() {
        assertIs<LinkAction.Refuse>(linkAction("file://${File(directory, "missing").path}"))
        assertIs<LinkAction.Refuse>(linkAction("file://other-host${directory.path}"))
        assertIs<LinkAction.Refuse>(linkAction("javascript:alert(1)"))
        assertIs<LinkAction.Refuse>(linkAction("x-man-page://ls"))
        assertIs<LinkAction.Refuse>(linkAction("not an address"))
    }
}
