package app.katty.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import app.katty.core.KattyState
import app.katty.core.ProjectOrder
import app.katty.core.environmentNames
import app.katty.ui.KattyIconButton
import app.katty.ui.KattyIcons
import app.katty.ui.KattyMenu
import app.katty.ui.MenuEntry
import app.katty.ui.menu

/** What the user reads for each order of the projects. */
internal val ProjectOrder.label: String
    get() = when (this) {
        ProjectOrder.MANUAL -> "Manual"
        ProjectOrder.ENVIRONMENT -> "By environment"
    }

/**
 * The button that chooses how the lists of projects are ordered (see [ProjectOrder]): the order that the user gave them, or grouped by environment.
 * Its menu checks the one that is in use.
 *
 * There is no button when there is nothing to group: no environment exists or is used (an order that was left on can be undone).
 *
 * @param available The environments that exist.
 * @param onChange Called with the order that the user chose.
 */
@Composable
fun ProjectOrderButton(state: KattyState, available: Set<String>, onChange: (ProjectOrder) -> Unit, modifier: Modifier = Modifier) {
    val order = state.settings.projectOrder
    if (state.environmentNames(available).isEmpty() && order == ProjectOrder.MANUAL) return
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        KattyIconButton(
            KattyIcons.Sort, "Order of the projects", { open = !open },
            Modifier.semantics {
                contentDescription = "Order of the projects"
                stateDescription = order.label
            },
        )
        if (open) {
            val entries: List<MenuEntry> = menu {
                for (choice in ProjectOrder.entries) action(choice.label, checked = choice == order) { onChange(choice) }
            }
            KattyMenu(entries, onDismiss = { open = false })
        }
    }
}

/** This order, as the palette's command that sets the other one says it. */
internal fun ProjectOrder.toggled(): ProjectOrder = when (this) {
    ProjectOrder.MANUAL -> ProjectOrder.ENVIRONMENT
    ProjectOrder.ENVIRONMENT -> ProjectOrder.MANUAL
}
