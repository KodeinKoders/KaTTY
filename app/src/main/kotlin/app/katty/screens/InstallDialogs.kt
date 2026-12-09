package app.katty.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.katty.ui.ConfirmDialog
import app.katty.ui.DialogScrim
import app.katty.ui.Katty
import app.katty.ui.uiScaleFactor
import app.katty.update.InstallControls
import app.katty.update.LinuxInstallPlace
import app.katty.update.displayPath
import app.katty.update.installOffer
import org.jetbrains.jewel.ui.component.Text

/**
 * The question that a copy of KaTTY that is not installed asks (Linux): install it, or replace the one that is installed. While it is copied it
 * says so, and a failure says why; once it is installed the dialog goes, and the application quits (asking first, as any quit) to open the
 * installed copy.
 */
@Composable
internal fun InstallDialog(install: InstallControls, onClose: () -> Unit) {
    val places = install.places
    val status by install.status.collectAsState()
    val place = status.place as? LinuxInstallPlace.NotInstalled
    // A failure of an earlier attempt (from the settings) is not this question's.
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(place == null, status.installed) { if (place == null || status.installed) onClose() }
    if (place == null) return
    val failure = status.failure
    when {
        status.working -> ProgressDialog("Installing KaTTY", "Copying KaTTY to ${displayPath(places.app)}…")
        started && failure != null -> MessageDialog("Could not install KaTTY", failure, onClose)
        else -> {
            val offer = installOffer(place, places)
            ConfirmDialog(
                offer.title, offer.message, offer.action,
                onConfirm = { started = true; install.onInstall() },
                onCancel = onClose,
                cancelLabel = "Not now",
                destructive = false,
            )
        }
    }
}

/** A dialog that only says what is being done, with no button: it goes when it is done. */
@Composable
internal fun ProgressDialog(title: String, message: String) {
    val colors = Katty.colors
    DialogScrim(width = 460.dp * uiScaleFactor()) {
        Column(
            Modifier.semantics { contentDescription = title }.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, fontSize = 16.sp, color = colors.text, fontWeight = FontWeight.SemiBold)
            Text(message, color = colors.muted)
        }
    }
}

/** The question before KaTTY is uninstalled (Linux): it quits, then its folder and its menu entry are removed; the data stays. */
@Composable
internal fun UninstallDialog(install: InstallControls, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val data = install.data?.let { " in ${displayPath(it)}" }.orEmpty()
    ConfirmDialog(
        "Uninstall KaTTY?",
        "KaTTY quits, then ${displayPath(install.places.app)} and its entry in the applications menu are removed. " +
            "Your settings, projects and the history of your terminals stay$data.",
        "Uninstall",
        onConfirm = onConfirm,
        onCancel = onCancel,
    )
}
