package app.katty.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KattyStoreTest {
    private var counter = 0
    private val store = KattyStore(newId = { "id${counter++}" })

    private val state get() = store.state.value

    private fun addProject(directory: String = "/dev/api-gateway") = store.addProject(directory)

    private val workspace get() = state.selectedWorkspace!!

    private fun names(workspace: Workspace) = workspace.layout.terminals().map { it.id.value }

    @Test
    fun aProjectTakesTheNameOfItsFolderAndStartsWithAWorkspaceAndAShell() {
        val id = addProject("/dev/api-gateway/")

        val project = state.projects.single()
        assertEquals(id, project.id)
        assertEquals("api-gateway", project.name)
        assertEquals("/dev/api-gateway/", project.directory)
        assertEquals("api-gateway", project.workspaces.single().name, "The first workspace is named after its project")
        val terminal = project.workspaces.single().layout.terminals().single()
        assertEquals("/dev/api-gateway/", terminal.directory)
        assertEquals(Selection(id, project.workspaces.single().id, terminal.id), state.selection)
    }

    @Test
    fun aWorkspaceIsGivenAnIdeAndHasItTakenOff() {
        addProject()
        val other = store.addWorkspace(state.projects.single().id, "other")!!
        val first = state.projects.single().workspaces.first().id

        store.setWorkspaceIde(first, Ide.XCODE)

        assertEquals("XCODE", state.projects.single().workspaces.first().ide)
        assertNull(state.projects.single().workspaces.first { it.id == other }.ide, "The other workspace has none")
        store.setWorkspaceIde(first, null)
        assertNull(state.projects.single().workspaces.first().ide)
    }

    @Test
    fun aWorkspaceKeepsWhatOpensItsImagesApartFromItsIde() {
        addProject()
        val first = state.projects.single().workspaces.first().id
        store.setWorkspaceIde(first, Ide.XCODE)

        store.setWorkspaceImageOpener(first, ImageOpener.DEFAULT_VIEWER)

        assertEquals("DEFAULT_VIEWER", state.projects.single().workspaces.first().imageOpener)
        assertEquals("XCODE", state.projects.single().workspaces.first().ide, "Its IDE stays")
        store.setWorkspaceImageOpener(first, null)
        assertNull(state.projects.single().workspaces.first().imageOpener)
    }

    @Test
    fun theCommandThatWasRunIsOfferedToItsWorkspaceThenToTheOthersOfItsProject() {
        addProject()
        val project = state.projects.single().id
        val first = workspace.id
        val other = store.addWorkspace(project, "other")!!
        assertEquals("", state.runCommandFor(first), "Nothing was run")

        store.setRunCommand(first, "./gradlew :app:run")
        store.setRunCommand(other, "make test")

        assertEquals("./gradlew :app:run", state.runCommandFor(first), "A workspace is offered what it ran last")
        assertEquals("make test", state.runCommandFor(other))
        val third = store.addWorkspace(project, "third")!!
        assertEquals("make test", state.runCommandFor(third), "A workspace that ran nothing is offered what its project ran last")
        addProject("/dev/web")
        assertEquals("", state.runCommandFor(state.projects.last().workspaces.single().id), "Not what another project ran")
    }

    @Test
    fun aFolderThatIsAlreadyAProjectIsSelectedInsteadOfAddedAgain() {
        val first = addProject("/a")
        addProject("/b")

        val again = addProject("/a")

        assertEquals(first, again)
        assertEquals(2, state.projects.size)
        assertEquals(first, state.selection.project)
    }

    @Test
    fun aNewProjectIsOpen() {
        addProject("/a")
        addProject("/b")

        assertEquals(listOf(true, true), state.projects.map { it.open })
    }

    @Test
    fun anyNumberOfProjectsAreOpenAtOnce() {
        val a = addProject("/a")
        val b = addProject("/b")
        val c = addProject("/c")

        store.setProjectOpen(b, false)

        assertEquals(mapOf(a to true, b to false, c to true), state.projects.associate { it.id to it.open })
        store.setProjectOpen(b, true)
        assertEquals(listOf(true, true, true), state.projects.map { it.open })
    }

    @Test
    fun allProjectsAreOpenedAndClosedAtOnce() {
        addProject("/a")
        val b = addProject("/b")
        store.setProjectOpen(b, false)

        store.setAllProjectsOpen(true)
        assertEquals(listOf(true, true), state.projects.map { it.open })
        store.setAllProjectsOpen(false)
        assertEquals(listOf(false, false), state.projects.map { it.open })
    }

    @Test
    fun closingAProjectDoesNotMoveTheSelection() {
        val a = addProject("/a")
        val selection = state.selection

        store.setProjectOpen(a, false)

        assertEquals(selection, state.selection)
    }

    @Test
    fun choosingTheProjectThatIsSelectedKeepsItsWorkspaceAndAnotherOneGoesToTheWorkspaceItWasLeftAt() {
        val a = addProject("/a")
        val first = state.selection.workspace!!
        val second = store.addWorkspace(a, "second")!!
        val b = addProject("/b")
        val other = state.selection.workspace!!

        // Adding a workspace selected it, so that is where "a" was left.
        store.selectProject(a)
        assertEquals(second, state.selection.workspace)
        // Choosing the project that is selected changes nothing.
        store.selectProject(a)
        assertEquals(second, state.selection.workspace)
        store.selectWorkspace(first)
        store.selectProject(b)
        assertEquals(other, state.selection.workspace)
        store.selectProject(a)
        assertEquals(first, state.selection.workspace, "The workspace that was selected in it last, and not its first one by chance")
    }

    @Test
    fun aProjectCanBeMovedWithoutChangingTheSelection() {
        val a = addProject("/a")
        val b = addProject("/b")
        val c = addProject("/c")
        val selection = state.selection

        store.moveProject(c, 0)
        assertEquals(listOf(c, a, b), state.projects.map { it.id })
        store.moveProject(c, 99)
        assertEquals(listOf(a, b, c), state.projects.map { it.id })
        store.moveProject(a, 1)
        assertEquals(listOf(b, a, c), state.projects.map { it.id })
        assertEquals(selection, state.selection)
    }

    @Test
    fun aWorkspaceIsMovedAmongTheOnesOfItsProjectOnly() {
        val a = addProject("/a")
        addProject("/b")
        val first = state.projects.first { it.id == a }.workspaces.single().id
        val second = store.addWorkspace(a)!!
        val third = store.addWorkspace(a)!!

        store.moveWorkspace(third, 0)
        assertEquals(listOf(third, first, second), state.projects.first { it.id == a }.workspaces.map { it.id })
        store.moveWorkspace(third, -5)
        assertEquals(third, state.projects.first { it.id == a }.workspaces.first().id)
        assertEquals(1, state.projects.last().workspaces.size)
    }

    @Test
    fun theFirstWorkspaceOfAProjectWithNoneIsNamedLikeTheProject() {
        val a = addProject("/code/alpha")
        store.closeWorkspace(state.selection.workspace!!)

        store.addWorkspace(a)
        store.addWorkspace(a)

        assertEquals(listOf("alpha", "workspace"), state.projects.single().workspaces.map { it.name })
    }

    @Test
    fun aWorkspaceThatIsAddedOrSelectedOpensItsProject() {
        val a = addProject("/a")
        val first = state.selection.workspace!!
        store.setProjectOpen(a, false)

        val second = store.addWorkspace(a)!!
        assertTrue(state.projects.single().open)

        store.setProjectOpen(a, false)
        store.selectWorkspace(first)
        assertTrue(state.projects.single().open)
        assertEquals(second, state.projects.single().workspaces.last().id)
    }

    @Test
    fun focusingATerminalDoesNotOpenAProjectThatTheUserClosed() {
        val a = addProject("/a")
        val terminal = state.selection.terminal!!
        store.setProjectOpen(a, false)

        store.focus(terminal)

        assertFalse(state.projects.single().open)
    }

    @Test
    fun renamingAProjectNeedsAName() {
        val id = addProject()

        store.renameProject(id, "  gateway ")
        store.renameProject(id, "   ")

        assertEquals("gateway", state.projects.single().name)
    }

    @Test
    fun removingTheSelectedProjectSelectsTheNextOneElseThePreviousOne() {
        val a = addProject("/a")
        val b = addProject("/b")
        val c = addProject("/c")

        store.removeProject(b)
        assertEquals(c, state.selection.project)
        store.removeProject(c)
        assertEquals(a, state.selection.project)
        store.removeProject(a)
        assertEquals(Selection(), state.selection)
        assertEquals(emptyList(), state.projects)
    }

    @Test
    fun removingAnotherProjectKeepsTheSelection() {
        val a = addProject("/a")
        val b = addProject("/b")
        val selection = state.selection

        store.removeProject(a)

        assertEquals(selection, state.selection)
        assertEquals(b, state.projects.single().id)
    }

    @Test
    fun newWorkspacesAreNamedWithTheLowestFreeNumber() {
        val project = addProject()

        val second = store.addWorkspace(project)
        val third = store.addWorkspace(project)
        store.renameWorkspace(second!!, "refactor-auth")
        val fourth = store.addWorkspace(project)
        store.closeWorkspace(third!!)
        val fifth = store.addWorkspace(project)

        val names = state.projects.single().workspaces.associate { it.id to it.name }
        // The first is named after the project; the ones after it are "workspace", "workspace 2"…
        assertEquals("api-gateway", names.values.first())
        assertEquals("refactor-auth", names[second])
        assertEquals("workspace", names[fourth])
        assertEquals("workspace 2", names[fifth])
    }

    @Test
    fun aNewWorkspaceIsSelectedWithOneShellInTheProjectsFolder() {
        val project = addProject("/dev/x")

        val workspace = store.addWorkspace(project)

        assertEquals(workspace, state.selection.workspace)
        assertEquals("/dev/x", this.workspace.layout.terminals().single().directory)
        assertEquals(this.workspace.layout.terminals().single().id, state.selection.terminal)
    }

    @Test
    fun noWorkspaceCanBeAddedToAProjectThatIsNotThere() {
        assertNull(store.addWorkspace(ProjectId("nothing")))
    }

    @Test
    fun closingTheSelectedWorkspaceSelectsTheNextOneElseThePreviousOne() {
        val project = addProject()
        val first = state.selection.workspace!!
        val second = store.addWorkspace(project)!!
        val third = store.addWorkspace(project)!!

        store.closeWorkspace(second)
        assertEquals(third, state.selection.workspace)
        store.closeWorkspace(third)
        assertEquals(first, state.selection.workspace)
        store.closeWorkspace(first)
        assertNull(state.selection.workspace)
        assertEquals(project, state.selection.project)
        assertEquals(emptyList(), state.projects.single().workspaces)
    }

    @Test
    fun splittingReplacesTheTerminalBySplitOfItAndANewShellThatHasTheFocus() {
        addProject("/dev/x")
        val old = state.selection.terminal!!

        val new = store.split(old, SplitDirection.ROW)!!

        val layout = workspace.layout as PaneNode.Split
        assertEquals(SplitDirection.ROW, layout.direction)
        assertEquals(0.5f, layout.ratio)
        assertEquals(listOf(old, new), workspace.layout.terminals().map { it.id })
        assertEquals(new, state.selection.terminal)
        assertEquals("/dev/x", workspace.layout.terminals().last().directory)
    }

    @Test
    fun theNewShellOfASplitStartsWhereTheSplitTerminalIs() {
        addProject("/dev/x")
        val old = state.selection.terminal!!
        store.setDirectory(old, "/dev/x/src")

        store.split(old, SplitDirection.COLUMN)

        assertEquals("/dev/x/src", workspace.layout.terminals().last().directory)
    }

    @Test
    fun splittingATerminalInTheMiddleOfATreeKeepsTheRest() {
        addProject()
        val a = state.selection.terminal!!
        val b = store.split(a, SplitDirection.ROW)!!
        val c = store.split(b, SplitDirection.COLUMN)!!

        val root = workspace.layout as PaneNode.Split
        assertEquals(a, (root.first as PaneNode.Leaf).terminal.id)
        val right = root.second as PaneNode.Split
        assertEquals(SplitDirection.COLUMN, right.direction)
        assertEquals(listOf(b, c), right.terminals().map { it.id })
    }

    private val PaneNode.terminals get() = terminals()

    @Test
    fun closingATerminalGivesItsSpaceToItsSibling() {
        addProject()
        val a = state.selection.terminal!!
        val b = store.split(a, SplitDirection.ROW)!!
        val c = store.split(b, SplitDirection.COLUMN)!!

        val result = store.closeTerminal(b)

        assertEquals(CloseResult.CLOSED, result)
        val root = workspace.layout as PaneNode.Split
        // The split that held b and c is gone: c is where it was.
        assertEquals(a, (root.first as PaneNode.Leaf).terminal.id)
        assertEquals(c, (root.second as PaneNode.Leaf).terminal.id)
    }

    @Test
    fun closingTheFocusedTerminalMovesTheFocusToTheOneBeforeItElseAfter() {
        addProject()
        val a = state.selection.terminal!!
        val b = store.split(a, SplitDirection.ROW)!!
        val c = store.split(b, SplitDirection.ROW)!!

        store.closeTerminal(c)
        assertEquals(b, state.selection.terminal)
        store.closeTerminal(a)
        assertEquals(b, state.selection.terminal)
    }

    @Test
    fun closingAnUnfocusedTerminalKeepsTheFocus() {
        addProject()
        val a = state.selection.terminal!!
        val b = store.split(a, SplitDirection.ROW)!!

        store.closeTerminal(a)

        assertEquals(b, state.selection.terminal)
    }

    @Test
    fun closingTheLastTerminalOfAWorkspaceDeletesIt() {
        val project = addProject()
        val first = state.selection.workspace!!
        val second = store.addWorkspace(project)!!
        val terminal = state.selection.terminal!!

        val result = store.closeTerminal(terminal)

        assertEquals(CloseResult.WORKSPACE_DELETED, result)
        assertEquals(listOf(first), state.projects.single().workspaces.map { it.id })
        assertEquals(first, state.selection.workspace)
        assertFalse(second in state.projects.single().workspaces.map { it.id })
    }

    @Test
    fun closingATerminalThatIsNotThereDoesNothing() {
        addProject()
        val before = state

        assertEquals(CloseResult.NOT_FOUND, store.closeTerminal(TerminalId("nothing")))
        assertEquals(before, state)
    }

    @Test
    fun aTerminalCanBeRenamedAndGoBackToItsDefaultName() {
        addProject()
        val id = state.selection.terminal!!

        store.renameTerminal(id, " build ")
        assertEquals("build", workspace.layout.terminals().single().name)
        store.renameTerminal(id, "  ")
        assertNull(workspace.layout.terminals().single().name)
    }

    @Test
    fun aTerminalCanHaveItsOwnColorScheme() {
        addProject()
        val id = state.selection.terminal!!

        store.setColorScheme(id, "Nord")
        assertEquals("Nord", workspace.layout.terminals().single().colorScheme)
        store.setColorScheme(id, null)
        assertNull(workspace.layout.terminals().single().colorScheme)
    }

    @Test
    fun movingATerminalAddsItToTheRightOfTheOtherWorkspaceAndFocusesIt() {
        val project = addProject()
        val first = state.selection.workspace!!
        val a = state.selection.terminal!!
        val b = store.split(a, SplitDirection.ROW)!!
        val second = store.addWorkspace(project)!!
        val c = state.selection.terminal!!

        assertTrue(store.moveTerminal(b, second))

        val target = state.projects.single().workspaces.first { it.id == second }
        assertEquals(listOf(c, b), target.layout.terminals().map { it.id })
        assertEquals(Selection(project, second, b), state.selection)
        // What it left is a single terminal now.
        assertEquals(a, (state.projects.single().workspaces.first { it.id == first }.layout as PaneNode.Leaf).terminal.id)
    }

    @Test
    fun movingTheLastTerminalOfAWorkspaceDeletesTheWorkspace() {
        val project = addProject()
        val first = state.selection.workspace!!
        val a = state.selection.terminal!!
        val second = store.addWorkspace(project)!!

        assertTrue(store.moveTerminal(a, second))

        assertEquals(listOf(second), state.projects.single().workspaces.map { it.id })
        assertFalse(first in state.projects.single().workspaces.map { it.id })
    }

    @Test
    fun aTerminalIsNotMovedToItsOwnWorkspaceNorToOneThatIsNotThere() {
        addProject()
        val terminal = state.selection.terminal!!

        assertFalse(store.moveTerminal(terminal, state.selection.workspace!!))
        assertFalse(store.moveTerminal(terminal, WorkspaceId("nothing")))
        assertFalse(store.moveTerminal(TerminalId("nothing"), state.selection.workspace!!))
    }

    @Test
    fun theRatioOfASplitIsKeptAwayFromTheEdges() {
        addProject()
        store.split(state.selection.terminal!!, SplitDirection.ROW)
        val split = workspace.layout as PaneNode.Split

        store.setSplitRatio(workspace.id, split.id, 0.7f)
        assertEquals(0.7f, (workspace.layout as PaneNode.Split).ratio)
        store.setSplitRatio(workspace.id, split.id, 0f)
        assertEquals(0.05f, (workspace.layout as PaneNode.Split).ratio)
        store.setSplitRatio(workspace.id, split.id, 3f)
        assertEquals(0.95f, (workspace.layout as PaneNode.Split).ratio)
    }

    @Test
    fun focusingATerminalSelectsItsWorkspaceAndProject() {
        val a = addProject("/a")
        val firstTerminal = state.selection.terminal!!
        val firstWorkspace = state.selection.workspace!!
        addProject("/b")

        store.focus(firstTerminal)

        assertEquals(Selection(a, firstWorkspace, firstTerminal), state.selection)
    }

    @Test
    fun maximizingFocusesTheTerminalAndFocusingAnotherPutsItBack() {
        addProject()
        val a = state.selection.terminal!!
        val b = store.split(a, SplitDirection.ROW)!!

        store.maximize(a)
        assertEquals(a, state.maximized)
        assertEquals(a, state.selection.terminal)
        store.focus(b)
        assertNull(state.maximized)
        store.maximize(b)
        store.maximize(null)
        assertNull(state.maximized)
        assertEquals(b, state.selection.terminal)
    }

    // A workspace keeps its maximized terminal while another one is selected, and has it again when it is selected again.
    @Test
    fun aWorkspaceIsStillMaximizedWhenTheUserComesBackToIt() {
        addProject()
        val first = workspace.id
        val a = state.selection.terminal!!
        store.split(a, SplitDirection.ROW)
        store.maximize(a)
        val other = store.addWorkspace(state.projects.single().id, "other")!!

        store.selectWorkspace(other)
        assertNull(state.maximized, "The other workspace has nothing maximized")
        store.selectWorkspace(first)

        assertEquals(a, state.maximized)
    }

    // Opening a terminal of another workspace (the bell, the board, the palette) leaves the maximized terminal of this one; opening a terminal under
    // the scrim of its own workspace puts that workspace's back, so that it is seen.
    @Test
    fun focusingATerminalPutsBackOnlyTheMaximizedTerminalOfItsOwnWorkspace() {
        addProject()
        val first = workspace.id
        val a = state.selection.terminal!!
        val b = store.split(a, SplitDirection.ROW)!!
        store.maximize(a)
        val other = store.addWorkspace(state.projects.single().id, "other")!!
        store.selectWorkspace(other)
        val c = state.selection.terminal!!
        val d = store.split(c, SplitDirection.ROW)!!
        store.maximize(c)

        store.focus(a)
        assertEquals(a, state.maximized)
        store.focus(d)
        assertNull(state.maximized, "The terminal that was opened is under the scrim")
        store.selectWorkspace(first)
        assertEquals(a, state.maximized)
        store.focus(b)
        assertNull(state.maximized)
    }

    @Test
    fun aMaximizedTerminalThatIsMovedAwayIsNoLongerMaximized() {
        addProject()
        val first = workspace.id
        val a = state.selection.terminal!!
        store.split(a, SplitDirection.ROW)
        store.maximize(a)
        val other = store.addWorkspace(state.projects.single().id, "other")!!

        store.moveTerminal(a, other)
        store.selectWorkspace(other)
        assertNull(state.maximized)
        store.selectWorkspace(first)
        assertNull(state.maximized)
    }

    @Test
    fun aClosedMaximizedTerminalThatIsReopenedIsNotMaximized() {
        addProject()
        val a = state.selection.terminal!!
        val b = store.split(a, SplitDirection.ROW)!!
        store.maximize(b)
        store.closeTerminal(b)

        store.reopenClosed()

        assertNull(state.maximized)
    }

    @Test
    fun closingTheMaximizedTerminalPutsTheOthersBack() {
        addProject()
        val a = state.selection.terminal!!
        val b = store.split(a, SplitDirection.ROW)!!
        store.maximize(b)

        store.closeTerminal(b)

        assertNull(state.maximized)
    }

    @Test
    fun selectingAWorkspaceSelectsItsFirstTerminal() {
        val project = addProject()
        val first = state.selection.workspace!!
        val firstTerminal = state.selection.terminal!!
        store.addWorkspace(project)

        store.selectWorkspace(first)

        assertEquals(Selection(project, first, firstTerminal), state.selection)
    }

    @Test
    fun theFontSizeStaysInTheRangeThatCanBeUsed() {
        store.updateSettings { it.copy(fontSize = 2f) }
        assertEquals(Settings.MIN_FONT_SIZE, state.settings.fontSize)
        store.updateSettings { it.copy(fontSize = 99f) }
        assertEquals(Settings.MAX_FONT_SIZE, state.settings.fontSize)
        store.updateSettings { it.copy(fontSize = 14f) }
        assertEquals(14f, state.settings.fontSize)
    }

    @Test
    fun theSelectionIsMadeToPointAtSomethingWhenTheStateIsBuiltFromAnInconsistentOne() {
        val workspace = Workspace(WorkspaceId("w"), "w", PaneNode.Leaf(TerminalSpec(TerminalId("t"), directory = "/p")), maximized = TerminalId("gone"))
        val project = Project(ProjectId("p"), "p", "/p", listOf(workspace))
        val built = KattyStore(KattyState(projects = listOf(project), selection = Selection(ProjectId("gone"), WorkspaceId("gone"), TerminalId("gone"))))

        assertEquals(Selection(ProjectId("p"), WorkspaceId("w"), TerminalId("t")), built.state.value.selection)
        assertNull(built.state.value.projects.single().workspaces.single().maximized)
    }

    @Test
    fun theIdsOfWhatIsCreatedAreDistinct() {
        val project = addProject()
        store.addWorkspace(project)
        store.split(state.selection.terminal!!, SplitDirection.ROW)

        val ids = state.allTerminals().map { it.terminal.id.value } + state.projects.flatMap { it.workspaces }.map { it.id.value } + project.value
        assertEquals(ids.size, ids.toSet().size)
        assertNotEquals(0, ids.size)
        assertNotNull(state.locate(state.selection.terminal!!))
    }

    @Test
    fun splittingAndClosingDoNotUndoAChangeMadeAtTheSameMoment() {
        // The sessions say where their shells are on threads of their own, while the window splits and closes.
        addProject("/a")
        val followed = state.selection.terminal!!
        val other = store.split(followed, SplitDirection.ROW)!!
        val lost = java.util.concurrent.atomic.AtomicInteger()
        val mover = Thread {
            repeat(20_000) {
                // What was written last is still there: a split or a close that was worked out from the state before it did not undo it.
                if (it > 0 && state.locate(followed)?.terminal?.directory != "/d${it - 1}") lost.incrementAndGet()
                store.setDirectory(followed, "/d$it")
            }
        }
        val splitter = Thread { repeat(20_000) { store.split(other, SplitDirection.COLUMN)?.let(store::closeTerminal) } }

        mover.start(); splitter.start()
        mover.join(); splitter.join()

        assertEquals(0, lost.get(), "Changes were undone")
    }

    @Test
    fun removingTheSelectedProjectOpensTheNextOneAtTheWorkspaceItHadLast() {
        val first = addProject("/a")
        val second = addProject("/b")
        val last = store.addWorkspace(second)!!
        store.selectProject(first)

        store.removeProject(first)

        assertEquals(second, state.selection.project)
        assertEquals(last, state.selection.workspace, "Not the first workspace of the project")
        assertEquals(last, state.projects.single().lastWorkspace)
    }

    @Test
    fun closingTheSelectedWorkspaceGivesTheNextOneTheTerminalThatHadTheFocusInIt() {
        val project = addProject("/a")
        val closed = state.selection.workspace!!
        store.addWorkspace(project)
        val first = state.selection.terminal!!
        val second = store.split(first, SplitDirection.ROW)!!
        store.focus(second)
        store.selectWorkspace(closed)

        store.closeWorkspace(closed)

        assertEquals(second, state.selection.terminal, "Not the first terminal of the workspace")
    }

    @Test
    fun theListenersAreToldOfAProjectThatIsRemovedAsItWas() {
        val id = addProject("/a")
        val terminal = workspace.layout.terminals().single().id
        store.setRunning(terminal, RunningCommand(listOf("vim")))
        addProject("/b")
        val told = mutableListOf<Project>()
        store.addRemovalListener { told += it }

        val before = state.projects.first { it.id == id }
        store.removeProject(id)
        store.removeProject(ProjectId("nothing"))

        assertEquals(listOf(before), told, "Told once, with what ran in it, before removeProject returned")
    }

    @Test
    fun aRemovedProjectIsRestoredWithItsIdsWhatRanAndTheWorkspaceItHadSelected() {
        val id = addProject("/a")
        val first = workspace.layout.terminals().single().id
        store.setRunning(first, RunningCommand(listOf("claude", "--resume", "x"), agent = "claude", agentSession = "x"))
        val split = store.split(first, SplitDirection.ROW)!!
        val second = store.addWorkspace(id, "second")!!
        store.selectWorkspace(state.projects.single().workspaces.first().id)
        store.focus(split)
        store.setProjectOpen(id, false)
        addProject("/b")
        val saved = state.projects.first { it.id == id }
        store.removeProject(id)

        val restored = store.restoreProject(saved)

        assertEquals(id, restored)
        val project = state.projects.last()
        assertEquals(saved.copy(open = true), project)
        assertEquals(listOf(id), state.projects.filter { it.directory == "/a" }.map { it.id })
        assertNotEquals(second, state.selection.workspace)
        assertEquals(Selection(id, saved.workspaces.first().id, split), state.selection, "The workspace selected last, and its terminal that had the focus")
        assertEquals("x", project.workspaces.first().layout.terminals().first().running?.agentSession)
    }

    @Test
    fun restoringAFolderThatIsAProjectSelectsIt() {
        val id = addProject("/a")
        val saved = state.projects.single()
        addProject("/b")

        assertEquals(id, store.restoreProject(saved.copy(id = ProjectId("other"))))
        assertEquals(2, state.projects.size)
        assertEquals(id, state.selection.project)
    }

    @Test
    fun aSavedProjectWhoseIdsAreTakenOpensAsANewProject() {
        addProject("/a")
        val taken = state.projects.single()
        val saved = taken.copy(id = ProjectId("saved"), directory = "/c")

        val restored = store.restoreProject(saved)

        assertNotEquals(ProjectId("saved"), restored)
        val project = state.projects.first { it.id == restored }
        assertEquals("/c", project.directory)
        assertTrue(project.workspaces.single().layout.terminals().none { it.id == taken.workspaces.single().layout.terminals().single().id })
    }
}

class UiScaleTest {
    // As the state file reads it: what a later version added is not an error.
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    @Test
    fun theUsualSizeIsOneAndTheScalesGoFromSmallerToBigger() {
        assertEquals(1f, Settings().effectiveUiScale)
        assertEquals(Settings.UI_SCALES.sorted(), Settings.UI_SCALES)
        assertEquals(true, 1f in Settings.UI_SCALES)
    }

    @Test
    fun steppingGoesToTheNextSizeAndStopsAtTheEnds() {
        assertEquals(1.1f, Settings().steppedUiScale(1))
        assertEquals(0.9f, Settings().steppedUiScale(-1))
        assertEquals(1.25f, Settings(uiScale = 1.1f).steppedUiScale(1))
        assertEquals(Settings.UI_SCALES.last(), Settings(uiScale = Settings.UI_SCALES.last()).steppedUiScale(1))
        assertEquals(Settings.UI_SCALES.first(), Settings(uiScale = Settings.UI_SCALES.first()).steppedUiScale(-1))
    }

    @Test
    fun aValueThatIsNotOneOfTheSizesIsTheNearestOne() {
        assertEquals(1.5f, Settings(uiScale = 1.6f).effectiveUiScale)
        assertEquals(1.75f, Settings(uiScale = 40f).effectiveUiScale, "A file edited by hand cannot make the text huge")
        assertEquals(0.8f, Settings(uiScale = 0.01f).effectiveUiScale)
    }

    @Test
    fun aFileWithoutTheSettingHasTheUsualSize() {
        val settings = json.decodeFromString(Settings.serializer(), """{"layout":"AUTO"}""")

        assertEquals(1f, settings.uiScale)
    }

}
