package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.fast.AlarmVoiceCommand.Command.Alarm
import com.omnix.assistant.agent.fast.AlarmVoiceCommand.Command.CancelAlarm
import com.omnix.assistant.agent.fast.AlarmVoiceCommand.Command.Timer
import com.omnix.assistant.agent.model.ToolCall
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmVoiceCommandTest {

    @Test
    fun `russian alarm phrases keep hour and minutes`() {
        assertEquals(Alarm(6, 30), AlarmVoiceCommand.parse("разбуди меня в 6:30"))
        assertEquals(Alarm(6, 30), AlarmVoiceCommand.parse("Разбуди в 6.30"))
        assertEquals(Alarm(7, 0), AlarmVoiceCommand.parse("поставь будильник на 7 утра"))
        assertEquals(Alarm(19, 0), AlarmVoiceCommand.parse("будильник на 7 вечера"))
        assertEquals(Alarm(7, 15), AlarmVoiceCommand.parse("разбуди меня завтра в 7 часов 15 минут"))
        assertEquals(Alarm(0, 0), AlarmVoiceCommand.parse("будильник на 12 ночи"))
    }

    @Test
    fun `english and turkmen alarm phrases`() {
        assertEquals(Alarm(6, 30), AlarmVoiceCommand.parse("wake me up at 6:30"))
        assertEquals(Alarm(19, 0), AlarmVoiceCommand.parse("set an alarm for 7 pm"))
        assertEquals(Alarm(7, 0), AlarmVoiceCommand.parse("meni sagat 7-de oýar"))
        assertEquals(Alarm(6, 30), AlarmVoiceCommand.parse("oýar meni sagat 6:30"))
    }

    @Test
    fun `timer keeps seconds instead of turning them into minutes`() {
        assertEquals(Timer(30), AlarmVoiceCommand.parse("таймер на 30 секунд"))
        assertEquals(Timer(300), AlarmVoiceCommand.parse("поставь таймер на 5 минут"))
        assertEquals(Timer(5_400), AlarmVoiceCommand.parse("таймер на 1 час 30 минут"))
        assertEquals(Timer(60), AlarmVoiceCommand.parse("таймер на минуту"))
        assertEquals(Timer(1_800), AlarmVoiceCommand.parse("таймер на полчаса"))
        assertEquals(Timer(120), AlarmVoiceCommand.parse("засеки 2 минуты"))
        assertEquals(Timer(600), AlarmVoiceCommand.parse("set a timer for 10 minutes"))
        assertEquals(Timer(300), AlarmVoiceCommand.parse("5 minutlyk taýmer goý"))
    }

    /** 23.12: на «Отмени будильник на 7:05» OMNIX предлагал ввести на экране слово «Отмена». */
    @Test
    fun `an alarm can be switched off`() {
        assertEquals(CancelAlarm(7, 5), AlarmVoiceCommand.parse("Отмени будильник на 7:05"))
        assertEquals(CancelAlarm(7, 0), AlarmVoiceCommand.parse("будильник на 7 отмени"))
        assertEquals(CancelAlarm(19, 0), AlarmVoiceCommand.parse("убери будильник в 7 вечера."))
        assertEquals(CancelAlarm(null, 0), AlarmVoiceCommand.parse("Омни, выключи будильник"))
        assertEquals(CancelAlarm(6, 30), AlarmVoiceCommand.parse("turn off my alarm for 6:30 am"))
        assertEquals(CancelAlarm(7, 0), AlarmVoiceCommand.parse("sagat 7-däki budilnigi öçür"))
        assertEquals(AlarmVoiceCommand.Command.CancelTimer, AlarmVoiceCommand.parse("отмени таймер"))
        assertNull(AlarmVoiceCommand.parse("выключи все будильники"))
        assertNull(AlarmVoiceCommand.parse("выключи будильник и свет на кухне"))
        assertNull(AlarmVoiceCommand.parse("не выключай будильник"))
    }

    @Test
    fun `questions and invalid times are not commands`() {
        assertNull(AlarmVoiceCommand.parse("какой будильник на завтра"))
        assertNull(AlarmVoiceCommand.parse("будильник на 7?"))
        assertNull(AlarmVoiceCommand.parse("будильник в 7 не прозвенел"))
        assertNull(AlarmVoiceCommand.parse("разбуди в 25:00"))
        assertNull(AlarmVoiceCommand.parse("разбуди через 20 минут"))
        assertNull(AlarmVoiceCommand.parse("что такое будильник"))
    }

    @Test
    fun `router sends alarm with minutes and timer with seconds to the clock tool`() {
        val router = FastCommandRouter()

        val alarm = alarmCall(router.route("разбуди в 6:30"))
        assertEquals(AlarmVoiceCommand.TOOL_ID, alarm.toolId)
        assertEquals("alarm", alarm.arguments["type"]?.jsonPrimitive?.content)
        assertEquals(6, alarm.arguments["value"]?.jsonPrimitive?.int)
        assertEquals(30, alarm.arguments["minute"]?.jsonPrimitive?.int)

        val timer = alarmCall(router.route("таймер на 30 секунд"))
        assertEquals("timer", timer.arguments["type"]?.jsonPrimitive?.content)
        assertEquals(30, timer.arguments["seconds"]?.jsonPrimitive?.int)
        assertEquals(1, timer.arguments["value"]?.jsonPrimitive?.int)
    }

    private fun alarmCall(result: FastRouteResult): ToolCall {
        assertTrue(result is FastRouteResult.HandledLocally)
        return (result as FastRouteResult.HandledLocally).toolCall!!
    }
}
