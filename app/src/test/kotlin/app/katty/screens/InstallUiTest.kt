@file:OptIn(ExperimentalTestApi::class)

package app.katty.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import app.katty.ShortcutMap
import app.katty.core.AppVersion
import app.katty.core.Settings
import app.katty.ui.KattyTheme
import app.katty.ui.render
import app.katty.update.InstallControls
import app.katty.update.InstallStatus
import app.katty.update.LinuxCopy
import app.katty.update.LinuxInstallPlace
import app.katty.update.LinuxPlaces
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InstallUiTest {
    private val home = Path.of(System.getProperty("user.home"))
    private val places = LinuxPlaces.of(emptyMap(), home)
    private val running = LinuxCopy(home.resolve("Downloads/KaTTY-1.1.420"), AppVersion.parse("1.1.420"))
    private val status = MutableStateFlow(InstallStatus(LinuxInstallPlace.NotInstalled(running, null)))
    private val calls = mutableListOf<String>()
    private val controls = InstallControls(status, { calls += "install" }, { calls += "uninstall" }, places, home.resolve(".local/share/KaTTY"))

    private fun ComposeUiTest.showQuestion(): () -> Boolean {
        var open by mutableStateOf(true)
        setContent { KattyTheme(dark = false) { if (open) InstallDialog(controls) { open = false } } }
        waitForIdle()
        return { open }
    }

    @Test
    fun theQuestionInstallsAndSaysSoUntilItIsDone() = runSkikoComposeUiTest(size = Size(900f, 600f)) {
        val open = showQuestion()
        onNodeWithText("Install KaTTY?").assertExists()
        onNodeWithText("This KaTTY runs from ~/Downloads/KaTTY-1.1.420.", substring = true).assertExists()
        onNodeWithText("Install").performClick()
        assertEquals(listOf("install"), calls)

        status.value = status.value.copy(working = true)
        waitForIdle()
        onNodeWithText("Copying KaTTY to ~/.local/share/KaTTY-app…").assertExists()
        status.value = status.value.copy(working = false, installed = true)
        waitForIdle()
        assertTrue(!open(), "the dialog goes once it is installed: the quit comes")
    }

    @Test
    fun notNowClosesTheQuestionAndAFailureSaysWhy() = runSkikoComposeUiTest(size = Size(900f, 600f)) {
        val open = showQuestion()
        onNodeWithText("Install").performClick()
        status.value = status.value.copy(failure = "A KaTTY runs from ~/.local/share/KaTTY-app: quit it, then install this one.")
        waitForIdle()
        onNodeWithText("Could not install KaTTY").assertExists()
        onNodeWithText("OK").performClick()
        waitForIdle()
        assertTrue(!open())
    }

    @Test
    fun aFailureOfAnEarlierAttemptDoesNotAnswerTheQuestion() = runSkikoComposeUiTest(size = Size(900f, 600f)) {
        status.value = status.value.copy(failure = "earlier")
        val open = showQuestion()
        onNodeWithText("Install KaTTY?").assertExists()
        onNodeWithText("Not now").performClick()
        waitForIdle()
        assertTrue(!open())
        assertEquals(emptyList(), calls)
    }

    private fun ComposeUiTest.showUpdatesPage() {
        var settings by mutableStateOf(Settings())
        setContent {
            KattyTheme(dark = false) {
                SettingsContent(
                    page = SettingsPage.UPDATES, onPage = {}, settings = settings, onChange = { change -> settings = change(settings) },
                    schemes = emptyList(), fontFamilies = emptyList(), shortcuts = ShortcutMap.DEFAULT, onShortcuts = {}, agents = emptyMap(), onAbout = {},
                    updates = app.katty.update.UpdateControls.NONE.let {
                        app.katty.update.UpdateControls(it.current, it.state, it.policy, {}, {}, {}, {}, install = controls)
                    },
                )
            }
        }
        waitForIdle()
    }

    @Test
    fun theSettingsInstallTheCopyThatRuns() = runSkikoComposeUiTest(size = Size(1200f, 1000f)) {
        showUpdatesPage()
        onNodeWithContentDescription("Installation").performScrollTo()
        onNodeWithText("This KaTTY runs from ~/Downloads/KaTTY-1.1.420: it is not in the applications menu, and does not update itself.").assertExists()
        onNodeWithText("Install KaTTY").performScrollTo().performClick()
        assertEquals(listOf("install"), calls)
    }

    @Test
    fun theSettingsUninstallTheInstalledCopyOnceAsked() = runSkikoComposeUiTest(size = Size(1200f, 1000f)) {
        status.value = InstallStatus(LinuxInstallPlace.Installed(LinuxCopy(places.app, AppVersion.parse("1.1.420"))))
        showUpdatesPage()
        onNodeWithText("Uninstall KaTTY…").performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Uninstall KaTTY?").assertExists()
        assertEquals(emptyList(), calls, "nothing before the answer")
        onNodeWithText("Uninstall").performClick()
        waitForIdle()
        assertEquals(listOf("uninstall"), calls)
        onAllNodesWithText("Uninstall KaTTY?").assertCountEquals(0)
    }

    @Test
    fun theOtherSystemsHaveNoInstallation() = runSkikoComposeUiTest(size = Size(1200f, 1000f)) {
        status.value = InstallStatus(LinuxInstallPlace.None)
        showUpdatesPage()
        onAllNodesWithText("INSTALLATION").assertCountEquals(0)
    }

    @Test
    fun drawsTheQuestionAndTheSectionInBothThemes() {
        status.value = InstallStatus(LinuxInstallPlace.NotInstalled(running, LinuxCopy(places.app, AppVersion.parse("1.1.400"))))
        for (dark in listOf(false, true)) {
            val theme = if (dark) "dark" else "light"
            render("install-question-$theme", 1000, 600, dark = dark) { InstallDialog(controls) {} }
            render("settings-installation-$theme", 1640, 1400, dark = dark) {
                SettingsContent(
                    SettingsPage.UPDATES, {}, Settings(), {}, emptyList(), emptyList(), ShortcutMap.DEFAULT, {}, emptyMap(), {},
                    updates = app.katty.update.UpdateControls.NONE.let {
                        app.katty.update.UpdateControls(it.current, it.state, it.policy, {}, {}, {}, {}, install = controls)
                    },
                )
            }
        }
    }
}
