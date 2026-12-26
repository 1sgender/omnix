package com.omnix.assistant.domain.usecases

import com.omnix.assistant.agent.memory.v2.recall.SaidTurn
import com.omnix.assistant.agent.memory.manager.TalkMemory
import com.omnix.assistant.agent.memory.manager.TalkContext
import android.content.Context
import com.omnix.assistant.agent.decision.ExecutionRequest
import com.omnix.assistant.agent.decision.PrivacyLevel
import com.omnix.assistant.agent.decision.RequestSource
import com.omnix.assistant.agent.localai.LocalModelManager
import com.omnix.assistant.agent.localai.LocalModelState
import com.omnix.assistant.agent.memory.WorkingMemory
import com.omnix.assistant.agent.memory.context.ReferenceResolver
import com.omnix.assistant.agent.memory.manager.OmniMemoryManager
import com.omnix.assistant.agent.pipeline.AgentPipeline
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.domain.chat.ChatAnswerOriginStore
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.PromptExecutionResult
import com.omnix.assistant.domain.repository.MessageRepository
import com.omnix.assistant.domain.repository.SettingsRepository
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * «Отвечает тупо и не контекстно» (25.12): ИИ и память получают сказанное дословно, а не с
 * «темой», которую телефон угадал по слову с большой буквы.
 */
class SendPromptUseCaseContextTest {

    private val chat = mutableListOf<Message>()
    private val sent = mutableListOf<ExecutionRequest>()
    private val remembered = mutableListOf<String>()
    private val searched = mutableListOf<String>()
    private val answers = ArrayDeque<String>()
    private val prepared = mutableListOf<ExecutionRequest>()
    private var memoryRequest = false
    private var quote: SaidTurn? = null
    private val memory = WorkingMemory(ReferenceResolver())
    private lateinit var useCase: SendPromptUseCase

    @Before
    fun setUp() {
        val context = mockk<Context>(relaxed = true)
        every { context.getString(any()) } answers { "str-${firstArg<Int>()}" }

        val messages = mockk<MessageRepository>(relaxed = true)
        coEvery { messages.insertMessage(any()) } answers {
            chat += firstArg<Message>().copy(id = chat.size + 1L)
            chat.size.toLong()
        }
        coEvery { messages.getRecentMessages(any()) } answers { chat.takeLast(firstArg()) }

        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.systemPromptFlow } returns flowOf("")

        val memoryManager = mockk<OmniMemoryManager>(relaxed = true)
        every { memoryManager.workingMemory } returns memory
        coEvery { memoryManager.buildMemoryContexts(any()) } answers {
            searched += firstArg<String>()
            "" to ""
        }
        coEvery { memoryManager.processTurnGovernance(any(), any()) } coAnswers {
            remembered.add(firstArg())
            Unit
        }

        val localModel = mockk<LocalModelManager>(relaxed = true)
        every { localModel.state } returns LocalModelState.NotInstalled("/data/local/model.task")

        val pipeline = mockk<AgentPipeline>(relaxed = true)
        coEvery { pipeline.process(any<ExecutionRequest>()) } answers {
            sent += firstArg<ExecutionRequest>()
            Resource.Success(PromptExecutionResult.DirectAnswer(answers.removeFirstOrNull() ?: "Хорошо."))
        }

        coEvery { pipeline.prepareAnswer(any()) } answers {
            prepared += firstArg<ExecutionRequest>()
            Unit
        }
        val talks = object : TalkMemory {
            override fun hasMemoryRequest(text: String) = memoryRequest
            override suspend fun context(question: String, facts: Pair<String, String>, skip: Set<Long>, about: String) =
                TalkContext("видно ${skip.size - chat.count { it.id in skip && it.text == question }}", "", quote)
        }

        useCase = SendPromptUseCase(context, messages, settings, memoryManager, pipeline, localModel, ChatAnswerOriginStore(), talks = talks)
    }

    @After
    fun tearDown() = clearAllMocks()

    private suspend fun ask(text: String) {
        useCase(text, RequestSource.CHAT, PrivacyLevel.NORMAL, false)
    }

    @Test
    fun `follow-up questions reach the model and the memory word for word`() = runTest {
        val talks = listOf(
            Triple("Как приготовить плов?", "Сначала обжарьте мясо с луком. Затем добавьте морковь и рис.", "а это долго?"),
            Triple("Почему небо синее?", "Солнечный свет рассеивается в атмосфере.", "объясни это проще"),
            Triple("Мой брат купил машину", "Поздравляю! Какую марку он выбрал?", "он взял тойоту, это хорошая машина?"),
            Triple("Составь план на день", "Утро: зарядка. Вечером: прогулка.", "запиши это в дневник"),
            Triple("Кто президент Франции?", "Президент Франции — Эмманюэль Макрон.", "сколько ему лет?"),
            Triple("Что лучше, iPhone или Samsung?", "Камера лучше у Samsung.", "а какой из них дешевле?"),
            Triple("Как дела с погодой в Мары?", "В Мары +5.", "а что там с работой?")
        )
        for ((question, answer, followUp) in talks) {
            answers += answer
            ask(question)
            ask(followUp)

            assertEquals(followUp, sent.last().text)
            assertEquals(followUp, remembered.last())
            assertEquals("ИИ видит, о чём шла речь", listOf(question, answer), sent.last().history.map { it.text }.takeLast(2))
        }
    }

    @Test
    fun `memory is searched together with the question the follow-up refers to`() = runTest {
        answers += "Ваш брат живёт в Ашхабаде."
        ask("где живёт мой брат?")
        ask("а где он жил раньше?")

        assertEquals("где живёт мой брат?\nа где он жил раньше?", searched.last())
        assertEquals("а где он жил раньше?", sent.last().text)
    }

    /** Ответ, приготовленный во время паузы, годится, только если ИИ видел ровно то же, что увидел бы потом. */
    @Test
    fun `the question prepared ahead is the question that is asked`() = runTest {
        answers += "В Ашхабаде."
        ask("где живёт мой брат?")
        val before = chat.toList()

        useCase.prepareAnswer("а где он жил раньше?")
        assertEquals("в чат ничего не написано", before, chat)
        assertEquals(1, remembered.size)
        useCase("а где он жил раньше?", RequestSource.VOICE)

        val early = prepared.single()
        val asked = sent.last()
        assertEquals(asked.text, early.text)
        assertEquals(asked.source, early.source)
        assertEquals(asked.memoryContext, early.memoryContext)
        assertEquals(asked.effectivePrivacyLevel, early.effectivePrivacyLevel)
        assertEquals(asked.history.map { it.role to it.text }, early.history.map { it.role to it.text })
    }

    @Test
    fun `memory requests and answers from memory are never prepared ahead`() = runTest {
        memoryRequest = true
        useCase.prepareAnswer("забудь где живёт мой брат")
        memoryRequest = false
        quote = SaidTurn(id = 1, conversationId = 1, atMs = 1, text = "я должен Давуту 500 манат")
        useCase.prepareAnswer("сколько я должен Давуту?")
        useCase.prepareAnswer("  ")
        assertEquals(emptyList<ExecutionRequest>(), prepared)
    }

    @Test
    fun `write to her right after a call names the person`() = runTest {
        ask("позвони маме")
        memory.setLastContact("мама")
        ask("напиши ей, что я опоздаю")

        assertEquals("напиши маме, что я опоздаю", sent.last().text)
        assertEquals("в память — как сказано", "напиши ей, что я опоздаю", remembered.last())
    }
}
