package app.katty.core

import kotlinx.serialization.Serializable

/*
 * The order in which the projects are listed (the sidebar, the rail, the tabs, the board) and stepped through (the next project, the next workspace, the
 * shortcuts, the palette, the search, the bell). The order of `KattyState.projects` is the one that the user made, by dragging: it is never
 * rewritten by a mode, so that going back to the manual one finds it as it was. A mode is a way to read it.
 */

/** How the projects are listed. */
@Serializable
public enum class ProjectOrder {
    /** In the order of the list: the one that the user gave them. */
    MANUAL,

    /**
     * Grouped by the environment of the project (see [Project.environment]): the groups in alphabetical order with Standard (none) last, and the projects of
     * a group in their manual order.
     */
    ENVIRONMENT,
}

/** The projects that have the same environment, in their manual order. */
public data class ProjectGroup(val environment: String?, val projects: List<Project>)

// The names of the environments: a case does not set two apart, the name itself breaks the tie so that the order is the same on every machine, and Standard is last.
private val ENVIRONMENT_NAMES: Comparator<String?> = nullsLast(String.CASE_INSENSITIVE_ORDER.then(naturalOrder()))

/**
 * The projects in groups by environment, in the order of [ProjectOrder.ENVIRONMENT]: what the lists draw a header for. A group that has no project is not
 * there, so there is none for no project.
 */
public fun List<Project>.groups(): List<ProjectGroup> =
    groupBy { it.environment }.entries.sortedWith(compareBy(ENVIRONMENT_NAMES) { it.key }).map { ProjectGroup(it.key, it.value) }

/** These projects in the [order] that the lists show them: themselves for [ProjectOrder.MANUAL]. */
public fun List<Project>.ordered(order: ProjectOrder): List<Project> = when (order) {
    ProjectOrder.MANUAL -> this
    ProjectOrder.ENVIRONMENT -> groups().flatMap { it.projects }
}

/**
 * The projects in the order that the lists show them (see [Settings.projectOrder]). Everything that goes through the projects "in the order of the
 * sidebar" goes by this one, and not by [KattyState.projects], which is the order that the user gave.
 */
public val KattyState.displayedProjects: List<Project> get() = projects.ordered(settings.projectOrder)

/**
 * The projects that [id] can be moved among: the ones of its group in [ProjectOrder.ENVIRONMENT] (a project never changes environment by being moved),
 * all of them in [ProjectOrder.MANUAL]. Empty when there is no such project.
 */
private fun KattyState.neighbours(id: ProjectId): List<Project> {
    val project = projects.firstOrNull { it.id == id } ?: return emptyList()
    return when (settings.projectOrder) {
        ProjectOrder.MANUAL -> projects
        ProjectOrder.ENVIRONMENT -> projects.filter { it.environment == project.environment }
    }
}

/**
 * Where the project [id] goes in `projects` (the index that [KattyStore.moveProject] takes) when it is dropped on [onto]: the place that [onto] has in
 * the list, which it takes. `null` when it may not be dropped there: [onto] is not in the group of the project in [ProjectOrder.ENVIRONMENT], or one of
 * them is not a project.
 */
public fun KattyState.dropIndex(id: ProjectId, onto: ProjectId): Int? {
    if (neighbours(id).none { it.id == onto }) return null
    return projects.indexOfFirst { it.id == onto }
}

/**
 * Where the project [id] goes in `projects` when it moves by [offset] places among the ones that it can move among (see [dropIndex]): the place of the
 * project that it takes the place of. `null` when it would leave them, or when there is no such project.
 */
public fun KattyState.moveIndex(id: ProjectId, offset: Int): Int? {
    val among = neighbours(id)
    val from = among.indexOfFirst { it.id == id }
    val target = among.getOrNull(from + offset)?.takeIf { from >= 0 } ?: return null
    return projects.indexOfFirst { it.id == target.id }
}

/**
 * What a list of projects draws together: the projects of [environment] under a header when it is [titled] ([ProjectOrder.ENVIRONMENT]), or all of
 * them with none ([ProjectOrder.MANUAL]). A project is dragged among the ones of its section.
 */
public data class ProjectSection(val environment: String?, val titled: Boolean, val projects: List<Project>)

/** The sections of the projects that the [filter] shows (see [shownProjects]), in the order that the lists show them: none when it shows no project. */
public fun KattyState.shownSections(filter: EnvironmentFilter): List<ProjectSection> {
    val shown = shownProjects(filter)
    return when (settings.projectOrder) {
        ProjectOrder.MANUAL -> if (shown.isEmpty()) emptyList() else listOf(ProjectSection(null, titled = false, shown))
        ProjectOrder.ENVIRONMENT -> shown.groups().map { ProjectSection(it.environment, titled = true, it.projects) }
    }
}
