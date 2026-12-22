package app.katty

import androidx.compose.runtime.collectAsState
import app.katty.core.UpdateState
import app.katty.core.UpdateUnavailable
import app.katty.update.UpdateControls
import app.katty.update.canCheck
import app.katty.update.updateStatus
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import org.jetbrains.jewel.ui.component.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.DialogModalityType
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import app.katty.ui.Katty
import app.katty.ui.UiScale
import org.slf4j.LoggerFactory
import java.awt.Desktop
import java.awt.EventQueue
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

private val logger = LoggerFactory.getLogger("app.katty.AboutWindow")

/** Where the credits of the About window link to. */
internal const val KODEIN_KODERS_URL = "https://kodein-koders.com"

/** What the About window says of the version: the project's, and the commit it was built from (see `buildConfig` in `app/build.gradle.kts`). */
internal fun versionText(version: String = BuildConfig.VERSION, commit: String = BuildConfig.GIT_COMMIT): String =
    if (commit.isEmpty() || commit == "unknown") "Version $version" else "Version $version ($commit)"

/**
 * What the About window says of the branch it was built on (see `buildConfig` in `app/build.gradle.kts`): `Branch feature/x`, and `null` for main,
 * which is what is distributed, and for a build of no branch, which is not shown.
 */
internal fun branchText(branch: String = BuildConfig.GIT_BRANCH): String? =
    if (branch.isEmpty() || branch == "main") null else "Branch $branch"

/**
 * What the About window says of when the commit it was built from was made (see `buildConfig` in `app/build.gradle.kts`), in the user's time zone,
 * written the same in every language (`Committed: 2026-11-03 19:43`); `null` when the date cannot be read, and it is not shown.
 */
internal fun commitDateText(date: String = BuildConfig.GIT_COMMIT_DATE, zone: ZoneId = ZoneId.systemDefault()): String? = try {
    "Committed: " + COMMIT_DATE_FORMAT.format(OffsetDateTime.parse(date).atZoneSameInstant(zone))
} catch (e: DateTimeParseException) {
    null
}

private val COMMIT_DATE_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")

/**
 * Makes the About item of the application menu of macOS call [onAbout], so that it shows [AboutWindow] and not the system's panel, which for a
 * Java program says Java. Nothing is done elsewhere, and a failure leaves the system's panel.
 */
internal fun takeAboutItem(onAbout: () -> Unit) {
    if (!System.getProperty("os.name").startsWith("Mac")) return
    try {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_ABOUT)) {
            Desktop.getDesktop().setAboutHandler { onAbout() }
        }
    } catch (e: Throwable) {
        logger.warn("Could not take the About item of the application menu", e)
    }
}

/**
 * Makes the Settings item of the application menu of macOS (⌘, there) call [onSettings], which opens the settings window. Nothing is done elsewhere,
 * and a failure leaves the item disabled, as it was.
 */
internal fun takeSettingsItem(onSettings: () -> Unit) {
    if (!System.getProperty("os.name").startsWith("Mac")) return
    try {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_PREFERENCES)) {
            Desktop.getDesktop().setPreferencesHandler { EventQueue.invokeLater(onSettings) }
        }
    } catch (e: Throwable) {
        logger.warn("Could not take the Settings item of the application menu", e)
    }
}

/**
 * Makes the Quit item of the application menu of macOS, ⌘Q, the Dock's Quit and logging out go through [onQuitRequest] before the process ends,
 * which otherwise exits at once, without writing what the application keeps or asking anything. [onQuitRequest] runs on the thread that draws, as
 * a click on the window's close button does, and calls `answer` once, later if it asks the user: `true` lets the process end (after it has done
 * what quitting does), `false` cancels the quit. A cancelled logout stops: it is what asking is for, as Terminal.app does with what runs in it.
 * Nothing is done elsewhere.
 */
internal fun takeQuitItem(onQuitRequest: (answer: (Boolean) -> Unit) -> Unit) {
    if (!System.getProperty("os.name").startsWith("Mac")) return
    try {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
            Desktop.getDesktop().setQuitHandler { _, response ->
                EventQueue.invokeLater {
                    try {
                        onQuitRequest { quit -> if (quit) response.performQuit() else response.cancelQuit() }
                    } catch (e: Throwable) {
                        logger.warn("Asking whether to quit failed: quitting", e)
                        response.performQuit()
                    }
                }
            }
        }
    } catch (e: Throwable) {
        logger.warn("Could not take the Quit item of the application menu", e)
    }
}

/**
 * The About window: the logo, the name, the version and the commit, and who made it, with a link. A dialog that is modal for the whole
 * application: no other window of KaTTY takes a click or a key while it is open. It is closed with its button, Escape or ⌘W, and keeps nothing.
 *
 * It is not a `DecoratedWindow` of Jewel, which is a frame, and a frame cannot be modal: its title bar is the system's. On macOS that bar is
 * transparent, with the content under it, as macOS's own About panels are, in the appearance of the application's theme.
 */
// The modality of a dialog is experimental in Compose.
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun AboutWindow(uiScale: Float, onClose: () -> Unit, updates: UpdateControls = UpdateControls.NONE) {
    val content = aboutContentSize(uiScale)
    val size = DpSize(content.width, content.height + TITLE_BAR_HEIGHT)
    val state = rememberDialogState(position = WindowPosition(Alignment.Center), size = size)
    // The text of the application made bigger or smaller while the window is open.
    LaunchedEffect(size) { state.size = size }
    val dark = Katty.colors.dark
    DialogWindow(
        onCloseRequest = onClose,
        state = state,
        title = "About $APP_NAME",
        icon = remember { AppIcon.painter() },
        resizable = false,
        modalityType = DialogModalityType.ApplicationModal,
        onPreviewKeyEvent = { event ->
            val close = event.type == KeyEventType.KeyDown &&
                (event.key == Key.Escape || event.isCommandPressed() && !event.isShiftPressed && !event.isAltPressed && event.key == Key.W)
            if (close) onClose()
            close
        },
    ) {
        if (MAC) {
            // The JetBrains Runtime reads these properties of the root pane when they change, so they apply to the dialog that is already shown.
            LaunchedEffect(dark) {
                window.rootPane.putClientProperty("apple.awt.fullWindowContent", true)
                window.rootPane.putClientProperty("apple.awt.transparentTitleBar", true)
                window.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
                window.rootPane.putClientProperty("apple.awt.windowAppearance", if (dark) "NSAppearanceNameDarkAqua" else "NSAppearanceNameAqua")
            }
        }
        UiScale(uiScale) {
            AboutContent(updates = updates)
        }
    }
}

private val MAC = System.getProperty("os.name").startsWith("Mac")

/**
 * The size of what the About window shows under its title bar, which grows with the text of the application ([uiScale]): at a fixed size the
 * lines wrap, and the last ones are cut.
 */
internal fun aboutContentSize(uiScale: Float): DpSize = DpSize(360.dp * uiScale, 412.dp * uiScale)

/** What [APP_NAME] stands for. */
internal const val APP_NAME_MEANING = "Kodein agentic TeleTYpe"

// The height of a title bar of the system, at most: it does not follow the text of the application, and the content is centered in what is left.
private val TITLE_BAR_HEIGHT = 40.dp

/**
 * What the About window shows, apart from the window; [branch] is the one it was built on. Where the updates are is said under the version,
 * with a link that looks for one, except for an application that does not update itself (one that runs from Gradle).
 */
@Composable
internal fun AboutContent(modifier: Modifier = Modifier, branch: String = BuildConfig.GIT_BRANCH, updates: UpdateControls = UpdateControls.NONE) {
    val colors = Katty.colors
    val logo = remember { AppIcon.painter() }
    Column(
        modifier.fillMaxSize().background(colors.panel).padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (logo != null) Image(logo, contentDescription = "$APP_NAME logo", modifier = Modifier.size(120.dp))
        Spacer(Modifier.height(12.dp))
        Text(APP_NAME, color = colors.text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        // What the name stands for: its capitals are its letters.
        Text(APP_NAME_MEANING, color = colors.text, fontSize = 14.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(versionText(), color = colors.muted, fontSize = 13.sp, textAlign = TextAlign.Center)
        branchText(branch)?.let { text ->
            Spacer(Modifier.height(2.dp))
            // A branch can have a name of any length: it does not push what follows out of the window.
            Text(text, color = colors.muted, fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        commitDateText()?.let { committed ->
            Spacer(Modifier.height(2.dp))
            Text(committed, color = colors.muted, fontSize = 13.sp, textAlign = TextAlign.Center)
        }
        val update = updates.state.collectAsState().value
        if ((update as? UpdateState.Unavailable)?.reason != UpdateUnavailable.NOT_PACKAGED) {
            Spacer(Modifier.height(10.dp))
            val action = remember(update) { updates.policy().action }
            Text(updateStatus(update, action), color = colors.muted, fontSize = 12.sp, textAlign = TextAlign.Center)
            if (canCheck(update)) {
                Text(
                    buildAnnotatedString {
                        withLink(LinkAnnotation.Clickable("check", TextLinkStyles(SpanStyle(color = colors.accent, textDecoration = TextDecoration.Underline))) { updates.onCheck() }) {
                            append("Check for updates")
                        }
                    },
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            buildAnnotatedString {
                append("Made with love by ")
                withLink(
                    LinkAnnotation.Url(
                        KODEIN_KODERS_URL,
                        TextLinkStyles(SpanStyle(color = colors.accent, textDecoration = TextDecoration.Underline)),
                    ),
                ) { append("Kodein Koders") }
            },
            color = colors.text,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
        )
    }
}
