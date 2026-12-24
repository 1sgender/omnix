package com.omnix.assistant.agent.fast

import kotlinx.serialization.json.jsonPrimitive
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

    /** Владелец, 23.12: память не удаляется ни сама, ни по просьбе. «Unutma» — вообще «не забудь». */
    @Test
    fun `no phrase deletes memory`() {
        listOf(
            "забудь, где я живу", "forget my name", "unut meniň adymy", "ýatdan çykar meniň adymy",
            "удали мой адрес из памяти", "сотри всю память", "delete my address from your memory",
            // 23.12, Alcatel: ИИ ответил «я удаляю все данные», хотя память осталась цела.
            "удали всё, что ты обо мне помнишь", "удали все что ты обо мне знаешь", "очисти память",
            "пожалуйста, сотри все воспоминания обо мне", "удали всё, что запомнил", "очисти свою память"
        ).forEach { phrase ->
            val result = router.route(phrase)
            assertEquals(phrase, FastRouteResult.HandledLocally(immediateVoiceResponse = MEMORY_IS_NOT_DELETED), result)
        }
        listOf(
            "unutma, men çaý halaýaryn", "unutma meniň adym Aman", "don't forget my birthday", "forget it",
            "unut gitsin", "не забудь купить хлеб", "не запоминай мой адрес", "забудь обо мне", "я забыл ключи"
        ).forEach { phrase -> assertEquals(phrase, null, toolOf(phrase)) }
    }

    @Test
    fun `memory of the phone is not the memory of OMNIX`() {
        listOf(
            "очисти память телефона", "удали фото из памяти телефона", "очисти кэш", "удали письмо про меня",
            "удали напоминание про маму"
        ).forEach { phrase ->
            val answer = (router.route(phrase) as? FastRouteResult.HandledLocally)?.immediateVoiceResponse
            assertEquals(phrase, false, answer == MEMORY_IS_NOT_DELETED)
        }
    }

    /** 23.12: «Какая громкость на компьютере?» прибавила громкость телефону. */
    @Test
    fun `phrases about the computer never run on the phone`() {
        listOf(
            "какая громкость на компьютере", "сделай ярче экран на компьютере", "включи блютуз на ноутбуке",
            "сделай что-нибудь со звуком на компьютере"
        ).forEach { phrase -> assertEquals(phrase, null, toolOf(phrase)) }
    }

    @Test
    fun `a question about the volume changes nothing`() {
        fun volume(text: String) = (router.route(text) as FastRouteResult.HandledLocally).toolCall!!
            .let { call -> call.arguments.mapValues { it.value.jsonPrimitive.content } }

        listOf("какая громкость", "какая сейчас громкость на телефоне", "громкость", "сколько громкость", "скажи уровень громкости")
            .forEach { phrase -> assertEquals(phrase, mapOf("action" to "get"), volume(phrase)) }
        listOf("громкость 30", "поставь громкость на 30", "звук 30", "громкость 30%")
            .forEach { phrase -> assertEquals(phrase, mapOf("action" to "set", "percent" to "30"), volume(phrase)) }
        assertEquals(mapOf("action" to "up"), volume("прибавь громкость на 10"))
        assertEquals(mapOf("action" to "down"), volume("сделай тише"))
        // 24.12, Alcatel без ответа ИИ: «громкость ноль» сделала громче.
        listOf("громкость ноль", "громкость на ноль", "сделай громкость до нуля")
            .forEach { phrase -> assertEquals(phrase, mapOf("action" to "set", "percent" to "0"), volume(phrase)) }
        listOf("сделай звук на половину", "громкость наполовину")
            .forEach { phrase -> assertEquals(phrase, mapOf("action" to "set", "percent" to "50"), volume(phrase)) }
        assertEquals(mapOf("action" to "set", "percent" to "10"), volume("громкость на минимум"))
        assertEquals(mapOf("action" to "up"), volume("громкость повыше"))
        assertEquals(mapOf("action" to "down"), volume("громкость пониже"))
        assertEquals(FastRouteResult.ForwardToLlm, router.route("сделай громкость нормальной"))
    }

    @Test
    fun `a long multi-line message goes to the AI`() {
        val note = "Обо мне:\n* Не задавать повторно вопросы.\n* В тренировках учитывать нагрузку и дисплей часов."
        assertEquals(FastRouteResult.ForwardToLlm, router.route(note))
    }

    /** 24.12: «не надо фонарик включать» включало фонарик. */
    @Test
    fun `asking not to do something is not a command`() {
        listOf(
            "не надо фонарик включать", "не включай фонарик", "не нужно громкость прибавлять", "не делай громче",
            "не ставь музыку на паузу", "не открывай телеграм", "не стоит сейчас включать музыку",
            "don't turn on the flashlight", "do not play music"
        ).forEach { phrase -> assertEquals(phrase, null, toolOf(phrase)) }
    }

    @Test
    fun `real commands still work`() {
        mapOf(
            "мне не надо громко сделай тише" to "device.volume",
            "включи режим не беспокоить" to "device.dnd",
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
            "что нового" to "productivity.ear_briefing"
        ).forEach { (phrase, tool) -> assertEquals(phrase, tool, toolOf(phrase)) }
    }
}
