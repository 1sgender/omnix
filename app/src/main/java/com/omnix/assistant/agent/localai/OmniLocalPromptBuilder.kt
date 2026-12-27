package com.omnix.assistant.agent.localai

import com.omnix.assistant.agent.decision.ExecutionRequest
import com.omnix.assistant.core.constants.AppConstants
import com.omnix.assistant.domain.chat.FollowUp
import com.omnix.assistant.domain.chat.SmallTalk
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Сборка промпта для локальной модели.
 *
 * Формат — ChatML-шаблон Qwen2.5-Instruct (`<|im_start|>` / `<|im_end|>`).
 * MediaPipe НЕ подставляет служебные токены сам, поэтому шаблон формируется
 * здесь. Если модель заменят на другую — меняется только этот класс.
 *
 * System prompt намеренно жёстко ограничивает модель (пункты 10-12 ТЗ):
 * она не должна утверждать, что выполнила действие на устройстве, и не должна
 * выдумывать актуальные данные.
 *
 * Правила короткие: модель читает их заново перед каждым ответом, и пока они занимали 2000 знаков из
 * 2700, человек ждал чтения правил, а не ответа (26.12). Список умений добавляется, только когда
 * спрашивают о самом OMNIX.
 */
@Singleton
class OmniLocalPromptBuilder @Inject constructor() : LocalPromptBuilder {

    private companion object {
        const val IM_START = "<|im_start|>"
        const val IM_END = "<|im_end|>"
        const val MEMORY_INTRO =
            "Справка о пользователе. Используй её, только если вопрос об этом; не пересказывай её и не отвечай ею на приветствие:"

        /**
         * У модели 1280 токенов на вопрос и ответ вместе. Ответу в 1–3 предложения хватает 200,
         * остальное — 1080 токенов по 2,5 знака.
         */
        const val MAX_PROMPT_CHARS = 2700

        /** Столько памяти модель видела и при длинных правилах; место от них отдано скорости, а не справке. */
        const val MAX_MEMORY_CHARS = 700

        /** Прошлые вопрос и ответ: чтобы понять «он» и «почему», хватает начала. */
        const val PREVIOUS_CHARS = 200

        const val WHO =
            "Ты OMNIX, помощник в телефоне. Тебя создала команда OMNIX: не называй себя ChatGPT или Qwen."
        const val RULES =
            "Одно-два коротких предложения обычным текстом, без списков. " +
                "Ты НЕ управляешь устройством: не говори, что открыл, позвонил или отправил. " +
                "У тебя НЕТ доступа в интернет: не выдумывай новости, погоду, цены. " +
                "Не знаешь — так и скажи. Не повторяй слова человека и не груби."

        /** «Что ты умеешь», «кто тебя создал», «удали мою память»: здесь без списка умений модель ошибается. */
        val ABOUT_OMNIX = Regex(
            "(?<!\\p{L})(?:ты|вы|тебя|тебе|тобой|вас|вам|твой|твоя|твоё|твои|ваш|ваша|умеешь|можешь|доступ\\p{L}*|" +
                "памят\\p{L}*|истори\\p{L}*|забудь|удали\\p{L}*|сотри|омни\\p{L}*|omni\\p{L}*|you|your|yourself|memory|" +
                "sen|seni\\p{L}*|saňa|siz|sizi\\p{L}*|sana|сен|сіз)(?!\\p{L})",
            RegexOption.IGNORE_CASE
        )
    }

    override fun build(request: ExecutionRequest): String {
        val question = request.text.trim()
        val rules = listOfNotNull(
            WHO,
            com.omnix.assistant.core.locale.SpeechLanguage.shortAnswerHint(),
            RULES,
            // Приветствие и «как дела» — тоже на «ты», но список умений в ответ на них ни к чему.
            AppConstants.IDENTITY_PROMPT_SHORT.takeIf { ABOUT_OMNIX.containsMatchIn(question) && !SmallTalk.isOnly(question) }
        ).joinToString("\n")
        // Прошлая реплика — только когда вопрос на неё опирается («а сколько ему лет?»): на остальных
        // она сбивает маленькую модель, а место в контексте занимает всегда.
        val before = if (FollowUp.continues(question)) FollowUp.lastExchange(request.history) else null
        val earlier = before?.let { turn("user", it.question.take(PREVIOUS_CHARS)) + turn("assistant", it.answer.take(PREVIOUS_CHARS)) }.orEmpty()

        // Память — в system-блоке как справка, а не в реплике пользователя:
        // там 0.5B-модель принимала её за вопрос и пересказывала дословно
        // («salam» → «Имя пользователя: Иван, Майк.», скриншот владельца 2026-10-21).
        val memory = memoryWithin((MAX_PROMPT_CHARS - rules.length - earlier.length - question.length - MEMORY_INTRO.length).coerceAtMost(MAX_MEMORY_CHARS), request)
        val system = if (memory.isEmpty()) rules else "$rules\n$MEMORY_INTRO\n$memory"
        return turn("system", system) + earlier + turn("user", question) + IM_START + "assistant\n"
    }

    private fun turn(role: String, text: String) = "$IM_START$role\n$text$IM_END\n"

    /** Столько записей памяти, сколько помещается целиком: лучшие идут первыми. */
    private fun memoryWithin(room: Int, request: ExecutionRequest): String {
        // Маленькая модель пересказывает справку и на «привет», поэтому на вежливость её нет вовсе.
        if (SmallTalk.isOnly(request.text)) return ""
        var used = 0
        return listOf(request.memoryContext, request.localOnlyMemoryContext)
            .flatMap { it.trim().lines() }
            .filter { it.isNotBlank() }
            .takeWhile { line -> (used + line.length + 1 <= room).also { used += line.length + 1 } }
            .joinToString("\n")
    }
}
