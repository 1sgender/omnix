package com.omnix.assistant.agent.fast

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.omnix.assistant.agent.journal.JournalVoiceCommand
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.MessengerVoiceCommand
import com.omnix.assistant.agent.reminder.ReminderTimeParser
import com.omnix.assistant.agent.tools.productivity.ReminderTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Разбор голосовых команд на настоящем Android.
 *
 * JVM-тесты проверяют те же правила движком java.util.regex, а на телефоне работает
 * ICU: кириллица, `\b`, регистр и `\p{L}` там ведут себя иначе (см. ReminderTimeParser).
 * Здесь эталонные фразы всех функций прогоняются на эмуляторе.
 */
@RunWith(AndroidJUnit4::class)
class VoiceCommandRoutingOnDeviceTest {

    private val router = FastCommandRouter()

    private fun toolOf(text: String): String? =
        (router.route(text) as? FastRouteResult.HandledLocally)?.toolCall?.toolId

    @Test
    fun deviceCommandsRouteToTheirTools() {
        val expected = linkedMapOf(
            "Открой Telegram" to "device.open_app",
            "Открой камеру" to "device.open_app",
            "Сделай громче" to "device.volume",
            "Установи громкость 50 процентов" to "device.volume",
            "Выключи звук" to "device.volume",
            "Включи фонарик" to "device.flashlight",
            "Сделай экран ярче" to "device.brightness",
            "Включи Wi-Fi" to "device.wifi",
            "Выключи блютуз" to "device.bluetooth",
            "Сколько заряда батареи" to "system.battery",
            "Который час" to "system.time",
            "Сделай скриншот" to "device.screenshot",
            "Включи режим не беспокоить" to "device.dnd",
            "Включи музыку" to "media.control",
            "Следующий трек" to "media.control",
            "Проложи маршрут до Амстердама" to "location.navigation",
            "Какая модель у телефона" to "system.device_info",
            "Какая погода" to "intelligence.weather",
            "Позвони маме" to "communication.call",
            "Переведи на английский доброе утро" to "intelligence.translate",
            "Брифинг" to "productivity.ear_briefing",
            "Напомни в 18:00 позвонить маме" to ReminderTool.TOOL_ID,
            "Напомни через 20 минут выключить плиту" to ReminderTool.TOOL_ID,
            "Разбуди меня в 6:30" to AlarmVoiceCommand.TOOL_ID,
            "Таймер на 30 секунд" to AlarmVoiceCommand.TOOL_ID,
            "Забудь про машину" to "memory.forget"
        )
        val wrong = expected.mapNotNull { (phrase, tool) ->
            val actual = toolOf(phrase)
            if (actual == tool) null else "«$phrase» → $actual (ждали $tool)"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun smsAndReminderParsersKeepTheText() {
        assertEquals(SmsCommandParser.SmsIntent("Осману", "привет"), SmsCommandParser.parse("отправь смс Осману привет"))
        assertEquals(SmsCommandParser.SmsIntent("маме", "опоздаю"), SmsCommandParser.parse("отправь смс маме, что опоздаю"))
        val reminder = ReminderTimeParser.parse("напомни в 18:00 позвонить маме", System.currentTimeMillis())
        assertTrue("$reminder", reminder is ReminderTimeParser.Result.Ok)
        assertTrue((reminder as ReminderTimeParser.Result.Ok).text.contains("позвонить маме"))
    }

    @Test
    fun messengerAndJournalPhrasesOnAndroidRegex() {
        assertEquals(
            MessengerVoiceCommand.Command.Read(null, "мама", true),
            MessengerVoiceCommand.parse("что написала мама")
        )
        assertEquals(MessengerApp.WHATSAPP, (MessengerVoiceCommand.parse("что в ватсапе") as? MessengerVoiceCommand.Command.Read)?.app)
        assertEquals(
            MessengerVoiceCommand.Command.Reply("маме скоро буду у Ахмеда", null),
            MessengerVoiceCommand.parse("ответь маме скоро буду у Ахмеда")
        )
        assertNull(MessengerVoiceCommand.parse("ответь мне на вопрос"))
        assertNull(MessengerVoiceCommand.parse("кто написал войну и мир"))
        assertEquals(
            JournalVoiceCommand.Command.Add("встретился с Ахмедом"),
            JournalVoiceCommand.parse("Запиши в дневник: встретился с Ахмедом")
        )
        assertEquals(JournalVoiceCommand.Command.Read(true), JournalVoiceCommand.parse("дневник за вчера"))
    }
}
