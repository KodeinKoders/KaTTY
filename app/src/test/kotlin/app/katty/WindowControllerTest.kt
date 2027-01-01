package app.katty

import app.katty.core.Direction
import app.katty.core.KattyStore
import app.katty.core.MainView
import app.katty.core.RecentProjects
import app.katty.core.RecentProjectsFile
import app.katty.core.SecureInput
import app.katty.core.Settings
import app.katty.core.SplitDirection
import app.katty.core.TerminalId
import app.katty.core.terminals
import app.katty.screens.paletteCommands
import app.katty.screens.toTerminal
import app.katty.terminal.compose.TerminalSecureInput
import app.katty.terminal.TerminalSession
import app.katty.terminal.sh
import app.katty.terminals.ExportFormat
import app.katty.terminals.TerminalHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowControllerTest {
    @kotlin.test.BeforeTest
    fun useAMacKeyboard() {
        Shortcuts.map = MAC_SHORTCUTS
    }

    @kotlin.test.AfterTest
    fun putTheKeyboardBack() {
        Shortcuts.map = ShortcutMap.DEFAULT
    }

    private var counter = 0
    private val store = KattyStore(newId = { "id${counter++}" })
    private val restarted = mutableListOf<TerminalId>()
    private val opened = mutableListOf<Pair<String, String>>()
    private val openedFiles = mutableListOf<Pair<app.katty.core.Ide, app.katty.terminal.TerminalFilePosition>>()
    private val revealed = mutableListOf<String>()
    private val openedImages = mutableListOf<String>()
    // What the save panel is asked (its folder and the name it proposes), and what it answers.
    private val saveRequests = mutableListOf<Pair<String?, String>>()
    private var saveAnswer: String? = null
    private val sessions = mutableListOf<TerminalSession>()
    // What the folder chooser answers.
    private var folderAnswer: String? = null
    private val platform = object : WindowPlatform {
        override fun chooseFolder(title: String, initial: String?): String? = folderAnswer
        override fun chooseSaveFile(title: String, directory: String?, name: String): String? {
            saveRequests += directory to name
            return saveAnswer
        }
        override fun copy(text: String) = Unit
        override fun readClipboard(): String? = null
        override fun reveal(directory: String) {
            revealed += directory
        }
        override fun openIn(application: String, directory: String) {
            opened += application to directory
        }
        override fun openFile(ide: app.katty.core.Ide, application: String, file: app.katty.terminal.TerminalFilePosition) {
            openedFiles += ide to file
        }
        override fun openImage(path: String) {
            openedImages += path
        }
        override fun openBoardWindow() = Unit
        override fun openAbout() = Unit
    }
    private val seen = mutableListOf<TerminalId>()
    private val controller = WindowController(store, CoroutineScope(Dispatchers.Unconfined), platform, { restarted += it }, {}, { seen += it })

    private val state get() = store.state.value
    private val terminal get() = state.selection.terminal!!

    init {
        store.addProject("/tmp/project")
        // Two panes, so that the focus has somewhere to go.
        store.split(state.selection.terminal!!, SplitDirection.ROW)
    }

    private fun showBoard() = store.updateSettings { it.copy(view = MainView.BOARD) }

    // A terminal whose shell runs a program: closing or restarting it asks first.
    private fun runProgram(id: TerminalId) {
        val handle = TerminalHandle(id, session = null)
        handle.processState.value = "vim"
        controller.handles = mapOf(id to handle)
    }

    @Test
    fun theRecentListOpensFromThePaletteAndItsChoiceAddsAndSelectsTheProject() {
        controller.paletteOpen = true
        controller.paletteHandlers().openRecent()

        assertTrue(controller.recentOpen)
        assertFalse(controller.paletteOpen, "The palette stays over the list")
        // Nothing the shortcuts do reaches the window behind it.
        val before = state
        assertTrue(controller.handle(AppShortcut.SPLIT_MAIN, null))
        assertEquals(before, state)

        controller.openRecentProject("/tmp/other", "Other")

        controller.handle(AppShortcut.OPEN_RECENT, null)
        assertTrue(controller.recentOpen, "The shortcut opens the list")
        controller.recentOpen = false

        assertFalse(controller.recentOpen)
        assertEquals("Other", state.selectedProject?.name)
        assertEquals("/tmp/other", state.selectedProject?.directory)
    }

    @Test
    fun thePaletteDoesNotActOnATerminalWhileTheBoardIsShown() {
        showBoard()
        val handlers = controller.paletteHandlers()
        val terminals = state.selectedWorkspace!!.layout.terminals().size
        val focused = terminal

        handlers.maximize()
        handlers.find()
        handlers.splitRight()
        handlers.closeTerminal()
        handlers.focusPane(Direction.LEFT)

        assertNull(state.maximized, "Maximized a terminal that is not shown")
        assertNull(controller.findingTerminal, "Opened a find bar that is not shown")
        assertEquals(terminals, state.selectedWorkspace!!.layout.terminals().size, "Split or closed a terminal that is not shown")
        assertEquals(focused, terminal, "Moved the focus between panes that are not shown")
    }

    @Test
    fun thePaletteActsOnTheSelectedTerminalOverTheTerminals() {
        val handlers = controller.paletteHandlers()

        handlers.maximize()
        assertEquals(terminal, state.maximized)
        handlers.find()
        assertEquals(terminal, controller.findingTerminal)
    }

    @Test
    fun aDialogSwallowsTheShortcutsAndThePaletteLetsOnlyItsOwnThrough() {
        controller.closingTerminal = terminal
        assertTrue(controller.handle(AppShortcut.MAXIMIZE, null), "A shortcut under a dialog is consumed")
        assertNull(state.maximized, "and does nothing")
        controller.closingTerminal = null

        controller.paletteOpen = true
        assertTrue(controller.handle(AppShortcut.MAXIMIZE, null))
        assertNull(state.maximized)
        assertTrue(controller.handle(AppShortcut.PALETTE, null))
        assertFalse(controller.paletteOpen, "The palette's shortcut closes it")
    }

    // The settings are a window of their own: the main window stays usable meanwhile, and asking for them again brings them to the front.
    @Test
    fun commandCommaOpensTheSettingsWindowWhichIsNoDialog() {
        assertTrue(controller.handle(AppShortcut.SETTINGS, null))
        assertTrue(controller.settingsOpen)
        assertFalse(controller.overlayOpen)
        assertEquals(0, controller.settingsFocusTick)

        controller.handle(AppShortcut.MAXIMIZE, null)
        assertEquals(terminal, state.maximized, "The main window's shortcuts still act")
        controller.handle(AppShortcut.SETTINGS, null)
        assertTrue(controller.settingsOpen, "Asked again, it stays open")
        assertEquals(1, controller.settingsFocusTick, "and comes to the front")
    }

    @Test
    fun thePaletteOpensTheSettingsOnThePageOfWhatItNames() {
        val labels = paletteCommands(state, emptyMap(), titleOf = { "zsh" }, handlers = controller.paletteHandlers(worktree = null, closed = null))

        labels.run(labels.entries.single { it.label == "Edit keyboard shortcuts…" })
        assertTrue(controller.settingsOpen)
        assertEquals(app.katty.screens.SettingsPage.SHORTCUTS, controller.settingsPage)
        labels.run(labels.entries.single { it.label == "AI command…" })
        assertEquals(app.katty.screens.SettingsPage.AGENTS, controller.settingsPage)
        labels.run(labels.entries.single { it.label == "Open the settings" })
        assertEquals(app.katty.screens.SettingsPage.AGENTS, controller.settingsPage, "The page it showed last")
        assertEquals(2, controller.settingsFocusTick)
    }

    @Test
    fun theShortcutsDoNotActOnATerminalWhileTheBoardIsShown() {
        showBoard()

        assertTrue(controller.handle(AppShortcut.MAXIMIZE, null))
        assertTrue(controller.handle(AppShortcut.FIND, null))

        assertNull(state.maximized)
        assertNull(controller.findingTerminal)
    }

    @Test
    fun closingOrRestartingATerminalWhereAProgramRunsAsks() {
        runProgram(terminal)

        controller.handle(AppShortcut.CLOSE_TERMINAL, null)
        controller.handle(AppShortcut.RESTART_TERMINAL, null)

        assertEquals(terminal, controller.closingTerminal)
        assertEquals(emptyList(), restarted)
        controller.closingTerminal = null
        assertEquals(2, state.selectedWorkspace!!.layout.terminals().size, "Closed without asking")
    }

    @Test
    fun aShellAtItsPromptClosesAndRestartsAtOnce() {
        val id = terminal
        controller.handle(AppShortcut.RESTART_TERMINAL, null)
        assertEquals(listOf(id), restarted)

        controller.handle(AppShortcut.CLOSE_TERMINAL, null)
        assertNull(controller.closingTerminal)
        assertEquals(1, state.selectedWorkspace!!.layout.terminals().size)
    }

    @Test
    fun aTerminalThatIsBeingRenamedIsNotClosedUnderTheField() {
        controller.renamingTerminal = terminal

        assertTrue(controller.handle(AppShortcut.CLOSE_TERMINAL, null))

        assertEquals(2, state.selectedWorkspace!!.layout.terminals().size)
    }

    @Test
    fun theOverlayIsOpenWhileAnythingIsOverTheTerminals() {
        assertFalse(controller.overlayOpen)
        controller.attentionOpen = true
        assertTrue(controller.overlayOpen)
        controller.attentionOpen = false
        controller.renamingWorkspace = state.selection.workspace
        assertTrue(controller.overlayOpen)
        controller.renamingWorkspace = null
        assertFalse(controller.overlayOpen)
    }

    @Test
    fun aRenameThatNothingShowsEnds() {
        controller.renamingWorkspace = state.selection.workspace
        controller.renamingTerminal = terminal
        showBoard()

        controller.dropStaleRenames()

        assertNull(controller.renamingWorkspace)
        assertNull(controller.renamingTerminal)
    }

    @Test
    fun thePaletteSetsWhenTheKeysAreKeptFromTheOtherApplications() {
        // The secure keyboard entry is macOS's, which the palette is told it runs on.
        val commands = paletteCommands(state, emptyMap(), titleOf = { "zsh" }, handlers = controller.paletteHandlers(), macOs = true)
        val entry = commands.entries.single { it.label == "Secure keyboard entry: always" }

        commands.run(entry)

        assertEquals(SecureInput.ALWAYS, state.settings.secureInput)
        // What the terminals are given of it.
        assertEquals(
            listOf(TerminalSecureInput.NEVER, TerminalSecureInput.PASSWORD_PROMPTS, TerminalSecureInput.ALWAYS),
            SecureInput.entries.map { it.toTerminal() },
        )
    }

    @Test
    fun quittingWithNothingToStopDoesNotAsk() = kotlinx.coroutines.runBlocking {
        assertTrue(controller.confirmQuit())
        assertNull(controller.quitting)
    }

    @Test
    fun quittingWhileAProgramRunsWaitsForTheAnswerAndTwoRequestsShareIt() {
        runProgram(terminal)
        val first = CoroutineScope(Dispatchers.Unconfined).async { controller.confirmQuit() }
        val second = CoroutineScope(Dispatchers.Unconfined).async { controller.confirmQuit() }

        val request = controller.quitting!!
        assertTrue(controller.blockingDialog, "The question is a dialog: the shortcuts wait")
        assertEquals(listOf(terminal), controller.stoppedByQuitting().map { it.terminal.id })
        assertFalse(first.isCompleted)
        request.answer.complete(false)

        assertFalse(kotlinx.coroutines.runBlocking { first.await() })
        assertFalse(kotlinx.coroutines.runBlocking { second.await() })
        assertNull(controller.quitting)
    }

    // The real git, so that the worktree is what git makes.
    private fun git(directory: java.nio.file.Path, vararg arguments: String) {
        val process = ProcessBuilder(listOf("git", "-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false", "-c", "init.defaultBranch=main") + arguments)
            .directory(directory.toFile()).redirectErrorStream(true).start()
        val output = process.inputStream.readBytes().decodeToString()
        check(process.waitFor() == 0) { "git ${arguments.joinToString(" ")} failed: $output" }
    }

    private val file = app.katty.terminal.TerminalFilePosition("/tmp/project/src/Foo.kt", 42, 5)
    private val idea = app.katty.core.Ide.INTELLIJ_IDEA
    private val xcode = app.katty.core.Ide.XCODE

    @Test
    fun theIdeOfAFileIsAskedForInAWorkspaceThatHasNone() {
        controller.installedIdes = mapOf(idea to "com.jetbrains.intellij", xcode to "com.apple.dt.Xcode")

        controller.openFile(terminal, file)

        assertEquals(IdeRequest(state.selection.workspace!!, file), controller.choosingIde)
        assertTrue(controller.blockingDialog, "The question has the keys")
        assertEquals(emptyList(), openedFiles, "Nothing is opened before the answer")
    }

    @Test
    fun anIdeThatTheUserSaysToRememberOpensTheNextFilesOfTheWorkspaceAtOnce() {
        controller.installedIdes = mapOf(idea to "com.jetbrains.intellij", xcode to "com.apple.dt.Xcode")
        controller.openFile(terminal, file)

        controller.answerIde(xcode, remember = true)

        assertNull(controller.choosingIde)
        assertEquals("XCODE", state.selectedWorkspace!!.ide)
        val next = file.copy(line = 7)
        controller.openFile(terminal, next)
        assertNull(controller.choosingIde, "Not asked again")
        assertEquals(listOf(xcode to file, xcode to next), openedFiles)
    }

    @Test
    fun anIdeThatIsNotRememberedIsAskedForAgain() {
        controller.installedIdes = mapOf(idea to "com.jetbrains.intellij")
        controller.openFile(terminal, file)

        controller.answerIde(idea, remember = false)
        controller.openFile(terminal, file)

        assertNull(state.selectedWorkspace!!.ide)
        assertEquals(listOf(idea to file), openedFiles)
        assertEquals(IdeRequest(state.selection.workspace!!, file), controller.choosingIde)
    }

    @Test
    fun aRememberedIdeThatIsNotInstalledAnyMoreIsAskedForAgain() {
        store.setWorkspaceIde(state.selection.workspace!!, xcode)
        controller.installedIdes = mapOf(idea to "com.jetbrains.intellij")

        controller.openFile(terminal, file)

        assertEquals(emptyList(), openedFiles)
        assertEquals(IdeRequest(state.selection.workspace!!, file), controller.choosingIde)
    }

    @Test
    fun theIdeOfAWorkspaceIsChosenAndTakenOffFromItsMenu() {
        controller.installedIdes = mapOf(idea to "com.jetbrains.intellij")
        val workspace = state.selection.workspace!!

        controller.editingWorkspaceIde = workspace
        assertTrue(controller.blockingDialog)
        controller.setWorkspaceIde(workspace, idea)
        assertNull(controller.editingWorkspaceIde)
        assertEquals("INTELLIJ_IDEA", state.selectedWorkspace!!.ide)
        controller.openFile(terminal, file)
        assertEquals(listOf(idea to file), openedFiles)

        controller.setWorkspaceIde(workspace, null)
        controller.openFile(terminal, file)
        assertEquals(IdeRequest(workspace, file), controller.choosingIde, "Asked at each file again")
    }

    @Test
    fun theQuestionOfAWorkspaceThatIsClosedGoes() {
        controller.installedIdes = mapOf(idea to "com.jetbrains.intellij")
        val project = state.selection.project!!
        val other = store.addWorkspace(project, "other")!!
        store.selectWorkspace(other)
        controller.openFile(terminal, file)
        controller.editingWorkspaceIde = other

        store.closeWorkspace(other)
        controller.dropStaleRenames()

        assertNull(controller.choosingIde)
        assertNull(controller.editingWorkspaceIde)
    }

    @Test
    fun theFinderOpensWhatIsClickedAndIsNotOfferedTheProject() {
        controller.installedIdes = mapOf(idea to "com.jetbrains.intellij", app.katty.core.Ide.FINDER to "com.apple.finder")
        controller.openFile(terminal, file)
        controller.answerIde(app.katty.core.Ide.FINDER, remember = true)

        assertEquals(listOf(app.katty.core.Ide.FINDER to file), openedFiles)
        assertEquals("FINDER", state.selectedWorkspace!!.ide)
        assertEquals(listOf(idea), controller.paletteHandlers().ides, "A project's folder is already revealed by its own command")
    }

    // Real files: the default viewer is only given an image that is on the disk, by its real path.
    private val pictures = kotlin.io.path.createTempDirectory("katty-pictures")
    private fun picture(name: String) = app.katty.terminal.TerminalFilePosition(
        java.nio.file.Files.createFile(pictures.resolve(name)).toString(),
    )
    private val image by lazy { picture("Capture d’écran.png") }
    private fun real(file: app.katty.terminal.TerminalFilePosition) = java.nio.file.Path.of(file.path).toRealPath().toString()

    @kotlin.test.AfterTest
    fun deletePictures() {
        pictures.toFile().deleteRecursively()
    }

    @Test
    fun anImageIsNotOpenedInTheIdeOfItsWorkspaceButAskedAbout() {
        controller.installedIdes = mapOf(idea to "com.jetbrains.intellij")
        store.setWorkspaceIde(state.selection.workspace!!, idea)

        controller.openFile(terminal, image)

        assertEquals(ImageRequest(state.selection.workspace!!, image), controller.choosingImageOpener)
        assertNull(controller.choosingIde)
        assertTrue(controller.blockingDialog, "The question has the keys")
        assertEquals(emptyList(), openedFiles + revealed + openedImages, "Nothing is opened before the answer")
    }

    @Test
    fun anImageIsAskedAboutWhenNoIdeIsInstalled() {
        controller.openFile(terminal, image)

        assertEquals(ImageRequest(state.selection.workspace!!, image), controller.choosingImageOpener)
    }

    @Test
    fun theDefaultViewerThatTheUserSaysToRememberOpensTheNextImagesOfTheWorkspaceAtOnce() {
        controller.openFile(terminal, image)

        controller.answerImageOpener(app.katty.core.ImageOpener.DEFAULT_VIEWER, remember = true)

        assertNull(controller.choosingImageOpener)
        assertEquals("DEFAULT_VIEWER", state.selectedWorkspace!!.imageOpener)
        assertNull(state.selectedWorkspace!!.ide, "Not an IDE")
        val next = picture("photo.JPG")
        controller.openFile(terminal, next)
        assertNull(controller.choosingImageOpener, "Not asked again")
        assertEquals(listOf(real(image), real(next)), openedImages)
        assertEquals(emptyList(), revealed)
    }

    @Test
    fun theFileManagerShowsTheImageAndIsAskedAgainWhenNotRemembered() {
        controller.openFile(terminal, image)

        controller.answerImageOpener(app.katty.core.ImageOpener.FILE_MANAGER, remember = false)
        controller.openFile(terminal, image)

        assertEquals(listOf(image.path), revealed)
        assertEquals(emptyList(), openedImages)
        assertNull(state.selectedWorkspace!!.imageOpener)
        assertEquals(ImageRequest(state.selection.workspace!!, image), controller.choosingImageOpener)
    }

    @Test
    fun anImageThatIsNotOnTheDiskIsShownInItsFolderRatherThanOpened() {
        store.setWorkspaceImageOpener(state.selection.workspace!!, app.katty.core.ImageOpener.DEFAULT_VIEWER)
        val gone = app.katty.terminal.TerminalFilePosition(pictures.resolve("deleted.png").toString())

        controller.openFile(terminal, gone)

        assertEquals(emptyList(), openedImages)
        assertEquals(listOf(gone.path), revealed)
    }

    @Test
    fun anSvgAndAFolderNamedAsAnImageGoToTheIde() {
        controller.installedIdes = mapOf(idea to "com.jetbrains.intellij")
        store.setWorkspaceIde(state.selection.workspace!!, idea)
        store.setWorkspaceImageOpener(state.selection.workspace!!, app.katty.core.ImageOpener.DEFAULT_VIEWER)
        val svg = app.katty.terminal.TerminalFilePosition("/tmp/project/logo.svg")
        val folder = app.katty.terminal.TerminalFilePosition("/tmp/project/icons.png", directory = true)

        controller.openFile(terminal, svg)
        controller.openFile(terminal, folder)

        assertEquals(listOf(idea to svg, idea to folder), openedFiles)
        assertEquals(emptyList(), openedImages)
    }

    @Test
    fun theQuestionAboutAnImageOfAWorkspaceThatIsClosedGoes() {
        val other = store.addWorkspace(state.selection.project!!, "other")!!
        store.selectWorkspace(other)
        controller.openFile(terminal, image)

        store.closeWorkspace(other)
        controller.dropStaleRenames()

        assertNull(controller.choosingImageOpener)
    }

    @Test
    fun thePaletteChoosesTheIdeOfTheSelectedWorkspaceWhenOneIsInstalled() {
        val commands = { paletteCommands(state, emptyMap(), titleOf = { it.id.value }, handlers = controller.paletteHandlers()) }
        assertTrue(commands().entries.none { it.id == "command:workspace-ide" }, "No IDE to choose")

        controller.installedIdes = mapOf(idea to "com.jetbrains.intellij")
        val palette = commands()
        palette.run(palette.entries.single { it.id == "command:workspace-ide" })

        assertEquals(state.selection.workspace, controller.editingWorkspaceIde)
    }

    @Test
    fun theEditorsOpenTheWorktreeThatTheSelectedTerminalIsInElseTheProject() {
        val root = java.nio.file.Files.createTempDirectory("katty-worktree").toRealPath()
        try {
            val repo = java.nio.file.Files.createDirectories(root.resolve("api"))
            git(repo, "init")
            java.nio.file.Files.writeString(repo.resolve("a.txt"), "a")
            git(repo, "add", ".")
            git(repo, "commit", "-m", "first")
            val tree = root.resolve("api-feature")
            git(repo, "worktree", "add", "-b", "feature", tree.toString())
            val deep = java.nio.file.Files.createDirectories(tree.resolve("src/deep"))
            val counted = KattyStore(newId = { "w${counter++}" })
            counted.addProject(repo.toString())
            val terminalHere = counted.state.value.selection.terminal!!
            val inProject = WindowController(counted, CoroutineScope(Dispatchers.Unconfined), platform, {}, {})
            inProject.installedIdes = mapOf(app.katty.core.Ide.INTELLIJ_IDEA to "com.jetbrains.intellij")

            // In a folder of the worktree: the worktree's root.
            counted.setDirectory(terminalHere, deep.toString())
            val handlers = inProject.paletteHandlers()
            assertEquals(tree.toString(), handlers.worktree)
            handlers.openProjectIn(app.katty.core.Ide.INTELLIJ_IDEA)

            // Back in the project: the project.
            counted.setDirectory(terminalHere, repo.toString())
            val back = inProject.paletteHandlers()
            assertNull(back.worktree)
            back.openProjectIn(app.katty.core.Ide.INTELLIJ_IDEA)

            assertEquals(listOf("com.jetbrains.intellij" to tree.toString(), "com.jetbrains.intellij" to repo.toString()), opened)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun openingATerminalShowsItAndGivesItTheKeyboard() {
        val other = state.selectedWorkspace!!.layout.terminals().first { it.id != terminal }.id
        showBoard()
        controller.attentionOpen = true
        val tick = controller.focusTick

        controller.openTerminal(other)

        assertEquals(MainView.TERMINALS, state.settings.view)
        assertEquals(other, terminal)
        assertFalse(controller.attentionOpen)
        assertEquals(tick + 1, controller.focusTick)
    }

    @Test
    fun theShortcutReopensWhatWasClosedLastAndShowsItWithTheKeyboard() {
        val closed = terminal
        controller.closeTerminal(closed)
        showBoard()
        val tick = controller.focusTick

        assertTrue(controller.handle(AppShortcut.REOPEN_CLOSED, null))

        assertEquals(closed, terminal)
        assertEquals(2, state.selectedWorkspace!!.layout.terminals().size)
        assertEquals(MainView.TERMINALS, state.settings.view, "From the board too: it is shown")
        assertEquals(tick + 1, controller.focusTick)
    }

    @Test
    fun withNothingClosedTheShortcutDoesNothing() {
        showBoard()
        val before = state
        val tick = controller.focusTick

        assertTrue(controller.handle(AppShortcut.REOPEN_CLOSED, null))

        assertEquals(before, state)
        assertEquals(tick, controller.focusTick)
    }

    @Test
    fun aDialogKeepsTheShortcutFromReopening() {
        val closed = terminal
        controller.closeTerminal(closed)
        controller.closingWorkspace = state.selection.workspace

        controller.handle(AppShortcut.REOPEN_CLOSED, null)

        assertNull(state.locate(closed))
    }

    @Test
    fun thePaletteReopensWhatWasClosedAndSaysWhatItIs() {
        fun commands() = paletteCommands(state, emptyMap(), titleOf = { "zsh" }, handlers = controller.paletteHandlers()).let { c -> c to c.entries.filter { it.id == "command:reopen-closed" } }
        assertTrue(commands().second.isEmpty(), "Nothing was closed")

        val closed = terminal
        controller.closeTerminal(closed)
        val (withTerminal, terminalEntry) = commands()
        assertEquals("Reopen closed terminal", terminalEntry.single().label)
        assertEquals("⌘⇧T", terminalEntry.single().shortcut)
        withTerminal.run(terminalEntry.single())
        assertEquals(closed, terminal)

        val workspace = state.selectedWorkspace!!
        controller.closeWorkspace(workspace.id)
        assertEquals("Reopen closed workspace “${workspace.name}”", commands().second.single().label)
    }

    @Test
    fun theShortcutOpensAndClosesTheSearchOfEveryTerminalWhichKeepsTheOthersFromActing() {
        controller.handle(AppShortcut.SEARCH_ALL, null)
        assertTrue(controller.searchingAll)
        assertTrue(controller.overlayOpen)

        val before = state
        assertTrue(controller.handle(AppShortcut.SPLIT_MAIN, null), "Swallowed")
        assertEquals(before, state)

        controller.handle(AppShortcut.SEARCH_ALL, null)
        assertFalse(controller.searchingAll)
    }

    @Test
    fun thePaletteOpensTheSearchOfEveryTerminalInItsPlace() {
        controller.paletteOpen = true

        controller.paletteHandlers().searchAll()

        assertTrue(controller.searchingAll)
        assertFalse(controller.paletteOpen)
    }

    @Test
    fun goingToARowOfTheSearchShowsItsTerminalWithItsFindBarOnTheText() {
        val other = state.selectedWorkspace!!.layout.terminals().first { it.id != terminal }.id
        showBoard()
        controller.searchingAll = true
        val request = controller.findRequest

        controller.openSearchResult(other, row = 40, query = "needle")

        assertFalse(controller.searchingAll)
        assertEquals(MainView.TERMINALS, state.settings.view, "From the board too")
        assertEquals(other, terminal)
        assertEquals(other, controller.findingTerminal)
        assertEquals("needle", controller.findQuery)
        assertEquals(request + 1, controller.findRequest, "A bar that is open is made again with the text")
    }

    @Test
    fun aFindBarThatTheUserOpensStartsEmpty() {
        controller.openSearchResult(terminal, row = 0, query = "needle")
        controller.findingTerminal = null

        controller.handle(AppShortcut.FIND, null)

        assertEquals(terminal, controller.findingTerminal)
        assertEquals("", controller.findQuery)
    }

    @Test
    fun aRowOfATerminalThatIsGoneGoesNowhere() {
        controller.searchingAll = true

        controller.openSearchResult(TerminalId("gone"), row = 0, query = "needle")

        assertFalse(controller.searchingAll)
        assertNull(controller.findingTerminal)
    }

    @Test
    fun goingToATerminalIsHavingSeenWhatItFinished() {
        val other = state.selectedWorkspace!!.layout.terminals().first { it.id != terminal }.id

        controller.openTerminal(other)

        assertEquals(listOf(other), seen)
    }

    @Test
    fun theJumpGoesToATerminalThatFinishedAndSeesIt() {
        val other = state.selectedWorkspace!!.layout.terminals().first { it.id != terminal }.id
        controller.infos = mapOf(other to app.katty.core.AgentInfo(app.katty.core.AgentReport(app.katty.core.AgentState.DONE, "claude"), 1))

        controller.handle(AppShortcut.JUMP_TO_WAITING, null)

        assertEquals(other, terminal)
        assertEquals(listOf(other), seen)
    }

    @kotlin.test.AfterTest
    fun closeSessions() {
        sessions.forEach { it.close() }
    }

    // The selected terminal, with a session whose program wrote [text].
    private fun terminalThatWrote(text: String): TerminalId {
        val session = TerminalSession.start(80, 5, command = sh("printf '$text\\r\\n'; sleep 30"), shellIntegration = false).also { sessions += it }
        val deadline = System.nanoTime() + 15_000_000_000L
        while (text !in session.screenText()) {
            check(System.nanoTime() < deadline) { "The program did not write: ${session.screenText()}" }
            Thread.sleep(10)
        }
        controller.handles = mapOf(terminal to TerminalHandle(terminal, session))
        return terminal
    }

    private fun awaitTrue(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Still waiting for $what" }
            Thread.sleep(10)
        }
    }

    private val now = java.time.LocalDateTime.of(2026, 11, 10, 19, 43)

    @Test
    fun theHistoryIsExportedInTheFormatThatIsChosenWhereTheUserSays() {
        val id = terminalThatWrote("hello export")
        val folder = java.nio.file.Files.createTempDirectory("katty-export")
        saveAnswer = folder.resolve("history.html").toString()

        controller.paletteHandlers().exportHistory()
        assertEquals(id, controller.exportingHistory, "The format is asked first")
        assertTrue(controller.blockingDialog)
        controller.answerExport(ExportFormat.HTML, now)

        assertNull(controller.exportingHistory)
        val (directory, name) = saveRequests.single()
        val downloads = java.io.File(System.getProperty("user.home"), "Downloads")
        assertEquals(if (downloads.isDirectory) downloads.path else System.getProperty("user.home"), directory, "The first export proposes the Downloads")
        assertEquals("zsh 2026-11-10 19-43.html", name)
        val file = folder.resolve("history.html")
        awaitTrue("the file") { java.nio.file.Files.exists(file) }
        val page = java.nio.file.Files.readString(file)
        assertTrue(page.startsWith("<!DOCTYPE html>") && "hello export" in page)
        assertEquals(ExportFormat.HTML, controller.lastExportFormat, "The next export starts on it")

        // The next one proposes the folder of the last.
        saveAnswer = null
        controller.exportHistory(id)
        controller.answerExport(ExportFormat.TEXT, now)
        assertEquals(folder.toString() to "zsh 2026-11-10 19-43.txt", saveRequests.last())
    }

    @Test
    fun aSavePanelThatIsCancelledWritesNothing() {
        terminalThatWrote("hello")
        val folder = java.nio.file.Files.createTempDirectory("katty-export")

        controller.exportHistory()
        controller.answerExport(ExportFormat.TEXT, now)

        assertEquals(1, saveRequests.size)
        assertEquals(emptyList(), folder.toFile().list()!!.toList())
        assertNull(controller.exportFailure)
    }

    @Test
    fun aFileThatCannotBeWrittenIsTold() {
        terminalThatWrote("hello")
        saveAnswer = "/no/such/folder/history.txt"

        controller.exportHistory()
        controller.answerExport(ExportFormat.TEXT, now)

        awaitTrue("the failure") { controller.exportFailure != null }
        assertEquals("/no/such/folder/history.txt could not be written: its folder is not there.", controller.exportFailure)
        assertTrue(controller.blockingDialog, "It is told in a dialog")
    }

    @Test
    fun thereIsNothingToExportOnTheBoardNorForATerminalWithoutASession() {
        controller.exportHistory()
        assertNull(controller.exportingHistory, "No session")

        terminalThatWrote("hello")
        showBoard()
        controller.paletteHandlers().exportHistory()
        assertNull(controller.exportingHistory, "The palette's terminal commands are for the terminals")
    }

    // Teach mode shows the keys and changes nothing else: the font shortcuts change the setting, as without it.
    @Test
    fun teachModeShowsTheKeysAndLeavesTheFontToTheSetting() {
        store.updateSettings { it.copy(fontSize = 14f) }

        assertTrue(controller.handle(AppShortcut.TEACH, null))
        assertTrue(controller.teaching)
        assertTrue(controller.showingKeys)
        assertFalse(controller.presenting)

        controller.handle(AppShortcut.FONT_BIGGER, null)
        assertEquals(15f, state.settings.fontSize, "Not a font of its own")

        controller.presentedKeys.show(PresentedKey("⌃C"))
        controller.paletteHandlers().toggleTeaching()
        assertFalse(controller.teaching)
        assertFalse(controller.showingKeys)
        assertEquals(emptyList(), controller.presentedKeys.lines, "The keys go with it")
    }

    // Presentation mode has a font of its own, half as big again: what the font shortcuts change then, and the setting is what comes back.
    @Test
    fun presentationModeHasABiggerFontOfItsOwnThatTheFontShortcutsChange() {
        store.updateSettings { it.copy(fontSize = 14f) }

        assertTrue(controller.handle(AppShortcut.PRESENTATION, null))
        assertTrue(controller.presenting)
        assertEquals(21f, controller.presentationFontSize)

        controller.handle(AppShortcut.FONT_BIGGER, null)
        controller.handle(AppShortcut.FONT_BIGGER, null)
        controller.paletteHandlers().fontSmaller()
        assertEquals(22f, controller.presentationFontSize)
        controller.handle(AppShortcut.FONT_RESET, null)
        assertEquals(21f, controller.presentationFontSize, "Back to the presentation's, not to the default")
        assertEquals(14f, state.settings.fontSize, "The setting is not touched")

        controller.presentedKeys.show(PresentedKey("⌃C"))
        controller.paletteHandlers().togglePresentation()
        assertFalse(controller.presenting)
        assertEquals(emptyList(), controller.presentedKeys.lines, "The keys go with it")
        controller.handle(AppShortcut.FONT_BIGGER, null)
        assertEquals(15f, state.settings.fontSize, "Out of it, the shortcuts change the setting again")
    }

    @Test
    fun thePresentationFontIsInWholePointsWithinTheLimits() {
        assertEquals(21f, presentationFontSize(14f))
        assertEquals(20f, presentationFontSize(13f), "19.5 is rounded")
        assertEquals(12f, presentationFontSize(8f))
        assertEquals(Settings.MAX_FONT_SIZE, presentationFontSize(30f))
    }

    // A controller with the recent projects, where the project of [folder] was removed with a second workspace and a program in its first terminal.
    private fun withRemovedProject(folder: String, test: (WindowController, RecentProjects, app.katty.core.Project) -> Unit) {
        val directory = java.nio.file.Files.createTempDirectory("katty-recent")
        val recent = RecentProjects(store, RecentProjectsFile(directory.resolve("recent-projects.json")), CoroutineScope(Dispatchers.Unconfined))
        try {
            val id = store.addProject(folder)
            store.setRunning(state.selection.terminal!!, app.katty.core.RunningCommand(listOf("vim")))
            store.addWorkspace(id, "second")
            val saved = state.projects.first { it.id == id }
            store.removeProject(id)
            test(WindowController(store, CoroutineScope(Dispatchers.Unconfined), platform, {}, {}, {}, recent), recent, saved)
        } finally {
            recent.stop()
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun addingTheFolderOfAProjectRemovedWithItsStateAsksAndRestoresIt() = withRemovedProject("/tmp/removed") { controller, recent, saved ->
        folderAnswer = "/tmp/removed"

        controller.addProject()

        assertEquals(RestoreRequest("/tmp/removed", saved), controller.restoring)
        assertTrue(controller.blockingDialog)
        assertTrue(state.projects.none { it.directory == "/tmp/removed" }, "Nothing is added before the answer")

        controller.answerRestore(true)

        assertNull(controller.restoring)
        assertEquals(saved.copy(open = true), state.projects.single { it.directory == "/tmp/removed" })
        assertEquals(saved.id, state.selection.project)
        assertNull(recent.saved("/tmp/removed"), "Its state is dropped once it is back")
        assertNull(controller.renamingWorkspace)
    }

    @Test
    fun notRestoringOpensTheFolderFreshAndDropsItsState() = withRemovedProject("/tmp/removed") { controller, recent, saved ->
        folderAnswer = "/tmp/removed"
        controller.addProject()

        controller.answerRestore(false)

        val project = state.projects.single { it.directory == "/tmp/removed" }
        assertTrue(project.id != saved.id)
        assertEquals("vim", saved.workspaces.first().layout.terminals().single().running?.argv?.single())
        assertNull(project.workspaces.single().layout.terminals().single().running, "A new shell")
        assertNull(recent.saved("/tmp/removed"))
        assertEquals(project.workspaces.single().id, controller.renamingWorkspace, "A new project's workspace is renamed, as always")
    }

    @Test
    fun aFolderWithNoStateIsAddedWithoutAQuestion() = withRemovedProject("/tmp/removed") { controller, _, _ ->
        folderAnswer = "/tmp/other"

        controller.addProject()

        assertNull(controller.restoring)
        assertEquals("/tmp/other", state.selectedProject?.directory)
    }

    @Test
    fun openingAProjectOfTheRecentListRestoresItWithoutAsking() = withRemovedProject("/tmp/removed") { controller, recent, saved ->
        controller.openRecentProject("/tmp/removed", saved.name)

        assertNull(controller.restoring)
        assertEquals(saved.copy(open = true), state.projects.single { it.directory == "/tmp/removed" })
        assertEquals(saved.id, state.selection.project)
        assertNull(recent.saved("/tmp/removed"))
    }

    @Test
    fun commandOptionWAsksToRemoveTheSelectedProject() {
        val project = state.selection.project!!

        assertTrue(controller.handle(AppShortcut.REMOVE_PROJECT, null))

        assertEquals(project, controller.removing, "It asks first: the project is still there")
        assertTrue(state.projects.any { it.id == project })
        assertTrue(controller.blockingDialog)
    }
}
