package app.katty.core

/**
 * The data folders of XDG, where the desktop entries are (in their `applications` folder), in their order of precedence: `XDG_DATA_HOME` (else
 * `~/.local/share`), then `XDG_DATA_DIRS` (else `/usr/local/share:/usr/share`), then the folders of Flatpak and Snap that a session has in
 * `XDG_DATA_DIRS` and an application started otherwise (from a terminal of another session, a service) may not: their applications are found anyway.
 */
public fun xdgDataFolders(environment: Map<String, String>, home: String): List<String> {
    val home = home.trimEnd('/')
    val dataHome = environment["XDG_DATA_HOME"]?.takeIf { it.startsWith("/") } ?: "$home/.local/share"
    val dataDirs = environment["XDG_DATA_DIRS"]?.split(':')?.filter { it.startsWith("/") }?.takeIf { it.isNotEmpty() }
        ?: listOf("/usr/local/share", "/usr/share")
    val packaged = listOf("$home/.local/share/flatpak/exports/share", "/var/lib/flatpak/exports/share", "/var/lib/snapd/desktop")
    return (listOf(dataHome) + dataDirs + packaged).map { it.trimEnd('/') }.distinct()
}

/**
 * The `mimeapps.list` files that say which application is the default for a type, in their order of precedence (the specification of XDG's
 * associations): for each of the configuration folders (`XDG_CONFIG_HOME`, else `~/.config`, then `XDG_CONFIG_DIRS`, else `/etc/xdg`) then of the
 * `applications` folders of the [dataFolders], the lists of the desktops of `XDG_CURRENT_DESKTOP` (`ubuntu-mimeapps.list`, `gnome-mimeapps.list`)
 * then `mimeapps.list`.
 */
public fun mimeAppsLists(environment: Map<String, String>, home: String, dataFolders: List<String>): List<String> {
    val configHome = environment["XDG_CONFIG_HOME"]?.takeIf { it.startsWith("/") } ?: "${home.trimEnd('/')}/.config"
    val configDirs = environment["XDG_CONFIG_DIRS"]?.split(':')?.filter { it.startsWith("/") }?.takeIf { it.isNotEmpty() } ?: listOf("/etc/xdg")
    val desktops = environment["XDG_CURRENT_DESKTOP"]?.split(':')?.filter { it.isNotBlank() }?.map { it.lowercase() }.orEmpty()
    val names = desktops.map { "$it-mimeapps.list" } + "mimeapps.list"
    val folders = listOf(configHome) + configDirs + dataFolders.map { "$it/applications" }
    return folders.flatMap { folder -> names.map { "${folder.trimEnd('/')}/$it" } }
}

/**
 * The id of the desktop entry that is the default application of [type] (`x-scheme-handler/https`: the browser), from the contents of the
 * `mimeapps.list` files in their order of precedence ([lists], see [mimeAppsLists]): the first application that their `[Default Applications]`
 * groups name for it and that [isInstalled] (a list names several, in their order). `null` when none does.
 */
public fun defaultApplication(type: String, lists: List<String>, isInstalled: (String) -> Boolean): String? {
    for (text in lists) {
        var inDefaults = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith('[')) {
                inDefaults = line == "[Default Applications]"
                continue
            }
            if (!inDefaults || !line.startsWith("$type=")) continue
            val found = line.substringAfter('=').split(';').map { it.trim() }.filter { it.isNotEmpty() }.firstOrNull(isInstalled)
            if (found != null) return found
        }
    }
    return null
}
