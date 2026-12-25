package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStep
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStepsTool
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
 * и её легко вернуть назад. Звонки, сообщения, напоминания и всё со свободным текстом ждут как раньше.
 */
@Singleton
class CommandPace @Inject constructor(private val router: FastCommandRouter) {

    enum class Readiness(val silenceMs: Long) {
        /** Продолжать нечем: «громче», «пауза», «листай вниз», «стоп». */
        COMPLETE(600L),

        /** Похоже на конец, но бывает продолжение: «открой ютуб» … «и найди котиков». */
        LIKELY_COMPLETE(1_000L),

        /** Вопрос, свободный текст или обрыв на полуслове. */
        OPEN(2_400L)
    }

    fun readiness(text: String): Readiness {
        if (BargeInPhrases.isCancel(text)) return Readiness.COMPLETE
        val phrase = CommandText.normalize(text).lowercase()
        val words = phrase.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > MAX_WORDS || words.last().trimEnd(',') in UNFINISHED) return Readiness.OPEN
        return CompoundCommand.split(phrase) { callFor(it)?.toolId }.maxOf(::readinessOf)
    }

    private fun callFor(phrase: String): ToolCall? =
        (router.route(phrase) as? FastRouteResult.HandledLocally)?.toolCall

    private fun readinessOf(phrase: String): Readiness {
        val call = callFor(phrase) ?: return Readiness.OPEN
        fun argument(name: String): String? = call.arguments[name]?.jsonPrimitive?.contentOrNull
        return when (call.toolId) {
            "device.flashlight", "device.dnd", "device.wifi", "device.bluetooth", "device.screenshot",
            "system.battery", "system.time" -> Readiness.COMPLETE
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
            else -> Readiness.OPEN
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
