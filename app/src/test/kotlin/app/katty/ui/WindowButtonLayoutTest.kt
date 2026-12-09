package app.katty.ui

import app.katty.ui.WindowButton.CLOSE
import app.katty.ui.WindowButton.MAXIMIZE
import app.katty.ui.WindowButton.MINIMIZE
import kotlin.test.Test
import kotlin.test.assertEquals

class WindowButtonLayoutTest {
    @Test
    fun theDefaultOfGnomeIsOnlyTheCloseButtonOnTheRight() {
        assertEquals(WindowButtonLayout(emptyList(), listOf(CLOSE)), parseButtonLayout("'appmenu:close'"))
    }

    @Test
    fun theButtonsAreOnTheSideTheyAreWrittenOnInTheirOrder() {
        assertEquals(WindowButtonLayout(emptyList(), listOf(MINIMIZE, MAXIMIZE, CLOSE)), parseButtonLayout(":minimize,maximize,close"))
        assertEquals(WindowButtonLayout(listOf(CLOSE, MINIMIZE, MAXIMIZE), emptyList()), parseButtonLayout("close,minimize,maximize:"))
        assertEquals(WindowButtonLayout(listOf(CLOSE), listOf(MAXIMIZE)), parseButtonLayout("close:maximize"))
    }

    @Test
    fun whatIsNoButtonOfTheWindowIsIgnored() {
        assertEquals(WindowButtonLayout(emptyList(), listOf(CLOSE)), parseButtonLayout("icon,appmenu:close"))
        assertEquals(WindowButtonLayout(emptyList(), listOf(MINIMIZE, CLOSE)), parseButtonLayout(" 'menu: minimize , spacer, unknown,close '\n"))
        assertEquals(WindowButtonLayout(emptyList(), listOf(CLOSE)), parseButtonLayout(":close,close"))
    }

    @Test
    fun theThreeButtonsAreAlwaysThereOnTheSideOfTheCloseButton() {
        val right = WindowButtonLayout(emptyList(), listOf(MINIMIZE, MAXIMIZE, CLOSE))
        assertEquals(right, parseButtonLayout("'appmenu:close'").withAllButtons())
        assertEquals(right, parseButtonLayout("':maximize,close'").withAllButtons())
        assertEquals(right, parseButtonLayout("''").withAllButtons())
        assertEquals(right, parseButtonLayout("appmenu").withAllButtons())
        assertEquals(WindowButtonLayout(listOf(CLOSE, MINIMIZE, MAXIMIZE), emptyList()), parseButtonLayout("'close:'").withAllButtons())
        assertEquals(WindowButtonLayout(listOf(CLOSE, MAXIMIZE, MINIMIZE), emptyList()), parseButtonLayout("close,maximize,minimize:").withAllButtons())
        assertEquals(WindowButtonLayout(listOf(MINIMIZE), listOf(MAXIMIZE, CLOSE)), parseButtonLayout("minimize:close").withAllButtons())
    }

    @Test
    fun anEmptyLayoutHasNoButtonAndOneWithNoColonIsTheLeftSide() {
        assertEquals(WindowButtonLayout(emptyList(), emptyList()), parseButtonLayout("''"))
        assertEquals(WindowButtonLayout(listOf(CLOSE), emptyList()), parseButtonLayout("close"))
    }
}
