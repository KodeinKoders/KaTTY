package app.katty.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinuxDesktopTest {
    @Test
    fun theDataFoldersAreTheUsersThenTheSystemsThenFlatpaksAndSnaps() {
        assertEquals(
            listOf(
                "/home/me/.local/share", "/usr/local/share", "/usr/share",
                "/home/me/.local/share/flatpak/exports/share", "/var/lib/flatpak/exports/share", "/var/lib/snapd/desktop",
            ),
            xdgDataFolders(emptyMap(), "/home/me/"),
        )
        assertEquals(
            listOf("/data", "/usr/share/ubuntu", "/var/lib/snapd/desktop", "/home/me/.local/share/flatpak/exports/share", "/var/lib/flatpak/exports/share"),
            xdgDataFolders(mapOf("XDG_DATA_HOME" to "/data", "XDG_DATA_DIRS" to "/usr/share/ubuntu:relative:/var/lib/snapd/desktop/"), "/home/me"),
        )
    }

    @Test
    fun theListsOfTheDesktopComeBeforeTheCommonOneInEachFolder() {
        val lists = mimeAppsLists(mapOf("XDG_CURRENT_DESKTOP" to "ubuntu:GNOME"), "/home/me", listOf("/usr/share"))
        assertEquals(
            listOf(
                "/home/me/.config/ubuntu-mimeapps.list", "/home/me/.config/gnome-mimeapps.list", "/home/me/.config/mimeapps.list",
                "/etc/xdg/ubuntu-mimeapps.list", "/etc/xdg/gnome-mimeapps.list", "/etc/xdg/mimeapps.list",
                "/usr/share/applications/ubuntu-mimeapps.list", "/usr/share/applications/gnome-mimeapps.list", "/usr/share/applications/mimeapps.list",
            ),
            lists,
        )
    }

    @Test
    fun theDefaultApplicationIsTheFirstThatIsInstalledInTheFirstListThatNamesOne() {
        // Ubuntu's own list, as it is in /usr/share/applications/ubuntu-mimeapps.list of Ubuntu 26.04.
        val ubuntu = """
            [Default Applications]
            x-scheme-handler/flatpak+https=org.gnome.Software.desktop;
            x-scheme-handler/https=firefox_firefox.desktop;firefox-esr.desktop;firefox.desktop;chromium.desktop;org.gnome.Epiphany.desktop;
        """.trimIndent()
        val user = """
            [Added Associations]
            x-scheme-handler/https=chromium.desktop;

            [Default Applications]
            text/html=org.gnome.TextEditor.desktop
        """.trimIndent()
        val installed = setOf("firefox.desktop", "chromium.desktop")

        assertEquals("firefox.desktop", defaultApplication("x-scheme-handler/https", listOf(user, ubuntu)) { it in installed })
        val chosen = "[Default Applications]\nx-scheme-handler/https=chromium.desktop\n"
        assertEquals("chromium.desktop", defaultApplication("x-scheme-handler/https", listOf(chosen, ubuntu)) { it in installed })
        assertNull(defaultApplication("x-scheme-handler/https", listOf(user, ubuntu)) { false })
    }
}
