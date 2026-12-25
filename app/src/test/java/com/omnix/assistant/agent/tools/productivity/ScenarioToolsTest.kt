package com.omnix.assistant.agent.tools.productivity

import android.content.Context
import com.omnix.assistant.R
import com.omnix.assistant.agent.automation.ScenarioVoiceCommand
import com.omnix.assistant.agent.automation.Scenarios
import com.omnix.assistant.agent.policy.ActionCategory
import com.omnix.assistant.agent.policy.ActionPolicyEngine
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenarioToolsTest {

    private val context = mockk<Context> {
        fun text(id: Int, prefix: String) = every { getString(id, any()) } answers { prefix + (args[1] as Array<*>).first() }
        every { getString(R.string.omnix_voice_automations_empty) } returns "Сценариев пока нет."
        every { getString(R.string.omnix_scenario_all_off) } returns "Выключил все сценарии"
        text(R.string.omnix_scenario_list_on, "Включены: ")
        text(R.string.omnix_scenario_list_off, "Выключены: ")
        text(R.string.omnix_scenario_on, "Включил сценарий: ")
        text(R.string.omnix_scenario_off, "Выключил сценарий: ")
        text(R.string.omnix_scenario_deleted, "Удалил сценарий: ")
        text(R.string.omnix_scenario_which, "Какой сценарий? ")
        text(R.string.omnix_scenario_not_found, "Такого сценария нет. Есть: ")
    }
    private val scenarios = mockk<Scenarios>(relaxed = true)
    private val tool = ScenariosTool(context, scenarios)
    private val delete = ScenarioDeleteTool(context, scenarios)

    private val pause = Scenarios.Item("pause", "Пауза", "Когда отключу наушники — поставить музыку на паузу", enabled = true)
    private val play = Scenarios.Item("play", "Музыка", "Когда подключу наушники — включить музыку", enabled = false)
    private val morning = Scenarios.Item("morning", "Утреннее расписание", "Каждый день в 07:00 — рассказать про мой день", enabled = true)

    private fun stored(vararg items: Scenarios.Item) = coEvery { scenarios.all() } returns items.toList()

    private suspend fun ask(action: String, about: String = "", all: Boolean = false) = tool.execute(
        buildJsonObject {
            put(ScenarioVoiceCommand.ARG_ACTION, action)
            put(ScenarioVoiceCommand.ARG_ABOUT, about)
            put(ScenarioVoiceCommand.ARG_ALL, all)
        }
    ).summary

    private suspend fun remove(target: String) =
        delete.execute(buildJsonObject { put(ScenarioVoiceCommand.ARG_TARGET, target) }).summary

    @Test
    fun `the list says what is on and what is off`() = runTest {
        stored(pause, play)
        assertEquals("Включены: ${pause.text}. Выключены: ${play.text}", ask(ScenarioVoiceCommand.ACTION_LIST))
        stored()
        assertEquals("Сценариев пока нет", ask(ScenarioVoiceCommand.ACTION_LIST))
    }

    @Test
    fun `of two music scenarios the one that can be switched is meant`() = runTest {
        stored(pause, play, morning)

        assertEquals("Выключил сценарий: ${pause.text}", ask(ScenarioVoiceCommand.ACTION_OFF, "про музыку"))
        assertEquals("Включил сценарий: ${play.text}", ask(ScenarioVoiceCommand.ACTION_ON, "про музыку"))

        coVerify(exactly = 1) { scenarios.setEnabled("pause", false) }
        coVerify(exactly = 1) { scenarios.setEnabled("play", true) }
    }

    @Test
    fun `an unclear request asks instead of guessing`() = runTest {
        stored(pause, play, morning)

        assertTrue(ask(ScenarioVoiceCommand.ACTION_OFF).startsWith("Какой сценарий? ${pause.text}; ${morning.text}"))
        assertTrue(ask(ScenarioVoiceCommand.ACTION_OFF, "про фонарик").startsWith("Такого сценария нет. Есть: "))
        assertTrue(remove("сценарий про музыку").startsWith("Какой сценарий? "))

        coVerify(exactly = 0) { scenarios.setEnabled(any(), any()) }
        coVerify(exactly = 0) { scenarios.delete(any()) }
    }

    @Test
    fun `everything is switched off at once`() = runTest {
        stored(pause, play, morning)

        assertEquals("Выключил все сценарии", ask(ScenarioVoiceCommand.ACTION_OFF, all = true))

        coVerify(exactly = 1) { scenarios.setEnabled("pause", false) }
        coVerify(exactly = 1) { scenarios.setEnabled("morning", false) }
        coVerify(exactly = 0) { scenarios.setEnabled("play", any()) }
    }

    @Test
    fun `deleting removes one scenario and always asks first`() = runTest {
        stored(pause, play, morning)

        assertEquals("Удалил сценарий: ${morning.text}", remove("сценарий утренний"))

        coVerify(exactly = 1) { scenarios.delete("morning") }
        assertEquals(ActionCategory.DELETE, ActionPolicyEngine.categoryOf(delete.toolId))
        assertEquals(ActionCategory.OTHER, ActionPolicyEngine.categoryOf(tool.toolId))
    }
}
