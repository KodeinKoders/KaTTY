package app.katty.terminal

// An address starts with its scheme and goes on until what cannot be in one.
private val URL = Regex("""(?:https?|ftp|file)://[^\s<>"`]+|mailto:[^\s<>"`]+""")

private const val TRAILING = ".,;:!?'\""

/**
 * The address in [text] that has the character at [index], or its range of characters, both ends included; `null` when the
 * character is not part of one.
 *
 * What ends a sentence is not part of the address: `see https://kodein.net.` is `https://kodein.net`. Nor is a closing
 * parenthesis or bracket that has no opening one in it, so `(https://kodein.net)` is the address and `https://x/a_(b)` still has its own.
 */
internal fun findUrl(text: String, index: Int): IntRange? {
    for (match in URL.findAll(text)) {
        if (match.range.first > index) return null
        val range = match.range.first until match.range.first + trimmedLength(match.value)
        if (index in range) return range
    }
    return null
}

// A path as tools print it: the characters of a file name but a space and a colon, after what cannot be in one (or nothing), and then a line
// and a column.
private val PATH = Regex("""(?<![^\s(\[<{"'`=,])([A-Za-z0-9._~@%+\-/]+)(?::(\d{1,9})(?::(\d{1,9}))?)?""")

// The same on Windows, where a path may start with its drive (`C:\…`, `C:/…`: the colon of a drive is one when a separator follows it, so that
// `a:12` is still the line 12 of `a`), and is separated by backslashes.
private val WINDOWS_PATH = Regex("""(?<![^\s(\[<{"'`=,])((?:[A-Za-z]:(?=[\\/]))?[A-Za-z0-9._~@%+\-/\\]+)(?::(\d{1,9})(?::(\d{1,9}))?)?""")

/**
 * A path that [findPath] found: its characters, [path] as it is written (absolute, from the home, or relative to a directory that is not known
 * here), and the [line] and [column] written after it, `null` when there are none.
 */
internal class PathMatch(val range: IntRange, val path: String, val line: Int?, val column: Int?)

/**
 * The path of a file or a folder in [text] that has the character at [index], with the line and the column that follow it, as compilers, test
 * runners and `grep -n` print them (`src/Foo.kt:42:5`, `Foo.java:42: error`), or a path alone (`git status`, `ls`: `src`, `Makefile`); `null`
 * when the character is not part of one. Whether it is there is not known here: any word with a letter may be one (not `12:34:56` nor `1.2.3`),
 * and only the ones that are on the disk are links. A space ends it (the paths that have one are [findPaths]'s), and so does what ends a
 * sentence, as for an address. On [windows], a path may start with a drive and have backslashes (`C:\src\Foo.kt:42`).
 */
internal fun findPath(text: String, index: Int, windows: Boolean = isWindows): PathMatch? {
    for (match in (if (windows) WINDOWS_PATH else PATH).findAll(text)) {
        if (match.range.first > index) return null
        val written = match.groups[1]!!.value
        val lineGroup = match.groups[2]
        // A path with no line may end a sentence: `see src/Foo.kt.`. A line ends the path, so what follows it is not part of it.
        val path = if (lineGroup == null) written.substring(0, trimmedLength(written)) else written
        val end = lineGroup?.let { match.range.last } ?: (match.range.first + path.length - 1)
        if (index > end || path.none { it.isLetter() }) continue
        val line = lineGroup?.value?.toInt()?.takeIf { it > 0 }
        val column = match.groups[3]?.value?.toInt()?.takeIf { it > 0 && line != null }
        return PathMatch(match.range.first..end, path, line, column)
    }
    return null
}

// A path that has spaces has this many words at most: each run of words is looked for on the disk, and a line of prose has many.
private const val MAX_PATH_WORDS = 8

/**
 * The paths in [text] that may have the character at [index], the longest first, which the disk decides between ([fileLink] takes the first that
 * is there). A path may have spaces: written as it is (`/Users/me/My Project/Foo.kt:12`, `My File.txt` as `ls` prints it, or in quotes), or with
 * the backslash of a shell before each (`My\ File.txt`, not on [windows], where it is a separator), and nothing in the text tells it from words
 * that follow one another. So each run of up to [MAX_PATH_WORDS] words of [findPath] separated by one space that has the character is one, the
 * space included; only its last word may have a line, which ends a path. The last is the word alone ([findPath]), when it is one.
 */
internal fun findPaths(text: String, index: Int, windows: Boolean = isWindows): List<PathMatch> {
    val alone = findPath(text, index, windows)
    val words = (if (windows) WINDOWS_PATH else PATH).findAll(text).toList()
    // The word that has the character, or the two around the space that it is.
    val after = words.indexOfFirst { it.range.last >= index }
    if (after < 0) return listOfNotNull(alone)
    val before = if (index >= words[after].range.first) after else after - 1
    if (before < 0 || (before != after && !joined(text, words[before], words[after], windows))) return listOfNotNull(alone)

    var first = before
    while (first > 0 && after - first + 1 < MAX_PATH_WORDS && joined(text, words[first - 1], words[first], windows)) first--
    var last = after
    while (last + 1 < words.size && last - before + 1 < MAX_PATH_WORDS && joined(text, words[last], words[last + 1], windows)) last++

    val spaced = ArrayList<PathMatch>()
    for (start in first..before) {
        for (end in after..last) {
            if (end == start || end - start + 1 > MAX_PATH_WORDS) continue
            spacedPath(text, index, words[start], words[end], windows)?.let { spaced += it }
        }
    }
    spaced.sortByDescending { it.range.last - it.range.first }
    return spaced + listOfNotNull(alone)
}

// Whether [a] and [b] are words of one path: one space between them, which a shell may have escaped, and no line after [a].
private fun joined(text: String, a: MatchResult, b: MatchResult, windows: Boolean): Boolean {
    if (a.groups[2] != null) return false
    val between = text.substring(a.range.last + 1, b.range.first)
    return between == " " || (!windows && between == "\\ ")
}

// The path from the word [first] to the word [last], with the line and the column of the last, or `null` when it has no letter or does not
// reach [index] once what ends a sentence is left out.
private fun spacedPath(text: String, index: Int, first: MatchResult, last: MatchResult, windows: Boolean): PathMatch? {
    val start = first.range.first
    val written = text.substring(start, last.groups[1]!!.range.last + 1)
    val lineGroup = last.groups[2]
    val kept = if (lineGroup == null) written.substring(0, trimmedLength(written)) else written
    val end = lineGroup?.let { last.range.last } ?: (start + kept.length - 1)
    val path = if (windows) kept else kept.replace("\\ ", " ")
    if (index > end || path.none { it.isLetter() }) return null
    val line = lineGroup?.value?.toInt()?.takeIf { it > 0 }
    val column = last.groups[3]?.value?.toInt()?.takeIf { it > 0 && line != null }
    return PathMatch(start..end, path, line, column)
}

private fun trimmedLength(url: String): Int {
    var end = url.length
    while (end > 0) {
        val last = url[end - 1]
        val trim = last in TRAILING ||
            (last == ')' && url.count(0, end, ')') > url.count(0, end, '(')) ||
            (last == ']' && url.count(0, end, ']') > url.count(0, end, '['))
        if (!trim) break
        end--
    }
    return end
}

private fun String.count(from: Int, to: Int, char: Char) = substring(from, to).count { it == char }
