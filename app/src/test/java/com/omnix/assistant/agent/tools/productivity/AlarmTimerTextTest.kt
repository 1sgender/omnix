package com.omnix.assistant.agent.tools.productivity

import org.junit.Assert.assertEquals
import org.junit.Test

class AlarmTimerTextTest {

    @Test
    fun `alarm time keeps minutes`() {
        assertEquals("6:30", clockText(6, 30))
        assertEquals("7:00", clockText(7, 0))
        assertEquals("7:05", clockText(7, 5))
    }

    @Test
    fun `timer duration uses russian plural forms`() {
        assertEquals("30 секунд", timerDurationText(30))
        assertEquals("1 минуту", timerDurationText(60))
        assertEquals("2 минуты", timerDurationText(120))
        assertEquals("11 минут", timerDurationText(660))
        assertEquals("21 минуту", timerDurationText(1_260))
        assertEquals("1 час 30 минут", timerDurationText(5_400))
        assertEquals("1 минуту 1 секунду", timerDurationText(61))
    }
}
