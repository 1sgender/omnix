package com.omnix.assistant.agent.automation

import com.omnix.assistant.agent.automation.ScenarioVoiceCommand.Command
import com.omnix.assistant.agent.automation.ScenarioVoiceCommand.parse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenarioVoiceCommandTest {

    @Test
    fun `asking what there is shows the list`() {
        listOf(
            "Какие у меня сценарии?", "покажи мои сценарии", "сценарии", "какие протоколы включены", "открой сценарии",
            "what routines do I have", "show my automations",
            "ssenariýalary görkez", "hangi rutinler var", "qanday ssenariylar bor", "қандай сценарийлер бар"
        ).forEach { assertEquals(it, Command.ShowAll, parse(it)) }
    }

    @Test
    fun `a scenario is switched by what it is about`() {
        assertEquals(Command.TurnOff("про музыку", all = false), parse("Омни, выключи сценарий про музыку"))
        assertEquals(Command.TurnOff("утренний", all = false), parse("отключи мой утренний сценарий"))
        assertEquals(Command.TurnOn("когда подключу наушники"), parse("включи сценарий «когда подключу наушники»"))
        assertEquals(Command.TurnOn("morning"), parse("turn on my morning routine"))
        assertEquals(Command.TurnOff("aýdym", all = false), parse("aýdym ssenariýasyny öçür"))
        assertEquals(Command.TurnOn("sabah"), parse("sabah rutinini aç"))
        assertEquals(Command.TurnOff("musiqa", all = false), parse("musiqa ssenariysini oʻchir"))
        assertEquals(Command.TurnOn("музыка"), parse("музыка сценарийін қос"))
    }

    @Test
    fun `everything can be switched off at once`() {
        assertEquals(Command.TurnOff("", all = true), parse("выключи все сценарии"))
        assertEquals(Command.TurnOff("", all = true), parse("turn off all my routines"))
        assertEquals("не уточнил — не значит все", Command.TurnOff("", all = false), parse("выключи сценарий"))
    }

    @Test
    fun `deleting names the scenario`() {
        assertEquals(Command.Delete("про хлеб"), parse("удали протокол про хлеб"))
        assertEquals(Command.Delete("sabah"), parse("sabah rutinini sil"))
    }

    @Test
    fun `other talk about scenarios is left to the model`() {
        listOf(
            "включи сценарий любви", "включи песню сценарий", "напиши сценарий для видео", "какие бывают протоколы связи",
            "сценарий фильма дюна", "создай сценарий: когда подключу наушники, включи музыку", "включи музыку"
        ).forEach { assertNull(it, parse(it)) }
    }

    @Test
    fun `a scenario is recognised by its text and by its name`() {
        val item = Scenarios.Item("default_morning", "Утреннее расписание 07:00", "Каждый день в 07:00 — рассказать про мой день", true)
        assertTrue(item.isAbout("утренний"))
        assertTrue(item.isAbout("на 07:00"))
        assertFalse(item.isAbout("про музыку"))
        assertEquals("про музыку", ScenarioVoiceCommand.withoutNoun("сценарий про музыку"))
    }
}
