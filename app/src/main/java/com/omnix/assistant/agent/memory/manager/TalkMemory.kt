package com.omnix.assistant.agent.memory.manager

import com.omnix.assistant.agent.fast.FastCommandRouter
import com.omnix.assistant.agent.fast.FastRouteResult
import com.omnix.assistant.agent.memory.v2.recall.HandledRequest
import com.omnix.assistant.agent.memory.v2.recall.HiddenMemory
import com.omnix.assistant.agent.memory.v2.recall.MemoryAsk
import com.omnix.assistant.agent.memory.v2.recall.MemoryRequests
import com.omnix.assistant.agent.memory.v2.recall.RecallBudget
import com.omnix.assistant.agent.memory.v2.recall.RecallQuestion
import com.omnix.assistant.agent.memory.v2.recall.SaidExcerpts
import com.omnix.assistant.agent.memory.v2.recall.SaidMemory
import com.omnix.assistant.agent.memory.v2.recall.SaidTurn
import com.omnix.assistant.agent.memory.v2.store.MemorySettingsStore
import com.omnix.assistant.agent.memory.v2.store.RoomSaidLog
import com.omnix.assistant.data.local.entity.toEntity
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Память для модели под один вопрос. */
data class TalkContext(val cloud: String, val localOnly: String, val quote: SaidTurn? = null)

/** Память о разговорах для чата и голоса: просьбы «забудь …» и сказанное раньше. */
interface TalkMemory {
    /** Есть ли в реплике просьба к памяти; она уже выполнена, когда функция вернулась. */
    suspend fun onUserTurn(message: Message): HandledRequest? = null

    /** Есть ли в реплике просьба к памяти. Только смотрит, ничего не выполняя. */
    fun hasMemoryRequest(text: String): Boolean = false

    /** Реплика без того, что просили не запоминать; null — запоминать нечего. */
    fun toRemember(message: Message): String? = message.text

    /** История для модели без скрытого. */
    fun visible(history: List<Message>): List<Message> = history

    /**
     * К найденным фактам добавляет сказанное в прошлых разговорах, в пределах обещанного объёма.
     * [about] — по чему искать: вопрос, который ссылается на прошлый, ищется вместе с ним.
     */
    suspend fun context(question: String, facts: Pair<String, String>, skip: Set<Long>, about: String = question): TalkContext =
        TalkContext(facts.first, facts.second)

    /** Что человек сам говорил об этом: облако молчит, отвечают его же слова. Старое впереди. */
    suspend fun told(question: String, about: String = question): List<SaidTurn> = emptyList()

    /** Ответ из облака пришёл — можно доразобрать просьбы, принятые без интернета. */
    fun onCloudAnswered() = Unit

    object None : TalkMemory
}

@Singleton
class OmnixTalkMemory @Inject constructor(
    private val said: SaidMemory,
    private val hidden: HiddenMemory,
    private val requests: MemoryRequests,
    private val settings: MemorySettingsStore,
    private val commands: FastCommandRouter
) : TalkMemory {

    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        // Разобрать историю, пока человек ещё не спросил: на слабом телефоне это секунды.
        background.launch {
            delay(AFTER_START_MS)
            said.prepare()
        }
    }

    override suspend fun onUserTurn(message: Message): HandledRequest? = withContext(Dispatchers.Default) {
        // «Удали будильник», «убери звук» — команды телефону: ждать ради них разбора просьбы незачем.
        if (isCommand(message.text)) return@withContext null
        val turn = RoomSaidLog.turnOf(message.toEntity()) ?: return@withContext null
        requests.handle(turn)
    }

    override fun hasMemoryRequest(text: String): Boolean = MemoryAsk.of(SaidTurn(id = 0, conversationId = 0, atMs = 0, text = text)) != null

    private fun isCommand(text: String): Boolean = (commands.route(text) as? FastRouteResult.HandledLocally)?.toolCall != null

    override fun toRemember(message: Message): String? {
        val turn = RoomSaidLog.turnOf(message.toEntity()) ?: return null
        return hidden.words().visible(turn)
    }

    override fun visible(history: List<Message>): List<Message> {
        val words = hidden.words()
        if (words.isEmpty) return history
        val turns = history.map { SaidTurn(it.id, it.conversationId, it.timestamp, it.text, it.role == MessageRole.USER) }
        val kept = words.visible(turns).associateBy { it.id }
        return history.mapNotNull { message -> kept[message.id]?.let { if (it.text == message.text) message else message.copy(text = it.text) } }
    }

    override suspend fun context(question: String, facts: Pair<String, String>, skip: Set<Long>, about: String): TalkContext = withContext(Dispatchers.Default) {
        val prefs = settings.current()
        if (!prefs.enabled || isCommand(question)) return@withContext TalkContext(facts.first, facts.second)
        val asked = RecallQuestion.of(question).asksToRecall
        val limit = MemoryLimit(CLOUD_CHARS)
        val known = limit.facts(facts.first, asked)
        val room = limit.room(known)
        val cloud = if (prefs.cloudPersonal) RecallBudget(room, minOf(room, HINT_CHARS)) else RecallBudget(0, 0)
        // Первый разбор долгой истории идёт в фоне: ответ его не ждёт, следующий вопрос уже получит прошлое.
        val search = background.async { said.recall(question, skip, cloud, RecallBudget(LOCAL_ASKED, HINT_CHARS), about) }
        val excerpts = withTimeoutOrNull(if (asked) WAIT_ASKED_MS else WAIT_HINT_MS) { search.await() } ?: SaidExcerpts()
        TalkContext(join(known, excerpts.cloud), join(facts.second, excerpts.localOnly), excerpts.quote?.let { it.turn.copy(text = it.text) })
    }

    override suspend fun told(question: String, about: String): List<SaidTurn> = withContext(Dispatchers.Default) {
        if (!settings.current().enabled) emptyList() else said.told(question, about).map { it.turn.copy(text = it.text) }
    }

    override fun onCloudAnswered() {
        if (hidden.spans.value.none { it.rough }) return
        background.launch { requests.refine() }
    }

    private fun join(vararg parts: String): String = parts.filter { it.isNotBlank() }.joinToString("\n")

    private companion object {
        /** Сколько символов памяти уходит в облако с одним вопросом — это число названо в политике конфиденциальности. */
        const val CLOUD_CHARS = 1_600
        const val HINT_CHARS = 400
        const val LOCAL_ASKED = 2_400
        const val AFTER_START_MS = 8_000L
        const val WAIT_ASKED_MS = 6_000L
        const val WAIT_HINT_MS = 1_000L
    }
}

/** Делит обещанный объём между записанными фактами и цитатами из разговоров. */
class MemoryLimit(private val chars: Int) {
    /** Просят вспомнить разговор — фактам остаётся меньшая часть. Строки не обрываются посередине. */
    fun facts(text: String, asked: Boolean): String = lines(text, if (asked) chars * FACTS_WHEN_ASKED / 100 else chars)

    fun room(facts: String): Int = (chars - facts.length - 1).coerceAtLeast(0)

    private fun lines(text: String, budget: Int): String {
        if (text.length <= budget) return text
        val kept = ArrayList<String>()
        var used = 0
        for (line in text.lines()) {
            if (used + line.length + 1 > budget) break
            kept += line
            used += line.length + 1
        }
        return kept.joinToString("\n")
    }

    private companion object {
        const val FACTS_WHEN_ASKED = 40
    }
}
