package com.omnix.assistant.presentation.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.awaitCancellation
import com.omnix.assistant.domain.models.MessageRole
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.agent.decision.RequestSource
import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.agent.executor.ToolExecutor
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.domain.chat.ChatAnswerOriginStore
import com.omnix.assistant.domain.chat.ChatConversationStore
import com.omnix.assistant.domain.models.PromptExecutionResult
import com.omnix.assistant.domain.models.VoiceSettings
import com.omnix.assistant.domain.repository.MessageRepository
import com.omnix.assistant.domain.usecases.GetChatHistoryUseCase
import com.omnix.assistant.domain.usecases.GetSettingsUseCase
import com.omnix.assistant.domain.usecases.SendPromptUseCase
import com.omnix.assistant.voice.stt.SpeechRecognizerManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Ответ не теряется, если уйти из чата, пока OMNIX думает (A5-1): запрос
 * живёт в [ChatSendScope], а не в viewModelScope экрана, который
 * уничтожается при уходе на «Главную».
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelSendScopeTest {

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var context: Context
    private lateinit var getChatHistory: GetChatHistoryUseCase
    private lateinit var getSettings: GetSettingsUseCase
    private lateinit var sendPrompt: SendPromptUseCase
    private lateinit var toolExecutor: ToolExecutor
    private lateinit var messageRepository: MessageRepository
    private lateinit var sendScope: ChatSendScope
    private val conversationStore = ChatConversationStore()
    private val draft = ChatDraft()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = mockk(relaxed = true)
        every { context.getString(any()) } answers { "str-${firstArg<Int>()}" }
        getChatHistory = mockk(relaxed = true)
        coEvery { getChatHistory.invoke() } returns flowOf(emptyList())
        getSettings = mockk(relaxed = true)
        every { getSettings.invoke() } returns flowOf(
            VoiceSettings(
                userName = "user",
                systemPrompt = "",
                speechRate = 1.0f,
                speechPitch = 1.0f,
                selectedModel = "local",
                isHeadsetOnlyMode = false,
                wakeWordSensitivity = 0.5f
            )
        )
        toolExecutor = mockk(relaxed = true)
        messageRepository = mockk(relaxed = true)
        sendPrompt = mockk(relaxed = true)
        sendScope = ChatSendScope()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel() = ChatViewModel(
        context = context,
        getChatHistoryUseCase = getChatHistory,
        sendPromptUseCase = sendPrompt,
        getSettingsUseCase = getSettings,
        speechRecognizerManager = mockk<SpeechRecognizerManager>(relaxed = true),
        toolExecutor = toolExecutor,
        messageRepository = messageRepository,
        answerOriginStore = ChatAnswerOriginStore(),
        conversationStore = conversationStore,
        sendScope = sendScope,
        draft = draft
    )

    /** sendPrompt ждёт [gate]; [finished] — дошёл ли запрос до конца, а не был отменён. */
    private fun suspendSendUntil(gate: CompletableDeferred<Unit>, finished: () -> Unit) {
        coEvery {
            sendPrompt.invoke(any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            gate.await()
            finished()
            Resource.Success(PromptExecutionResult.DirectAnswer("ответ"))
        }
    }

    @Test
    fun `leaving the chat while OMNIX thinks does not cancel the request`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var finished = false
        suspendSendUntil(gate) { finished = true }
        val vm = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.sendTextMessage("какая погода?")
        testDispatcher.scheduler.advanceUntilIdle()
        // Экран чата закрыт: viewModelScope отменяется, как в onCleared.
        vm.viewModelScope.cancel()
        gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("запрос дошёл до сохранения ответа", finished)
        assertNull(sendScope.sendingConversationId.value)
    }

    @Test
    fun `an unsent message waits for the chat to be opened again`() = runTest {
        val first = createViewModel()
        first.onInputTextChanged("не дописал")
        ViewModelStore().apply { put("chat", first) }.clear()

        assertEquals("не дописал", createViewModel().uiState.value.inputText)
        assertEquals("черновик отдаётся один раз", "", createViewModel().uiState.value.inputText)
    }

    @Test
    fun `a photo that was not sent yet waits too`() = runTest {
        draft.keep(ChatDraft.Unsent(text = "", imageId = "photo-1"))
        val reopened = createViewModel()
        assertEquals("photo-1", reopened.uiState.value.pendingImageId)
        ViewModelStore().apply { put("chat", reopened) }.clear()

        assertEquals("photo-1", createViewModel().uiState.value.pendingImageId)
    }

    @Test
    fun `a reopened chat shows thinking for the request still in flight`() = runTest {
        val gate = CompletableDeferred<Unit>()
        suspendSendUntil(gate) {}
        val first = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        first.sendTextMessage("какая погода?")
        testDispatcher.scheduler.advanceUntilIdle()
        first.viewModelScope.cancel()

        val reopened = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(reopened.uiState.value.isSending)
        assertEquals(conversationStore.currentId.value, reopened.uiState.value.sendingConversationId)

        gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(reopened.uiState.value.isSending)
        assertNull(reopened.uiState.value.sendingConversationId)
    }

    // ------------------------------------------------ ответ по мере готовности

    private fun message(id: Long, role: MessageRole, text: String) = Message(id = id, role = role, text = text)

    /** 26.12: модель на телефоне пишет ответ несколько секунд — первое предложение видно сразу. */
    @Test
    fun `sentences appear while the phone model is still writing`() = runTest {
        val feed = MutableStateFlow(emptyList<Message>())
        every { getChatHistory() } returns feed
        val gate = CompletableDeferred<Unit>()
        coEvery { sendPrompt.invoke(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            feed.value = listOf(message(1, MessageRole.USER, "как дела у моря"))
            val say = arg<((String) -> Unit)?>(6)!!
            say("Тихо.")
            say("Волн нет.")
            gate.await()
            feed.value += message(2, MessageRole.ASSISTANT, "Тихо. Волн нет.")
            Resource.Success(PromptExecutionResult.DirectAnswer("Тихо. Волн нет."))
        }
        val vm = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        vm.sendTextMessage("как дела у моря")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("Тихо. Волн нет.", vm.uiState.value.liveAnswer)
        assertTrue(vm.uiState.value.isSending)

        gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertNull("сохранённый ответ занял место начала", vm.uiState.value.liveAnswer)
        assertEquals(2, vm.uiState.value.messages.size)
    }

    @Test
    fun `a stopped answer leaves nothing behind`() = runTest {
        coEvery { sendPrompt.invoke(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            arg<((String) -> Unit)?>(6)!!("Тихо.")
            awaitCancellation()
        }
        val vm = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        vm.sendTextMessage("как дела у моря")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("Тихо.", vm.uiState.value.liveAnswer)

        vm.stopSending()
        testDispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.uiState.value.liveAnswer)
        assertFalse(vm.uiState.value.isSending)
    }

    @Test
    fun `the first letter opens the way to the answer`() = runTest {
        val vm = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 0) { sendPrompt.getReady(any()) }
        vm.onInputTextChanged("к")
        vm.onInputTextChanged("ка")
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { sendPrompt.getReady(RequestSource.CHAT) }
    }

    // ------------------------------------------------ «Повторить» (A5-4)

    @Test
    fun `retry keeps the typed draft and replaces the failed pair`() = runTest {
        coEvery {
            sendPrompt.invoke(any(), any(), any(), any(), any(), any(), any())
        } returns Resource.Success(PromptExecutionResult.DirectAnswer("ответ"))
        val vm = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onInputTextChanged("черновик")

        vm.resend("какая погода?", listOf(1L, 2L))
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("черновик", vm.uiState.value.inputText)
        assertFalse(vm.uiState.value.isSending)
        coVerify { messageRepository.deleteMessageById(1L) }
        coVerify { messageRepository.deleteMessageById(2L) }
        coVerify { sendPrompt.invoke("какая погода?", any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `retry is ignored while a request is in flight`() = runTest {
        val gate = CompletableDeferred<Unit>()
        suspendSendUntil(gate) {}
        val vm = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        vm.sendTextMessage("первый")
        testDispatcher.scheduler.advanceUntilIdle()

        vm.resend("второй", listOf(1L, 2L))
        gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { sendPrompt.invoke("второй", any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { messageRepository.deleteMessageById(any()) }
    }
}
