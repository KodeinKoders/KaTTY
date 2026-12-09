package app.katty.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * The IDEs of Linux, from desktop entries made after real ones: VS Code's package (its template in microsoft/vscode, `resources/linux/code.desktop`,
 * with what the package puts in it), Flathub's, as Flatpak exports them on the host (`flatpak run … --file-forwarding <id> @@ %F @@`: Sublime
 * Text's own), and the entry that a JetBrains IDE makes for itself (`platform-resources/src/entry.desktop` in intellij-community).
 */
class LinuxIdesTest {
    private val vsCode = """
        [Desktop Entry]
        Name=Visual Studio Code
        Comment=Code Editing. Redefined.
        GenericName=Text Editor
        Exec=/usr/share/code/code %F
        Icon=vscode
        Type=Application
        StartupNotify=false
        StartupWMClass=Code
        Actions=new-empty-window;

        [Desktop Action new-empty-window]
        Name=New Empty Window
        Name[fr]=Nouvelle fenêtre vide
        Exec=/usr/share/code/code --new-window %F
    """.trimIndent()

    private val vsCodeUrlHandler = """
        [Desktop Entry]
        Name=Visual Studio Code - URL Handler
        Exec=/usr/share/code/code --open-url %U
        Type=Application
        NoDisplay=true
    """.trimIndent()

    private val ideaCommunityFlatpak = """
        [Desktop Entry]
        Type=Application
        Name=IntelliJ IDEA OSS
        Exec=/usr/bin/flatpak run --branch=stable --arch=x86_64 --command=idea-wrapper --file-forwarding com.jetbrains.IntelliJ-IDEA-Community @@ %F @@
        StartupWMClass=com.jetbrains.IntelliJ-IDEA-Community
    """.trimIndent()

    private val ideaUltimateOwnEntry = """
        [Desktop Entry]
        Version=1.0
        Type=Application
        Name=IntelliJ IDEA Ultimate Edition
        Exec="/home/me/idea IU/bin/idea.sh" %f
        Categories=Development;IDE;
        Terminal=false
        StartupWMClass=jetbrains-idea
    """.trimIndent()

    private val pycharmCommunityOwnEntry = """
        [Desktop Entry]
        Type=Application
        Name=PyCharm Community Edition
        Exec=/opt/pycharm-community/bin/pycharm.sh %f
        StartupWMClass=jetbrains-pycharm-ce
    """.trimIndent()

    private val sublimeSnapLike = """
        [Desktop Entry]
        Name=Sublime Text
        Exec=env BAMF_DESKTOP_FILE_HINT=/var/lib/snapd/desktop/applications/sublime-text_subl.desktop /snap/bin/subl %F
        TryExec=/snap/bin/subl
    """.trimIndent()

    private fun entry(id: String, text: String) = parseDesktopEntry(id, text)!!

    @Test
    fun anEntryIsReadFromItsDesktopEntryGroupAlone() {
        val code = entry("code", vsCode)
        assertEquals(DesktopEntry("code", "Visual Studio Code", "/usr/share/code/code %F"), code)
        assertFalse(entry("code-url-handler", vsCodeUrlHandler).shown)
        assertNull(parseDesktopEntry("x", "[Desktop Action a]\nExec=a"))
        assertEquals("a b", parseDesktopEntry("x", "[Desktop Entry]\nName=a\\sb")?.name)
    }

    @Test
    fun theWordsOfAnExecAreReadWithoutFieldCodesNorFileForwarding() {
        assertEquals(listOf("/home/me/idea IU/bin/idea.sh"), parseExec("\"/home/me/idea IU/bin/idea.sh\" %f"))
        assertEquals(
            listOf("/usr/bin/flatpak", "run", "--branch=stable", "--arch=x86_64", "--command=idea-wrapper", "--file-forwarding", "com.jetbrains.IntelliJ-IDEA-Community"),
            parseExec("/usr/bin/flatpak run --branch=stable --arch=x86_64 --command=idea-wrapper --file-forwarding com.jetbrains.IntelliJ-IDEA-Community @@ %F @@"),
        )
        assertEquals(listOf("say", "50%", "a \"quoted\" \$word"), parseExec("say 50%% \"a \\\"quoted\\\" \\\$word\""))
        assertNull(parseExec("\"not closed"))
    }

    @Test
    fun theProgramIsTheOneAfterEnvOrTheFlatpakApplication() {
        assertEquals(LinuxProgram("subl"), linuxProgramOf(parseExec(entry("s", sublimeSnapLike).exec!!)!!))
        assertEquals(LinuxProgram("flatpak", "com.jetbrains.IntelliJ-IDEA-Community"), linuxProgramOf(parseExec(entry("i", ideaCommunityFlatpak).exec!!)!!))
        assertEquals(LinuxProgram("idea.sh"), linuxProgramOf(listOf("/home/me/idea IU/bin/idea.sh")))
    }

    @Test
    fun theIdesAreFoundByTheirEntriesTheirScriptsAndThePath() {
        val entries = listOf(
            entry("code-url-handler", vsCodeUrlHandler),
            entry("code", vsCode),
            entry("com.jetbrains.IntelliJ-IDEA-Community", ideaCommunityFlatpak),
            entry("jetbrains-idea", ideaUltimateOwnEntry),
            entry("jetbrains-pycharm-ce", pycharmCommunityOwnEntry),
            entry("sublime-text_subl", sublimeSnapLike),
        )
        val ides = detectLinuxIdes(
            entries,
            toolboxScript = { if (it == "goland") "/home/me/.local/share/JetBrains/Toolbox/scripts/goland" else null },
            onPath = { if (it == "eclipse") "/usr/bin/eclipse" else null },
            // The snap of Sublime Text is not installed: its entry is left out.
            isInstalled = { it != "/snap/bin/subl" },
            fileManager = "files",
        ).mapValues { linuxLauncherWords(it.value) }

        assertEquals(
            mapOf(
                Ide.VS_CODE to listOf("/usr/share/code/code"),
                Ide.INTELLIJ_IDEA to listOf("/home/me/idea IU/bin/idea.sh"),
                Ide.INTELLIJ_IDEA_CE to parseExec(entry("i", ideaCommunityFlatpak).exec!!)!!,
                Ide.GOLAND to listOf("/home/me/.local/share/JetBrains/Toolbox/scripts/goland"),
                Ide.PYCHARM_CE to listOf("/opt/pycharm-community/bin/pycharm.sh"),
                Ide.ECLIPSE to listOf("/usr/bin/eclipse"),
                Ide.FINDER to listOf("files"),
            ),
            ides,
        )
    }

    @Test
    fun aScriptOrAProgramWhoseNameTwoIdesShareIsTheFirstOnes() {
        val ides = detectLinuxIdes(emptyList(), toolboxScript = { null }, onPath = { if (it == "idea") "/usr/bin/idea" else null }, isInstalled = { true }, fileManager = "files")
        assertEquals(setOf(Ide.INTELLIJ_IDEA, Ide.FINDER), ides.keys)
    }

    @Test
    fun aFileIsOpenedAtItsLineByTheWordsOfItsLauncher() {
        val flatpak = linuxLauncher(listOf("/usr/bin/flatpak", "run", "--command=code", "com.visualstudio.code"))
        assertEquals(
            listOf("/usr/bin/flatpak", "run", "--command=code", "com.visualstudio.code", "--goto", "/src/Foo.kt:12:5"),
            linuxOpenFileCommand(Ide.VS_CODE, flatpak, "/src/Foo.kt", 12, 5),
        )
        assertEquals(
            listOf("/opt/idea/bin/idea.sh", "--line", "12", "--column", "4", "/src/Foo.kt"),
            linuxOpenFileCommand(Ide.INTELLIJ_IDEA, linuxLauncher(listOf("/opt/idea/bin/idea.sh")), "/src/Foo.kt", 12, 5),
        )
        assertEquals(listOf("subl", "/src/Foo.kt:12"), linuxOpenFileCommand(Ide.SUBLIME_TEXT, "subl", "/src/Foo.kt", 12, null))
        assertEquals(listOf("eclipse", "/src"), linuxOpenFileCommand(Ide.ECLIPSE, "eclipse", "/src", 3, 1, directory = true))
    }

    @Test
    fun aBrowserIsGivenTheFileWhereItsExecSaysAndFlatpakForwardsIt() {
        // Flathub's Firefox, as Flatpak exports it on the host (org.mozilla.firefox.desktop).
        val flatpak = "/usr/bin/flatpak run --branch=stable --arch=x86_64 --command=firefox --file-forwarding org.mozilla.firefox @@u %u @@"
        assertEquals(
            listOf(
                "/usr/bin/flatpak", "run", "--branch=stable", "--arch=x86_64", "--command=firefox", "--file-forwarding", "org.mozilla.firefox",
                "@@u", "file:///home/me/a%20page.html", "@@",
            ),
            execWithFile(flatpak, "/home/me/a page.html"),
        )
        // Ubuntu's snap (firefox_firefox.desktop).
        assertEquals(listOf("/snap/bin/firefox", "file:///home/me/page.html"), execWithFile("/snap/bin/firefox %u", "/home/me/page.html"))
        // The address is the one of a path of Linux on every system (a Windows that runs the tests would make `/home` a path of its drive).
        assertEquals(listOf("firefox", "file:///home/me/%C3%A9t%C3%A9.html"), execWithFile("firefox %u", "/home/me/été.html"))
        // An entry with no place for a file gets it at the end, and its other field codes are dropped.
        assertEquals(listOf("browser", "--new-window", "/p.html"), execWithFile("browser --new-window %i", "/p.html"))
    }
}
