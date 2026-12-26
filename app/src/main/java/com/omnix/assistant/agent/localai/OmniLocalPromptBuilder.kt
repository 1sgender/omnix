package com.omnix.assistant.agent.localai

import com.omnix.assistant.agent.decision.ExecutionRequest
import com.omnix.assistant.agent.decision.RequestSource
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

        /** Прошлые вопрос и ответ: чтобы понять «он» и «почему», хватает начала. */
        const val PREVIOUS_CHARS = 200

        val SYSTEM_PROMPT = """
            Ты OMNIX — локальный офлайн AI-ассистент на устройстве пользователя.

            Правила:
            1. Отвечай кратко и по существу: 1-3 предложения. Ответ будет озвучен вслух.
            2. Отвечай на языке пользователя (обычно русский).
            3. Ты НЕ управляешь устройством. Никогда не утверждай, что открыл приложение,
               позвонил, отправил сообщение или изменил настройки — этим занимается
               отдельная система инструментов.
            4. У тебя НЕТ доступа в интернет. Не выдумывай новости, курсы валют, погоду,
               цены и другие актуальные данные. Если вопрос требует свежей информации,
               прямо скажи, что нужен доступ в сеть.
            5. Если не знаешь ответа — честно скажи об этом.
            6. Без markdown, списков и спецсимволов — только обычный текст.
            7. Никогда не повторяй реплику пользователя дословно. Если собеседник грубит или
               ругается — не отвечай грубостью и не повторяй его слова: спокойно предложи помощь.
        """.trimIndent()
    }

    override fun build(request: ExecutionRequest): String {
        val styleHint = when (request.source) {
            RequestSource.VOICE -> "Ответ будет озвучен голосом: говори особенно кратко."
            RequestSource.CHAT -> "Ответ отобразится текстом в чате."
        }

        val rules = listOf(
            AppConstants.IDENTITY_PROMPT_SHORT,
            com.omnix.assistant.core.locale.SpeechLanguage.answerHint(),
            SYSTEM_PROMPT,
            styleHint
        ).joinToString("\n")
        val question = request.text.trim()
        // Прошлая реплика — только когда вопрос на неё опирается («а сколько ему лет?»): на остальных
        // она сбивает маленькую модель, а место в контексте занимает всегда.
        val before = if (FollowUp.continues(question)) FollowUp.lastExchange(request.history) else null
        val earlier = before?.let { turn("user", it.question.take(PREVIOUS_CHARS)) + turn("assistant", it.answer.take(PREVIOUS_CHARS)) }.orEmpty()

        // Память — в system-блоке как справка, а не в реплике пользователя:
        // там 0.5B-модель принимала её за вопрос и пересказывала дословно
        // («salam» → «Имя пользователя: Иван, Майк.», скриншот владельца 2026-10-21).
        val memory = memoryWithin(MAX_PROMPT_CHARS - rules.length - earlier.length - question.length - MEMORY_INTRO.length, request)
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
