package com.omnix.assistant.agent.tools.productivity

import com.omnix.assistant.agent.automation.model.AutomationReadback
import com.omnix.assistant.agent.automation.model.AutomationTriggerType
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CreateAutomationToolTest {

    @Test
    fun `headphones disconnected is not mistaken for connected`() {
        assertEquals(
            AutomationTriggerType.HEADPHONES_DISCONNECTED,
            CreateAutomationTool.parseTrigger("HEADPHONES_DISCONNECTED")
        )
        assertEquals(
            AutomationTriggerType.HEADPHONES_DISCONNECTED,
            CreateAutomationTool.parseTrigger("отключение наушников")
        )
        assertEquals(
            AutomationTriggerType.HEADPHONES_CONNECTED,
            CreateAutomationTool.parseTrigger("HEADPHONES_CONNECTED")
        )
    }

    @Test
    fun `other triggers keep their mapping`() {
        assertEquals(AutomationTriggerType.TIME_SCHEDULE, CreateAutomationTool.parseTrigger("TIME_SCHEDULE"))
        assertEquals(AutomationTriggerType.BATTERY_LOW, CreateAutomationTool.parseTrigger("battery_low"))
        assertEquals(AutomationTriggerType.WIFI_CONNECTED, CreateAutomationTool.parseTrigger("WIFI_CONNECTED"))
    }

    @Test
    fun `unknown events are rejected instead of becoming headphones`() {
        assertNull(CreateAutomationTool.parseTrigger(""))
        assertNull(CreateAutomationTool.parseTrigger("WIFI_DISCONNECTED"))
        assertNull(CreateAutomationTool.parseTrigger("POWER_CONNECTED"))
        assertNull(CreateAutomationTool.parseTrigger("CHARGING"))
        assertNull(CreateAutomationTool.parseTrigger("VOICE_MACRO"))
        assertEquals(AutomationTriggerType.WIFI_CONNECTED, CreateAutomationTool.parseTrigger("подключение к вайфаю"))
        assertEquals(AutomationTriggerType.BATTERY_LOW, CreateAutomationTool.parseTrigger("низкий заряд"))
    }

    @Test
    fun `schedule time is normalised to two digit hours and minutes`() {
        assertEquals("07:00", CreateAutomationTool.normalizeTime("7:00"))
        assertEquals("07:00", CreateAutomationTool.normalizeTime("7.00"))
        assertEquals("07:00", CreateAutomationTool.normalizeTime("7"))
        assertEquals("07:30", CreateAutomationTool.normalizeTime(" 07 30 "))
        assertEquals("23:59", CreateAutomationTool.normalizeTime("23:59"))
    }

    @Test
    fun `unclear schedule time is rejected`() {
        assertNull(CreateAutomationTool.normalizeTime("abc"))
        assertNull(CreateAutomationTool.normalizeTime(""))
        assertNull(CreateAutomationTool.normalizeTime("24:00"))
        assertNull(CreateAutomationTool.normalizeTime("7:60"))
        assertNull(CreateAutomationTool.normalizeTime("7:"))
    }

    @Test
    fun `say action names from the AI all mean voice say`() {
        assertTrue(CreateAutomationTool.isSayAction("voice.say"))
        assertTrue(CreateAutomationTool.isSayAction("TTS.speak"))
        assertTrue(CreateAutomationTool.isSayAction("say"))
        assertFalse(CreateAutomationTool.isSayAction("media.control"))
        assertFalse(CreateAutomationTool.isSayAction(""))
    }

    @Test
    fun `actions impossible in a protocol are refused with a reason`() {
        val none = JsonObject(emptyMap())
        assertTrue(CreateAutomationTool.problemWith("device.wifi", none, emptyList())!!.contains("Wi-Fi"))
        assertTrue(CreateAutomationTool.problemWith("accessibility.ui_click", none, listOf("action")) != null)
        assertTrue(CreateAutomationTool.problemWith("accessibility.screen_steps", none, listOf("steps")) != null)
        assertTrue(CreateAutomationTool.problemWith("memory.forget", none, listOf("target")) != null)
        assertTrue(CreateAutomationTool.problemWith("made.up_tool", none, null)!!.startsWith("Такого действия"))
    }

    @Test
    fun `missing required parameter is named in plain words`() {
        val problem = CreateAutomationTool.problemWith("device.open_app", JsonObject(emptyMap()), listOf("app_name"))
        assertTrue(problem!!.contains("какое приложение открыть"))
        assertNull(
            CreateAutomationTool.problemWith(
                "device.open_app",
                buildJsonObject { put("app_name", "telegram") },
                listOf("app_name")
            )
        )
    }

    @Test
    fun `obvious parameters are completed instead of refused`() {
        val volume = CreateAutomationTool.completeParams("device.volume", buildJsonObject { put("percent", 40) })
        assertEquals(JsonPrimitive("set"), volume["action"])
        val music = CreateAutomationTool.completeParams("media.control", JsonObject(emptyMap()))
        assertEquals(JsonPrimitive("play"), music["action"])
        val torch = CreateAutomationTool.completeParams("device.flashlight", JsonObject(emptyMap()))
        assertEquals(JsonPrimitive(true), torch["enabled"])
    }

    @Test
    fun `protocol is read back in plain words`() {
        assertEquals(
            "когда подключатся наушники — скажу «Сэр, салам»",
            AutomationReadback.sentence(
                AutomationTriggerType.HEADPHONES_CONNECTED,
                "",
                "voice.say",
                buildJsonObject { put("text", "Сэр, салам") }
            )
        )
        assertEquals(
            "каждый день в 07:30 — расскажу погоду",
            AutomationReadback.sentence(AutomationTriggerType.TIME_SCHEDULE, "07:30", "intelligence.weather", JsonObject(emptyMap()))
        )
    }

    @Test
    fun `old default announcement is recognised and no longer drowns the result`() {
        assertTrue(AutomationReadback.isGenericAnnouncement("Автоматизация 'Режим Wi-Fi' успешно сработала."))
        assertTrue(AutomationReadback.isGenericAnnouncement("Автоматизация 'Погода' выполнена."))
        assertFalse(AutomationReadback.isGenericAnnouncement("Сэр, салам"))
    }
}
