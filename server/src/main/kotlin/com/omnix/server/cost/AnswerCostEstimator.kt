package com.omnix.server.cost

import com.omnix.server.api.AiExecutionRequest
import com.omnix.server.api.DocumentDto
import com.omnix.server.license.AiPrices

/**
 * Во сколько обойдётся ответ, ещё до вопроса к модели. По этой цене сервер решает, хватит ли порции
 * человека на сильную модель. Считает с запасом: ошибиться в меньшую сторону значит потратить чужое.
 * Списывается потом настоящая цена по токенам, которые назвал поставщик.
 */
object AnswerCostEstimator {

    /** Русский и туркменский текст у Claude: около трёх букв на токен. */
    private const val CHARS_PER_TOKEN = 3
    private const val IMAGE_TOKENS = 2_600L

    /** Страница PDF: Claude получает и текст, и её картинку. */
    private const val PDF_PAGE_TOKENS = 2_000L
    private const val PDF_PAGE_CHARS = 1_800
    private const val PDF_PAGE_BYTES = 100_000

    /** Обычный ответ с запасом: замер 27.12 — 229 токенов в чате, 119 голосом. */
    private const val ORDINARY_OUTPUT_TOKENS = 400L

    /** Сильная модель ещё и думает перед ответом, это тоже платно. */
    private const val STRONG_OUTPUT_TOKENS = 1_000L

    /** Вопрос с обычной историей (замер 27.12): по нему приложение знает, хватит ли порции на сильный ответ. */
    private const val TYPICAL_INPUT_TOKENS = 3_200L

    fun inputTokens(request: AiExecutionRequest, systemPromptChars: Int): Long {
        val chars = systemPromptChars.toLong() + request.text.length +
            request.history.sumOf { it.content.length } +
            request.attachments.sumOf { it.text.length }
        return chars / CHARS_PER_TOKEN + request.images.size * IMAGE_TOKENS +
            request.documents.sumOf(::documentTokens)
    }

    private fun documentTokens(document: DocumentDto): Long {
        val bytes = document.data.length / 4 * 3
        val pages = maxOf(1, document.fallbackText.length / PDF_PAGE_CHARS, bytes / PDF_PAGE_BYTES)
        return pages * PDF_PAGE_TOKENS + document.fallbackText.length / CHARS_PER_TOKEN
    }

    fun ordinaryUsd(price: AiPrices.Price, inputTokens: Long): Double = price.usd(inputTokens, ORDINARY_OUTPUT_TOKENS)

    fun strongUsd(price: AiPrices.Price, inputTokens: Long): Double = price.usd(inputTokens, STRONG_OUTPUT_TOKENS)

    fun typicalStrongUsd(price: AiPrices.Price): Double = strongUsd(price, TYPICAL_INPUT_TOKENS)
}
