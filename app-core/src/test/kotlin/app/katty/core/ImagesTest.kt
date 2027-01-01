package app.katty.core

import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImagesTest {
    @Test
    fun anImageIsKnownByItsExtensionWhateverItsCase() {
        for (name in listOf("a.png", "b.jpg", "c.jpeg", "d.gif", "e.webp", "f.tiff", "g.tif", "h.bmp", "i.heic", "j.avif", "k.ico", "Capture.PNG", "photo.JPeg")) {
            assertTrue(isImageFile("/Users/me/Pictures/$name", directory = false), name)
        }
    }

    @Test
    fun anSvgAFolderAndAFileWithoutExtensionAreNoImages() {
        assertFalse(isImageFile("/Users/me/logo.svg", directory = false), "Text, edited in an IDE")
        assertFalse(isImageFile("/Users/me/assets.png", directory = true), "A folder, whatever its name")
        assertFalse(isImageFile("/Users/me/png", directory = false))
        assertFalse(isImageFile("/Users/me/Foo.kt", directory = false))
    }

    private val folder = createTempDirectory("katty-images")

    @AfterTest
    fun deleteFolder() {
        folder.toFile().deleteRecursively()
    }

    @Test
    fun anImageOnTheDiskIsOpenedByItsRealPath() {
        val image = folder.resolve("Capture d’écran.png").createFile()

        assertEquals(image.toRealPath().toString(), realImagePath(image.toString()))
    }

    @Test
    fun aMissingFileAndAFolderNamedAsAnImageAreNotOpened() {
        val directory = folder.resolve("icons.png").createDirectory()

        assertNull(realImagePath(folder.resolve("missing.png").toString()))
        assertNull(realImagePath(directory.toString()))
    }

    @Test
    fun aLinkNamedAsAnImageIsOpenedOnlyWhenItLeadsToAnImage() {
        val script = folder.resolve("run.command").createFile()
        val image = folder.resolve("real.jpg").createFile()
        val toScript = folder.resolve("innocent.png").createSymbolicLinkPointingTo(script)
        val toImage = folder.resolve("other.png").createSymbolicLinkPointingTo(image)

        assertNull(realImagePath(toScript.toString()), "Its target would be run")
        assertEquals(image.toRealPath().toString(), realImagePath(toImage.toString()), "The image that it leads to")
    }

    @Test
    fun anOpenerIsReadByItsNameAndAnUnknownOneIsNone() {
        assertEquals(ImageOpener.DEFAULT_VIEWER, ImageOpener.named("DEFAULT_VIEWER"))
        assertEquals(ImageOpener.FILE_MANAGER, ImageOpener.named("FILE_MANAGER"))
        assertNull(ImageOpener.named("GIMP"))
        assertNull(ImageOpener.named(null))
    }

    @Test
    fun theFileManagerIsNamedAsTheFinderOfTheIdesIs() {
        assertEquals("Default image viewer", ImageOpener.DEFAULT_VIEWER.displayName)
        assertEquals(Ide.FINDER.displayName, ImageOpener.FILE_MANAGER.displayName)
    }
}
