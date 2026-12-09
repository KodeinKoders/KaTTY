package app.katty.platform.linux

import app.katty.core.DesktopEntry
import app.katty.core.parseDesktopEntry
import app.katty.core.xdgDataFolders
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("app.katty.platform.linux.DesktopEntries")

/** The data folders of XDG of this session ([xdgDataFolders]). */
internal fun dataFolders(): List<String> = xdgDataFolders(System.getenv(), System.getProperty("user.home"))

/**
 * The desktop entries of the `applications` folders of the [folders], in their order of precedence: an id that two folders have is the first one's
 * (the user's own entry hides the system's). The id is the path under `applications`, its slashes as dashes, without `.desktop`. A file that cannot
 * be read is left out. It reads the disk: not for the UI thread.
 */
internal fun desktopEntries(folders: List<String> = dataFolders()): List<DesktopEntry> {
    val entries = LinkedHashMap<String, DesktopEntry>()
    for (folder in folders) {
        val applications = Path.of(folder, "applications")
        if (!applications.isDirectory()) continue
        try {
            Files.walk(applications, MAX_DEPTH).use { files ->
                for (file in files.filter { it.extension == "desktop" && Files.isRegularFile(it) }.sorted().toList()) {
                    val id = applications.relativize(file).toString().removeSuffix(".desktop").replace('/', '-')
                    if (id in entries) continue
                    val entry = runCatching { parseDesktopEntry(id, file.readText()) }.getOrNull() ?: continue
                    entries[id] = entry
                }
            }
        } catch (e: Exception) {
            logger.debug("Could not read the applications of {}", applications, e)
        }
    }
    return entries.values.toList()
}

// The applications of a data folder are in it or in a folder of it (`applications/kde/…`), not deeper.
private const val MAX_DEPTH = 3
