package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStep
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStepsTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ScreenVoiceCommandTest {

    private val router = FastCommandRouter()

    private fun steps(phrase: String): List<ScreenStep>? =
        (router.route(phrase) as? FastRouteResult.HandledLocally)?.toolCall?.let(ScreenStepsTool::stepsOf)

    @Test
    fun `open find and play the first`() {
        val expected = listOf(ScreenStep.Open("youtube", "смешных котов"), ScreenStep.Pick(1))
        listOf(
            "открой ютуб, найди смешных котов и включи первое",
            "открой ютуб найди смешных котов и включи первое видео",
            "найди на ютубе смешных котов и открой самое первое видео"
        ).forEach { assertEquals(it, expected, steps(it)) }
        assertEquals(ScreenStep.Pick(2), steps("открой ютуб и найди смешных котов, включи второе")?.last())
    }

    @Test
    fun `screen gestures by voice`() {
        assertEquals(listOf(ScreenStep.Tap(listOf("войти"))), steps("Нажми на войти."))
        assertEquals(listOf(ScreenStep.Tap(listOf("войти"))), steps("нажми кнопку войти"))
        assertEquals(listOf(ScreenStep.Scroll(down = true)), steps("листай вниз"))
        assertEquals(listOf(ScreenStep.Back), steps("вернись назад"))
        assertEquals(listOf(ScreenStep.Home), steps("выйди на главный экран"))
        assertEquals(listOf(ScreenStep.Recents), steps("покажи недавние приложения"))
        assertEquals(
            listOf(ScreenStep.Type("смешные коты", ScreenStep.SEARCH_LABELS), ScreenStep.Submit),
            steps("введи в поиске смешные коты")
        )
    }

    @Test
    fun `ordinary talk is not a gesture`() {
        listOf("назад в будущее фильм", "вернись ко мне песня", "что такое главный экран", "неделю назад я был в Мары")
            .forEach { assertEquals(it, null, steps(it)) }
        assertNotEquals(listOf(ScreenStep.Back), steps("назад"))
    }
}
