package com.omnix.assistant.agent.tools.productivity

import com.omnix.assistant.agent.automation.model.AutomationTriggerType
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
}
