package app.katty.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class DoubleClickTest {
    @Test
    fun theFirstClickNearTheCornerOfASmallElementIsNoDoubleClick() = runComposeUiTest {
        var doubleClicks = 0
        // As small as a short title (`sh`), so that its middle is within the slop of its corner, where nothing was clicked before.
        setContent { Box(Modifier.size(8.dp).onDoubleClick { doubleClicks++ }.semantics { contentDescription = "title" }) }

        onNodeWithContentDescription("title").performMouseInput { click(Offset(4f, 4f)) }
        waitForIdle()
        assertEquals(0, doubleClicks, "One click")

        onNodeWithContentDescription("title").performMouseInput { click(Offset(4f, 4f)) }
        waitForIdle()
        assertEquals(1, doubleClicks, "Two clicks")
    }
}
