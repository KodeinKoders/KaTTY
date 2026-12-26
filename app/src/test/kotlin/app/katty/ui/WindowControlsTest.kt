package app.katty.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.katty.ui.WindowButton.CLOSE
import app.katty.ui.WindowButton.MAXIMIZE
import app.katty.ui.WindowButton.MINIMIZE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class WindowControlsTest {
    private val all = listOf(MINIMIZE, MAXIMIZE, CLOSE)

    @Test
    fun eachButtonDoesWhatItSays() = runComposeUiTest {
        val clicked = ArrayList<String>()
        setContent {
            WindowControls(all, Color.Black, active = true, maximized = false, resizable = true, { clicked += "minimize" }, { clicked += "maximize" }, { clicked += "close" })
        }

        onNodeWithContentDescription("Minimize").performClick()
        onNodeWithContentDescription("Maximize").performClick()
        onNodeWithContentDescription("Close").performClick()

        assertEquals(listOf("minimize", "maximize", "close"), clicked)
    }

    @Test
    fun aMaximizedWindowHasTheRestoreButtonAndOneThatCannotBeResizedHasNeither() = runComposeUiTest {
        var maximized = true
        var resizable = true
        val restored = ArrayList<Boolean>()
        setContent { WindowControls(all, Color.Black, true, maximized, resizable, {}, { restored += true }, {}) }

        onNodeWithContentDescription("Restore").performClick()
        assertEquals(1, restored.size)
        onNodeWithContentDescription("Maximize").assertDoesNotExist()

        maximized = false
        resizable = false
        setContent { WindowControls(all, Color.Black, true, maximized, resizable, {}, {}, {}) }
        onNodeWithContentDescription("Maximize").assertDoesNotExist()
        onNodeWithContentDescription("Restore").assertDoesNotExist()
        onNodeWithContentDescription("Close").assertExists()
    }

    @Test
    fun theButtonsAreRoundPastillesOfTheTextColorWithTheirGlyph() {
        for (dark in listOf(false, true)) {
            for ((name, active, maximized) in listOf(Triple("active", true, false), Triple("inactive", false, false), Triple("maximized", true, true))) {
                val text = if (dark) Color.White else Color(0xFF2E3436)
                val background = if (dark) Color(0xFF2B2B2B) else Color(0xFFEBEBEB)
                val rendered = render("window-controls-$name-${if (dark) "dark" else "light"}", 240, 80, dark) {
                    Box(Modifier.size(120.dp, 40.dp).background(background), contentAlignment = Alignment.CenterEnd) {
                        WindowControls(all, text, active, maximized, resizable = true, {}, {}, {}, Modifier.windowControlsEdge(start = false))
                    }
                }
                // The middle of the close button (the last, 4 dp from the edge, 34 dp wide), at a density of 2: its glyph is the text's color.
                val center = (120 - 4 - 17) * 2
                val glyph = rendered.pixel(center, 40)
                val pastille = rendered.pixel(center - 20, 40)
                val edge = rendered.pixel(center - 30, 40)
                assertTrue(glyph != pastille, "$name, dark $dark: the glyph is drawn over the pastille")
                assertTrue(pastille != edge, "$name, dark $dark: the pastille is not the background")
                assertEquals(background.toRgb(), edge, "$name, dark $dark: outside the pastille is the title bar")
            }
        }
    }

    private fun Color.toRgb(): Int = (((red * 255).toInt() shl 16) or ((green * 255).toInt() shl 8) or (blue * 255).toInt())
}
