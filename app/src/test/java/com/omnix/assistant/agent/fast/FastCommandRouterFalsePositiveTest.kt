package com.omnix.assistant.agent.fast

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Обычные фразы и вопросы, которые быстрый роутер раньше принимал за команды
 * телефону (13.12: заметка владельца о себе ответила «Команда play/pause
 * отправлена медиаплееру»). Все они должны уйти к ИИ.
 */
class FastCommandRouterFalsePositiveTest {

    private val router = FastCommandRouter()

    private fun toolOf(text: String): String? =
        (router.route(text) as? FastRouteResult.HandledLocally)?.toolCall?.toolId

    @Test
    fun `everyday phrases are not phone commands`() {
        listOf(
            "мне нравится этот дисплей",
            "какой звук издаёт кот",
            "это было громкое дело",
            "в лесу стояла тишина",
            "мне дали прибавку к зарплате",
            "почему темнеет в 5 вечера",
            "как сделать фото ярче",
            "зарядка утром полезна",
            "батарея отопления холодная",
            "сколько стоит аккумулятор для машины",
            "что такое bluetooth",
            "как сделать скриншот на айфоне",
            "что написано в библии про терпение",
            "языковая модель это что",
            "характеристики iphone 17",
            "что нового в android 16",
            "купил новый фонарик",
            "открой карточку товара",
            "забудь об этом"
        ).forEach { phrase -> assertEquals(phrase, null, toolOf(phrase)) }
    }

    @Test
    fun `a long multi-line message goes to the AI`() {
        val note = "Обо мне:\n* Не задавать повторно вопросы.\n* В тренировках учитывать нагрузку и дисплей часов."
        assertEquals(FastRouteResult.ForwardToLlm, router.route(note))
    }

    @Test
    fun `real commands still work`() {
        mapOf(
            "сделай громче" to "device.volume",
            "сделай тише" to "device.volume",
            "выключи звук" to "device.volume",
            "убавь громкость" to "device.volume",
            "сделай экран ярче" to "device.brightness",
            "сделай темнее" to "device.brightness",
            "сколько заряда батареи" to "system.battery",
            "заряд" to "system.battery",
            "какая модель у телефона" to "system.device_info",
            "что тут написано" to "accessibility.screen_reader",
            "включи фонарик" to "device.flashlight",
            "открой карты" to "device.open_app",
            "открой тг" to "device.open_app",
            "что нового" to "productivity.ear_briefing",
            "забудь мой адрес" to "memory.forget"
        ).forEach { (phrase, tool) -> assertEquals(phrase, tool, toolOf(phrase)) }
    }
}
