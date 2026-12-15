package app.katty.core

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** How the application is arranged. */
@Serializable
public enum class LayoutMode {
    /** Vertical when the window is taller than it is wide, horizontal otherwise. */
    AUTO,
    HORIZONTAL,
    VERTICAL,
}

@Serializable
public enum class ThemeMode {
    LIGHT,
    DARK,

    /** The one of the system. */
    SYSTEM,
}

/**
 * When what is typed in a terminal is kept from the other programs of the system (macOS's secure keyboard entry). It also stops what listens to
 * the keys for the user (a text expander, a global shortcut) while it is on, which is why it is off by default.
 */
@Serializable
public enum class SecureInput {
    NEVER,

    /** While a program reads a password: it turned the echo off. */
    PASSWORD_PROMPTS,

    /** Whenever a terminal has the keys. */
    ALWAYS,
}

/** The shape of the cursor of the terminals. */
@Serializable
public enum class CursorShape {
    BLOCK,
    BAR,
    UNDERLINE,
}

/**
 * Which Option keys of the keyboard are the program's Alt (Option and `b` is `ESC b`, which is how the shell's line editor and Emacs move by word)
 * and which type the characters of the layout (`∫`).
 */
@Serializable
public enum class OptionKey {
    /** Option types the characters of the layout. */
    CHARACTERS,

    /** Only the left Option key is Alt: the right one still types the characters. */
    LEFT_IS_ALT,

    /** Only the right Option key is Alt. */
    RIGHT_IS_ALT,

    /** Both are Alt. */
    BOTH_ARE_ALT,
}

/** What a BEL character does in a terminal. */
@Serializable
public enum class BellMode {
    OFF,

    /** A ring pulses around the cursor. */
    VISUAL,

    /** The system beeps. */
    SOUND,

    /** Both. */
    VISUAL_AND_SOUND,
}

/** The least WCAG contrast ratio between a text and its background: a text that is less readable is moved towards white or black until it is. */
@Serializable
public enum class MinimumContrast(public val ratio: Float) {
    OFF(1f),
    LOW(3f),
    NORMAL(4.5f),
    HIGH(7f),
}

/** About how much memory the history of a terminal may take, which is what makes how many lines it keeps. */
@Serializable
public enum class ScrollbackSize(public val megabytes: Int) {
    SMALL(2),
    DEFAULT(10),
    LARGE(50),
    HUGE(200),
    ;

    /** The limit as the terminal takes it. */
    public val bytes: Long get() = megabytes * 1_000_000L
}

/** How the git label of a terminal or a workspace says that its working tree has changes that are not committed. */
@Serializable
public enum class GitChangesDisplay {
    /** A dot after the branch. */
    DOT,

    /** How many files are staged, modified, untracked and in conflict. */
    COUNTS,
}

/** What the window shows: the terminals of the workspace, or the board of the agents of the projects. */
@Serializable
public enum class MainView {
    TERMINALS,
    BOARD,
}

/**
 * The settings, all of them in the settings window.
 *
 * @param lightColorScheme The name of the color scheme of the terminals that have none of their own while the application is light ([colorScheme]).
 * @param darkColorScheme The one while it is dark.
 * @param colorScheme The one scheme of a file written before there were two: [StateFile] reads it into the two and it is never written.
 * @param fontFamily The family of the terminals' font; `null` for the bundled JetBrains Mono.
 * @param fontSize In pixels.
 * @param shortcuts What the user changed of the shortcuts of the window, by the name of the shortcut and the keys written as the application writes
 * them (`meta+shift:68`, or `none` for a shortcut that has been unbound): only what is not the default, so that a default that changes is followed.
 * @param uiScale How big the text of the application is, as a multiple of its usual size (not the terminals': they have [fontSize]); one of
 * [UI_SCALES].
 * @param secureInput When what is typed in the terminals is kept from the other programs.
 * @param restoreContents Whether what a terminal showed comes back when the application starts again (its screen and history, in files that only
 * the user can read: see [TerminalSnapshotStore]). The programs of the terminals do not.
 * @param optionKey Which Option keys are the program's Alt, and which type characters.
 * @param bell What a BEL character does.
 * @param attentionSound Whether the system's alert sound is played when an agent that the user is not looking at starts needing them: it waits
 * for them, or it failed.
 * @param copyOnSelect Whether what is selected is put in the clipboard as soon as the selection is made.
 * @param commandMarks Whether a mark is shown beside each command that a shell ran, green when it succeeded and red when it failed.
 * @param boldIsBright Whether bold text in one of the 8 normal colors is drawn in the bright one.
 * @param minimumContrast The least contrast between a text and its background.
 * @param scrollback How much history a terminal keeps. Lowering it deletes the older lines of the terminals that are open.
 * @param gitChanges How the git labels say that a working tree has changes that are not committed.
 * @param cursorShape The cursor of the terminals, at the prompt and until a program sets its own.
 * @param cursorBlink Whether that cursor blinks.
 * @param usageShown The agents whose usage the sidebar shows, by their ids.
 * @param showUsage Whether the usage of the agents is shown at all.
 * @param usageInWindow Whether it is shown in a window of its own instead of the panel. It only counts while [showUsage] is on, and goes back to
 * `false` when the user closes that window.
 * @param aiCommand The command that asks the AI something (the run terminal asks it for the command that runs the project), with `$PROMPT` for the
 * question: see [AiPrompt]. `null` for the default, the one of the first agent that is installed ([defaultAiCommand]), which follows what is installed;
 * an empty one turns the AI off (see [aiCommand]).
 * @param spendLastDays Whether the agents that count what they spent (and have no allowance) also say it over the last [spendDays] days, today included, each starting at [dayStartHour].
 * Off by default: it is turned on in the settings' Agents page.
 * @param spendDays How many days that window has, kept while it is off; [effectiveSpendDays] is what is used.
 * @param dayStartHour The hour at which a day starts for the spend lines (today, this week, this month and that window), from 0 (midnight, the
 * default) to 23: before it, it is still the day before, for someone who works past midnight. [effectiveDayStartHour] is what is used.
 * @param usageHidden The limits of those agents that are not shown, each made by [usageKey]. It is the hidden ones that are kept, so that a
 * limit that an agent starts to report later is shown.
 * @param environmentDirectories The folders where the environments are looked for (see [Environments]), in the order their files are read in, with
 * `~` for the home folder.
 * @param defaultEnvironment The environment that a project is given when it is added, `null` for none.
 * @param environmentColors The colors that the user gave the badges of environments, by their names, each kept as [EnvironmentColor.encoded]; an
 * environment that is not in it has the one its name falls on. The color of an environment that is no longer found is kept: it comes back with
 * its file.
 * @param environmentFolders The environments of the folders that projects are added under, which win over [defaultEnvironment] (see
 * [environmentForProject]).
 * @param environmentFilter Which environments the lists of projects and the board show (see [EnvironmentFilter]). It is kept for the next launch.
 * @param projectOrder How the lists of projects are ordered (see [ProjectOrder]): the order that the user gave them, or grouped by environment. It is kept
 * for the next launch.
 * @param updateCheck How often the application looks for a new version of itself (see [UpdatePolicy]: an organization may impose it).
 * @param updateAction What it does with one that it finds.
 * @param shell The shell that the terminals start (see [resolveShell]): `null` for the default one (the login shell, or PowerShell on Windows), the
 * path of the program of a shell that was found on the machine ([InstalledShell.id]), or [CUSTOM_SHELL] for [shellCommand]. It is read when a shell
 * starts: the terminals that run keep theirs.
 * @param shellCommand The command line of a shell that the user typed, kept while another one is chosen so that choosing it again finds it.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class Settings(
    val layout: LayoutMode = LayoutMode.AUTO,
    val theme: ThemeMode = ThemeMode.LIGHT,
    val lightColorScheme: String = DEFAULT_LIGHT_COLOR_SCHEME,
    val darkColorScheme: String = DEFAULT_DARK_COLOR_SCHEME,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val colorScheme: String? = null,
    val fontFamily: String? = null,
    val fontSize: Float = DEFAULT_FONT_SIZE,
    val uiScale: Float = DEFAULT_UI_SCALE,
    val shortcuts: Map<String, String> = emptyMap(),
    val ligatures: Boolean = true,
    val secureInput: SecureInput = SecureInput.NEVER,
    val cursorShape: CursorShape = CursorShape.BLOCK,
    val cursorBlink: Boolean = true,
    val restoreContents: Boolean = true,
    val optionKey: OptionKey = OptionKey.CHARACTERS,
    val bell: BellMode = BellMode.VISUAL,
    val attentionSound: Boolean = true,
    val copyOnSelect: Boolean = false,
    val commandMarks: Boolean = true,
    val boldIsBright: Boolean = false,
    val minimumContrast: MinimumContrast = MinimumContrast.OFF,
    val scrollback: ScrollbackSize = ScrollbackSize.DEFAULT,
    val usageShown: Set<String> = setOf("claude", "codex", "antigravity", "copilot", "opencode", "kilocode", "omp"),
    val usageHidden: Set<String> = emptySet(),
    val spendLastDays: Boolean = false,
    val spendDays: Int = DEFAULT_SPEND_DAYS,
    val dayStartHour: Int = 0,
    val compactUsage: Boolean = false,
    val showUsage: Boolean = true,
    val usageInWindow: Boolean = false,
    val sidebarCollapsed: Boolean = false,
    val view: MainView = MainView.TERMINALS,
    val aiCommand: String? = null,
    val gitChanges: GitChangesDisplay = GitChangesDisplay.DOT,
    val environmentDirectories: List<String> = listOf(Environments.DEFAULT_DIRECTORY),
    val defaultEnvironment: String? = null,
    val environmentColors: Map<String, String> = emptyMap(),
    val environmentFolders: List<EnvironmentFolder> = emptyList(),
    val environmentFilter: EnvironmentFilter = EnvironmentFilter.NONE,
    val projectOrder: ProjectOrder = ProjectOrder.MANUAL,
    val updateCheck: UpdateCheck = UpdateCheck.DAILY,
    val updateAction: UpdateAction = UpdateAction.INSTALL_ON_QUIT,
    val shell: String? = null,
    val shellCommand: String = "",
) {
    public companion object {
        public const val DEFAULT_LIGHT_COLOR_SCHEME: String = "Alabaster"
        public const val DEFAULT_DARK_COLOR_SCHEME: String = "Dracula"
        public const val DEFAULT_FONT_SIZE: Float = 14f
        public const val MIN_FONT_SIZE: Float = 8f
        public const val MAX_FONT_SIZE: Float = 32f
        public const val DEFAULT_UI_SCALE: Float = 1f

        /** The sizes that the text of the application can have, from the smallest: one that is kept in the file and is not one of them is the nearest. */
        public val UI_SCALES: List<Float> = listOf(0.8f, 0.9f, 1f, 1.1f, 1.25f, 1.5f, 1.75f)

        public const val DEFAULT_SPEND_DAYS: Int = 7
        // One day would be today, which has a line of its own.
        public const val MIN_SPEND_DAYS: Int = 2
        public const val MAX_SPEND_DAYS: Int = 365

        // What the second period of the spend lines was called, in a key of [usageHidden].
        private const val FORMER_WEEK = "/7 days"
    }

    /** The color scheme of the terminals that have none of their own, in the [dark] or the light application. */
    public fun colorScheme(dark: Boolean): String = if (dark) darkColorScheme else lightColorScheme

    /**
     * These settings with the one scheme of a file written before there were two ([colorScheme]) read into them. The scheme that was the default
     * then (Alabaster, which an older file always writes) was not the user's choice, so the dark one is the new default; any other is theirs, and
     * is the scheme of both until they choose another for one. A file of now has none, and its settings are as they are.
     *
     * The second period of the spend lines was the last 7 days, `7 days`, and is the week from Monday, `This week`: a hidden one is kept by its
     * label ([usageKey]), so it stays hidden under the new one.
     */
    public fun migrated(): Settings {
        val settings = if (usageHidden.none { it.endsWith(FORMER_WEEK) }) this else copy(
            usageHidden = usageHidden.mapTo(LinkedHashSet()) { if (it.endsWith(FORMER_WEEK)) it.removeSuffix(FORMER_WEEK) + "/This week" else it },
        )
        val old = settings.colorScheme ?: return settings
        return settings.copy(lightColorScheme = old, darkColorScheme = if (old == DEFAULT_LIGHT_COLOR_SCHEME) DEFAULT_DARK_COLOR_SCHEME else old, colorScheme = null)
    }

    /**
     * The days of the window of the spend lines ([spendLastDays]), `null` while it is off: [spendDays] kept to [MIN_SPEND_DAYS]..[MAX_SPEND_DAYS], so
     * that a file that was edited by hand cannot ask for no day or for years.
     */
    val effectiveSpendDays: Int? get() = if (spendLastDays) spendDays.coerceIn(MIN_SPEND_DAYS, MAX_SPEND_DAYS) else null

    /** [dayStartHour] kept to an hour of the day, so that a file that was edited by hand cannot ask for another. */
    val effectiveDayStartHour: Int get() = dayStartHour.coerceIn(0, 23)

    /** [uiScale] as it is used: the one of [UI_SCALES] that is nearest to it, so that a file that was edited by hand cannot make the text unreadable. */
    val effectiveUiScale: Float get() = UI_SCALES.minByOrNull { kotlin.math.abs(it - uiScale) } ?: DEFAULT_UI_SCALE

    /** The scale that is [steps] sizes bigger than [effectiveUiScale] (smaller for a negative number), stopping at the ends of [UI_SCALES]. */
    public fun steppedUiScale(steps: Int): Float {
        val index = UI_SCALES.indexOf(effectiveUiScale)
        return UI_SCALES[(index + steps).coerceIn(UI_SCALES.indices)]
    }
}

/**
 * The environment of the projects under a [folder]: one that is added there is given it, instead of the default environment of the settings.
 *
 * @param folder The folder, with `~` for the home folder. A project in it, or in a folder of it, is under it.
 * @param environment The environment, `null` for none: the folder is then left out of the default one, or of the rule of a folder above it.
 */
@Serializable
public data class EnvironmentFolder(val folder: String, val environment: String? = null)

/** What [Settings.usageHidden] keeps for the limit that [agent] calls [label] (`Week (Sonnet only)`, `Session`…). */
public fun usageKey(agent: Agent, label: String): String = "${agent.id}/$label"

/**
 * What is selected: one project, one workspace of it and one terminal of that has the focus. What is maximized is the workspace's
 * ([Workspace.maximized]).
 */
@Serializable
public data class Selection(
    val project: ProjectId? = null,
    val workspace: WorkspaceId? = null,
    val terminal: TerminalId? = null,
)

/**
 * Everything that is kept of the application between launches.
 *
 * @param version The version of the format of the file, which grows when a later version of the application changes it.
 */
@Serializable
public data class KattyState(
    val version: Int = VERSION,
    val projects: List<Project> = emptyList(),
    val selection: Selection = Selection(),
    val settings: Settings = Settings(),
) {
    /** The selected project, `null` when there is none. */
    val selectedProject: Project? get() = projects.firstOrNull { it.id == selection.project }

    /** The selected workspace, `null` when there is none. */
    val selectedWorkspace: Workspace? get() = selectedProject?.workspaces?.firstOrNull { it.id == selection.workspace }

    /** The terminal that is maximized over the selected workspace ([Workspace.maximized]), `null` when none is. */
    val maximized: TerminalId? get() = selectedWorkspace?.maximized

    /** Where a terminal is, with its workspace and its project. */
    public data class Location(val project: Project, val workspace: Workspace, val terminal: TerminalSpec)

    /** The place of the terminal [id], `null` if there is none. */
    public fun locate(id: TerminalId): Location? {
        for (project in projects) for (workspace in project.workspaces) {
            workspace.layout.terminals().firstOrNull { it.id == id }?.let { return Location(project, workspace, it) }
        }
        return null
    }

    /** Every terminal, with where it is, in the order that the sidebar lists them (see [displayedProjects]). */
    public fun allTerminals(): List<Location> =
        displayedProjects.flatMap { project -> project.workspaces.flatMap { workspace -> workspace.layout.terminals().map { Location(project, workspace, it) } } }

    /**
     * The workspace that is [delta] places after the selected one (before it for a negative [delta]), in the order that the sidebar, the rail and
     * the tabs list them: the projects in their order (see [displayedProjects]), each with its workspaces. It goes from a project to the next, and wraps around at the ends.
     * When the selected project has no workspace, it is the first of the next project (the last of the previous one for a negative [delta]).
     * `null` when there is no workspace at all.
     */
    public fun workspaceStep(delta: Int): WorkspaceId? {
        // The workspaces that the environment filter hides are not stepped to.
        val filter = settings.environmentFilter
        val listed = displayedProjects
        val all = listed.flatMap { it.shownWorkspaces(filter) }
        if (all.isEmpty()) return null
        val current = all.indexOfFirst { it.id == selection.workspace }
        if (current >= 0) return all[Math.floorMod(current + delta, all.size)].id
        val project = listed.indexOfFirst { it.id == selection.project }
        return when {
            delta >= 0 -> listed.drop(project + 1).flatMap { it.shownWorkspaces(filter) }.firstOrNull() ?: all.first()
            project < 0 -> all.last()
            else -> listed.take(project).flatMap { it.shownWorkspaces(filter) }.lastOrNull() ?: all.last()
        }.id
    }

    /**
     * The project that is [delta] places after the selected one (before it for a negative [delta]), in the order they are listed, wrapping around at the
     * ends. With none selected, the first (the last for a negative [delta]). `null` when there is no project.
     */
    public fun projectStep(delta: Int): ProjectId? {
        // The projects that the environment filter hides are not stepped to.
        val projects = shownProjects(settings.environmentFilter)
        if (projects.isEmpty()) return null
        val current = projects.indexOfFirst { it.id == selection.project }
        return if (current < 0) (if (delta >= 0) projects.first() else projects.last()).id else projects[Math.floorMod(current + delta, projects.size)].id
    }

    /** The workspace that the shortcut of [number] (from 1) goes to, in the selected project: the one at that place, and for 9 the last one, as tabs do. */
    public fun workspaceByNumber(number: Int): WorkspaceId? {
        // The numbers are the places among the workspaces that the environment filter shows, as the tabs have them.
        val workspaces = selectedProject?.shownWorkspaces(settings.environmentFilter).orEmpty()
        return (if (number == LAST_NUMBER) workspaces.lastOrNull() else workspaces.getOrNull(number - 1))?.id
    }

    /** The terminal that has the place [number] (from 1) in the selected workspace, in the order they are drawn. */
    public fun terminalByNumber(number: Int): TerminalId? = selectedWorkspace?.layout?.terminals()?.getOrNull(number - 1)?.id

    /**
     * The state with a selection that points at something: the project, workspace and terminal that are not there are replaced by the
     * first one that is, a workspace's maximized terminal that is not in it any more (closed, moved away) is forgotten, and the project keeps its
     * selected workspace ([Project.lastWorkspace]). What was read from a file may not be consistent.
     */
    public fun normalized(): KattyState {
        val selectedOrFirst = selectedProject ?: projects.firstOrNull()
        // The workspace that is selected, else the one that the project had selected last, else its first one.
        val chosen = selectedOrFirst?.workspaces?.let { workspaces ->
            workspaces.firstOrNull { it.id == selection.workspace } ?: workspaces.firstOrNull { it.id == selectedOrFirst.lastWorkspace } ?: workspaces.firstOrNull()
        }
        // A workspace that the environment filter hides is not selected: the nearest one that it shows is, in its project. When it shows none the
        // selection stays where it is, and the window says so (see `EnvironmentFilter`).
        val filter = settings.environmentFilter
        val nearest = if (chosen != null && !filter.shows(chosen)) nearestShownWorkspace(filter, chosen.id) else null
        val project = if (nearest != null) projects.first { p -> p.workspaces.any { it.id == nearest } } else selectedOrFirst
        val workspace = if (nearest != null) project?.workspaces?.first { it.id == nearest } else chosen
        val terminals = workspace?.layout?.terminals().orEmpty()
        // The terminal that is selected, else the one that had the focus last in the workspace.
        val terminal = terminals.firstOrNull { it.id == selection.terminal } ?: workspace?.terminalToFocus()?.let { id -> terminals.firstOrNull { it.id == id } }
            ?: terminals.firstOrNull()
        val normalized = Selection(project?.id, workspace?.id, terminal?.id)
        val result = (if (normalized == selection) this else copy(selection = normalized)).withoutStaleMaximized()
        // Every change comes through here, so a project always keeps the workspace that is selected in it, however it got selected (chosen, added,
        // found again after the one that was selected was closed): the one that it is selected at again.
        return if (project != null && workspace != null && project.lastWorkspace != workspace.id) {
            result.copy(projects = result.projects.map { if (it.id == project.id) it.copy(lastWorkspace = workspace.id) else it })
        } else {
            result
        }
    }

    // A workspace's maximized terminal that is not in it any more: copied only when there is one, since every change comes through here.
    private fun withoutStaleMaximized(): KattyState {
        fun Workspace.stale() = maximized != null && layout.terminals().none { it.id == maximized }
        if (projects.none { project -> project.workspaces.any { it.stale() } }) return this
        return copy(projects = projects.map { project -> project.copy(workspaces = project.workspaces.map { if (it.stale()) it.copy(maximized = null) else it }) })
    }

    public companion object {
        /** The version of the file that this application writes. */
        public const val VERSION: Int = 1

        /** The number of the shortcut that goes to the last workspace, whatever how many there are. */
        public const val LAST_NUMBER: Int = 9
    }
}
