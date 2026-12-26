@file:OptIn(ExperimentalTestApi::class)

package app.katty.screens

import app.katty.Shortcuts
import app.katty.MAC_SHORTCUTS
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasClickAction
import app.katty.core.UsageStatus
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import app.katty.AppShortcut
import app.katty.ShortcutMap
import app.katty.core.Agent
import app.katty.core.CUSTOM_SHELL
import app.katty.core.InstalledShell
import app.katty.core.BellMode
import app.katty.core.CursorShape
import app.katty.core.GitChangesDisplay
import app.katty.core.LayoutMode
import app.katty.core.MinimumContrast
import app.katty.core.OptionKey
import app.katty.core.ScrollbackSize
import app.katty.core.SecureInput
import app.katty.core.Settings
import app.katty.core.ThemeMode
import app.katty.terminal.themes.ITermColorSchemes
import app.katty.ui.KattyTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsPagesTest {
    @kotlin.test.BeforeTest
    fun useAMacKeyboard() {
        Shortcuts.map = MAC_SHORTCUTS
    }

    @kotlin.test.AfterTest
    fun putTheKeyboardBack() {
        Shortcuts.map = ShortcutMap.DEFAULT
    }

    private var settings by mutableStateOf(Settings())
    private var page by mutableStateOf(SettingsPage.APPEARANCE)
    private var shortcuts by mutableStateOf(MAC_SHORTCUTS)
    private var abouts = 0
    private var agents by mutableStateOf(setOf(Agent.CLAUDE, Agent.CODEX))
    // A Mac's settings, whatever the system that runs the tests: the Keyboard page is only on macOS.
    private var macOs = true
    private val shells = listOf(InstalledShell("/opt/homebrew/bin/fish", "fish", "fish", listOf("/opt/homebrew/bin/fish", "-l")))

    private fun ComposeUiTest.show(families: List<String> = listOf("Menlo", "Monaco")) {
        setContent {
            KattyTheme(dark = false) {
                SettingsContent(
                    page = page,
                    onPage = { page = it },
                    settings = settings,
                    onChange = { change -> settings = change(settings) },
                    schemes = ITermColorSchemes.entries,
                    fontFamilies = families,
                    shortcuts = shortcuts,
                    onShortcuts = { shortcuts = it },
                    agents = agents.associateWith { java.nio.file.Path.of("/usr/local/bin", it.executable) },
                    onAbout = { abouts++ },
                    macOs = macOs,
                    shells = shells,
                    defaultShellLabel = "zsh",
                )
            }
        }
    }

    // The entry of a page in the list on the left: its title is also the heading of the page that is shown.
    private fun ComposeUiTest.goTo(page: SettingsPage) {
        onNode(hasText(page.title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        waitForIdle()
    }

    // A page that is taller than the window scrolls: what is below is scrolled to before it is clicked.
    private fun ComposeUiTest.clickOn(text: String, index: Int = 0) {
        onAllNodesWithText(text)[index].performScrollTo().performClick()
        waitForIdle()
    }

    @Test
    fun thePagesAreListedAndTheFirstIsTheAppearance() = runComposeUiTest {
        show()

        for (entry in SettingsPage.entries) onNode(hasText(entry.title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertExists()
        onNode(hasText("Appearance") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertIsSelected()
        onNodeWithText("LAYOUT").assertExists()
        onNodeWithText("Auto uses Vertical when the window is taller than it is wide.").assertExists()
        onNodeWithText("THEME").assertExists()
        onNodeWithText("INTERFACE TEXT SIZE").assertExists()
        onNodeWithText("100%").assertExists()
        onNodeWithText("TERMINAL COLOR SCHEME").assertExists()
        onNodeWithText("FONT FAMILY").assertExists()
        onNodeWithText("Shows sequences like => and != as single glyphs.").assertExists()
        onNodeWithText("14 px").assertExists()
    }

    // At the bottom of the list of the pages, whatever page is shown.
    @Test
    fun theButtonAtTheBottomOfThePagesOpensTheAboutWindow() = runComposeUiTest {
        show()
        goTo(SettingsPage.AGENTS)

        onNode(hasText("About KaTTY") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        waitForIdle()

        assertEquals(1, abouts)
        assertEquals(SettingsPage.AGENTS, page)
    }

    @Test
    fun aClickOrTheArrowsShowAnotherPage() = runComposeUiTest {
        show()

        goTo(SettingsPage.TERMINAL)
        assertEquals(SettingsPage.TERMINAL, page)
        onNodeWithText("CURSOR").assertExists()
        assertEquals(0, onAllNodesWithText("LAYOUT").fetchSemanticsNodes().size, "One page at a time")

        onNodeWithContentDescription("Settings pages").requestFocus()
        onNodeWithContentDescription("Settings pages").performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        assertEquals(SettingsPage.KEYBOARD, page)
        onNodeWithText("OPTION AS ALT").assertExists()
        onNodeWithContentDescription("Settings pages").performKeyInput { pressKey(Key.DirectionUp); pressKey(Key.DirectionUp); pressKey(Key.DirectionUp) }
        waitForIdle()
        assertEquals(SettingsPage.entries.last(), page, "The arrows go round")
    }

    @Test
    fun theLayoutAndTheThemeAreChosenAmongTheirOptions() = runComposeUiTest {
        show()

        onNodeWithText("Vertical").performClick()
        // The button of the theme, not the label of the terminals' scheme of the dark theme.
        onNode(hasText("Dark") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).performClick()
        waitForIdle()

        assertEquals(LayoutMode.VERTICAL, settings.layout)
        assertEquals(ThemeMode.DARK, settings.theme)
        onNodeWithText("System").performClick()
        assertEquals(ThemeMode.SYSTEM, settings.theme)
    }

    @Test
    fun theGitChangesAreSaidWithADotOrTheirCounts() = runComposeUiTest {
        show()
        assertEquals(GitChangesDisplay.DOT, settings.gitChanges)

        clickOn("Counts")
        waitForIdle()
        assertEquals(GitChangesDisplay.COUNTS, settings.gitChanges)

        clickOn("Dot")
        waitForIdle()
        assertEquals(GitChangesDisplay.DOT, settings.gitChanges)
    }

    @Test
    fun theChosenLayoutIsMarked() = runComposeUiTest {
        settings = Settings(layout = LayoutMode.HORIZONTAL)
        show()

        onNodeWithText("Horizontal").assertIsSelected()
    }

    @Test
    fun theFontSizeGoesUpAndDownByHalfAPixelAndLigaturesAreTurnedOffAndOn() = runSkikoComposeUiTest(size = Size(1400f, 1600f)) {
        show()

        onNodeWithContentDescription("Increase font size").performClick()
        onNodeWithContentDescription("Increase font size").performClick()
        assertEquals(15f, settings.fontSize)
        onNodeWithContentDescription("Decrease font size").performClick()
        assertEquals(14.5f, settings.fontSize)
        waitForIdle()
        onNodeWithText("14.5 px").assertExists()

        onNodeWithText("Font ligatures").performClick()
        assertFalse(settings.ligatures)
        onNodeWithText("Font ligatures").performClick()
        assertTrue(settings.ligatures)
    }

    @Test
    fun theFontIsChosenAmongTheFamiliesOfTheSystemOrTheBundledOne() = runSkikoComposeUiTest(size = Size(1400f, 1600f)) {
        show()

        onNodeWithContentDescription("Font family: JetBrains Mono").performClick()
        onNodeWithText("Menlo").performClick()
        waitForIdle()
        assertEquals("Menlo", settings.fontFamily)

        onNodeWithContentDescription("Font family: Menlo").performClick()
        onNodeWithText("JetBrains Mono (bundled)").performClick()
        waitForIdle()
        assertEquals(null, settings.fontFamily)
    }

    @Test
    fun theTextOfTheApplicationIsMadeBiggerAndSmallerOneSizeAtATime() = runComposeUiTest {
        show()

        onNodeWithContentDescription("Increase interface text size").performClick()
        assertEquals(1.1f, settings.uiScale)
        onNodeWithText("110%").assertExists()
        onNodeWithContentDescription("Increase interface text size").performClick()
        assertEquals(1.25f, settings.uiScale)
        onNodeWithContentDescription("Decrease interface text size").performClick()
        onNodeWithContentDescription("Decrease interface text size").performClick()
        onNodeWithContentDescription("Decrease interface text size").performClick()
        assertEquals(0.9f, settings.uiScale)
        // The terminals' own font is another setting, and does not change with it.
        assertEquals(14f, settings.fontSize)
    }

    @Test
    fun theStepperStopsAtTheBiggestAndTheSmallestSize() = runComposeUiTest {
        settings = Settings(uiScale = Settings.UI_SCALES.last())
        show()

        onNodeWithContentDescription("Increase interface text size").performClick()
        assertEquals(Settings.UI_SCALES.last(), settings.uiScale)
        settings = Settings(uiScale = Settings.UI_SCALES.first())
        waitForIdle()
        onNodeWithContentDescription("Decrease interface text size").performClick()
        assertEquals(Settings.UI_SCALES.first(), settings.uiScale)
    }

    // The picker opens over the settings, in their window, on the scheme of the theme it was opened for; its tabs go to the other one.
    @Test
    fun theColorSchemeOfEachThemeIsChosenInThePickerOverTheSettings() = runSkikoComposeUiTest(size = Size(2000f, 1600f)) {
        show()

        onNodeWithContentDescription("Terminal color scheme, dark theme: Dracula").performClick()
        waitForIdle()
        onNodeWithContentDescription("Terminal color scheme").assertExists()
        onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("Darcula")
        waitForIdle()
        onNodeWithText("Solarized Darcula").performClick()
        waitForIdle()
        assertEquals("Solarized Darcula", settings.darkColorScheme)
        assertEquals("Alabaster", settings.lightColorScheme, "The other theme's is left")

        onNodeWithContentDescription("Close").performClick()
        waitForIdle()
        assertEquals(0, onAllNodesWithContentDescription("Terminal color scheme").fetchSemanticsNodes().size, "The picker is closed")
        onNodeWithContentDescription("Terminal color scheme, dark theme: Solarized Darcula").assertExists()
    }

    @Test
    fun theBehaviorOfTheTerminalsIsChosenInItsPage() = runSkikoComposeUiTest(size = Size(1400f, 900f)) {
        show()
        goTo(SettingsPage.TERMINAL)
        assertEquals(BellMode.VISUAL, settings.bell)
        assertEquals(MinimumContrast.OFF, settings.minimumContrast)
        assertEquals(ScrollbackSize.DEFAULT, settings.scrollback)
        assertFalse(settings.boldIsBright)
        assertFalse(settings.copyOnSelect)
        assertTrue(settings.commandMarks, "The marks are on by default")
        assertTrue(settings.restoreContents, "On by default")

        clickOn("Bar")
        assertEquals(CursorShape.BAR, settings.cursorShape)
        clickOn("Blinking")
        assertFalse(settings.cursorBlink)
        // The bell's Off is the first, the contrast's the second.
        clickOn("Off", 0)
        assertEquals(BellMode.OFF, settings.bell)
        clickOn("Sound")
        assertEquals(BellMode.SOUND, settings.bell)
        clickOn("Both")
        assertEquals(BellMode.VISUAL_AND_SOUND, settings.bell)
        clickOn("Bold text uses bright colors")
        assertTrue(settings.boldIsBright)
        clickOn("4.5")
        assertEquals(MinimumContrast.NORMAL, settings.minimumContrast)
        clickOn("50")
        assertEquals(ScrollbackSize.LARGE, settings.scrollback)
        clickOn("Copy on select")
        assertTrue(settings.copyOnSelect)
        clickOn("Command marks")
        assertFalse(settings.commandMarks)
        clickOn("Restore terminal contents")
        assertFalse(settings.restoreContents)
    }

    @Test
    fun theShellIsChosenAmongTheInstalledOnesOrTyped() = runComposeUiTest {
        show()
        goTo(SettingsPage.TERMINAL)
        onNodeWithText("Default (zsh)").assertExists()

        onNodeWithContentDescription("Shell: Default (zsh)").performClick()
        waitForIdle()
        // An item of the menu, which is a popup: nothing to scroll to.
        onNodeWithText("fish").performClick()
        waitForIdle()
        assertEquals("/opt/homebrew/bin/fish", settings.shell)
        assertEquals(0, onAllNodesWithContentDescription("Shell command").fetchSemanticsNodes().size, "No command to type")

        onNodeWithContentDescription("Shell: fish").performClick()
        waitForIdle()
        onNodeWithText("Custom command").performClick()
        waitForIdle()
        assertEquals(CUSTOM_SHELL, settings.shell)
        onNodeWithContentDescription("Shell command").performTextInput("/bin/bash -l")
        waitForIdle()
        assertEquals("/bin/bash -l", settings.shellCommand)
    }

    @Test
    fun theKeyboardPageHasTheOptionKeysAndTheSecureEntry() = runComposeUiTest {
        show()
        goTo(SettingsPage.KEYBOARD)
        assertEquals(OptionKey.CHARACTERS, settings.optionKey, "Today's behavior is the default")

        clickOn("Left")
        assertEquals(OptionKey.LEFT_IS_ALT, settings.optionKey)
        clickOn("Both")
        assertEquals(OptionKey.BOTH_ARE_ALT, settings.optionKey)
        clickOn("Passwords")
        assertEquals(SecureInput.PASSWORD_PROMPTS, settings.secureInput)
    }

    @Test
    fun offMacOsThereIsNoKeyboardPage() = runComposeUiTest {
        macOs = false
        show()
        assertEquals(0, onAllNodesWithText(SettingsPage.KEYBOARD.title).fetchSemanticsNodes().size, "Its Option keys and its secure entry are macOS's")

        goTo(SettingsPage.TERMINAL)
        onNodeWithContentDescription("Settings pages").requestFocus()
        onNodeWithContentDescription("Settings pages").performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        assertEquals(SettingsPage.SHORTCUTS, page, "The arrows go over it")

        page = SettingsPage.KEYBOARD
        waitForIdle()
        assertEquals(0, onAllNodesWithText("OPTION AS ALT").fetchSemanticsNodes().size)
        onNodeWithText("LAYOUT").assertExists()
    }

    @Test
    fun theShortcutsAreChangedInTheirPage() = runComposeUiTest {
        show()
        goTo(SettingsPage.SHORTCUTS)

        onNodeWithContentDescription("Change Add a project folder").performClick()
        onNodeWithContentDescription("Keyboard shortcuts").performKeyInput { withKeyDown(Key.MetaLeft) { pressKey(Key.E) } }
        waitForIdle()

        assertEquals("⌘E", shortcuts.label(AppShortcut.ADD_PROJECT))
    }

    @Test
    fun theUsageIsShownOrHiddenAndPutInThePanelOrInAWindowButNotWhileHidden() = runSkikoComposeUiTest(size = Size(1400f, 1600f)) {
        show()
        goTo(SettingsPage.AGENTS)

        onNodeWithText("Window").performClick()
        waitForIdle()
        assertTrue(settings.usageInWindow)
        onNodeWithText("Panel").performClick()
        waitForIdle()
        assertFalse(settings.usageInWindow)

        onNodeWithText("Show agent usage").performClick()
        waitForIdle()
        assertFalse(settings.showUsage)
        onNodeWithText("Window").performClick()
        waitForIdle()
        assertFalse(settings.usageInWindow, "The choice does nothing while the usage is hidden")
    }

    // Off by default: turned on in the Agents page, with its days, whose stepper is there only while it is on and changes them one at a time.
    @Test
    fun theWindowOfTheSpendLinesIsTurnedOnAndItsDaysChosen() = runSkikoComposeUiTest(size = Size(1400f, 1600f)) {
        show()
        goTo(SettingsPage.AGENTS)
        assertFalse(settings.spendLastDays, "Off by default")
        onNodeWithContentDescription("Increase days of the spend window").assertDoesNotExist()

        onNodeWithText("Add a line for the spend of the last days").performClick()
        assertTrue(settings.spendLastDays)
        onNodeWithContentDescription("Increase days of the spend window").performClick()
        onNodeWithContentDescription("Increase days of the spend window").performClick()
        onNodeWithContentDescription("Decrease days of the spend window").performClick()
        assertEquals(8, settings.effectiveSpendDays)
        onNodeWithText("8").assertExists()

        onNodeWithText("Add a line for the spend of the last days").performClick()
        assertEquals(null, settings.effectiveSpendDays)
        assertEquals(8, settings.spendDays, "The days are kept while it is off")
        onNodeWithContentDescription("Increase days of the spend window").assertDoesNotExist()
    }

    // Midnight by default, by the hour, from 00:00 to 23:00.
    @Test
    fun theHourADayStartsAtIsChosenByTheHour() = runSkikoComposeUiTest(size = Size(1400f, 1600f)) {
        show()
        goTo(SettingsPage.AGENTS)
        onNodeWithText("00:00").assertExists()

        onNodeWithContentDescription("Decrease hour a day starts at").performClick()
        assertEquals(0, settings.dayStartHour, "Not before midnight")
        repeat(4) { onNodeWithContentDescription("Increase hour a day starts at").performClick() }
        assertEquals(4, settings.dayStartHour)
        onNodeWithText("04:00").assertExists()

        settings = settings.copy(dayStartHour = 23)
        waitForIdle()
        onNodeWithContentDescription("Increase hour a day starts at").performClick()
        assertEquals(23, settings.dayStartHour, "Not after 23:00")
    }

    @Test
    fun theSoundOfAnAgentThatNeedsTheUserIsTurnedOffAndOn() = runSkikoComposeUiTest(size = Size(1400f, 1600f)) {
        show()
        goTo(SettingsPage.AGENTS)
        assertTrue(settings.attentionSound, "On by default")

        onNodeWithText("Sound when an agent needs you").performClick()
        assertFalse(settings.attentionSound)
        onNodeWithText("Sound when an agent needs you").performClick()
        assertTrue(settings.attentionSound)
    }

    // Every agent that KaTTY supports is listed, with where it was found or that it was not; the page looks for them again when it is shown.
    @Test
    fun theAgentsPageListsEverySupportedAgentWithWhereItWasFound() = runSkikoComposeUiTest(size = Size(1400f, 2400f)) {
        var detections = 0
        setContent {
            KattyTheme(dark = false) {
                SettingsContent(
                    page = page, onPage = { page = it }, settings = settings, onChange = { change -> settings = change(settings) },
                    schemes = emptyList(), fontFamilies = emptyList(), shortcuts = shortcuts, onShortcuts = { shortcuts = it },
                    agents = mapOf(Agent.CLAUDE to java.nio.file.Path.of(System.getProperty("user.home"), ".local/bin/claude")),
                    onAbout = {}, onDetectAgents = { detections++ },
                )
            }
        }
        assertEquals(0, detections, "Another page does not look for them")
        goTo(SettingsPage.AGENTS)
        assertEquals(1, detections)

        onNodeWithText("DETECTED AGENTS").performScrollTo().assertExists()
        onNodeWithText("1 of the ${Agent.entries.size} agents", substring = true).assertExists()
        // The home is abbreviated with the separator of the system.
        onNodeWithContentDescription("Claude Code: Detected, ~${java.io.File.separator}${java.nio.file.Path.of(".local", "bin", "claude")}").assertExists()
        for (agent in Agent.entries - Agent.CLAUDE) onNodeWithContentDescription("${agent.displayName}: Not found").assertExists()
    }

    // Each installed agent says where the reading of its usage is; a click turns it on or off, except where KaTTY cannot read it.
    @Test
    fun theUsageOfEachInstalledAgentHasAStatusThatAClickTurnsOnOrOff() = runSkikoComposeUiTest(size = Size(1400f, 2400f)) {
        val toggled = mutableListOf<Pair<Agent, Boolean>>()
        val installed = listOf(Agent.CLAUDE, Agent.CODEX, Agent.COPILOT, Agent.JUNIE)
        page = SettingsPage.AGENTS
        setContent {
            KattyTheme(dark = false) {
                SettingsContent(
                    page = page, onPage = { page = it }, settings = settings, onChange = { change -> settings = change(settings) },
                    schemes = emptyList(), fontFamilies = emptyList(), shortcuts = shortcuts, onShortcuts = { shortcuts = it },
                    agents = installed.associateWith { java.nio.file.Path.of("/usr/local/bin", it.executable) }, onAbout = {},
                    usageStatuses = mapOf(
                        Agent.CLAUDE to UsageStatus.On, Agent.CODEX to UsageStatus.Off,
                        Agent.COPILOT to UsageStatus.Failed("the database of Copilot CLI could not be read"), Agent.JUNIE to UsageStatus.Unsupported,
                    ),
                    onUsageShown = { agent, on -> toggled += agent to on },
                )
            }
        }

        fun status(agent: Agent, text: String) = onNodeWithContentDescription("Usage of ${agent.displayName}: $text")
        status(Agent.CLAUDE, "Its usage is read every 2 minutes. Click to stop.").performScrollTo().performClick()
        status(Agent.CODEX, "Its usage can be read. Click to read it.").performScrollTo().performClick()
        status(Agent.COPILOT, "Its usage could not be read: the database of Copilot CLI could not be read. Click to stop reading it.").performScrollTo().performClick()
        status(Agent.JUNIE, "KaTTY cannot read the usage of Junie.").performScrollTo().assertHasNoClickAction()
        waitForIdle()

        assertEquals(listOf(Agent.CLAUDE to false, Agent.CODEX to true, Agent.COPILOT to false), toggled)
        onAllNodesWithContentDescription("Usage of", substring = true).assertCountEquals(4)
    }

    // The text of the AI command's field.
    private fun ComposeUiTest.aiCommandText(): String =
        onNodeWithContentDescription("AI command").fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    // The field always shows the command in use: the default is in it, the select puts an agent's command in it, and emptying it turns the AI off.
    @Test
    fun theAiCommandIsInItsFieldAndAnAgentsCommandIsChosenInTheSelect() = runSkikoComposeUiTest(size = Size(1400f, 1600f)) {
        show()
        goTo(SettingsPage.AGENTS)
        assertEquals(DEFAULT_AI, aiCommandText())
        onNodeWithContentDescription("AI agent: Claude Code").assertExists()

        onNodeWithContentDescription("AI agent: Claude Code").performClick()
        onNode(hasText("Codex") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(CODEX_AI, aiCommandText())
        assertEquals(CODEX_AI, settings.aiCommand)
        onNodeWithContentDescription("AI agent: Codex").assertExists()

        onNodeWithContentDescription("AI agent: Codex").performClick()
        onNodeWithText("Claude Code (default)").performClick()
        waitForIdle()
        assertEquals(DEFAULT_AI, aiCommandText())
        assertNull(settings.aiCommand, "The default is not kept as the user's: a default that changes is followed")

        onNodeWithContentDescription("AI command").performTextInput(" --model sonnet")
        waitForIdle()
        assertEquals("$DEFAULT_AI --model sonnet", settings.aiCommand)
        onNodeWithContentDescription("AI agent: Custom").assertExists()

        onNodeWithContentDescription("AI command").performTextClearance()
        waitForIdle()
        assertEquals("", settings.aiCommand, "Empty is the AI turned off")
        onNodeWithContentDescription("AI agent: Off").assertExists()

        onNodeWithContentDescription("AI agent: Off").performClick()
        onNode(hasText("Codex") and hasClickAction()).performClick()
        waitForIdle()
        onNodeWithContentDescription("AI agent: Codex").performClick()
        onNodeWithText("Off").performClick()
        waitForIdle()
        assertEquals("", aiCommandText())
        assertEquals("", settings.aiCommand)
    }

    // The agents are found after the window opens: a field that follows the default shows it once it is known, and one that is off stays off.
    @Test
    fun theFieldShowsTheDefaultOnceTheAgentsAreFound() = runComposeUiTest {
        agents = emptySet()
        page = SettingsPage.AGENTS
        show()
        assertEquals("", aiCommandText())
        onNodeWithText("No installed agent has an AI command: type one. Empty, the AI is off.").assertExists()

        agents = setOf(Agent.CODEX, Agent.CLAUDE)
        waitForIdle()
        assertEquals(DEFAULT_AI, aiCommandText())
        assertNull(settings.aiCommand)
    }

    @Test
    fun anAiCommandThatIsOffStaysOffWhenTheAgentsAreFound() = runComposeUiTest {
        agents = emptySet()
        settings = Settings(aiCommand = "")
        page = SettingsPage.AGENTS
        show()
        agents = setOf(Agent.CLAUDE)
        waitForIdle()
        assertEquals("", aiCommandText())
        assertEquals("", settings.aiCommand)
    }

    @Test
    fun whatIsTypedIsTheSettingUnlessItIsTheDefaultOrEmptyWithoutADefault() {
        assertEquals("make run", aiCommandSetting("  make run \n", DEFAULT_AI))
        assertEquals("", aiCommandSetting("   ", DEFAULT_AI))
        assertNull(aiCommandSetting("   ", null))
        assertNull(aiCommandSetting(" $DEFAULT_AI ", DEFAULT_AI))
        assertEquals(DEFAULT_AI, aiCommandSetting(DEFAULT_AI, null))
    }

    @Test
    fun theSizeIsWrittenWithoutADecimalWhenItIsWhole() {
        assertEquals("12.5 px", formatSize(12.5f))
        assertEquals("13 px", formatSize(13f))
        assertEquals("8 px", formatSize(8f))
    }

    private companion object {
        const val DEFAULT_AI = "claude -p \"\$PROMPT\""
        const val CODEX_AI = "codex exec --skip-git-repo-check \"\$PROMPT\""
    }
}

/** Each page of the settings, drawn in `build/renders` (`settings-*.png`) in both themes: look at them. */
class SettingsPagesRenderTest {
    @kotlin.test.BeforeTest
    fun useAMacKeyboard() {
        Shortcuts.map = MAC_SHORTCUTS
    }

    @kotlin.test.AfterTest
    fun putTheKeyboardBack() {
        Shortcuts.map = ShortcutMap.DEFAULT
    }

    @Test
    fun drawsEveryPageInBothThemes() {
        for (dark in listOf(false, true)) {
            for (page in SettingsPage.entries) {
                val rendered = app.katty.ui.render("settings-${page.name.lowercase()}-${if (dark) "dark" else "light"}", 1640, 1200, dark = dark) {
                    SettingsContent(
                        page, onPage = {},
                        settings = Settings(layout = LayoutMode.HORIZONTAL, theme = if (dark) ThemeMode.DARK else ThemeMode.LIGHT),
                        onChange = {}, schemes = ITermColorSchemes.entries, fontFamilies = emptyList(),
                        shortcuts = MAC_SHORTCUTS, onShortcuts = {}, agents = RENDERED_AGENTS, onAbout = {}, usageStatuses = RENDERED_STATUSES,
                    )
                }
                // The panel of the page is drawn.
                assertTrue(rendered.count(if (dark) 0x2B2D30 else 0xFFFFFF) > 20_000, "${page.title}, dark: $dark")
            }
        }
    }

    // A window that is shorter than a page: the page scrolls, and its scrollbar is drawn, which the image shows.
    @Test
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    fun drawsTheScrollbarOfAPageInAShortWindow() {
        val scene = androidx.compose.ui.ImageComposeScene(width = 1640, height = 600, density = androidx.compose.ui.unit.Density(2f)) {
            KattyTheme(false) {
                SettingsContent(
                    SettingsPage.TERMINAL, onPage = {}, settings = Settings(), onChange = {}, schemes = emptyList(), fontFamilies = emptyList(),
                    shortcuts = MAC_SHORTCUTS, onShortcuts = {}, agents = emptyMap(), onAbout = {},
                )
            }
        }
        try {
            scene.render(0)
            val inside = androidx.compose.ui.geometry.Offset(1000f, 300f)
            scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Move, inside)
            scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Scroll, inside, scrollDelta = androidx.compose.ui.geometry.Offset(0f, 2f))
            // Jewel draws the thumb some frames after the scroll, whatever the time between them.
            for (frame in 1..4) scene.render(frame * 100_000_000L)
            val image = scene.render(500_000_000)
            java.io.File("build/renders").apply { mkdirs() }.resolve("settings-scrolled.png")
                .writeBytes(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes)
            // The thumb, a gray bar along the right edge of the white page.
            val bitmap = org.jetbrains.skia.Bitmap.makeFromImage(image)
            val thumb = (0 until 600).map { y -> (1620 until 1640).map { x -> bitmap.getColor(x, y) and 0xFFFFFF } }.flatten().filter { it != 0xFFFFFF && it < 0xF0F0F0 }
            assertTrue(thumb.size > 50, "The scrollbar is drawn")
        } finally {
            scene.close()
        }
    }
}

// What the renders of the Agents page list: an agent for each status of its usage.
internal val RENDERED_AGENTS = mapOf(
    Agent.CLAUDE to java.nio.file.Path.of("/opt/homebrew/bin/claude"),
    Agent.COPILOT to java.nio.file.Path.of("/opt/homebrew/bin/copilot"),
    Agent.OPENCODE to java.nio.file.Path.of(System.getProperty("user.home"), ".opencode/bin/opencode"),
    Agent.JUNIE to java.nio.file.Path.of(System.getProperty("user.home"), ".local/bin/junie"),
)

internal val RENDERED_STATUSES = mapOf(
    Agent.CLAUDE to UsageStatus.On,
    Agent.COPILOT to UsageStatus.Failed("the database of Copilot CLI could not be read"),
    Agent.OPENCODE to UsageStatus.Off,
    Agent.JUNIE to UsageStatus.Unsupported,
)
