package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStep
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStepsTool
import com.omnix.assistant.agent.tools.communication.CallsTool
import com.omnix.assistant.agent.tools.device.NotificationsTool
import com.omnix.assistant.agent.tools.device.PhoneScreenTool
import com.omnix.assistant.voice.bargein.BargeInPhrases
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Сколько тишины ждать после сказанного, прежде чем выполнять (решение владельца 25.12).
 *
 * 2,4 с нужны, чтобы не оборвать мысль на паузе. Но «выключи фонарик» — законченная команда:
 * добавить к ней нечего, и ждать незачем. Коротко ждём только там, где команда понята целиком
 * и её легко вернуть назад. Вопрос тоже обычно закончен, но думают над ним дольше: пауза у него своя
 * (26.12). Звонки, сообщения, напоминания и всё со свободным текстом ждут как раньше.
 */
@Singleton
class CommandPace @Inject constructor(private val router: FastCommandRouter) {

    enum class Readiness(val silenceMs: Long) {
        /** Продолжать нечем: «громче», «пауза», «листай вниз», «стоп». */
        COMPLETE(600L),

        /** Похоже на конец, но бывает продолжение: «открой ютуб» … «и найди котиков». */
        LIKELY_COMPLETE(1_000L),

        /** «Какая столица Франции», «привет»: отвечать нужно словами, и ответ готовится уже во время паузы. */
        QUESTION(1_200L),

        /** «Расскажи сказку» … «про дракона»: договаривают чаще, чем вопрос. */
        STORY(1_700L),

        /** Свободный текст или обрыв на полуслове. */
        OPEN(2_400L);

        /** Отвечает ИИ, а не телефон. */
        val isTalk: Boolean get() = this == QUESTION || this == STORY
    }

    fun readiness(text: String): Readiness {
        if (BargeInPhrases.isCancel(text)) return Readiness.COMPLETE
        val phrase = CommandText.normalize(text).lowercase()
        val words = phrase.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || words.last().trimEnd(',') in UNFINISHED) return Readiness.OPEN
        val talk = when (SpokenRequest.kindOf(text)) {
            SpokenRequest.Kind.QUESTION -> Readiness.QUESTION
            SpokenRequest.Kind.STORY -> Readiness.STORY
            null -> Readiness.OPEN
        }
        if (words.size > MAX_WORDS) return talk
        return CompoundCommand.split(phrase) { callFor(it)?.toolId }.maxOf { readinessOf(it, talk) }
    }

    private fun callFor(phrase: String): ToolCall? =
        (router.route(phrase) as? FastRouteResult.HandledLocally)?.toolCall

    /** [talk] — сколько ждать, если это не команда, которую можно выполнить сразу. */
    private fun readinessOf(phrase: String, talk: Readiness): Readiness {
        val call = callFor(phrase) ?: return talk
        fun argument(name: String): String? = call.arguments[name]?.jsonPrimitive?.contentOrNull
        return when (call.toolId) {
            "device.flashlight", "device.dnd", "device.wifi", "device.bluetooth", "device.screenshot",
            "system.battery", "system.time", NotificationsTool.TOOL_ID, PhoneScreenTool.TOOL_ID -> Readiness.COMPLETE
            // Звонок ждать не будет. «Кто звонил» … «сегодня» могут договорить.
            CallsTool.TOOL_ID ->
                if (argument(CallsTool.ARG_ACTION) in setOf(CallsTool.ANSWER, CallsTool.HANG_UP)) Readiness.COMPLETE
                else Readiness.LIKELY_COMPLETE
            // «на пять» может оказаться началом «на пятьдесят».
            "device.volume" ->
                if ((call.arguments["percent"]?.jsonPrimitive?.intOrNull ?: MAX_PERCENT) < TWO_DIGITS) Readiness.LIKELY_COMPLETE
                else Readiness.COMPLETE
            "device.brightness" -> if (call.arguments.isEmpty()) Readiness.OPEN else Readiness.COMPLETE
            // «Включи музыку» … «Барсам болянок»: название могут сказать следом.
            "media.control" -> if (argument("action") == "play") Readiness.LIKELY_COMPLETE else Readiness.COMPLETE
            "device.open_app" -> if (argument("search") == null) Readiness.LIKELY_COMPLETE else Readiness.OPEN
            "accessibility.ui_click" -> if (argument("action") == "click") Readiness.LIKELY_COMPLETE else Readiness.COMPLETE
            // «… и включи первое» — конец; «введи в поиске …» могут продолжить.
            ScreenStepsTool.TOOL_ID ->
                if (ScreenStepsTool.stepsOf(call)?.lastOrNull() is ScreenStep.Pick) Readiness.LIKELY_COMPLETE else Readiness.OPEN
            else -> talk
        }
    }

    private companion object {
        const val MAX_WORDS = 8
        const val MAX_PERCENT = 100
        const val TWO_DIGITS = 10

        /** Фраза явно не закончена, если обрывается на этом слове. */
        val UNFINISHED = setOf(
            "и", "а", "но", "или", "потом", "затем", "на", "в", "во", "до", "с", "со", "к", "ко", "по", "за", "из", "от",
            "для", "про", "без", "не", "мне", "мой", "мою", "ещё", "еще", "чтобы", "как", "пожалуйста,",
            "and", "then", "to", "the", "a", "in", "on", "for", "with", "my",
            "we", "hem", "ve", "ile", "için", "üçin", "va", "bilan", "uchun", "және", "мен", "үшін"
        )
    }
}
