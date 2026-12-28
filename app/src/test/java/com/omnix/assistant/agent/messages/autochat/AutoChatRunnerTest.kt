package com.omnix.assistant.agent.messages.autochat

import com.omnix.assistant.agent.messages.IncomingMessage
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.ParsedMessage
import com.omnix.assistant.agent.messages.ReplyChannel
import com.omnix.assistant.domain.models.Message
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutoChatRunnerTest {

    private val store = IncomingMessageStore()
    private val state = AutoChatState()
    private val sent = ArrayList<String>()
    private val asked = ArrayList<Pair<Int, String>>()
    private var answer: String? = "Всё хорошо!"
    private var time = 1_000_000L
    private val view = RecordingView()

    private class RecordingView : AutoChatView {
        val log = ArrayList<String>()
        override suspend fun onStarted(session: AutoChatSession) { log += "start ${session.label}" }
        override suspend fun onExchange(session: AutoChatSession, theirs: String, ours: String) { log += "$theirs -> $ours" }
        override suspend fun onProblem(session: AutoChatSession, theirs: String) { log += "problem $theirs" }
        override fun onAskWho(session: AutoChatSession, message: IncomingMessage) { log += "who ${message.sender}" }
        override suspend fun onEnded(session: AutoChatSession, end: AutoChatEnd) { log += "end $end" }
    }

    private fun TestScope.runner() = AutoChatRunner(
        store = store, state = state,
        brain = AutoChatBrain { _, history: List<Message>, text -> asked += history.size to text; answer },
        view = view, dispatcher = StandardTestDispatcher(testScheduler), now = { time }
    )

    private fun post(sender: String, text: String, key: String = sender, group: String? = null, app: MessengerApp = MessengerApp.TELEGRAM) {
        time += 1_000
        store.onPosted(key, app, group, listOf(ParsedMessage(sender, text, time)), ReplyChannel { sent.add(it) }, nowMs = time)
    }

    private fun TestScope.settle() { advanceTimeBy(AutoChatRunner.QUIET_MS + 100); runCurrent() }

    private suspend fun AutoChatRunner.startWith(name: String, app: MessengerApp? = MessengerApp.TELEGRAM, introduced: Boolean = false) =
        start(AutoChatRequest(name, app, null), store.findTarget(name, app), conversationId = 7, introduced = introduced)

    @Test
    fun `waiting messages are answered together and the first answer says it is an assistant`() = runTest {
        post("Zyrokomek", "Привет")
        post("Zyrokomek", "Как дела?")
        runner().startWith("zyrokomek")
        settle()

        assertEquals(listOf(0 to "Привет\nКак дела?"), asked)
        assertEquals(1, sent.size)
        assertTrue(sent[0], sent[0].contains("ИИ-ассистент") && sent[0].endsWith("Всё хорошо!"))

        post("Zyrokomek", "А ты кто?")
        settle()
        assertEquals("Всё хорошо!", sent[1])
        assertEquals("диалог уходит модели", 2, asked[1].first)
        assertEquals(2, state.session.value?.replies)
        runner().stop()
    }

    @Test
    fun `with nothing to answer OMNIX says hello first`() = runTest {
        post("Merdan", "Salam, nähili?")
        store.markHeard(store.unheard().map { it.id })
        runner().startWith("Merdan")
        settle()
        assertEquals(1, sent.size)
        assertTrue("на языке собеседника", sent[0].startsWith("Salam! Men OMNIX"))
        assertTrue(asked.isEmpty())
        runner().stop()
    }

    /** «Напиши ему «ты где?», а дальше общайся сам»: здороваться после слов человека незачем. */
    @Test
    fun `after the words of the person OMNIX waits and then says who it is`() = runTest {
        post("Давут", "Салам")
        store.markHeard(store.unheard().map { it.id })
        val request = AutoChatRequest("Давут", MessengerApp.TELEGRAM, null, firstText = "Ты где?")
        runner().start(request, store.findTarget("Давут", null), conversationId = 7, introduced = false, said = "Ты где?")
        settle()
        assertTrue("первое сообщение уже ушло, второго быть не должно", sent.isEmpty())
        assertTrue(view.log.contains(" -> Ты где?"))

        post("Давут", "Еду домой")
        settle()
        assertEquals("ИИ видит, что ему написали", listOf(1 to "Еду домой"), asked)
        assertTrue(sent.single(), sent.single().contains("ИИ-ассистент"))
        runner().stop()
    }

    @Test
    fun `other people and groups are never answered`() = runTest {
        post("Zyrokomek", "Привет")
        val runner = runner()
        runner.startWith("zyrokomek")
        settle()
        post("Мама", "Ты где?")
        post("Zyrokomek", "Всем привет", key = "group", group = "Друзья")
        post("Zyrokomek", "Привет", key = "wa", app = MessengerApp.WHATSAPP)
        settle()
        assertEquals(1, sent.size)
        runner.stop()
    }

    @Test
    fun `a nickname that does not match the name asks who it is`() = runTest {
        val runner = runner()
        runner.startWith("zyrokomek", introduced = true)
        runCurrent()
        post("Зыро", "Привет")
        settle()
        assertTrue(sent.isEmpty())
        assertTrue(view.log.contains("who Зыро"))

        runner.confirmWho("Зыро")
        settle()
        assertEquals(listOf("Всё хорошо!"), sent)
        assertEquals("Зыро", state.session.value?.label)
        runner.stop()
    }

    @Test
    fun `a person without a contact is recognised by the phone number`() = runTest {
        val runner = runner()
        runner.startWith("865123456", app = MessengerApp.WHATSAPP, introduced = true)
        runCurrent()
        post("+993 61 00-00-00", "Привет", app = MessengerApp.WHATSAPP)
        settle()
        assertTrue(sent.isEmpty())
        post("+993 65 12-34-56", "Это я", app = MessengerApp.WHATSAPP)
        settle()
        assertEquals(listOf("Всё хорошо!"), sent)
        runner.stop()
    }

    @Test
    fun `stop ends the chat at once`() = runTest {
        post("Zyrokomek", "Привет")
        val runner = runner()
        runner.startWith("zyrokomek")
        settle()
        post("Zyrokomek", "Ещё вопрос")
        assertEquals(1, runner.stop()?.replies)
        settle()
        assertEquals(1, sent.size)
        assertFalse(state.active)
        assertNull(runner.stop())
        assertTrue(view.log.contains("end USER"))
    }

    @Test
    fun `no answer from the model is shown, not invented`() = runTest {
        post("Zyrokomek", "Привет")
        answer = null
        val runner = runner()
        runner.startWith("zyrokomek")
        settle()
        advanceTimeBy(AutoChatRunner.RETRY_MS + 100)
        runCurrent()
        assertEquals("одна повторная попытка", 2, asked.size)
        assertTrue(sent.isEmpty())
        assertTrue(view.log.contains("problem Привет"))
        runner.stop()
    }

    @Test
    fun `the chat stops by itself after the limit`() = runTest {
        post("Zyrokomek", "Привет")
        val runner = runner()
        runner.startWith("zyrokomek")
        settle()
        state.set(state.session.value!!.copy(replies = AutoChatRunner.MAX_REPLIES - 1))
        post("Zyrokomek", "Ещё")
        settle()
        assertFalse(state.active)
        assertTrue(view.log.contains("end LIMIT"))
    }

    @Test
    fun `the model learns the name but never the number`() {
        val session = AutoChatSession(contact = "+99365123456", app = MessengerApp.WHATSAPP, topic = null, conversationId = 7, startedAt = 0)
        assertFalse(AutoChatRules.prompt(session).contains("993"))
        assertTrue(AutoChatRules.prompt(session.copy(contact = "Давут")).contains("с человеком («Давут») по поручению"))
    }

    @Test
    fun `rules keep only a plain message`() {
        assertNull(AutoChatRules.clean("{\"tool_calls\":[]}"))
        assertNull(AutoChatRules.clean("  "))
        assertEquals("Привет!", AutoChatRules.clean("«Привет!»"))
        assertTrue(AutoChatRules.clean("Слово. ".repeat(200))!!.length <= AutoChatRules.MAX_REPLY_CHARS)
    }
}
