package app.katty.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StateFileTest {
    private val directory: Path = Files.createTempDirectory("katty-state")
    private val path = directory.resolve("state.json")
    private val file = StateFile(path)

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    private fun built(): KattyState {
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        val project = store.addProject("/dev/api-gateway")
        val first = store.state.value.selection.terminal!!
        val second = store.split(first, SplitDirection.ROW)!!
        store.split(second, SplitDirection.COLUMN)
        store.renameTerminal(first, "claude")
        store.setColorScheme(second, "Nord")
        store.addWorkspace(project, "release-notes")
        store.setProjectOpen(project, false)
        store.updateSettings { it.copy(theme = ThemeMode.DARK, layout = LayoutMode.VERTICAL, fontSize = 14f, ligatures = false, secureInput = SecureInput.PASSWORD_PROMPTS, cursorShape = CursorShape.BAR, cursorBlink = false, restoreContents = false, optionKey = OptionKey.LEFT_IS_ALT, bell = BellMode.SOUND, attentionSound = false, copyOnSelect = true, commandMarks = false, boldIsBright = true, minimumContrast = MinimumContrast.NORMAL, scrollback = ScrollbackSize.LARGE, view = MainView.BOARD, usageHidden = setOf(usageKey(Agent.CLAUDE, "Week (Sonnet only)"))) }
        return store.state.value
    }

    @Test
    fun theUsageIsShownInThePanelUnlessAFileSaysOtherwise() {
        path.writeText("""{"version": ${KattyState.VERSION}, "settings": {"compactUsage": true}}""")
        val settings = file.load().settings
        assertTrue(settings.showUsage)
        assertFalse(settings.usageInWindow)

        file.save(KattyState(settings = Settings(showUsage = false, usageInWindow = true)))
        assertEquals(false, file.load().settings.showUsage)
        assertTrue(file.load().settings.usageInWindow)
    }

    @Test
    fun theSoundOfAnAgentThatNeedsTheUserIsOnUnlessAFileSaysOtherwise() {
        // A file that was written before the setting existed.
        path.writeText("""{"version": ${KattyState.VERSION}, "settings": {"bell": "OFF"}}""")
        assertTrue(file.load().settings.attentionSound)

        file.save(KattyState(settings = Settings(attentionSound = false)))
        assertFalse(file.load().settings.attentionSound)
    }

    @Test
    fun aRunningProgramSurvivesBeingWrittenAndReadAndAnOldFileHasNone() {
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        store.addProject("/dev/api")
        val terminal = store.state.value.selection.terminal!!
        store.setRunning(terminal, RunningCommand(listOf("claude", "--resume", "abc"), "/dev/api/sub", "claude", "abc"))
        val state = store.state.value

        file.save(state)

        assertEquals(state, file.load())
        assertEquals("abc", file.load().locate(terminal)!!.terminal.running!!.agentSession)
        store.setRunning(terminal, null)
        file.save(store.state.value)
        assertFalse("argv" in path.readText(), "A terminal at its shell has nothing of the command in the file")
        assertEquals(null, file.load().locate(terminal)!!.terminal.running)
    }

    @Test
    fun theTerminalThatHadTheFocusInAWorkspaceSurvivesBeingWrittenAndReadAndAnOldFileHasNone() {
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        store.addProject("/dev/api")
        val first = store.state.value.selection.terminal!!
        val second = store.split(first, SplitDirection.ROW)!!
        store.focus(first)
        store.focus(second)
        val state = store.state.value

        file.save(state)

        assertEquals(second, file.load().selectedWorkspace!!.focused)
        // A file that was written before the field existed has none, and the first terminal has the focus.
        path.writeText(path.readText().replace(Regex(""",\s*"focused":\s*("[^"]*"|null)"""), ""))
        assertEquals(null, file.load().selectedWorkspace!!.focused)
    }

    @Test
    fun theIdeOfAWorkspaceSurvivesBeingWrittenAndReadAndOneThatIsNotKnownIsNone() {
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        store.addProject("/dev/api")
        store.setWorkspaceIde(store.state.value.selection.workspace!!, Ide.INTELLIJ_IDEA)

        file.save(store.state.value)

        assertEquals(Ide.INTELLIJ_IDEA, Ide.named(file.load().selectedWorkspace!!.ide))
        // An IDE that a later version knows, and this one does not: the file is read, and the workspace asks.
        path.writeText(path.readText().replace("\"INTELLIJ_IDEA\"", "\"ZED\""))
        val loaded = file.load().selectedWorkspace!!
        assertEquals("ZED", loaded.ide)
        assertEquals(null, Ide.named(loaded.ide))
    }

    @Test
    fun theAiCommandSurvivesBeingWrittenAndReadAndAFileWithoutItHasTheDefault() {
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        store.updateSettings { it.copy(aiCommand = "claude --model sonnet -p \"\$PROMPT\"", fontSize = 20f) }

        file.save(store.state.value)

        assertEquals("claude --model sonnet -p \"\$PROMPT\"", file.load().settings.aiCommand)
        // A file written before the setting existed has none: the default.
        path.writeText(path.readText().replace(Regex(",\\s*\"aiCommand\":\\s*\"(\\\\.|[^\"\\\\])*\""), ""))
        val loaded = file.load().settings
        assertEquals(null, loaded.aiCommand)
        assertEquals(20f, loaded.fontSize, "The rest of the file is read")
    }

    @Test
    fun theCommandThatWasRunSurvivesBeingWrittenAndRead() {
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        store.addProject("/dev/api")
        val workspace = store.state.value.selection.workspace!!
        store.setRunCommand(workspace, "./gradlew :app:run")

        file.save(store.state.value)

        val loaded = file.load()
        assertEquals("./gradlew :app:run", loaded.selectedWorkspace!!.runCommand)
        assertEquals("./gradlew :app:run", loaded.selectedProject!!.runCommand)
    }

    @Test
    fun theShortcutsThatWereChangedSurviveBeingWrittenAndReadAndAnOldFileHasNone() {
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        store.addProject("/dev/api")
        store.updateSettings { it.copy(shortcuts = mapOf("SPLIT_MAIN" to "meta+shift:69", "FIND" to "none")) }
        val state = store.state.value

        file.save(state)

        assertEquals(mapOf("SPLIT_MAIN" to "meta+shift:69", "FIND" to "none"), file.load().settings.shortcuts)
        // A file that was written before the setting existed has none: every shortcut is its default.
        path.writeText(path.readText().replace(Regex(",\\s*\"shortcuts\":\\s*\\{[^}]*\\}"), ""))
        assertEquals(emptyMap(), file.load().settings.shortcuts)
    }

    @Test
    fun noFileIsAnEmptyState() {
        assertEquals(KattyState(), file.load())
    }

    @Test
    fun theOneColorSchemeOfAnOlderFileIsTheSchemeOfBothThemes() {
        path.writeText("""{"version": ${KattyState.VERSION}, "settings": {"colorScheme": "Nord"}}""")

        val settings = file.load().settings

        assertEquals("Nord", settings.lightColorScheme)
        assertEquals("Nord", settings.darkColorScheme, "What the user chose stays until they choose another for a theme")
        assertEquals(null, settings.colorScheme)
    }

    // The second spend line was "7 days" and is "This week": a period that the user hid stays hidden under its new name.
    @Test
    fun aHiddenSevenDaysIsAHiddenWeek() {
        path.writeText("""{"version": ${KattyState.VERSION}, "settings": {"usageHidden": ["opencode/7 days", "omp/Today", "claude/Week (Sonnet only)"]}}""")

        assertEquals(setOf("opencode/This week", "omp/Today", "claude/Week (Sonnet only)"), file.load().settings.usageHidden)
    }

    // The window of the last days is not called "7 days": what the user hid of it is not taken for the week of an older file.
    @Test
    fun aHiddenWindowOfTheLastDaysStaysWhatItIs() {
        val hidden = usageKey(Agent.OPENCODE, lastDaysLabel(Settings.DEFAULT_SPEND_DAYS))
        path.writeText("""{"version": ${KattyState.VERSION}, "settings": {"usageHidden": ["$hidden"]}}""")

        assertEquals(setOf(hidden), file.load().settings.usageHidden)
    }

    // Off by default, 7 days once it is turned on, and kept to what can be read whatever the file says.
    @Test
    fun theSpendWindowIsOffByDefaultAndItsDaysAreKeptInRange() {
        assertEquals(null, Settings().effectiveSpendDays)
        assertEquals(7, Settings(spendLastDays = true).effectiveSpendDays)
        assertEquals(Settings.MIN_SPEND_DAYS, Settings(spendLastDays = true, spendDays = 0).effectiveSpendDays)
        assertEquals(Settings.MAX_SPEND_DAYS, Settings(spendLastDays = true, spendDays = 10_000).effectiveSpendDays)
        path.writeText("""{"version": ${KattyState.VERSION}, "settings": {"spendLastDays": true, "spendDays": 30}}""")
        assertEquals(30, file.load().settings.effectiveSpendDays)
    }

    // Midnight by default, an hour of the day whatever the file says.
    @Test
    fun theHourADayStartsAtIsMidnightByDefaultAndAnHourOfTheDay() {
        assertEquals(0, Settings().effectiveDayStartHour)
        assertEquals(0, Settings(dayStartHour = -3).effectiveDayStartHour)
        assertEquals(23, Settings(dayStartHour = 30).effectiveDayStartHour)
        path.writeText("""{"version": ${KattyState.VERSION}, "settings": {"dayStartHour": 4}}""")
        assertEquals(4, file.load().settings.effectiveDayStartHour)
    }

    @Test
    fun theDefaultSchemeOfAnOlderFileWasNoChoiceAndTheDarkThemeGetsItsOwn() {
        // An older file always wrote the scheme, the default too.
        path.writeText("""{"version": ${KattyState.VERSION}, "settings": {"colorScheme": "Alabaster"}}""")

        val settings = file.load().settings

        assertEquals("Alabaster", settings.lightColorScheme)
        assertEquals("Dracula", settings.darkColorScheme)
    }

    @Test
    fun theSchemesOfBothThemesSurviveAndTheOldOneIsNotWritten() {
        val state = KattyState(settings = Settings(lightColorScheme = "GitHub", darkColorScheme = "Nord"))

        file.save(state)

        assertEquals(state.settings, file.load().settings)
        assertFalse("\"colorScheme\"" in path.readText(), "Only the schemes of the two themes are written")
        assertEquals("Nord", file.load().settings.colorScheme(dark = true))
        assertEquals("GitHub", file.load().settings.colorScheme(dark = false))
    }

    @Test
    fun aStateSurvivesBeingWrittenAndRead() {
        val state = built()

        file.save(state)

        assertEquals(state, file.load())
    }

    // What is maximized is kept in memory only: a launch starts with nothing maximized.
    @Test
    fun theTerminalThatIsMaximizedIsNotKept() {
        val state = built()
        val maximized = state.copy(projects = state.projects.map { project ->
            project.copy(workspaces = project.workspaces.map { it.copy(maximized = it.layout.terminals().first().id) })
        })
        assertEquals(state.selection.terminal, maximized.maximized)

        file.save(maximized)

        assertFalse(path.readText().contains("maximized"))
        assertEquals(state, file.load())
    }

    // A file of a version that kept the maximized terminal in the selection (and wrote it as null) is still read.
    @Test
    fun theMaximizedTerminalOfAnOlderSelectionIsIgnored() {
        file.save(built())
        path.writeText(path.readText().replace("\"selection\": {", "\"selection\": {\n        \"maximized\": null,"))
        assertTrue(path.readText().contains("\"maximized\": null"))

        assertEquals(built(), file.load())
    }

    @Test
    fun writingLeavesNoTemporaryFile() {
        file.save(built())

        assertEquals(listOf("state.json"), directory.listDirectoryEntries().map { it.fileName.toString() })
    }

    @Test
    fun twoWritersAtOnceLeaveAWholeFile() {
        // The debounced writer and the flush of the quit, on two threads.
        val state = built()
        val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val writers = List(2) {
            Thread {
                try {
                    repeat(300) { file.save(state) }
                } catch (e: Throwable) {
                    failures += e
                }
            }.apply { start() }
        }
        writers.forEach { it.join() }

        assertEquals(emptyList(), failures.toList())
        assertEquals(state, file.load())
        assertEquals(listOf("state.json"), directory.listDirectoryEntries().map { it.fileName.toString() })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun nothingIsWrittenAfterTheLastFlush() {
        val scope = TestScope(StandardTestDispatcher())
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        val persistence = StatePersistence(store, file, scope.backgroundScope, delay = kotlin.time.Duration.parse("500ms"))
        scope.runCurrent()
        store.addProject("/a")
        persistence.flush()
        val flushed = file.load()

        // What changes as the application ends (the sessions that are closed) is not written over what the quit wrote.
        store.addProject("/b")
        scope.advanceTimeBy(1_000)
        scope.runCurrent()

        assertEquals(flushed, file.load())
    }

    @Test
    fun aDamagedFileThatCannotBeSetAsideIsNotWrittenOver() {
        path.writeText("{ not json")
        // Nothing can be made in the folder: the file can be neither moved nor copied aside.
        directory.toFile().setWritable(false)
        val loaded = try {
            file.load()
        } finally {
            directory.toFile().setWritable(true)
        }
        assertEquals(KattyState(), loaded)

        // What the application does next is to save its state, which is empty.
        file.save(KattyState())

        assertEquals("{ not json", path.readText(), "The file that could not be kept aside is still there")
    }

    @Test
    fun aDamagedFileIsKeptAsideAndTheStateIsEmpty() {
        path.writeText("{ not json")

        assertEquals(KattyState(), file.load())

        assertFalse(path.exists())
        assertEquals("{ not json", directory.resolve("state.json.damaged").readText())
    }

    @Test
    fun aFileThatDoesNotMatchTheFormatIsKeptAsideToo() {
        path.writeText("""{"version":1,"projects":[{"id":"p"}]}""")

        assertEquals(KattyState(), file.load())

        assertTrue(directory.resolve("state.json.damaged").exists())
    }

    @Test
    fun aFileOfALaterVersionIsKeptAsideAndNotWrittenOver() {
        path.writeText("""{"version":99,"projects":[]}""")

        assertEquals(KattyState(), file.load())

        assertEquals("""{"version":99,"projects":[]}""", directory.resolve("state.json.version-99").readText())
    }

    @Test
    fun aSecondDamagedFileDoesNotReplaceTheFirstOneThatWasKept() {
        path.writeText("one")
        file.load()
        path.writeText("two")
        file.load()

        assertEquals("one", directory.resolve("state.json.damaged").readText())
        assertEquals("two", directory.resolve("state.json.damaged.1").readText())
    }

    @Test
    fun aFileFromBeforeTheLimitsCouldBeHiddenShowsAllOfThem() {
        val state = built().let { it.copy(settings = it.settings.copy(usageHidden = emptySet())) }
        file.save(state)
        path.writeText(path.readText().replace(Regex(""","?\s*"usageHidden"\s*:\s*\[\s*\]"""), ""))
        check("usageHidden" !in path.readText())

        assertEquals(state, file.load())
    }

    @Test
    fun whatALaterVersionAddedIsIgnoredAsLongAsTheVersionIsOurs() {
        val state = built()
        file.save(state)
        path.writeText(path.readText().replaceFirst("{", """{"somethingNew": 1,"""))

        assertEquals(state, file.load())
    }

    @Test
    fun theSelectionOfAFileIsMadeToPointAtSomething() {
        val state = built()
        file.save(state.copy(selection = Selection(ProjectId("gone"), WorkspaceId("gone"), TerminalId("gone"))))

        val loaded = file.load()

        assertEquals(state.projects.first().id, loaded.selection.project)
        // The workspace that the project had selected last, as when it is selected again.
        val project = state.projects.first()
        assertEquals(project.lastWorkspace ?: project.workspaces.first().id, loaded.selection.workspace)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theStateIsWrittenOnceAfterAnActivityThatChangesItManyTimes() {
        val scope = TestScope(StandardTestDispatcher())
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        val persistence = StatePersistence(store, file, scope.backgroundScope, delay = kotlin.time.Duration.parse("500ms"))
        scope.runCurrent()

        val project = store.addProject("/a")
        scope.advanceTimeBy(100)
        store.addWorkspace(project)
        scope.advanceTimeBy(100)
        store.addWorkspace(project)
        scope.advanceTimeBy(400)
        assertFalse(path.exists(), "Not yet: the state is still changing")
        scope.advanceTimeBy(200)
        scope.runCurrent()

        assertEquals(store.state.value, file.load())
        persistence.stop()
    }

    @Test
    fun flushingWritesAtOnce() {
        val scope = TestScope(StandardTestDispatcher())
        val store = KattyStore()
        val persistence = StatePersistence(store, file, scope.backgroundScope)
        store.addProject("/a")

        persistence.flush()

        assertEquals(store.state.value, file.load())
        persistence.stop()
    }
}
