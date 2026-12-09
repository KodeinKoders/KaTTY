package app.katty.terminal.platform.linux

import app.katty.terminal.ForegroundCommand
import app.katty.terminal.platform.ProcessInspector
import app.katty.terminal.platform.PtyControl
import app.katty.terminal.platform.TerminalPlatform
import app.katty.terminal.platform.posix.PosixPtyControl
import app.katty.terminal.platform.posix.TermiosLayout
import app.katty.terminal.platform.posix.foregroundGroup
import app.katty.terminal.platform.posix.ioctl
import app.katty.terminal.platform.posix.killProcess
import app.katty.terminal.platform.posix.masterOf
import app.katty.terminal.platform.posix.readHostName
import com.pty4j.PtyProcess
import org.slf4j.LoggerFactory
import java.lang.foreign.Arena
import java.lang.foreign.Linker
import java.lang.foreign.ValueLayout

private val logger = LoggerFactory.getLogger("app.katty.terminal.platform.linux.LinuxTerminalPlatform")

// The longest name that Linux keeps of a process (`TASK_COMM_LEN` less its null): a longer one is cut there.
private const val COMM_LENGTH = 15

// The most open files that are read of a process.
private const val MAX_OPEN_FILES = 16_384

// `TIOCGPTN`, `_IOR('T', 0x30, unsigned int)`: the number of the slave of a pty, from its master. The same on x86_64 and aarch64 (measured).
private const val TIOCGPTN = 0x80045430L

/** Linux: the pty of a Unix system with glibc's values, and the programs as /proc tells them. */
internal object LinuxTerminalPlatform : TerminalPlatform {
    override val pty: PtyControl = PosixPtyControl(
        // `struct termios` of glibc, the same on x86_64 and aarch64 (measured: 60 bytes, `c_lflag` at 12): four flag words of 4 bytes (the
        // local ones are the fourth), the line discipline, 32 control characters, and two speeds of 4 bytes. ECHO and ICANON are asm-generic's.
        termios = TermiosLayout(size = 60, localFlagsOffset = 12, localFlagsBytes = 4, echo = 0x8, canonical = 0x2),
        // `TIOCSWINSZ` of asm-generic.
        setWindowSize = 0x5414L,
    )

    override val processes: ProcessInspector = object : ProcessInspector {
        override fun foregroundProcessName(process: PtyProcess): String? = guarded("the foreground process") {
            val group = masterOf(process)?.let(::foregroundGroup)?.takeIf { it > 0 } ?: return@guarded null
            processName(group)
        }

        override fun foregroundCommand(process: PtyProcess): ForegroundCommand? = guarded("the command of the foreground process") {
            val fd = masterOf(process) ?: return@guarded null
            val shell = process.pid().toInt()
            val group = foregroundGroup(fd)
            if (group <= 0 || group == shell) return@guarded null
            val argv = commandLine(group)
            if (argv.isEmpty()) return@guarded null
            val members = allPids().mapNotNull { pid -> procStat(pid)?.takeIf { it.group == group }?.let { pid to it } }
            ForegroundCommand(
                pid = group,
                argv = argv,
                directory = procLink(group, "cwd"),
                startedAtMillis = startTime(group),
                // The shell starts every program of a pipeline itself, in one group: more than one member of the group is its child.
                pipeline = members.count { (_, stat) -> stat.parent == shell } > 1,
                executable = procLink(group, "exe")?.removeSuffix(" (deleted)"),
                groupPids = members.map { it.first },
                tty = ptyNumber(fd)?.let { "pts/$it" },
            )
        }

        override fun sessionPids(session: Int, since: Long): List<Int> =
            if (session <= 0) emptyList() else allPids().filter { pid -> procStat(pid)?.session == session }

        override fun kill(pid: Int) = killProcess(pid)

        override fun openFilePaths(pid: Int): List<String> = openFiles(pid, MAX_OPEN_FILES)
    }

    override fun hostName(): String? = readHostName()
}

/**
 * The name of the program [pid] runs (`emacs`, `zsh`), as the kernel keeps it. That name is cut at 15 bytes: a longer one is taken from the
 * executable, or the first argument, whose file name starts with it. A program may rename itself (`pi`), which the kernel's name says.
 */
internal fun processName(pid: Int): String? {
    // The executable and the command line before the name: a child that runs its program between the reads is then taken for one that has not
    // yet, and asked again at the next poll, rather than named after the thread that forked it.
    val executable = procLink(pid, "exe")
    val arguments = commandLine(pid)
    val stat = procStat(pid) ?: return null
    if (stat.parent == ThisProcess.pid && executable != null && executable == ThisProcess.executable && arguments == ThisProcess.arguments) return null
    val name = stat.name.removePrefix("-").takeIf { it.isNotEmpty() } ?: return null
    if (name.toByteArray().size < COMM_LENGTH) return name
    val candidates = listOfNotNull(procLink(pid, "exe")?.removeSuffix(" (deleted)"), commandLine(pid).firstOrNull()?.removePrefix("-"))
    return candidates.map { it.substringAfterLast('/') }.firstOrNull { it.startsWith(name) } ?: name
}

// pty4j forks the program of a terminal from a thread of this JVM, and until the child runs it, it is a copy of this process with the name of
// that thread (`PtyProcess Reap`, measured: a child of this JVM, with its executable): such a child has not started its program yet. A program
// that runs the same Java in a terminal is not one: it has a command line of its own.
private object ThisProcess {
    val pid: Int = ProcessHandle.current().pid().toInt()
    val executable: String? = procLink(pid, "exe")
    val arguments: List<String> = commandLine(pid)
}

private fun startTime(pid: Int): Long =
    ProcessHandle.of(pid.toLong()).flatMap { it.info().startInstant() }.map { it.toEpochMilli() }.orElse(0L)

/** The number of the slave of the pty whose master is [fd] (`3` for `/dev/pts/3`), `null` when it cannot be known. */
private fun ptyNumber(fd: Int): Int? = try {
    Arena.ofConfined().use { arena ->
        val number = arena.allocate(ValueLayout.JAVA_INT)
        val state = arena.allocate(Linker.Option.captureStateLayout())
        if (ioctl.invokeExact(state, fd, TIOCGPTN, number) as Int == 0) number.get(ValueLayout.JAVA_INT, 0) else null
    }
} catch (e: Throwable) {
    null
}

@Volatile
private var warned = false

// What is asked of every terminal, often, never throws: the first failure is logged.
private inline fun <T> guarded(what: String, read: () -> T?): T? = try {
    read()
} catch (e: Throwable) {
    if (!warned) {
        warned = true
        logger.warn("Could not read {} of a pty", what, e)
    }
    null
}
