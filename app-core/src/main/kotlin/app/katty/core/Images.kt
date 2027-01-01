package app.katty.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * The extensions of the files that a click opens as an image ([isImageFile]), case ignored: the formats of pixels that the image viewers of the
 * systems show. Not SVG, which is text that is often edited in an IDE, and goes to the IDEs as any other file.
 */
public val IMAGE_EXTENSIONS: Set<String> = setOf("avif", "bmp", "gif", "heic", "heif", "ico", "jpeg", "jpg", "png", "tif", "tiff", "webp")

/** Whether the file at [path] is an image, by its extension ([IMAGE_EXTENSIONS]): a folder never is, whatever its name. */
public fun isImageFile(path: String, directory: Boolean): Boolean = !directory && File(path).extension.lowercase() in IMAGE_EXTENSIONS

/**
 * The real path of the image at [path], which the image viewer of the system is given: `null` when it is not a regular file whose own name is an
 * image's too. The name that was clicked is the program's text, and a link `x.png` to a script or an application would be opened by its target's
 * type, which runs it: what is opened is the file that the links lead to, and only when it is an image itself. It reads the disk.
 */
public fun realImagePath(path: String): String? = try {
    val real = Path.of(path).toRealPath()
    real.toString().takeIf { Files.isRegularFile(real) && isImageFile(it, directory = false) }
} catch (_: IOException) {
    null
} catch (_: InvalidPathException) {
    null
}

/**
 * What opens an image whose path is clicked in a terminal, instead of the IDEs: the application that the system has for its type, or the file manager,
 * which shows it selected in its folder (as [Ide.FINDER] does a file).
 */
public enum class ImageOpener {
    DEFAULT_VIEWER,
    FILE_MANAGER;

    /** What the user is shown: the file manager is named as [Ide.FINDER] is on this system (the Finder, File Explorer, Files). */
    public val displayName: String get() = when (this) {
        DEFAULT_VIEWER -> "Default image viewer"
        FILE_MANAGER -> Ide.FINDER.displayName
    }

    public companion object {
        /** The opener called [name], as [Workspace.imageOpener] keeps it: `null` for none, and for a name that this version does not know. */
        public fun named(name: String?): ImageOpener? = entries.firstOrNull { it.name == name }
    }
}
