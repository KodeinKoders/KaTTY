package app.katty.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class ProjectOrderTest {
    private var counter = 0
    private val store = KattyStore(newId = { "id${counter++}" })
    private val state get() = store.state.value

    // Projects in the manual order a, b, c, d, e, with the environments sunday, none, kodein, sunday, Kodein.
    private fun fiveProjects(): Map<String, ProjectId> {
        val environments = mapOf("a" to "sunday", "b" to null, "c" to "kodein", "d" to "sunday", "e" to "Kodein")
        return environments.entries.associate { (name, environment) ->
            val id = store.addProject("/dev/$name", name)
            store.setProjectEnvironment(id, environment)
            // The workspace has the environment of its project, as the ones that are made after it do.
            store.setWorkspacesEnvironment(state.projects.single { it.id == id }.workspaces.map { it.id }.toSet(), environment)
            name to id
        }
    }

    private fun grouped() = store.updateSettings { it.copy(projectOrder = ProjectOrder.ENVIRONMENT) }

    private fun KattyState.names(order: ProjectOrder = settings.projectOrder) = projects.ordered(order).map { it.name }

    @Test
    fun theManualOrderIsTheOneOfTheList() {
        fiveProjects()

        assertEquals(listOf("a", "b", "c", "d", "e"), state.names(ProjectOrder.MANUAL))
        assertEquals(ProjectOrder.MANUAL, state.settings.projectOrder, "Manual is what a state starts with")
    }

    @Test
    fun theEnvironmentsAreInAlphabeticalOrderStandardLastAndEachKeepsTheManualOrder() {
        fiveProjects()

        // `kodein` and `Kodein` are two environments, which a case does not set apart in the order: the name itself breaks the tie.
        assertEquals(listOf("e", "c", "a", "d", "b"), state.names(ProjectOrder.ENVIRONMENT))
    }

    @Test
    fun theGroupsAreTheEnvironmentsWithTheirProjectsInOrder() {
        fiveProjects()

        val groups = state.projects.groups()

        assertEquals(listOf("Kodein", "kodein", "sunday", null), groups.map { it.environment })
        assertEquals(listOf(listOf("e"), listOf("c"), listOf("a", "d"), listOf("b")), groups.map { group -> group.projects.map { it.name } })
    }

    @Test
    fun noProjectGivesNoGroup() {
        assertEquals(emptyList(), state.projects.groups())
    }

    @Test
    fun theOrderIsStoredInTheSettingsAndItIsReadAgainWithoutBeingWritten() {
        fiveProjects()
        store.updateSettings { it.copy(projectOrder = ProjectOrder.ENVIRONMENT) }

        assertEquals(listOf("e", "c", "a", "d", "b"), state.displayedProjects.map { it.name })
        assertEquals(listOf("a", "b", "c", "d", "e"), state.projects.map { it.name }, "The manual order below is not touched")

        store.updateSettings { it.copy(projectOrder = ProjectOrder.MANUAL) }

        assertEquals(listOf("a", "b", "c", "d", "e"), state.displayedProjects.map { it.name }, "Back to what it was")
    }

    @Test
    fun aStateWrittenBeforeTheOrderIsReadAsManual() {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val written = json.encodeToString(KattyState.serializer(), KattyState())
        assertTrue("\"projectOrder\"" in written, "The default is written, so that the file says everything")

        val before = written.replace(Regex("\"projectOrder\":\"[A-Z]+\","), "")

        assertEquals(ProjectOrder.MANUAL, json.decodeFromString(KattyState.serializer(), before).settings.projectOrder)
    }

    @Test
    fun aProjectDropsOnAnotherOfItsGroupAtItsPlaceInTheManualList() {
        val ids = fiveProjects()
        grouped()

        // d is dropped on a: it takes a's place, and the others of the list go on.
        assertEquals(0, state.dropIndex(ids.getValue("d"), onto = ids.getValue("a")))
        // a is dropped on d.
        assertEquals(3, state.dropIndex(ids.getValue("a"), onto = ids.getValue("d")))
    }

    @Test
    fun aProjectCannotBeDroppedOnOneOfAnotherGroup() {
        val ids = fiveProjects()
        grouped()

        assertNull(state.dropIndex(ids.getValue("a"), onto = ids.getValue("c")))
        assertNull(state.dropIndex(ids.getValue("b"), onto = ids.getValue("a")), "Standard is a group too")
    }

    @Test
    fun aProjectMovesByOnePlaceInItsGroupAndNotOutOfIt() {
        val ids = fiveProjects()
        grouped()

        assertEquals(3, state.moveIndex(ids.getValue("a"), 1), "Down: where d is in the manual list")
        assertEquals(0, state.moveIndex(ids.getValue("d"), -1))
        assertNull(state.moveIndex(ids.getValue("a"), -1), "It is the first of its group")
        assertNull(state.moveIndex(ids.getValue("d"), 1), "It is the last of its group")
        assertNull(state.moveIndex(ids.getValue("b"), 1), "Alone in its group")
    }

    @Test
    fun theWholeListMovesWhenTheOrderIsManual() {
        val ids = fiveProjects()
        store.updateSettings { it.copy(projectOrder = ProjectOrder.MANUAL) }

        assertEquals(1, state.moveIndex(ids.getValue("a"), 1))
        assertNull(state.moveIndex(ids.getValue("a"), -1))
        assertEquals(1, state.dropIndex(ids.getValue("a"), onto = ids.getValue("b")), "A project drops anywhere")
    }

    @Test
    fun movingByTheIndexOfTheGroupLeavesTheOtherGroupsWhereTheyAre() {
        val ids = fiveProjects()
        store.updateSettings { it.copy(projectOrder = ProjectOrder.ENVIRONMENT) }

        store.moveProject(ids.getValue("d"), state.dropIndex(ids.getValue("d"), onto = ids.getValue("a"))!!)

        assertEquals(listOf("d", "a", "b", "c", "e"), state.projects.map { it.name }, "d took a's place in the list, and a goes after it")
        assertEquals(listOf("e", "c", "d", "a", "b"), state.displayedProjects.map { it.name })
    }

    @Test
    fun theProjectThatFollowsGoesByTheGroupedOrder() {
        val ids = fiveProjects()
        store.updateSettings { it.copy(projectOrder = ProjectOrder.ENVIRONMENT) }
        store.selectProject(ids.getValue("c"))

        assertEquals(ids.getValue("a"), state.projectStep(1), "After c comes a, not d")
        assertEquals(ids.getValue("e"), state.projectStep(-1), "Before c comes e, the group before")
    }

    @Test
    fun theWorkspaceThatFollowsGoesByTheGroupedOrder() {
        val ids = fiveProjects()
        store.updateSettings { it.copy(projectOrder = ProjectOrder.ENVIRONMENT) }
        store.selectProject(ids.getValue("c"))
        val a = state.projects.single { it.id == ids.getValue("a") }.workspaces.first().id
        val d = state.projects.single { it.id == ids.getValue("d") }.workspaces.first().id

        assertEquals(a, state.workspaceStep(1))
        store.selectProject(ids.getValue("a"))
        assertEquals(d, state.workspaceStep(1))
    }

    @Test
    fun theTerminalsAreListedInTheDisplayedOrder() {
        fiveProjects()
        store.updateSettings { it.copy(projectOrder = ProjectOrder.ENVIRONMENT) }

        assertEquals(listOf("e", "c", "a", "d", "b"), state.allTerminals().map { it.project.name })
    }

    @Test
    fun theNearestWorkspaceThatIsShownIsNearestInTheDisplayedOrder() {
        val ids = fiveProjects()
        store.updateSettings { it.copy(projectOrder = ProjectOrder.ENVIRONMENT, environmentFilter = EnvironmentFilter(hidden = setOf("sunday"))) }
        // The workspace of a is hidden: with the grouped order its neighbours are c (before) and d (after, hidden), so the nearest shown one is c's.
        val a = state.projects.single { it.id == ids.getValue("a") }
        store.setWorkspacesEnvironment(a.workspaces.map { it.id }.toSet(), "sunday")
        val c = state.projects.single { it.id == ids.getValue("c") }.workspaces.first().id

        assertEquals(c, state.nearestShownWorkspace(state.settings.environmentFilter, a.workspaces.first().id))
    }

    @Test
    fun theManualOrderIsOneSectionWithoutAHeader() {
        fiveProjects()

        val sections = state.shownSections(EnvironmentFilter.NONE)

        assertEquals(1, sections.size)
        assertEquals(false, sections.single().titled)
        assertEquals(listOf("a", "b", "c", "d", "e"), sections.single().projects.map { it.name })
        assertEquals(emptyList(), KattyState().shownSections(EnvironmentFilter.NONE))
    }

    @Test
    fun theGroupedOrderIsOneSectionPerEnvironmentThatHasAProjectShown() {
        fiveProjects()
        grouped()

        val all = state.shownSections(EnvironmentFilter.NONE)
        assertEquals(listOf("Kodein", "kodein", "sunday", null), all.map { it.environment })
        assertEquals(true, all.all { it.titled })

        // The filter goes by the workspaces: with `sunday` hidden, the two projects of that group are out and so is its header.
        val withoutSunday = state.shownSections(EnvironmentFilter(hidden = setOf("sunday")))
        assertEquals(listOf("Kodein", "kodein", null), withoutSunday.map { it.environment })
    }
}
