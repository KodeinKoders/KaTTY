package app.katty.ui

import androidx.compose.ui.focus.FocusRequester

/**
 * Gives the focus to what this requester is attached to, and does nothing when it is attached to nothing: the field is not drawn yet, or not any
 * more (Compose throws then).
 */
internal fun FocusRequester.requestFocusIfAttached() {
    try {
        requestFocus()
    } catch (_: IllegalStateException) {
        // Attached to nothing.
    }
}
