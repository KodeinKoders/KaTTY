package app.katty.terminal.platform.linux

import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.Path

// What Linux says of its processes in /proc, read as files: no system call is needed. Each field is read on its own and is `null` or empty when it
// cannot be: a process that ends while it is read, and one of another user (`sudo vim`), whose current directory, executable and open files are
// not ours to read while its command line is.

private val PROC: Path = Path.of("/proc")

/**
 * What `/proc/<pid>/stat` says of a process that the terminal needs.
 *
 * @property name The name the kernel keeps (`comm`): the program's file name, cut at 15 bytes, or what the program renamed itself to.
 * @property parent The pid of its parent.
 * @property group Its process group.
 * @property session Its session.
 */
internal class ProcStat(val name: String, val parent: Int, val group: Int, val session: Int)

/**
 * Reads the line of `/proc/<pid>/stat`: the pid, the name in parentheses (which may hold spaces and parentheses itself: it ends at the last `)`),
 * then the fields separated by spaces, the state first. `null` when the line is not that.
 */
internal fun parseProcStat(line: String): ProcStat? {
    val open = line.indexOf('(')
    val close = line.lastIndexOf(')')
    if (open < 0 || close < open) return null
    val fields = line.substring(close + 1).trim().split(' ')
    // state, ppid, pgrp, session.
    if (fields.size < 4) return null
    return ProcStat(
        name = line.substring(open + 1, close),
        parent = fields[1].toIntOrNull() ?: return null,
        group = fields[2].toIntOrNull() ?: return null,
        session = fields[3].toIntOrNull() ?: return null,
    )
}

/** What `/proc/<pid>/stat` says of [pid], `null` when it is gone. */
internal fun procStat(pid: Int): ProcStat? = readText(PROC.resolve("$pid/stat"))?.let(::parseProcStat)

/** The arguments of [pid], `/proc/<pid>/cmdline`: each one ended by a null. Empty when it is gone, or a kernel thread. */
internal fun commandLine(pid: Int): List<String> = readText(PROC.resolve("$pid/cmdline"))?.let(::parseCommandLine).orEmpty()

/** The arguments of the content of a `cmdline` file. A program that rewrote them may have left nulls at their end, which are not arguments. */
internal fun parseCommandLine(text: String): List<String> = text.trimEnd('\u0000').takeIf { it.isNotEmpty() }?.split('\u0000').orEmpty()

/** Where the link [name] of [pid] goes (`cwd`, `exe`), `null` when it cannot be read. */
internal fun procLink(pid: Int, name: String): String? = link(PROC.resolve("$pid/$name"))

/** The pids of every process, which the folders of /proc are named after. */
internal fun allPids(): List<Int> = try {
    Files.newDirectoryStream(PROC).use { folders -> folders.mapNotNull { it.fileName.toString().toIntOrNull() } }
} catch (e: IOException) {
    emptyList()
} catch (e: DirectoryIteratorException) {
    emptyList()
}

/**
 * The files that [pid] has open: where the links of `/proc/<pid>/fd` go, when they are paths (not a pipe, a socket or an anonymous inode), at
 * most [limit]. A file that was deleted is said `/path (deleted)`: it is not a path any more, and is left out.
 */
internal fun openFiles(pid: Int, limit: Int): List<String> = try {
    Files.newDirectoryStream(PROC.resolve("$pid/fd")).use { links ->
        links.asSequence().mapNotNull(::link).filter { it.startsWith("/") && !it.endsWith(" (deleted)") }.take(limit).toList()
    }
} catch (e: IOException) {
    emptyList()
} catch (e: DirectoryIteratorException) {
    emptyList()
}

private fun readText(path: Path): String? = try {
    String(Files.readAllBytes(path), Charsets.UTF_8)
} catch (e: IOException) {
    null
}

private fun link(path: Path): String? = try {
    Files.readSymbolicLink(path).toString()
} catch (e: IOException) {
    null
} catch (e: UnsupportedOperationException) {
    null
}
