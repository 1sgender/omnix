package com.omnix.server.router

import com.omnix.server.api.AiExecutionRequest
import com.omnix.server.api.ApiErrorCode
import com.omnix.server.api.AttachmentDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

/** Телефон повторил вопрос — модель спрашивают один раз. */
class RepeatedQuestionsTest {

    private var now = 0L
    private var asked = 0
    private val questions = RepeatedQuestions { now }

    private fun question(id: String? = "omx_1", text: String = "реши уравнение") =
        AiExecutionRequest(text = text, requestId = id)

    private fun answer(text: String = "x = 3") = RouterResult.Success(text, "omx_1")

    private suspend fun ask(request: AiExecutionRequest = question(), client: String = "phone", result: RouterResult = answer()) =
        questions.answerOnce(client, request) {
            asked++
            result
        }

    @Test
    fun `a repeat waits for the answer already being written`() = runBlocking {
        val ready = CompletableDeferred<RouterResult>()
        val first = async { questions.answerOnce("phone", question()) { asked++; ready.await() } }
        yield()
        val second = async { ask(result = answer("второй ответ")) }
        yield()
        ready.complete(answer())
        assertEquals(answer(), first.await())
        assertEquals(answer(), second.await())
        assertEquals(1, asked)
    }

    @Test
    fun `an answer lost on the way is given again for half a minute`() = runBlocking {
        ask()
        now = 30_000
        assertEquals(answer(), ask(result = answer("второй ответ")))
        assertEquals(1, asked)
        now = 30_001
        ask()
        assertEquals(2, asked)
    }

    @Test
    fun `a refusal is not remembered`() = runBlocking {
        ask(result = RouterResult.Failure(ApiErrorCode.ALL_PROVIDERS_UNAVAILABLE, "omx_1"))
        assertEquals(answer(), ask())
        assertEquals(2, asked)
    }

    @Test
    fun `when the first is cut off the repeat answers itself`() = runBlocking {
        val first = async { questions.answerOnce("phone", question()) { asked++; CompletableDeferred<RouterResult>().await() } }
        yield()
        val second = async { ask() }
        yield()
        first.cancelAndJoin()
        assertEquals(answer(), second.await())
        assertEquals(2, asked)
    }

    @Test
    fun `only the same question of the same client is a repeat`() = runBlocking {
        ask()
        ask(client = "other")
        ask(question(text = "другой вопрос"))
        ask(question(id = "omx_2"))
        assertEquals(4, asked)
    }

    @Test
    fun `questions without a number or with files are never shared`() = runBlocking {
        repeat(2) { ask(question(id = null)) }
        repeat(2) { ask(question().copy(attachments = listOf(AttachmentDto("a.txt", "текст")))) }
        assertEquals(4, asked)
    }
}
