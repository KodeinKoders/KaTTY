package app.katty.core

/**
 * What a desktop entry of Linux says of the application it launches (a `.desktop` file of the `applications` folder of one of the data folders of
 * XDG), of its `[Desktop Entry]` group: its id (its path under `applications`, the slashes as dashes, without `.desktop`), its `Name`, its `Exec`,
 * its `TryExec`, and whether it is shown (`NoDisplay`, `Hidden`, a `Type` that is not `Application`).
 */
public data class DesktopEntry(
    val id: String,
    val name: String?,
    val exec: String?,
    val tryExec: String? = null,
    val shown: Boolean = true,
)

/**
 * The desktop entry of [text], the content of the file of [id], from its `[Desktop Entry]` group alone (an action, `[Desktop Action …]`, runs
 * something else), its values unescaped (`\s`, `\n`, `\t`, `\r`, `\\`); `null` when it has no such group. A localized key (`Name[fr]`) is not the key.
 */
public fun parseDesktopEntry(id: String, text: String): DesktopEntry? {
    var inEntry = false
    var found = false
    val values = HashMap<String, String>()
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith('#')) continue
        if (line.startsWith('[')) {
            inEntry = line == "[Desktop Entry]"
            found = found || inEntry
            continue
        }
        if (!inEntry) continue
        val equals = line.indexOf('=').takeIf { it > 0 } ?: continue
        values.putIfAbsent(line.substring(0, equals).trim(), unescapeDesktopValue(line.substring(equals + 1).trim()))
    }
    if (!found) return null
    val shown = values["NoDisplay"] != "true" && values["Hidden"] != "true" && (values["Type"] ?: "Application") == "Application"
    return DesktopEntry(id, values["Name"], values["Exec"], values["TryExec"], shown)
}

private fun unescapeDesktopValue(value: String): String = buildString {
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c == '\\' && i + 1 < value.length) {
            when (val next = value[i + 1]) {
                's' -> append(' ')
                'n' -> append('\n')
                't' -> append('\t')
                'r' -> append('\r')
                '\\' -> append('\\')
                else -> append(c).append(next)
            }
            i += 2
        } else {
            append(c)
            i++
        }
    }
}

/**
 * The words of the command line of an `Exec` key, as the specification of desktop entries reads it: split at spaces, a word in double quotes kept
 * whole (`\"`, `` \` ``, `\$` and `\\` in it are the character), without its field codes (`%f`, `%U`…: where the launcher puts the files, which
 * the caller adds itself; `%%` is `%`) and without the markers of Flatpak's file forwarding (`@@`, `@@u`), which would give the sandbox the file
 * and change its path (an IDE is then given `file:line` arguments that are no files): a Flatpak IDE reads the files of the host only when it was
 * given the right to, which Flathub's IDEs are (`--filesystem=host`, not checked on an installation). `null` for a line that cannot be read (a
 * quote that is not closed).
 */
public fun parseExec(exec: String): List<String>? =
    execWords(exec)?.filterNot { it in FILE_FORWARDING || FIELD_CODE.matches(it) }?.map { it.replace("%%", "%") }

/**
 * The command of an `Exec` key that opens [file] (an absolute path): its field code of a file or an address takes it (`%f`, `%F` the path, `%u`,
 * `%U` its `file:` address), the markers of Flatpak's file forwarding are kept around it (`@@u %u @@`: Flatpak gives the sandbox that file, which a
 * Flatpak browser cannot read otherwise), the other field codes are dropped, and the file is added at the end when the line has no place for it.
 * `null` for a line that cannot be read.
 */
public fun execWithFile(exec: String, file: String): List<String>? {
    val words = execWords(exec) ?: return null
    var placed = false
    val command = words.mapNotNull { word ->
        when {
            word in FILE_FORWARDING -> word
            FIELD_CODE.matches(word) -> when (word[1]) {
                // One file: a second field code of a file is dropped.
                'f', 'F' -> file.takeUnless { placed }.also { placed = true }
                'u', 'U' -> fileUri(file).takeUnless { placed }.also { placed = true }
                else -> null
            }
            else -> word.replace("%%", "%")
        }
    }
    return if (placed) command else command.filterNot { it in FILE_FORWARDING } + file
}

private fun execWords(exec: String): List<String>? {
    val words = ArrayList<String>()
    val word = StringBuilder()
    var inWord = false
    var quoted = false
    var i = 0
    while (i < exec.length) {
        val c = exec[i]
        when {
            quoted && c == '\\' && i + 1 < exec.length && exec[i + 1] in "\"`$\\" -> {
                word.append(exec[i + 1])
                i++
            }
            c == '"' -> {
                quoted = !quoted
                inWord = true
            }
            !quoted && c == ' ' -> {
                if (inWord) words += word.toString()
                word.clear()
                inWord = false
            }
            else -> {
                word.append(c)
                inWord = true
            }
        }
        i++
    }
    if (quoted) return null
    if (inWord) words += word.toString()
    return words
}

// A field code alone in its word: the files and addresses (`%f %F %u %U`), the icon, the name and the location (`%i %c %k`), and the deprecated ones.
private val FIELD_CODE = Regex("%[fFuUickdDnNvm]")

// What Flatpak puts around the files that it forwards to the sandbox.
private val FILE_FORWARDING = setOf("@@", "@@u")

/**
 * What runs the application of the command [words]: the name of the program (its file, without its folder), after `env` and its variables, and,
 * when the program is `flatpak run`, the id of the Flatpak application (the first word after `run` that is not an option).
 */
public data class LinuxProgram(val name: String, val flatpakId: String? = null)

/** The program that [words] run (see [LinuxProgram]); `null` when there is none. */
public fun linuxProgramOf(words: List<String>): LinuxProgram? {
    var rest = words
    if (rest.firstOrNull()?.substringAfterLast('/') == "env") rest = rest.drop(1).dropWhile { it.startsWith("-") || ENV_ASSIGNMENT.matches(it) }
    val program = rest.firstOrNull()?.substringAfterLast('/')?.takeIf { it.isNotEmpty() } ?: return null
    if (program == "flatpak") {
        val run = rest.indexOf("run").takeIf { it > 0 } ?: return LinuxProgram(program)
        return LinuxProgram(program, rest.drop(run + 1).firstOrNull { !it.startsWith("-") })
    }
    return LinuxProgram(program)
}

private val ENV_ASSIGNMENT = Regex("[A-Za-z_][A-Za-z0-9_]*=.*")

/**
 * What the map of [detectLinuxIdes] keeps for an IDE: the words of the command that runs it, in one string (separated by NUL, which no path or
 * argument has), so that the platform's API, which keeps a string for each IDE, can give them back ([linuxLauncherWords]).
 */
public fun linuxLauncher(words: List<String>): String = words.joinToString("\u0000")

/** The words of a launcher that [linuxLauncher] made. */
public fun linuxLauncherWords(launcher: String): List<String> = launcher.split('\u0000')

/**
 * The IDEs that are installed on Linux, with the command that runs each ([linuxLauncher]), in the order of [Ide]: a script of JetBrains Toolbox
 * named after one of its [Ide.linuxPrograms] ([toolboxScript] finds it), then the first of the shown desktop [entries] (in their order of precedence)
 * whose program is one of its [Ide.linuxPrograms] or whose Flatpak id is one of its [Ide.flatpakIds], and whose `TryExec` is there ([isInstalled]);
 * when two IDEs run the same program (`idea`), the longest of their [Ide.editionNames] that starts the entry's `Name` decides, as on Windows, and
 * the first of them when it names none; then a program of the `PATH` ([onPath]). The file manager ([Ide.FINDER]) is always there: [fileManager] is what it is kept as.
 */
public fun detectLinuxIdes(
    entries: List<DesktopEntry>,
    toolboxScript: (String) -> String?,
    onPath: (String) -> String?,
    isInstalled: (String) -> Boolean,
    fileManager: String,
): Map<Ide, String> {
    val claimed = HashMap<Ide, List<String>>()
    for (entry in entries) {
        if (!entry.shown) continue
        if (entry.tryExec != null && !isInstalled(entry.tryExec)) continue
        val words = entry.exec?.let(::parseExec)?.takeIf { it.isNotEmpty() } ?: continue
        val program = linuxProgramOf(words) ?: continue
        val candidates = Ide.entries.filter { ide ->
            if (program.flatpakId != null) program.flatpakId in ide.flatpakIds else program.name in ide.linuxPrograms
        }
        fun nameLength(ide: Ide) = ide.editionNames.filter { entry.name.orEmpty().startsWith(it, ignoreCase = true) }.maxOfOrNull { it.length }
        // An entry whose name says no edition is the first of the IDEs that run its program (`idea` is IntelliJ IDEA).
        val ide = candidates.filter { nameLength(it) != null }.maxByOrNull { nameLength(it)!! } ?: candidates.firstOrNull() ?: continue
        claimed.putIfAbsent(ide, words)
    }
    return buildMap {
        for (ide in Ide.entries) {
            if (ide == Ide.FINDER) {
                put(ide, fileManager)
                continue
            }
            // A script or a program on the `PATH` says no edition: its name is the first IDE's that runs it (`idea` is IntelliJ IDEA's).
            val names = ide.linuxPrograms.filter { name -> Ide.entries.first { name in it.linuxPrograms } == ide }
            val words = names.firstNotNullOfOrNull(toolboxScript)?.let { listOf(it) }
                ?: claimed[ide]
                ?: names.firstNotNullOfOrNull(onPath)?.let { listOf(it) }
                ?: continue
            put(ide, linuxLauncher(words))
        }
    }
}

/**
 * The command that opens the file or the [directory] at [path] (absolute: it starts with `/`, so that no tool takes it for an option) at its [line]
 * and [column] in [ide], which [launcher] runs ([linuxLauncher]), on Linux. It is never given to a shell. The file manager is not opened this way.
 */
public fun linuxOpenFileCommand(ide: Ide, launcher: String, path: String, line: Int?, column: Int?, directory: Boolean = false): List<String> {
    require(path.startsWith("/")) { "The path of the file is absolute, not $path" }
    require(ide != Ide.FINDER) { "The file manager is asked through D-Bus" }
    return launcherOpenFileCommand(ide, linuxLauncherWords(launcher), path, line, column, directory)
}

/** The `file` address of an absolute path of Linux, its spaces and the characters that are not ASCII escaped, whatever system reads it. */
internal fun fileUri(path: String): String = java.net.URI("file", "", path, null).toASCIIString()
