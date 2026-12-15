package app.katty.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.katty.core.EnvironmentBadge
import app.katty.core.ProjectSection
import app.katty.ui.EnvironmentPill
import app.katty.ui.Katty
import app.katty.ui.LocalEnvironmentColors
import app.katty.ui.environmentColor

/** The badge that names the group of an environment ([ProjectSection.environment], `null` for Standard): red when no file has it. */
internal fun groupBadge(environment: String?, available: Set<String>): EnvironmentBadge =
    EnvironmentBadge(environment ?: EnvironmentBadge.STANDARD, missing = environment != null && environment !in available)

/** The header of a group of projects in the sidebar: the pill of its environment, and a line that goes on to the end of the row. */
@Composable
internal fun EnvironmentGroupHeader(section: ProjectSection, available: Set<String>, modifier: Modifier = Modifier) {
    val colors = Katty.colors
    val badge = groupBadge(section.environment, available)
    Row(
        modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 2.dp).semantics { contentDescription = "Projects of ${badge.label}" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        EnvironmentPill(badge)
        Box(Modifier.weight(1f).height(1.dp).background(colors.line))
    }
}

/** What separates a group from the one before it in a row of tabs: a pill is too wide there, so it is the line, with the pill of the environment. */
@Composable
internal fun EnvironmentGroupTabSeparator(section: ProjectSection, available: Set<String>, modifier: Modifier = Modifier) {
    val colors = Katty.colors
    val badge = groupBadge(section.environment, available)
    Row(modifier.padding(horizontal = 6.dp).semantics { contentDescription = "Projects of ${badge.label}" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.width(1.dp).height(20.dp).background(colors.line))
        EnvironmentPill(badge)
    }
}

/** What separates a group from the one before it in the rail, where there is room for no name: a bar across the tiles, in the color of the environment. */
@Composable
internal fun EnvironmentGroupRailSeparator(section: ProjectSection, modifier: Modifier = Modifier) {
    val colors = Katty.colors
    val color = section.environment?.let { environmentColor(it, colors, LocalEnvironmentColors.current) } ?: colors.muted
    Box(modifier.width(20.dp).height(2.dp).background(color.copy(alpha = 0.6f)).semantics { contentDescription = "Projects of ${section.environment ?: EnvironmentBadge.STANDARD}" })
}
