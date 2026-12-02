package app.katty.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.katty.AboutContent
import app.katty.aboutContentSize
import app.katty.core.KattyStore
import app.katty.core.LayoutMode
import app.katty.core.PaletteEntry
import app.katty.core.PaletteGroup
import app.katty.core.Settings
import app.katty.core.terminals
import app.katty.ui.UiScale
import app.katty.ui.render
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The screens at the usual size and at the biggest one, drawn in `build/renders` (`ui-*-100.png` and `ui-*-175.png`): look at them when the
 * text of a row or a header is made to grow, since a row that cannot grow cuts what is in it.
 */
class UiScaleRenderTest {
    private fun store(): KattyStore {
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        store.addProject("/Users/me/dev/web-client")
        val gateway = store.addProject("/Users/me/dev/api-gateway")
        store.renameWorkspace(store.state.value.selection.workspace!!, "refactor-auth")
        store.addWorkspace(gateway, "rate-limiter")
        return store
    }

    @Composable
    private fun SidebarOf(store: KattyStore) {
        val state by store.state.collectAsState()
        // The terminals of the first workspace of the second project are all in one branch: it says which.
        val gits = state.projects.last().workspaces.first().layout.terminals().associate { it.id to app.katty.core.GitInfo(
            "feature/auth-refactor", app.katty.core.GitKind.BRANCH,
            status = app.katty.core.GitStatusReading(app.katty.core.GitChanges(modified = 3), ahead = 2, behind = 0),
        ) }
        Sidebar(state, store, onAddProject = {}, onRemoveProject = {}, onCloseWorkspace = {}, onReveal = {}, renamingProject = null, onRenamingProject = {}, renamingWorkspace = null, onRenamingWorkspace = {}, modifier = Modifier, gits = gits)
    }

    private val entries = listOf(
        PaletteEntry("w1", PaletteGroup.WORKSPACES, "refactor-auth", "api-gateway"),
        PaletteEntry("t1", PaletteGroup.TERMINALS, "Claude Code", "refactor-auth  ·  working"),
        PaletteEntry("c1", PaletteGroup.COMMANDS, "Split right", shortcut = "⌘D"),
        PaletteEntry("c2", PaletteGroup.COMMANDS, "Close terminal", shortcut = "⌘W"),
    )

    private fun draws(name: String, width: Int, height: Int, content: @Composable () -> Unit) {
        for ((suffix, scale) in listOf("100" to 1f, "175" to 1.75f)) {
            val rendered = render("ui-$name-$suffix", width, height) { UiScale(scale) { content() } }
            assertTrue(rendered.count(0xFFFFFF) + rendered.count(0xF2F3F5) > 100, "$name at $suffix is drawn")
        }
    }

    @Test
    fun drawsTheSidebar() = draws("sidebar", 560, 700) { SidebarOf(store()) }

    @Test
    fun drawsThePalette() = draws("palette", 1000, 700) { CommandPalette(entries, onRun = {}, onDismiss = {}) }

    @Test
    fun drawsTheSearchOfEveryTerminal() = draws("search-all", 1000, 700) {
        val found = app.katty.terminals.AllTerminalsResults(
            "needle",
            listOf(app.katty.terminals.TerminalMatches(app.katty.core.TerminalId("a"), listOf(app.katty.core.LineMatch(3, "the needle is here", listOf(4..9))), more = false)),
        )
        SearchAllPopup({ kotlinx.coroutines.flow.flowOf(found) }, { SearchedTerminal("zsh", "api / main") }, { _, _, _ -> }, {}, initialQuery = "needle", initialResults = found)
    }

    // A build of a branch has one line more, and the window grows with the text.
    @Test
    fun drawsTheAboutWindow() {
        for ((suffix, scale) in listOf("100" to 1f, "175" to 1.75f)) {
            val size = aboutContentSize(scale)
            // `render` draws at a density of 2.
            val rendered = render("ui-about-$suffix", (size.width.value * 2).roundToInt(), (size.height.value * 2).roundToInt()) {
                UiScale(scale) { AboutContent(branch = "feature/rate-limit") }
            }
            assertTrue(rendered.count(0xFFFFFF) + rendered.count(0xF2F3F5) > 100, "about at $suffix is drawn")
        }
    }

    @Test
    fun drawsTheQuestionOfTheIdeOfAFile() = draws("open-file", 1600, 1000) {
        OpenFileDialog(
            app.katty.terminal.TerminalFilePosition("/Users/me/dev/api-gateway/src/main/kotlin/RateLimiter.kt", 42, 5), "refactor-auth",
            listOf(app.katty.core.Ide.VS_CODE, app.katty.core.Ide.INTELLIJ_IDEA, app.katty.core.Ide.XCODE, app.katty.core.Ide.FINDER), onOpen = { _, _ -> }, onCancel = {},
        )
    }

    @Test
    fun drawsTheIdeOfAWorkspace() = draws("workspace-ide", 1600, 1000) {
        WorkspaceIdeDialog(
            "refactor-auth", listOf(app.katty.core.Ide.VS_CODE, app.katty.core.Ide.INTELLIJ_IDEA, app.katty.core.Ide.XCODE, app.katty.core.Ide.FINDER), app.katty.core.Ide.INTELLIJ_IDEA,
            onChoose = {}, onCancel = {},
        )
    }

    @Test
    fun drawsTheSettings() {
        for (page in SettingsPage.entries) {
            draws("settings-${page.name.lowercase()}", 1640, 1300) {
                SettingsContent(
                    page, onPage = {}, settings = Settings(layout = LayoutMode.HORIZONTAL), onChange = {}, schemes = emptyList(), fontFamilies = emptyList(),
                    shortcuts = app.katty.ShortcutMap.DEFAULT, onShortcuts = {}, agents = RENDERED_AGENTS, onAbout = {}, usageStatuses = RENDERED_STATUSES,
                )
            }
        }
    }
}
