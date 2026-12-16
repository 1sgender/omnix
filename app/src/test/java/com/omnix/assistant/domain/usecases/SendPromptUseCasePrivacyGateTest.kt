package com.omnix.assistant.domain.usecases

import android.content.Context
import com.omnix.assistant.agent.decision.*
import com.omnix.assistant.agent.localai.LocalModelManager
import com.omnix.assistant.agent.localai.LocalModelState
import com.omnix.assistant.agent.tools.accessibility.ScreenContentPrivacy
import com.omnix.assistant.agent.memory.manager.OmniMemoryManager
import com.omnix.assistant.agent.pipeline.AgentPipeline
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.domain.models.PromptExecutionResult
import com.omnix.assistant.domain.chat.ChatAnswerOriginStore
import com.omnix.assistant.domain.repository.MessageRepository
import com.omnix.assistant.domain.repository.SettingsRepository
import io.mockk.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * C-02 (P0) privacy-gate unit tests for [SendPromptUseCase].
 *
 * Проверяют контракт:
 *   - NORMAL с cloudExplicitlyAllowed=false      → pipeline вызывается.
 *   - PRIVATE / SENSITIVE без флага              → НЕ вызывается pipeline,
 *                                                   возвращается NeedsConsent.
 *   - PRIVATE / SENSITIVE с флагом true          → pipeline вызывается
 *                                                   (согласие получено).
 *
 * Слом этого контракта — повторение P0-бага, когда приватные запросы
 * навсегда блокируются без UI-согласия.
 */
class SendPromptUseCasePrivacyGateTest {

    private lateinit var context: Context
    private lateinit var messageRepo: MessageRepository
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var memoryManager: OmniMemoryManager
    private lateinit var localModelManager: LocalModelManager
    private lateinit var pipeline: AgentPipeline
    private lateinit var useCase: SendPromptUseCase

    @Before
    fun setUp() {
        context = mockk(relaxed = true)
        every { context.getString(any()) } answers { "str-${firstArg<Int>()}" }

        messageRepo = mockk(relaxed = true)
        coEvery { messageRepo.getRecentMessages(any()) } returns emptyList()
        coEvery { messageRepo.insertMessage(any()) } returns 0L

        settingsRepo = mockk(relaxed = true)
        every { settingsRepo.systemPromptFlow } returns flowOf("")

        memoryManager = mockk(relaxed = true)
        // Memory 2.0: контекст для облака и отдельно для модели на телефоне.
        coEvery { memoryManager.buildMemoryContexts(any()) } returns ("" to "")
        every { memoryManager.workingMemory.resolveContextualQuery(any()) } answers { firstArg<String>() }

        // Модель на устройстве считаем нескачанной — это нейтральный фон для
        // privacy-gate тестов; sealed LocalModelState мокать нельзя, даём реальный NotInstalled.
        localModelManager = mockk(relaxed = true)
        every { localModelManager.state } returns LocalModelState.NotInstalled("/data/local/model.task")

        pipeline = mockk(relaxed = true)
        coEvery { pipeline.process(any<ExecutionRequest>()) } returns
            Resource.Success(PromptExecutionResult.DirectAnswer("ok"))

        useCase = SendPromptUseCase(context, messageRepo, settingsRepo, memoryManager, pipeline, localModelManager, ChatAnswerOriginStore())
    }

    @After
    fun tearDown() {
        clearAllMocks()
    }

    @Test
    fun `normal query passes through to pipeline without consent`() = runTest {
        // Простой запрос без приватных данных — классификатор даёт NORMAL →
        // pipeline должен быть вызван с cloudExplicitlyAllowed=false.
        val result = useCase("какая погода в Лондоне", RequestSource.CHAT, PrivacyLevel.NORMAL, false)
        assertTrue(result is Resource.Success)
        coVerify(exactly = 1) { pipeline.process(match<ExecutionRequest> {
            !it.cloudExplicitlyAllowed && it.effectivePrivacyLevel == PrivacyLevel.NORMAL
        }) }
    }

    @Test
    fun `PRIVATE query without consent returns NeedsConsent and does NOT call pipeline`() = runTest {
        // C-02 главная проверка: письмо с email без флага — не ходим в сеть.
        val emailQuery = "напиши ответ на test@example.com"
        val result = useCase(emailQuery, RequestSource.CHAT, PrivacyLevel.PRIVATE, false)

        assertTrue(
            "PRIVATE без consent должен вернуть NeedsConsent, а не Success/Error",
            result is Resource.NeedsConsent
        )
        val consent = result as Resource.NeedsConsent
        assertEquals(PrivacyLevel.PRIVATE, consent.privacyLevel)
        assertEquals(emailQuery.trim(), consent.retryOnConsentArgs.userPrompt)
        // Pipeline НЕ должен вызываться до согласия.
        coVerify(exactly = 0) { pipeline.process(any<ExecutionRequest>()) }
    }

    @Test
    fun `SENSITIVE query without consent returns NeedsConsent`() = runTest {
        val passwordQuery = "мой пароль Password123"
        val result = useCase(passwordQuery, RequestSource.CHAT, PrivacyLevel.SENSITIVE, false)
        assertTrue(result is Resource.NeedsConsent)
        assertEquals(PrivacyLevel.SENSITIVE, (result as Resource.NeedsConsent).privacyLevel)
        coVerify(exactly = 0) { pipeline.process(any<ExecutionRequest>()) }
    }

    @Test
    fun `PRIVATE query WITH explicit consent goes through to pipeline`() = runTest {
        // Пользователь нажал «Отправить в облако» — cloudExplicitlyAllowed=true.
        val result = useCase(
            userPrompt = "мой email test@example.com",
            source = RequestSource.VOICE,
            privacyLevel = PrivacyLevel.PRIVATE,
            cloudExplicitlyAllowed = true
        )
        assertTrue("Согласие получено → ответ должен быть Success", result is Resource.Success)
        coVerify(exactly = 1) { pipeline.process(match<ExecutionRequest> {
            it.cloudExplicitlyAllowed &&
                it.effectivePrivacyLevel == PrivacyLevel.PRIVATE &&
                it.source == RequestSource.VOICE
        }) }
    }
    // ---------------------- Accessibility Lockdown: persistence scrub ----------------------

    @Test
    fun `screen content answer is NOT persisted raw - placeholder goes to history`() = runTest {
        val screenText = "Баланс карты 4276 1600 1234 5678, код подтверждения 482913"
        coEvery { pipeline.process(any<ExecutionRequest>()) } returns
            Resource.Success(
                PromptExecutionResult.DirectAnswer(screenText, containsScreenContent = true)
            )

        val result = useCase("что на экране", RequestSource.CHAT, PrivacyLevel.NORMAL, false)
        assertTrue(result is Resource.Success)

        // В БД сообщений — placeholder, экрального текста нет.
        coVerify(exactly = 1) {
            messageRepo.insertMessage(match { msg ->
                msg.role == com.omnix.assistant.domain.models.MessageRole.ASSISTANT &&
                    msg.text == ScreenContentPrivacy.PLACEHOLDER &&
                    !msg.text.contains("4276") &&
                    !msg.text.contains("482913")
            })
        }
    }

    @Test
    fun `regular answer is persisted as-is`() = runTest {
        coEvery { pipeline.process(any<ExecutionRequest>()) } returns
            Resource.Success(PromptExecutionResult.DirectAnswer("Громкость установлена на 40 процентов."))

        useCase("сделай громкость 40", RequestSource.CHAT, PrivacyLevel.NORMAL, false)

        coVerify(exactly = 1) {
            messageRepo.insertMessage(match { it.text == "Громкость установлена на 40 процентов." })
        }
    }

    /**
     * Решение владельца 2026-09-21: провал инициализации локальной модели —
     * запрос уходит в облако, а пользователь видит в ИСТОРИИ SYSTEM-сообщение
     * про офлайн-версию. Дедуп: одна причина — одно уведомление; новая
     * причина — новое уведомление. Уведомление вставляется ПЕРЕД ответом.
     */
    @Test
    fun `local fallback notice is inserted once per reason before the answer`() = runTest {
        val inserted = mutableListOf<com.omnix.assistant.domain.models.Message>()
        coEvery { messageRepo.insertMessage(any()) } answers {
            inserted.add(firstArg()); 0L
        }

        coEvery { pipeline.process(any<ExecutionRequest>()) } returns
            Resource.Success(
                PromptExecutionResult.DirectAnswer(
                    "Облачный ответ",
                    localFallbackReason = "Unable to open zip archive"
                )
            )

        useCase("привет", RequestSource.CHAT, PrivacyLevel.NORMAL, false)
        useCase("ещё вопрос", RequestSource.CHAT, PrivacyLevel.NORMAL, false)

        val notices = inserted.filter {
            it.role == com.omnix.assistant.domain.models.MessageRole.SYSTEM
        }
        assertEquals("Одна и та же причина — одно уведомление", 1, notices.size)

        val answers = inserted.filter {
            it.role == com.omnix.assistant.domain.models.MessageRole.ASSISTANT
        }
        assertEquals(2, answers.size)
        assertTrue(
            "Уведомление должно идти перед ответом",
            inserted.indexOf(notices.first()) < inserted.indexOf(answers.first())
        )

        // Новая причина сбоя — новое уведомление.
        coEvery { pipeline.process(any<ExecutionRequest>()) } returns
            Resource.Success(
                PromptExecutionResult.DirectAnswer(
                    "Другой ответ",
                    localFallbackReason = "no memory"
                )
            )
        useCase("третий вопрос", RequestSource.CHAT, PrivacyLevel.NORMAL, false)

        assertEquals(
            "Новая причина — новое уведомление",
            2,
            inserted.filter { it.role == com.omnix.assistant.domain.models.MessageRole.SYSTEM }.size
        )
    }

}
