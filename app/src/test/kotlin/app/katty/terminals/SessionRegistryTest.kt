package app.katty.terminals

import app.katty.core.CursorShape
import app.katty.core.KattyStore
import app.katty.core.ScrollbackSize
import app.katty.core.SplitDirection
import app.katty.fileUrl
import app.katty.runsAProgram
import app.katty.terminal.TerminalCursorShape
import app.katty.terminal.TerminalSession
import app.katty.terminal.sh
import app.katty.tmpDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionRegistryTest {
    private var counter = 0
    private val store = KattyStore(newId = { "id${counter++}" })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val started = mutableListOf<TerminalSession>()
    private val themes = mutableListOf<String>()
    private val directories = mutableListOf<String>()
    private var script = "sleep 30"

    private val registry = SessionRegistry(
        store, scope, starter = kotlinx.coroutines.Dispatchers.Unconfined,
        loadTheme = { name -> themes += name; null },
        start = { spec, _, _ ->
            directories += spec.directory
            TerminalSession.start(80, 5, command = sh(script), directory = spec.directory).also { started += it }
        },
    )

    @AfterTest
    fun close() {
        registry.close()
        scope.cancel()
    }

    private fun sync(dark: Boolean = false) = registry.sync(store.state.value, dark)

    @Test
    fun aChangeOfTheCursorIsGivenToTheRunningSessions() {
        store.addProject(tmpDirectory)
        sync()
        val session = registry.handles.value.values.single().session!!

        store.updateSettings { it.copy(cursorShape = CursorShape.BAR, cursorBlink = false) }
        sync()

        val cursor = kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeout(15_000) { session.frames.first { it.cursor.shape == TerminalCursorShape.BAR }.cursor }
        }
        assertEquals(false, cursor.blinking)
    }

    @Test
    fun aChangeOfTheTextSettingsIsGivenToTheRunningSessions() {
        script = """printf '\033[31mn\033[1mb'; sleep 30"""
        store.addProject(tmpDirectory)
        sync()
        val session = registry.handles.value.values.single().session!!
        val normal = runBlocking {
            withTimeout(15_000) { session.frames.first { it.rows[0].cells.take(2).joinToString("") { c -> c.text } == "nb" } }
        }.rows[0].cells

        store.updateSettings { it.copy(boldIsBright = true) }
        sync()

        val bright = runBlocking {
            withTimeout(15_000) { session.frames.first { it.rows[0].cells[1].foreground != normal[1].foreground } }
        }.rows[0].cells
        assertEquals(normal[0].foreground, bright[0].foreground, "Red that is not bold stays")
    }

    @Test
    fun loweringTheScrollbackDeletesTheOlderLinesOfTheRunningSessions() {
        script = "seq 1 60000; echo done; sleep 30"
        store.addProject(tmpDirectory)
        sync()
        val session = registry.handles.value.values.single().session!!
        val deadline = System.nanoTime() + 30_000_000_000L
        while ("done" !in session.viewportText()) {
            check(System.nanoTime() < deadline) { "Still waiting for the output" }
            Thread.sleep(20)
        }
        val before = session.rowCount()

        store.updateSettings { it.copy(scrollback = ScrollbackSize.SMALL) }
        sync()

        assertTrue(session.rowCount() < before, "The older lines are gone: ${session.rowCount()} rows of $before")
    }

    @Test
    fun aShellThatIsStartedAgainHasTheSettingsAsTheyAreNow() {
        store.addProject(tmpDirectory)
        sync()
        val id = store.state.value.selection.terminal!!

        // Not synced: what the registry saw last is the old settings, which must not be what the new shell gets.
        store.updateSettings { it.copy(cursorShape = CursorShape.UNDERLINE) }
        registry.restart(id)

        val session = registry.handles.value.values.single().session!!
        val shape = runBlocking {
            withTimeout(15_000) { session.frames.first { it.cursor.shape == TerminalCursorShape.UNDERLINE } }.cursor.shape
        }
        assertEquals(TerminalCursorShape.UNDERLINE, shape)
    }

    @Test
    fun startsOneSessionForEachTerminalOfEveryWorkspace() {
        val project = store.addProject(tmpDirectory)
        store.addWorkspace(project)
        store.split(store.state.value.selection.terminal!!, SplitDirection.ROW)

        sync()

        assertEquals(3, registry.handles.value.size)
        assertEquals(store.state.value.allTerminals().map { it.terminal.id }.toSet(), registry.handles.value.keys)
        assertTrue(registry.handles.value.values.all { it.session != null })
    }

    // A registry whose shells take long to start, as a program on a slow disk does, started where they would be.
    private fun slowRegistry(made: MutableList<TerminalSession>) = SessionRegistry(
        store, scope, loadTheme = { null }, starter = Dispatchers.IO,
        start = { spec, _, _ ->
            Thread.sleep(500)
            TerminalSession.start(80, 5, command = sh("sleep 30"), directory = spec.directory).also { synchronized(made) { made += it } }
        },
    )

    @Test
    fun aShellThatTakesLongToStartDoesNotHoldTheCaller() {
        val made = mutableListOf<TerminalSession>()
        val slow = slowRegistry(made)
        try {
            store.addProject(tmpDirectory)
            val id = store.state.value.selection.terminal!!

            val begun = System.nanoTime()
            slow.sync(store.state.value)
            val tookMs = (System.nanoTime() - begun) / 1_000_000

            assertTrue(tookMs < 200, "Syncing took ${tookMs}ms: it is the UI's thread")
            awaitUntil("the shell to have started") { slow.handles.value[id]?.session != null }
        } finally {
            slow.close()
        }
    }

    @Test
    fun aTerminalThatIsGoneBeforeItsShellStartedHasThatShellClosed() {
        val made = mutableListOf<TerminalSession>()
        val slow = slowRegistry(made)
        try {
            store.addProject(tmpDirectory)
            val id = store.state.value.selection.terminal!!
            slow.sync(store.state.value)

            store.closeTerminal(id)
            slow.sync(store.state.value)

            awaitUntil("the shell to have started") { synchronized(made) { made.isNotEmpty() } }
            awaitUntil("and to be closed") { synchronized(made) { made.single() }.exited.value != null }
            assertNull(slow.handles.value[id])
        } finally {
            slow.close()
        }
    }

    @Test
    fun aTerminalThatIsOpenedAgainBeforeItsFirstShellStartedHasTheShellThatWasStartedForIt() {
        // The shells start one after the other, in the order they were asked for, and the first one waits until the terminal has been closed and
        // opened again: it is ready before the one that was started for it then.
        val starter = java.util.concurrent.Executors.newSingleThreadExecutor()
        val reopened = java.util.concurrent.CountDownLatch(1)
        val begun = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val made = java.util.concurrent.CopyOnWriteArrayList<TerminalSession>()
        val slow = SessionRegistry(
            store, scope, loadTheme = { null }, starter = starter.asCoroutineDispatcher(),
            start = { spec, _, _ ->
                val first = begun.merge(spec.id.value, 1, Int::plus) == 1
                if (first) reopened.await(10, java.util.concurrent.TimeUnit.SECONDS)
                val script = if (first) "echo first; sleep 30" else "echo second; sleep 30"
                TerminalSession.start(80, 5, command = sh(script), directory = spec.directory, shellIntegration = false).also { made += it }
            },
        )
        try {
            store.addProject(tmpDirectory)
            val id = store.state.value.selection.terminal!!
            store.split(id, SplitDirection.ROW)
            slow.sync(store.state.value)
            store.closeTerminal(id)
            slow.sync(store.state.value)

            assertEquals(id, store.reopenClosed())
            slow.sync(store.state.value)
            reopened.countDown()

            awaitUntil("the shell that was started for it again") { slow.handles.value[id]?.session?.readText()?.contains("second") == true }
            awaitUntil("the first to be closed") { made.size == 3 && made.count { it.exited.value != null } == 1 }
        } finally {
            slow.close()
            starter.shutdown()
        }
    }

    @Test
    fun reopeningAShellForgetsWhatRanOverTheOldOneForGood() {
        // The first shell of each terminal runs a program; the ones that are opened again do not.
        val begun = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val reopening = SessionRegistry(
            store, scope, starter = Dispatchers.Unconfined, loadTheme = { null },
            start = { spec, _, _ ->
                val first = begun.merge(spec.id.value, 1, Int::plus) == 1
                TerminalSession.start(80, 5, command = sh(if (first) runsAProgram(30) else "sleep 30"), directory = spec.directory)
            },
        )
        try {
            store.addProject(tmpDirectory)
            repeat(7) { store.split(store.state.value.selection.terminal!!, SplitDirection.ROW) }
            reopening.sync(store.state.value)
            val ids = store.state.value.allTerminals().map { it.terminal.id }
            awaitUntil("every program to be kept") { ids.all { store.state.value.locate(it)?.terminal?.running != null } }

            ids.forEach(reopening::restart)
            // A poll of an old shell that was on its way to write when it was stopped would put its program back.
            Thread.sleep(1_200)

            assertTrue(ids.all { store.state.value.locate(it)?.terminal?.running == null }, "What ran over an old shell came back")
            assertTrue(reopening.processNames.value.keys.all { it in reopening.handles.value.keys })
        } finally {
            reopening.close()
        }
    }

    @Test
    fun quittingClosesTheSessionsTogether() {
        // Programs that ignore the hang-up: each is killed after its grace, which one after another would add up.
        script = "trap '' HUP; while :; do sleep 1; done"
        val project = store.addProject(tmpDirectory)
        store.addWorkspace(project)
        repeat(4) { store.split(store.state.value.selection.terminal!!, SplitDirection.ROW) }
        sync()
        val count = registry.handles.value.size
        assertTrue(count >= 5)

        val begun = System.nanoTime()
        registry.close()
        val tookMs = (System.nanoTime() - begun) / 1_000_000

        assertTrue(tookMs < 1_000, "Closing $count sessions took ${tookMs}ms")
        assertTrue(started.all { it.exited.value != null }, "Every program ended")
    }

    @Test
    fun theProgramThatHasEachTerminalIsToldInOnePlaceAndForgottenWithTheTerminal() {
        store.addProject(tmpDirectory)
        val first = store.state.value.selection.terminal!!
        val second = store.split(first, SplitDirection.ROW)!!
        sync()

        awaitUntil("every terminal has its program") { registry.processNames.value.keys == setOf(first, second) }
        assertTrue(registry.processNames.value.values.all { !it.isNullOrEmpty() })

        store.closeTerminal(second)
        sync()
        awaitUntil("the closed terminal is forgotten") { second !in registry.processNames.value }
        assertEquals(setOf(first), registry.processNames.value.keys)
    }

    private fun awaitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue(condition(), what)
    }

    @Test
    fun whatRanOverAShellThatEndedIsNotStartedAgain() {
        // A program has the terminal (job control on, as in an interactive shell), and the shell ends right after it (as after `exec vim`).
        script = runsAProgram(2)
        store.addProject(tmpDirectory)
        sync()
        val id = store.state.value.selection.terminal!!
        awaitUntil("the program to be kept") { store.state.value.locate(id)?.terminal?.running != null }

        awaitUntil("the terminal to end") { registry.handles.value[id]?.session?.exited?.value != null }

        awaitUntil("what ran to be forgotten") { store.state.value.locate(id)?.terminal?.running == null }
    }

    @Test
    fun syncingAgainKeepsTheSessionsThatAreThere() {
        store.addProject(tmpDirectory)
        sync()
        val before = registry.handles.value.values.single()

        sync()

        assertEquals(1, started.size)
        assertTrue(before === registry.handles.value.values.single())
    }

    @Test
    fun closesTheSessionOfATerminalThatIsGone() {
        store.addProject(tmpDirectory)
        val first = store.state.value.selection.terminal!!
        val second = store.split(first, SplitDirection.ROW)!!
        sync()
        val session = registry.handles.value.getValue(first).session!!

        store.closeTerminal(first)
        sync()

        assertEquals(setOf(second), registry.handles.value.keys)
        // Its shell was ended: the session reports that it exited.
        runBlocking { withTimeout(10_000) { session.exited.filterNotNull().first() } }
    }

    @Test
    fun aShellThatCannotBeStartedLeavesATerminalWithItsFailure() {
        val failing = SessionRegistry(store, scope, starter = kotlinx.coroutines.Dispatchers.Unconfined, loadTheme = { null }, start = { _, _, _ -> throw IllegalStateException("no such shell") })
        store.addProject(tmpDirectory)

        failing.sync(store.state.value)

        val handle = failing.handles.value.values.single()
        assertNull(handle.session)
        assertEquals("no such shell", handle.failure)
    }

    @Test
    fun theColorSchemeOfATerminalIsItsOwnOrTheDefaultOfTheSettings() {
        store.addProject(tmpDirectory)
        val id = store.state.value.selection.terminal!!
        sync()
        assertEquals("Alabaster", registry.schemeOf(id))
        store.setColorScheme(id, "Nord")
        sync()
        assertEquals("Nord", registry.schemeOf(id))
        store.setColorScheme(id, null)
        sync()
        assertEquals("Alabaster", registry.schemeOf(id))

        // Each scheme is read once.
        assertEquals(listOf("Alabaster", "Nord"), themes)
    }

    @Test
    fun aChangeOfTheDefaultSchemeReachesTheTerminalsThatDoNotHaveTheirOwn() {
        store.addProject(tmpDirectory)
        sync()

        store.updateSettings { it.copy(lightColorScheme = "Nord") }
        sync()

        assertEquals(listOf("Alabaster", "Nord"), themes)
    }

    @Test
    fun aTerminalWithoutASchemeOfItsOwnFollowsTheThemeOfTheApplication() {
        store.addProject(tmpDirectory)
        val follows = store.state.value.selection.terminal!!
        val own = store.split(follows, app.katty.core.SplitDirection.ROW)!!
        store.setColorScheme(own, "Nord")
        sync()
        assertEquals("Alabaster", registry.schemeOf(follows))

        sync(dark = true)

        assertEquals("Dracula", registry.schemeOf(follows))
        assertEquals("Nord", registry.schemeOf(own), "A terminal's own scheme is its own in both themes")
        sync(dark = false)
        assertEquals("Alabaster", registry.schemeOf(follows))
        assertEquals(setOf("Alabaster", "Nord", "Dracula"), themes.toSet())
        assertEquals(themes.distinct(), themes, "Each scheme is read once")
    }

    @Test
    fun aTerminalThatIsStartedAgainInTheDarkTakesTheDarkScheme() {
        store.addProject(tmpDirectory)
        val id = store.state.value.selection.terminal!!
        sync(dark = true)

        registry.restart(id)

        assertEquals("Dracula", registry.schemeOf(id))
    }

    @Test
    fun whereTheShellGoesIsWhereTheTerminalStartsNextTime() {
        script = "printf '\\033]7;%s\\007' '${fileUrl(tmpDirectory)}'; sleep 30"
        store.addProject("/")
        val id = store.state.value.selection.terminal!!

        sync()

        val deadline = System.nanoTime() + 10_000_000_000
        while (store.state.value.locate(id)!!.terminal.directory != tmpDirectory && System.nanoTime() < deadline) Thread.sleep(20)
        assertEquals(tmpDirectory, store.state.value.locate(id)!!.terminal.directory)
    }

    private fun git(directory: java.io.File, vararg arguments: String) {
        val process = ProcessBuilder(listOf("git", "-c", "user.name=t", "-c", "user.email=t@t", "-c", "init.defaultBranch=main") + arguments).directory(directory).redirectErrorStream(true).start()
        val output = process.inputStream.readBytes()
        check(process.waitFor() == 0) { output.decodeToString() }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue(condition(), what)
    }

    // The branch that the terminal is in, as its handle says it.
    private fun branch(id: app.katty.core.TerminalId): String? =
        registry.handles.value.getValue(id).git.value?.takeIf { it.kind == app.katty.core.GitKind.BRANCH }?.name

    @Test
    fun aTerminalKnowsTheBranchItsShellIsIn() {
        val repo = kotlin.io.path.createTempDirectory("katty-registry").toRealPath().toFile()
        try {
            git(repo, "init")
            store.addProject(repo.path)
            val id = store.state.value.selection.terminal!!

            sync()

            await("the branch is read") { branch(id) == "main" }
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun aBranchThatIsCheckedOutWhileAProgramRunsIsSeen() {
        val repo = kotlin.io.path.createTempDirectory("katty-registry").toRealPath().toFile()
        try {
            git(repo, "init")
            store.addProject(repo.path)
            val id = store.state.value.selection.terminal!!
            sync()
            await("the branch is read") { branch(id) == "main" }

            // What an agent does: the program still runs, and the shell says nothing.
            git(repo, "checkout", "-b", "feature")

            await("the new branch is seen") { branch(id) == "feature" }
            assertEquals("feature", registry.gitInfos.value[id]?.name)
        } finally {
            repo.deleteRecursively()
        }
    }

    // What an agent or an IDE does: a file of the tree is edited, a file is staged, while the shell says nothing.
    @Test
    fun theChangesOfTheTreeAreSeenWithoutTheShellSayingAnything() {
        val repo = kotlin.io.path.createTempDirectory("katty-registry").toRealPath().toFile()
        try {
            git(repo, "init")
            java.io.File(repo, "a.txt").writeText("a")
            git(repo, "add", ".")
            git(repo, "-c", "commit.gpgsign=false", "commit", "-m", "first")
            store.addProject(repo.path)
            val id = store.state.value.selection.terminal!!
            sync()
            val changes = { registry.handles.value.getValue(id).git.value?.status?.changes }
            await("a clean tree is read") { changes() == app.katty.core.GitChanges() }

            java.io.File(repo, "a.txt").writeText("changed")
            await("an edit is seen") { changes() == app.katty.core.GitChanges(modified = 1) }

            git(repo, "add", ".")
            await("what is staged is seen") { changes() == app.katty.core.GitChanges(staged = 1) }
            assertEquals(repo.path, registry.gitInfos.value[id]?.tree)
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun theBranchIsTheOneOfTheDirectoryOfTheProgramThatRunsThenTheShells() {
        val repo = kotlin.io.path.createTempDirectory("katty-registry").toRealPath().toFile()
        val other = kotlin.io.path.createTempDirectory("katty-registry-other").toRealPath().toFile()
        try {
            git(repo, "init")
            git(other, "init")
            git(other, "checkout", "-b", "elsewhere")
            // A program that works in another repository than the shell's (job control on, so that it has the terminal), and the shell's own after it.
            // On Windows a program that the shell started in the background there, which is a child of the shell (and the other way does not
            // parse with TestProgram).
            script = if (app.katty.core.isWindows) "cd '${other.path}'; exec ping -n 4 127.0.0.1 & wait; cd '${repo.path}'; sleep 30" else "set -m; (cd '${other.path}' && exec sleep 3); sleep 30"
            store.addProject(repo.path)
            val id = store.state.value.selection.terminal!!

            sync()

            await("the branch of the program's directory") { branch(id) == "elsewhere" }
            await("the branch of the shell's once it ended") { branch(id) == "main" }
        } finally {
            repo.deleteRecursively()
            other.deleteRecursively()
        }
    }

    @Test
    fun aTerminalOutsideARepositoryHasNoBranchAndOneThatGoesThereLosesIt() {
        val repo = kotlin.io.path.createTempDirectory("katty-registry").toRealPath().toFile()
        val plain = kotlin.io.path.createTempDirectory("katty-registry-plain").toRealPath().toFile()
        try {
            git(repo, "init")
            // The shell goes to a folder that is not in a repository.
            script = "printf '\\033]7;%s\\007' '${fileUrl(plain.path)}'; sleep 30"
            store.addProject(repo.path)
            val id = store.state.value.selection.terminal!!

            sync()

            await("the folder that the shell went to is the terminal's") { store.state.value.locate(id)!!.terminal.directory == plain.path }
            await("it has no branch there") { registry.handles.value.getValue(id).git.value == null }
        } finally {
            repo.deleteRecursively()
            plain.deleteRecursively()
        }
    }

    @Test
    fun aTerminalStartsWhereItLastWasIfThatFolderIsStillThere() {
        val project = kotlin.io.path.createTempDirectory("katty-project").toRealPath().toFile()
        val inside = java.io.File(project, "src").also { it.mkdirs() }
        try {
            store.addProject(project.path)
            store.setDirectory(store.state.value.selection.terminal!!, inside.path)
            val directories = mutableListOf<String>()
            val recording = SessionRegistry(store, scope, starter = kotlinx.coroutines.Dispatchers.Unconfined, loadTheme = { null }, start = { spec, _, _ -> directories += spec.directory; TerminalSession.start(80, 5, command = listOf("/bin/sleep", "30"), directory = spec.directory) })

            recording.sync(store.state.value)

            assertEquals(listOf(inside.path), directories)
            recording.close()
        } finally {
            project.deleteRecursively()
        }
    }

    @Test
    fun aTerminalWhoseFolderIsGoneStartsInTheFolderOfItsProject() {
        val project = kotlin.io.path.createTempDirectory("katty-project").toRealPath().toFile()
        try {
            store.addProject(project.path)
            store.setDirectory(store.state.value.selection.terminal!!, "/nonexistent/folder")
            val directories = mutableListOf<String>()
            val recording = SessionRegistry(store, scope, starter = kotlinx.coroutines.Dispatchers.Unconfined, loadTheme = { null }, start = { spec, _, _ -> directories += spec.directory; TerminalSession.start(80, 5, command = listOf("/bin/sleep", "30"), directory = spec.directory) })

            recording.sync(store.state.value)

            assertEquals(listOf(project.path), directories)
            recording.close()
        } finally {
            project.deleteRecursively()
        }
    }

    @Test
    fun aShellThatEndsLeavesItsOutputAndSaysThatItIsOver() {
        script = "printf hello"
        store.addProject(tmpDirectory)
        val id = store.state.value.selection.terminal!!

        sync()

        val session = registry.handles.value.getValue(id).session!!
        await("the end is on the screen") { session.screenText().let { "hello" in it && "[Process completed]" in it } }
        assertEquals(0, session.exited.value)
    }

    @Test
    fun restartingStartsAnotherShellInThePlaceOfTheFirst() {
        store.addProject(tmpDirectory)
        val id = store.state.value.selection.terminal!!
        sync()
        val before = registry.handles.value.getValue(id)

        registry.restart(id)

        val after = registry.handles.value.getValue(id)
        assertNotSame(before, after)
        assertNotNull(after.session)
        assertNotSame(before.session, after.session)
        assertEquals(1, after.generation)
        assertEquals(2, started.size)
    }

    @Test
    fun aTerminalThatIsRestartedStartsAtTheRootOfItsProject() {
        val project = java.nio.file.Files.createTempDirectory("katty-restart").toRealPath()
        try {
            val deep = java.nio.file.Files.createDirectories(project.resolve("src/deep"))
            store.addProject(project.toString())
            val id = store.state.value.selection.terminal!!
            store.setDirectory(id, deep.toString())
            sync()

            registry.restart(id)

            assertEquals(listOf(deep.toString(), project.toString()), directories, "The first shell where it was, the new one at the root")
            assertEquals(project.toString(), store.state.value.locate(id)!!.terminal.directory)
        } finally {
            project.toFile().deleteRecursively()
        }
    }

    @Test
    fun hidesTheSessionsThatAreNotShown() {
        store.addProject(tmpDirectory)
        val first = store.state.value.selection.terminal!!
        val second = store.split(first, SplitDirection.ROW)!!
        sync()

        registry.setVisible(setOf(second))

        assertEquals(false, registry.handles.value.getValue(first).session!!.visible.value)
        assertEquals(true, registry.handles.value.getValue(second).session!!.visible.value)
    }
}
