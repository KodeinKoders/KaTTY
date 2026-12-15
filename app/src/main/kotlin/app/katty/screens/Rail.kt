package app.katty.screens

import app.katty.ui.ShortcutTooltip
import app.katty.AppShortcut
import app.katty.core.sharedGit
import app.katty.core.TerminalId
import app.katty.core.GitInfo
import app.katty.ui.uiScaleFactor
import app.katty.ui.rememberReorderState
import app.katty.ui.reorderItem
import app.katty.ui.reorderHandle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.katty.core.AgentState
import app.katty.core.AgentStates
import app.katty.core.KattyState
import app.katty.core.KattyStore
import app.katty.core.NoAgentStates
import app.katty.core.Project
import app.katty.core.ProjectId
import app.katty.core.counts
import app.katty.core.initialsOf
import app.katty.core.strip
import app.katty.core.EnvironmentFilter
import app.katty.core.environmentBadge
import app.katty.core.shownSections
import app.katty.core.shownWorkspaces
import app.katty.ui.EnvironmentPill
import app.katty.core.urgent
import app.katty.ui.GlyphSize
import app.katty.ui.Icon
import app.katty.ui.Katty
import app.katty.ui.hoverHighlight
import app.katty.ui.KattyIcons
import app.katty.ui.OneLine
import app.katty.ui.StateCount
import app.katty.ui.StateGlyph
import org.jetbrains.jewel.ui.component.Text

/** The width of the sidebar when it is folded into a rail. */
val RAIL_WIDTH = 56.dp

private val TILE_SIZE = 36.dp

/**
 * The sidebar folded: a tile with two letters for each project, with the state of the terminals that matters most in a badge, a dashed
 * tile to add one, and, at the bottom, [usage]. A click on a tile selects the project and opens the list of its workspaces.
 */
@Composable
fun Rail(
    state: KattyState,
    store: KattyStore,
    onAddProject: () -> Unit,
    onOpenRecent: () -> Unit = {},
    modifier: Modifier = Modifier,
    states: AgentStates = NoAgentStates,
    gits: Map<TerminalId, GitInfo?> = emptyMap(),
    usage: @Composable () -> Unit = {},
    environments: Set<String>? = null,
) {
    val colors = Katty.colors
    var open by remember { mutableStateOf<ProjectId?>(null) }
    Column(
        modifier.width(RAIL_WIDTH).fillMaxHeight().background(colors.side).border(1.dp, colors.line).semantics { contentDescription = "Projects" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val filter = state.settings.environmentFilter
            if (environments != null) {
                ProjectOrderButton(state, environments, { order -> store.updateSettings { it.copy(projectOrder = order) } })
                EnvironmentFilterButton(state, environments, { change -> store.updateSettings { it.copy(environmentFilter = change) } })
            }
            for (section in state.shownSections(filter)) key(section.environment) {
                // A bar in the color of the environment before each group: there is no room for its name.
                if (section.titled) EnvironmentGroupRailSeparator(section)
                val shown = section.projects
                // A project is dropped where the one that is at that place of the list is, which is not the same place when others are hidden.
                val projects = rememberReorderState(shown.map { it.id }) { id, index ->
                    store.moveProject(id, shown.getOrNull(index)?.let { target -> state.projects.indexOfFirst { it.id == target.id } } ?: index)
                }
                for (project in shown) {
                    Box(Modifier.reorderItem(projects, project.id)) {
                        RailTile(project, project.id == state.selection.project, states.urgent(project), Modifier.reorderHandle(projects, project.id)) {
                            store.selectProject(project.id)
                            open = if (open == project.id) null else project.id
                        }
                        if (open == project.id) {
                            Flyout(project, state, store, states, gits, environments, filter, onDismiss = { open = null })
                        }
                    }
                }
            }
            AddProjectMenuHost(onAddProject, onOpenRecent) {
                ShortcutTooltip("Add project", AppShortcut.ADD_PROJECT.label) { AddTile(onAddProject) }
            }
        }
        usage()
    }
}

@Composable
private fun RailTile(project: Project, selected: Boolean, urgent: AgentState, drag: Modifier, onClick: () -> Unit) {
    val colors = Katty.colors
    Box(Modifier.size(TILE_SIZE)) {
        Box(
            Modifier.size(TILE_SIZE).clip(RoundedCornerShape(8.dp))
                .background(if (selected) colors.sel else colors.hover)
                .hoverHighlight(enabled = !selected, color = colors.line)
                .semantics { contentDescription = project.name; this.selected = selected }
                .clickable(role = Role.Button, onClick = onClick)
                .then(drag),
            contentAlignment = Alignment.Center,
        ) {
            Text(initialsOf(project.name), color = colors.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        // The state that matters most among its terminals, at the corner.
        Box(Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp).background(colors.side, RoundedCornerShape(50)).padding(2.dp)) {
            StateGlyph(urgent, size = GlyphSize.SMALL)
        }
    }
}

@Composable
private fun AddTile(onClick: () -> Unit) {
    val colors = Katty.colors
    Box(
        Modifier.size(TILE_SIZE).clip(RoundedCornerShape(8.dp)).hoverHighlight()
            .semantics { contentDescription = "Add project" }
            .clickable(role = Role.Button, onClick = onClick)
            .drawBehind {
                // A dashed outline: the tile is where a project will be.
                drawRoundRect(
                    colors.line, size = Size(size.width, size.height), cornerRadius = CornerRadius(8.dp.toPx()),
                    style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(KattyIcons.Plus, colors.muted, size = 16.dp)
    }
}

// Beside the tile, with its top on the tile's.
private object BesideEnd : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset =
        IntOffset(anchorBounds.right + 12, anchorBounds.top.coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0)))
}

/** The workspaces of a project, in a panel that opens beside its tile. */
@Composable
private fun Flyout(project: Project, state: KattyState, store: KattyStore, states: AgentStates, gits: Map<TerminalId, GitInfo?>, environments: Set<String>?, filter: EnvironmentFilter, onDismiss: () -> Unit) {
    val colors = Katty.colors
    Popup(popupPositionProvider = BesideEnd, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        Column(
            Modifier.width(264.dp * uiScaleFactor()).shadow(16.dp, RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp)).background(colors.panel)
                .border(1.dp, colors.line, RoundedCornerShape(8.dp)).padding(6.dp).semantics { contentDescription = "Workspaces of ${project.name}" },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OneLine(project.name, Modifier.weight(1f), color = colors.text)
                environments?.let { project.environmentBadge(it) }?.let { EnvironmentPill(it) }
                for ((s, n) in states.counts(project, filter)) StateCount(s, n)
            }
            Text(
                project.directory.abbreviatedHome(), Modifier.padding(horizontal = 10.dp).padding(bottom = 4.dp),
                color = colors.muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1,
            )
            val visible = project.shownWorkspaces(filter)
            val workspaces = rememberReorderState(visible.map { it.id }) { id, index ->
                store.moveWorkspace(id, visible.getOrNull(index)?.let { target -> project.workspaces.indexOfFirst { it.id == target.id } } ?: index)
            }
            for (workspace in visible) {
                val selected = workspace.id == state.selection.workspace
                Row(
                    Modifier.reorderItem(workspaces, workspace.id).fillMaxWidth().heightIn(min = 30.dp).clip(RoundedCornerShape(5.dp))
                        .hoverHighlight(enabled = !selected)
                        .background(if (selected) colors.sel else Color.Transparent)
                        .semantics { contentDescription = workspace.name; this.selected = selected }
                        .clickable(role = Role.Tab) {
                            store.selectWorkspace(workspace.id)
                            onDismiss()
                        }
                        .reorderHandle(workspaces, workspace.id)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        OneLine(workspace.name, color = colors.text)
                        workspace.sharedGit(gits)?.let { GitLabel(it, fontSize = 11.sp) }
                    }
                    environments?.let { workspace.environmentBadge(project, it) }?.let { EnvironmentPill(it) }
                    for (s in states.strip(workspace)) StateGlyph(s, size = GlyphSize.SMALL)
                }
            }
            ShortcutTooltip("New workspace", AppShortcut.NEW_WORKSPACE.label) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 30.dp).clip(RoundedCornerShape(5.dp)).hoverHighlight()
                        .clickable(role = Role.Button) {
                            store.addWorkspace(project.id)
                            onDismiss()
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(KattyIcons.Plus, colors.muted, size = 14.dp)
                    Text("New workspace", color = colors.muted)
                }
            }
            Spacer(Modifier.height(2.dp))
        }
    }
}
