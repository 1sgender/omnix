package com.omnix.server.router

import com.omnix.server.api.AiExecutionRequest
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * Повторённый вопрос отвечается один раз.
 *
 * Телефон не дождался ответа за 5 секунд и отправляет тот же вопрос по новому соединению: через VPN
 * первое часто глохнет. Сильная модель думает дольше пяти секунд, поэтому без этой проверки каждый
 * сложный вопрос оплачивался бы дважды. Повтор ждёт ответ, который уже готовится, а только что
 * отданный получает сразу: первый мог не дойти.
 */
class RepeatedQuestions(private val nowMs: () -> Long = { System.nanoTime() / NANOS_IN_MS }) {

    private class Question(val request: AiExecutionRequest) {
        /** null — первого оборвали раньше ответа: отвечать должен кто-то другой. */
        val answer = CompletableDeferred<RouterResult?>()

        @Volatile
        var answeredAtMs: Long? = null
    }

    private val questions = ConcurrentHashMap<String, Question>()

    /** Ответ на [request]: готовит его [ask], но для одинаковых вопросов одного клиента — только один раз. */
    suspend fun answerOnce(
        clientId: String,
        request: AiExecutionRequest,
        ask: suspend () -> RouterResult
    ): RouterResult {
        // Вопросы с файлами телефон не повторяет, а держать их в памяти дорого.
        if (request.requestId.isNullOrBlank() || request.carriesFiles()) return ask()
        forgetOld()
        val key = "$clientId|${request.requestId}"
        while (true) {
            val mine = Question(request)
            val known = questions.putIfAbsent(key, mine) ?: return answerFirst(key, mine, ask)
            // Под тем же номером пришёл другой вопрос: это не повтор.
            if (known.request != request) return ask()
            known.answer.await()?.let { return it }
        }
    }

    private suspend fun answerFirst(key: String, mine: Question, ask: suspend () -> RouterResult): RouterResult {
        try {
            val result = ask()
            // Отказ не запоминается: следующая попытка может удаться.
            if (result is RouterResult.Success) mine.answeredAtMs = nowMs() else questions.remove(key, mine)
            mine.answer.complete(result)
            return result
        } finally {
            if (!mine.answer.isCompleted) {
                questions.remove(key, mine)
                mine.answer.complete(null)
            }
        }
    }

    private fun forgetOld() {
        val oldest = nowMs() - REMEMBER_MS
        questions.values.removeIf { question -> question.answeredAtMs?.let { it < oldest } == true }
    }

    private fun AiExecutionRequest.carriesFiles(): Boolean =
        images.isNotEmpty() || documents.isNotEmpty() || attachments.isNotEmpty()

    private companion object {
        /** Дольше телефон ответа не ждёт, и повтор прийти уже не может. */
        const val REMEMBER_MS = 30_000L
        const val NANOS_IN_MS = 1_000_000L
    }
}
