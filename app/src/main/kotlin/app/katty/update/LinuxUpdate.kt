package app.katty.update

import app.katty.core.AppVersion
import app.katty.core.KATTY_LINUX_SIGNING_KEY
import app.katty.core.MinisignException
import app.katty.core.MinisignPublicKey
import app.katty.core.UpdateTarget
import app.katty.core.UpdateUnavailable
import app.katty.core.verifyMinisign
import app.katty.terminal.withoutLauncherVariables
import org.slf4j.LoggerFactory
import java.io.IOException
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.ValueLayout
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

private val logger = LoggerFactory.getLogger("app.katty.update.LinuxUpdate")

/** Where the copy of Linux that runs updates itself, or why it cannot. */
internal sealed interface LinuxLocation {
    /** The installed copy ([app]) and its menu entry. The new version waits next to it, in [staged], on the same file system. */
    data class Installed(val app: Path, val desktopEntry: Path) : LinuxLocation {
        val staged: Path get() = app.resolveSibling(".${app.fileName}.update")
    }

    data class Unavailable(val reason: UpdateUnavailable) : LinuxLocation
}

/** Only the installed copy updates itself: one that runs from elsewhere offers to install itself instead ([LinuxInstaller]). */
internal fun locateLinuxInstallation(running: LinuxCopy? = runningLinuxCopy(), places: LinuxPlaces = LinuxPlaces.of()): LinuxLocation =
    when (linuxInstallPlace(running, places)) {
        is LinuxInstallPlace.Installed ->
            if (Files.isWritable(places.app.parent)) LinuxLocation.Installed(places.app, places.desktopEntry)
            else LinuxLocation.Unavailable(UpdateUnavailable.READ_ONLY)
        else -> LinuxLocation.Unavailable(UpdateUnavailable.NOT_PACKAGED)
    }

/**
 * The installed copy of Linux: the archive is checked with its signature of minisign, by KaTTY's key ([KATTY_LINUX_SIGNING_KEY]), and unpacked
 * next to the installed copy ([LinuxLocation.Installed.staged]), which it is exchanged with when the application quits ([swapBundles] with
 * `renameat2`); the process that waits for it to have exited then deletes the previous version and opens the new one when asked.
 */
internal class LinuxInstallation(
    override val target: UpdateTarget,
    private val location: LinuxLocation,
    private val updates: Path,
    private val key: MinisignPublicKey = MinisignPublicKey.parse(KATTY_LINUX_SIGNING_KEY),
    private val othersRunFrom: (Path) -> Boolean = { processesRunningFrom(it).isNotEmpty() },
    private val finish: (pid: Long, LinuxExitStep, log: Path) -> Unit = { pid, step, log -> startLinuxFinisher(pid, step, log) },
    private val exchange: (Path, Path) -> Int = ::renameExchange,
) : Installation {
    override val unavailable: UpdateUnavailable? get() = (location as? LinuxLocation.Unavailable)?.reason

    override fun downloadPath(version: AppVersion): Path = updates.resolve(target.fileName(version))

    override fun takeBack(current: AppVersion?): AppVersion? {
        val installed = location as? LinuxLocation.Installed ?: return null
        val staged = installed.staged
        if (!Files.exists(staged, LinkOption.NOFOLLOW_LINKS)) return null
        // Its signature was checked when it was unpacked, in a folder that is the user's as much as the installed copy is.
        val version = linuxCopyOf(staged)?.version
        if (version != null && current != null && version > current) return version
        logger.info("Deleting {}: it is not a newer version", staged)
        try {
            deleteTree(staged)
        } catch (e: IOException) {
            logger.warn("Could not delete {}", staged, e)
        }
        return null
    }

    override fun stage(download: Path, version: AppVersion, signature: String?) {
        val installed = location as? LinuxLocation.Installed ?: throw UpdateRejected("the application cannot update itself")
        val name = target.fileName(version)
        if (signature == null) throw UpdateRejected("the archive has no signature")
        val signed = try {
            verifyMinisign(download, signature, key)
        } catch (e: MinisignException) {
            throw UpdateRejected("the archive is not signed by Kodein (${e.message})")
        }
        // The trusted comment names the archive that was signed: another archive of Kodein (an older version, another processor) is not this one.
        if (signed != name) throw UpdateRejected("the signature is the one of $signed, not of $name")

        val unpacked = installed.app.resolveSibling(".${installed.app.fileName}.unpack")
        deleteTree(unpacked)
        Files.createDirectories(unpacked)
        try {
            untar(download, unpacked)
            val copy = linuxCopyOf(unpacked.resolve("KaTTY-$version"))
            if (copy == null || copy.version != version) throw UpdateRejected("the archive does not hold KaTTY $version")
            if (!Files.isExecutable(copy.launcher)) throw UpdateRejected("the launcher of KaTTY $version is not executable")
            deleteTree(installed.staged)
            Files.move(copy.folder, installed.staged, StandardCopyOption.ATOMIC_MOVE)
            logger.info("KaTTY {} is ready in {}", version, installed.staged)
        } finally {
            try {
                deleteTree(unpacked)
            } catch (e: IOException) {
                logger.warn("Could not delete {}", unpacked, e)
            }
        }
    }

    override fun installAtExit(version: AppVersion, relaunch: Boolean): Boolean {
        val installed = location as? LinuxLocation.Installed ?: return false
        // Another KaTTY that runs from the folder would go on from files that are deleted: the update waits for a quit when none does.
        if (othersRunFrom(installed.app)) {
            logger.info("KaTTY {} is not installed: another KaTTY runs from {}", version, installed.app)
            return false
        }
        return try {
            swapBundles(installed.staged, installed.app, RENAME_EXCHANGE_UNSUPPORTED, exchange)
            logger.info("KaTTY {} is installed in {}", version, installed.app)
            // The menu entry as the new version writes it, when it is still KaTTY's.
            if (desktopEntryLaunches(installed.desktopEntry, installed.app)) {
                linuxCopyOf(installed.app)?.let { copy ->
                    try {
                        writeDesktopEntry(installed.desktopEntry, copy)
                    } catch (e: IOException) {
                        logger.warn("Could not write {}", installed.desktopEntry, e)
                    }
                }
            }
            val launcher = launcherOf(installed.app).takeIf { relaunch }
            finish(ProcessHandle.current().pid(), LinuxExitStep.Replace(installed.staged, launcher), updates.resolve("install.log"))
            true
        } catch (e: Exception) {
            logger.warn("Could not install KaTTY {}", version, e)
            false
        }
    }
}

/** Unpacks the archive [archive] into [folder] with the system's `tar`, which keeps the permissions and the links. */
private fun untar(archive: Path, folder: Path) {
    val builder = ProcessBuilder("tar", "-xzf", archive.toString(), "-C", folder.toString(), "--no-same-owner")
        .redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null")))
        .redirectErrorStream(true)
    withoutLauncherVariables(builder.environment())
    val process = builder.start()
    val output = process.inputStream.bufferedReader().readText()
    if (!process.waitFor(2, TimeUnit.MINUTES)) {
        process.destroyForcibly()
        throw IOException("the archive could not be unpacked in time")
    }
    if (process.exitValue() != 0) throw IOException("the archive could not be unpacked: ${output.trim().lines().lastOrNull().orEmpty()}")
}

// What renameat2 answers when the file system, or the kernel, cannot exchange two names: two renames are done instead.
private const val EINVAL = 22
private const val ENOSYS = 38
private const val EOPNOTSUPP = 95
private val RENAME_EXCHANGE_UNSUPPORTED = setOf(EINVAL, ENOSYS, EOPNOTSUPP)

// renameat2's flag that exchanges the two names (linux/fs.h), and the descriptor that stands for the current folder.
private const val RENAME_EXCHANGE = 2
private const val AT_FDCWD = -100

/** `renameat2(from, to, RENAME_EXCHANGE)` through FFM (glibc 2.28): 0, or the `errno` of its failure. */
internal fun renameExchange(from: Path, to: Path): Int = Arena.ofConfined().use { arena ->
    val linker = Linker.nativeLinker()
    val errnoLayout = Linker.Option.captureStateLayout()
    val renameat2 = linker.downcallHandle(
        linker.defaultLookup().find("renameat2").orElse(null) ?: return@use ENOSYS,
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT),
        Linker.Option.captureCallState("errno"),
    )
    val state = arena.allocate(errnoLayout)
    val result = renameat2.invoke(state, AT_FDCWD, arena.allocateFrom(from.toString()), AT_FDCWD, arena.allocateFrom(to.toString()), RENAME_EXCHANGE) as Int
    if (result == 0) 0 else errnoLayout.varHandle(MemoryLayout.PathElement.groupElement("errno")).get(state, 0L) as Int
}
