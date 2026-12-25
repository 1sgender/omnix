package com.omnix.assistant.presentation.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

/** Направление движения экранов совпадает с направлением в приложении. */
class ScreenMoveTest {

    private val home = OmnixDestination.Home.route
    private val chat = OmnixDestination.Chat.route
    private val me = OmnixDestination.Me.route
    private val translator = OmnixDestination.Translator.route
    private val reminders = OmnixDestination.Reminders.route

    @Test
    fun `tabs move towards the pressed one`() {
        assertEquals(ScreenMove.TAB_NEXT, screenMove(home, chat, pop = false))
        assertEquals(ScreenMove.TAB_NEXT, screenMove(home, me, pop = false))
        assertEquals(ScreenMove.TAB_PREVIOUS, screenMove(me, chat, pop = false))
        assertEquals(ScreenMove.TAB_PREVIOUS, screenMove(me, home, pop = false))
    }

    @Test
    fun `back from a tab to home moves as tabs do`() {
        assertEquals(ScreenMove.TAB_PREVIOUS, screenMove(me, home, pop = true))
    }

    @Test
    fun `a deeper screen comes from the right and leaves to the right`() {
        assertEquals(ScreenMove.PUSH, screenMove(me, reminders, pop = false))
        assertEquals(ScreenMove.POP, screenMove(reminders, me, pop = true))
    }

    @Test
    fun `the translator rises over the app and goes down`() {
        assertEquals(ScreenMove.COVER, screenMove(home, translator, pop = false))
        assertEquals(ScreenMove.UNCOVER, screenMove(translator, home, pop = true))
    }

    @Test
    fun `the first screen has nowhere to come from and still resolves`() {
        assertEquals(ScreenMove.TAB_NEXT, screenMove(null, home, pop = false))
    }
}
