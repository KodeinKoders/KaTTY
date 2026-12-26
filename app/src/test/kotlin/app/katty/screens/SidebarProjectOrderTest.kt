@file:OptIn(ExperimentalTestApi::class)

package app.katty.screens

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import app.katty.core.KattyStore
import app.katty.core.ProjectOrder
import app.katty.ui.KattyTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SidebarProjectOrderTest {
    // The projects in the order that the user gave them: web (sunday), api (kodein), docs (sunday). Grouped, it is api, then web and docs.
    private fun store(): KattyStore {
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        for ((folder, environment) in listOf("web" to "sunday", "api" to "kodein", "docs" to "sunday")) {
            val id = store.addProject("/dev/$folder")
            store.setProjectEnvironment(id, environment)
            store.setWorkspacesEnvironment(store.state.value.projects.single { it.id == id }.workspaces.map { it.id }.toSet(), environment)
            // Closed, so that a project is one row: its workspace is not listed under it.
            store.setProjectOpen(id, false)
        }
        return store
    }

    private fun androidx.compose.ui.test.ComposeUiTest.show(store: KattyStore) = setContent {
        KattyTheme(dark = false) {
            val state by store.state.collectAsState()
            Sidebar(
                state, store, onAddProject = {}, onRemoveProject = {}, onCloseWorkspace = {}, onReveal = {}, renamingProject = null,
                onRenamingProject = {}, renamingWorkspace = null, onRenamingWorkspace = {}, modifier = Modifier,
                environments = EnvironmentControls(available = setOf("kodein", "sunday")),
            )
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.top(project: String) =
        onAllNodesWithContentDescription(project, useUnmergedTree = true).onFirst().getBoundsInRoot().top

    @Test
    fun theManualOrderHasNoHeaderAndKeepsEveryPill() = runComposeUiTest {
        val store = store()
        show(store)

        onAllNodesWithContentDescription("Projects of kodein", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("sunday", useUnmergedTree = true).assertCountEquals(2)
        assertTrue(top("web") < top("api") && top("api") < top("docs"))
    }

    @Test
    fun theButtonGroupsTheProjectsUnderAHeaderPerEnvironmentAndHidesTheirPills() = runComposeUiTest {
        val store = store()
        show(store)

        onNodeWithContentDescription("Order of the projects").performClick()
        onNodeWithText("By environment").performClick()
        waitForIdle()

        assertEquals(ProjectOrder.ENVIRONMENT, store.state.value.settings.projectOrder)
        onAllNodesWithContentDescription("Projects of kodein", useUnmergedTree = true).assertCountEquals(1)
        onAllNodesWithContentDescription("Projects of sunday", useUnmergedTree = true).assertCountEquals(1)
        // The header has the pill, and the projects have none.
        onAllNodesWithText("sunday", useUnmergedTree = true).assertCountEquals(1)
        onAllNodesWithText("kodein", useUnmergedTree = true).assertCountEquals(1)
        // The manual order is web, api, docs: grouped, api comes first, and docs follows web.
        assertTrue(top("Projects of kodein") < top("api"), "The header is above its project")
        assertTrue(top("api") < top("Projects of sunday"), "kodein comes before sunday")
        assertTrue(top("Projects of sunday") < top("web") && top("web") < top("docs"))
        assertEquals(listOf("web", "api", "docs"), store.state.value.projects.map { it.name }, "The order that the user gave is not touched")
    }

    @Test
    fun theManualOrderComesBackWithTheButton() = runComposeUiTest {
        val store = store()
        store.updateSettings { it.copy(projectOrder = ProjectOrder.ENVIRONMENT) }
        show(store)
        onAllNodesWithContentDescription("Projects of sunday", useUnmergedTree = true).assertCountEquals(1)

        onNodeWithContentDescription("Order of the projects").performClick()
        onNodeWithText("Manual").performClick()
        waitForIdle()

        assertEquals(ProjectOrder.MANUAL, store.state.value.settings.projectOrder)
        onAllNodesWithContentDescription("Projects of sunday", useUnmergedTree = true).assertCountEquals(0)
        assertTrue(top("web") < top("api"))
    }

    @Test
    fun withNoEnvironmentThereIsNoButton() = runComposeUiTest {
        var n = 0
        val store = KattyStore(newId = { "id${n++}" })
        store.addProject("/dev/plain")
        setContent {
            KattyTheme(dark = false) {
                val state by store.state.collectAsState()
                Sidebar(
                    state, store, onAddProject = {}, onRemoveProject = {}, onCloseWorkspace = {}, onReveal = {}, renamingProject = null,
                    onRenamingProject = {}, renamingWorkspace = null, onRenamingWorkspace = {}, modifier = Modifier,
                    environments = EnvironmentControls(available = emptySet()),
                )
            }
        }

        onAllNodesWithContentDescription("Order of the projects").assertCountEquals(0)
    }

    @Test
    fun theRailHasABarBeforeEachGroupAndTheTilesInTheGroupedOrder() = runComposeUiTest {
        val store = store()
        store.updateSettings { it.copy(projectOrder = ProjectOrder.ENVIRONMENT) }
        setContent {
            KattyTheme(dark = false) {
                val state by store.state.collectAsState()
                Rail(state, store, onAddProject = {}, environments = setOf("kodein", "sunday"))
            }
        }

        onAllNodesWithContentDescription("Projects of kodein", useUnmergedTree = true).assertCountEquals(1)
        onAllNodesWithContentDescription("Projects of sunday", useUnmergedTree = true).assertCountEquals(1)
        assertTrue(top("api") < top("web") && top("web") < top("docs"), "api (kodein) first, then web and docs (sunday), which keep their order")
    }

    @Test
    fun theTabsOfTheVerticalLayoutHaveASeparatorBeforeEachGroup() = runComposeUiTest {
        val store = store()
        store.updateSettings { it.copy(projectOrder = ProjectOrder.ENVIRONMENT) }
        setContent {
            KattyTheme(dark = false) {
                val state by store.state.collectAsState()
                ProjectTabs(
                    state, store, onAddProject = {}, onRemoveProject = {}, onReveal = {}, renamingProject = null, onRenamingProject = {}, onNewWorkspace = {},
                    environments = EnvironmentControls(available = setOf("kodein", "sunday")),
                )
            }
        }

        onAllNodesWithContentDescription("Projects of kodein", useUnmergedTree = true).assertCountEquals(1)
        onAllNodesWithContentDescription("Projects of sunday", useUnmergedTree = true).assertCountEquals(1)
        val left = { name: String -> onAllNodesWithContentDescription(name, useUnmergedTree = true).onFirst().getBoundsInRoot().left }
        assertTrue(left("api") < left("web") && left("web") < left("docs"))
    }
}
