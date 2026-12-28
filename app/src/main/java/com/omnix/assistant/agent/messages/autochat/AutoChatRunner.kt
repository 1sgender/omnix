package com.omnix.assistant.agent.messages.autochat

import android.util.Log
import com.omnix.assistant.agent.messages.IncomingMessage
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.messages.ReplyTarget
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Модель, которая придумывает ответ собеседнику. null — ответа нет (сеть, отказ). */
fun interface AutoChatBrain {
    suspend fun reply(session: AutoChatSession, history: List<Message>, text: String): String?
}

/** Почему переписка остановилась сама. */
enum class AutoChatEnd { USER, LIMIT, TIME }

/** Что видит пользователь: ход переписки в чате OMNIX и уведомление с кнопкой «Стоп». */
interface AutoChatView {
    suspend fun onStarted(session: AutoChatSession)
    suspend fun onExchange(session: AutoChatSession, theirs: String, ours: String)
    suspend fun onProblem(session: AutoChatSession, theirs: String)
    /** Написал кто-то, чьё имя не похоже на названное: это тот самый человек? */
    fun onAskWho(session: AutoChatSession, message: IncomingMessage)
    suspend fun onEnded(session: AutoChatSession, end: AutoChatEnd)
}

/**
 * Ведёт переписку с одним человеком вместо пользователя: ждёт его сообщений в уведомлениях,
 * отвечает через кнопку «Ответить» того же уведомления и показывает всё в чате OMNIX.
 * Останавливается по «стоп», по кнопке в уведомлении и сама — после [MAX_REPLIES] ответов
 * или [MAX_DURATION_MS], чтобы забытая переписка не шла вечно.
 */
class AutoChatRunner(
    private val store: IncomingMessageStore,
    private val state: AutoChatState,
    private val brain: AutoChatBrain,
    private val view: AutoChatView,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val answering = Mutex()
    private val lock = Any()
    private val waiting = ArrayList<IncomingMessage>()
    private val strangers = LinkedHashMap<String, IncomingMessage>()
    private val dialog = ArrayList<Message>()
    private var collectJob: Job? = null
    private var answerJob: Job? = null

    /**
     * Начинает переписку.
     * @param target чат, в который уже можно ответить; null — ждём, пока человек напишет.
     * @param introduced приветствие с «я ИИ-ассистент» уже отправлено или лежит в поле ввода.
     * @param said первое сообщение словами пользователя, которое уже ушло: здороваться сверх него незачем.
     */
    suspend fun start(
        request: AutoChatRequest,
        target: ReplyTarget?,
        conversationId: Long,
        introduced: Boolean,
        said: String? = null
    ): AutoChatSession {
        reset()
        val app = requireNotNull(target?.app ?: request.app) { "messenger is required" }
        val session = AutoChatSession(
            contact = request.contact, app = app, topic = request.topic, conversationId = conversationId,
            chatKey = target?.notificationKey, chatName = target?.label, introduced = introduced, startedAt = now()
        )
        state.set(session)
        collectJob = scope.launch { store.incoming.collect { onIncoming(it) } }
        view.onStarted(session)
        if (said != null) {
            remember(MessageRole.ASSISTANT, said)
            view.onExchange(session, "", said)
        } else if (target != null) {
            open(session, target)
        }
        return session
    }

    /** Человек уже писал и ждёт ответа — отвечаем; иначе здороваемся первыми. */
    private suspend fun open(session: AutoChatSession, target: ReplyTarget) {
        val unanswered = store.unheard(target.app).filter { session.matches(it) }
        if (unanswered.isNotEmpty()) {
            onIncoming(unanswered)
            return
        }
        val lastText = store.recent(target.app).lastOrNull { session.matches(it) }?.text
        val opening = AutoChatRules.opening(AutoChatRules.languageOf(lastText))
        if (store.channelFor(target)?.send(opening) == true) {
            state.set(session.copy(introduced = true))
            remember(MessageRole.ASSISTANT, opening)
            view.onExchange(session, "", opening)
        }
    }

    suspend fun stop(end: AutoChatEnd = AutoChatEnd.USER): AutoChatSession? {
        val session = state.session.value ?: return null
        reset()
        view.onEnded(session, end)
        return session
    }

    /** Пользователь подтвердил, что отправитель [notificationKey] — тот самый человек. */
    fun confirmWho(notificationKey: String) {
        val session = state.session.value ?: return
        val message = synchronized(lock) { strangers[notificationKey] } ?: return
        state.set(session.copy(chatKey = message.notificationKey, chatName = message.sender))
        onIncoming(listOf(message))
    }

    private fun reset() {
        collectJob?.cancel()
        answerJob?.cancel()
        synchronized(lock) {
            waiting.clear()
            strangers.clear()
            dialog.clear()
        }
        state.set(null)
    }

    private fun onIncoming(added: List<IncomingMessage>) {
        val session = state.session.value ?: return
        val mine = added.filter { session.matches(it) }
        if (mine.isEmpty()) {
            askAboutStranger(session, added)
            return
        }
        if (session.chatKey == null) {
            state.set(session.copy(chatKey = mine.last().notificationKey, chatName = mine.last().sender))
        }
        synchronized(lock) { waiting.addAll(mine) }
        // Люди пишут мысль несколькими сообщениями: отвечаем, когда человек замолчал.
        answerJob?.cancel()
        answerJob = scope.launch {
            delay(QUIET_MS)
            // Дальше не отменяется следующим сообщением: иначе ответ ушёл бы дважды или не ушёл вовсе.
            scope.launch { answering.withLock { answer() } }
        }
    }

    private fun askAboutStranger(session: AutoChatSession, added: List<IncomingMessage>) {
        if (session.chatKey != null) return
        val message = added.lastOrNull { it.app == session.app && it.conversation == null } ?: return
        val firstTime = synchronized(lock) { strangers.put(message.notificationKey, message) == null }
        if (firstTime) view.onAskWho(session, message)
    }

    private suspend fun answer() {
        val batch = synchronized(lock) { waiting.toList().also { waiting.clear() } }
        val session = state.session.value ?: return
        if (batch.isEmpty()) return
        if (now() - session.startedAt > MAX_DURATION_MS) {
            stop(AutoChatEnd.TIME)
            return
        }
        val theirs = batch.joinToString("\n") { it.text }
        val history = synchronized(lock) { dialog.takeLast(HISTORY_MESSAGES) }
        val answer = AutoChatRules.clean(ask(session, history, theirs))
        // Пока модель думала, пользователь мог сказать «стоп».
        val current = state.session.value?.takeIf { it.startedAt == session.startedAt } ?: return
        if (answer == null) {
            Log.w(TAG, "no reply from the model")
            view.onProblem(current, theirs)
            return
        }
        val ours = if (current.introduced) answer else AutoChatRules.introduction(AutoChatRules.languageOf(theirs)) + " " + answer
        val key = batch.last().notificationKey
        if (store.channelFor(ReplyTarget(key, current.app, current.label))?.send(ours) != true) {
            Log.w(TAG, "reply channel is gone")
            view.onProblem(current, theirs)
            return
        }
        store.markChatHeard(key)
        remember(MessageRole.USER, theirs)
        remember(MessageRole.ASSISTANT, ours)
        val updated = current.copy(introduced = true, replies = current.replies + 1, chatKey = key)
        state.set(updated)
        view.onExchange(updated, theirs, ours)
        if (updated.replies >= MAX_REPLIES) stop(AutoChatEnd.LIMIT)
    }

    private suspend fun ask(session: AutoChatSession, history: List<Message>, text: String): String? {
        brain.reply(session, history, text)?.let { return it }
        delay(RETRY_MS)
        return brain.reply(session, history, text)
    }

    private fun remember(role: MessageRole, text: String) {
        synchronized(lock) { dialog.add(Message(role = role, text = text, timestamp = now())) }
    }

    companion object {
        private const val TAG = "AutoChat"
        const val QUIET_MS = 3_500L
        const val RETRY_MS = 5_000L
        const val HISTORY_MESSAGES = 16
        const val MAX_REPLIES = 60
        const val MAX_DURATION_MS = 3 * 60 * 60 * 1000L
    }
}
