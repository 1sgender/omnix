package com.omnix.assistant.agent.memory.v2.recall

import com.omnix.assistant.agent.memory.v2.MemoryPrivacy
import com.omnix.assistant.agent.memory.v2.MemoryText
import com.omnix.assistant.agent.memory.v2.Predicates
import com.omnix.assistant.agent.memory.v2.Sensitivity
import com.omnix.assistant.domain.chat.SmallTalk
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** История чата, как её видит память: реплики человека и ответы OMNIX, без служебных строк. */
interface SaidLog {
    suspend fun turns(): List<SaidTurn>

    /** Меняется, когда в истории что-то добавили или удалили. */
    suspend fun stamp(): String

    /** Какие из этих реплик ещё есть в истории. */
    suspend fun existing(ids: Set<Long>): Set<Long>
}

/** Близость по смыслу (модель e5 на телефоне). */
fun interface SaidMeaning {
    /** Близость каждого куска к вопросу: косинус или null, если для куска её ещё нет. null вместо функции — модели нет. */
    suspend fun closeness(question: String, segments: List<SaidSegment>): ((SaidSegment) -> Float?)?

    companion object {
        /** Только слова. */
        val None = SaidMeaning { _, _ -> null }
    }
}

/**
 * Что сказано в прошлых разговорах — под этот вопрос.
 *
 * @param cloud можно отдать облачной модели.
 * @param localOnly здоровье, деньги, документы: только модели на телефоне.
 * @param quote прямой вопрос о личном, на который телефон отвечает сам словами человека.
 */
data class SaidExcerpts(val cloud: String = "", val localOnly: String = "", val quote: SaidSegment? = null)

/** Сколько символов прошлых разговоров уходит модели. */
data class RecallBudget(
    /** Человек просит вспомнить: «что я говорил про отпуск». */
    val asked: Int,
    /** Обычный вопрос, в котором прошлое может помочь. */
    val hint: Int
)

/** Память о разговорах: находит сказанное раньше, минуя скрытое. Всё на телефоне. */
class SaidMemory(
    private val log: SaidLog,
    private val hidden: HiddenMemory,
    private val meaning: SaidMeaning = SaidMeaning.None,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private class Snapshot(
        val stamp: String,
        val spans: List<HiddenSpan>,
        val usable: Boolean,
        val said: List<SaidTurn>,
        val reading: HiddenWords.Reading,
        val visible: MutableList<SaidTurn>,
        val index: SaidIndex
    )

    private val mutex = Mutex()
    private var snapshot: Snapshot? = null

    /** История без скрытого и поиск по ней. Новая реплика добавляется, заново всё читается, только если изменилось прежнее. */
    private suspend fun current(): Snapshot {
        val stamp = log.stamp()
        val spans = hidden.load().spans.value
        val usable = hidden.usable
        val before = snapshot?.takeIf { it.spans === spans && it.usable == usable }
        if (before?.stamp == stamp) return before
        val said = if (usable) log.turns() else emptyList()
        if (before != null && said.size >= before.said.size && said.firstOrNull() == before.said.firstOrNull() &&
            before.said.lastOrNull() == said.getOrNull(before.said.lastIndex)
        ) {
            val added = said.drop(before.said.size).mapNotNull { before.reading.next(it) }
            before.visible += added
            before.index.add(added)
            return Snapshot(stamp, spans, before.usable, said, before.reading, before.visible, before.index).also { snapshot = it }
        }
        dropDeleted(spans)
        val reading = hidden.words().Reading()
        val visible = said.mapNotNullTo(ArrayList()) { reading.next(it) }
        return Snapshot(stamp, hidden.spans.value, usable, said, reading, visible, SaidIndex(visible)).also { snapshot = it }
    }

    private suspend fun dropDeleted(spans: List<HiddenSpan>) {
        val ids = spans.flatMapTo(HashSet()) { listOf(it.turnId, it.requestTurnId) }.filterTo(HashSet()) { it > 0 }
        if (ids.isNotEmpty()) hidden.forgetTurns(ids - log.existing(ids))
    }

    /** Подготовить поиск заранее: первый разбор долгой истории на слабом телефоне занимает секунды. */
    suspend fun prepare() {
        mutex.withLock { current() }
    }

    suspend fun turns(): List<SaidTurn> = mutex.withLock { current().visible.toList() }

    suspend fun search(text: String): List<FoundSegment> = mutex.withLock {
        val index = current().index
        index.search(text, meaning.closeness(text, index.segments))
    }

    /**
     * @param skip реплики, которые модель и так видит: сам вопрос и последние сообщения чата.
     * @param about по чему искать: для «а где он жил раньше?» — вместе с прошлым вопросом.
     */
    suspend fun recall(question: String, skip: Set<Long>, cloud: RecallBudget, local: RecallBudget, about: String = question): SaidExcerpts {
        // На «привет» вспоминать нечего: иначе находится любая старая реплика с этим словом.
        if (SmallTalk.isOnly(question)) return SaidExcerpts()
        val asked = RecallQuestion.of(question).asksToRecall
        val floor = if (asked) ASKED_RELEVANCE else HINT_RELEVANCE
        val found = search(about).asSequence().filter { it.segment.turn.id !in skip && it.relevance >= floor }.take(BEST).toList()
        if (found.isEmpty()) return SaidExcerpts()
        val (secret, open) = found.partition { sensitive(it.segment.text) }
        fun text(list: List<FoundSegment>, budget: RecallBudget) =
            RecallContext.render(RecallContext.select(list, if (asked) budget.asked else budget.hint), nowMs())
        // Лучшее — о личном, что в облако не уходит: облачная модель ответила бы «не знаю», хотя телефон знает.
        val best = found.first()
        val quote = best.segment.takeIf { asked && question.length <= SHORT_QUESTION && best.segment.turn.byUser && best.relevance >= QUOTE_RELEVANCE && secret.isNotEmpty() && best == secret.first() }
        return SaidExcerpts(text(open, cloud), text(secret, local), quote)
    }

    /**
     * Что человек сам говорил об этом: ответ его же словами, когда облако молчит (аудит 25.12: про
     * переезд брата рассказали в чате, а «где живёт мой брат» без связи отвечало ошибкой).
     * Последнее сказанное; на вопрос о прошлом — два последних раза. Старое впереди.
     */
    suspend fun told(question: String, about: String = question): List<SaidSegment> {
        val asked = DirectQuestion(question, about)
        if (!asked.isAnswerable || !asked.isPersonal) return emptyList()
        return mutex.withLock { current().index.search(asked.topic) }.asSequence().take(BEST).map { it.segment }
            .filter { it.turn.byUser && !RecallQuestion.startsAsQuestion(it.text) && asked.isAnsweredByWords(it.text) && !sensitive(it.text) }
            .sortedWith(compareByDescending<SaidSegment> { it.turn.atMs }.thenByDescending { it.turn.id })
            .distinctBy { MemoryText.normalize(it.text) }
            .take(if (asked.asksAboutPast) TOLD_ABOUT_PAST else 1)
            .toList().asReversed()
    }

    companion object {
        fun sensitive(text: String): Boolean = MemoryPrivacy.classify(Predicates.NOTE, text, "") == Sensitivity.SENSITIVE

        /** Больше в самый большой объём всё равно не поместится. */
        private const val BEST = 80
        private const val TOLD_ABOUT_PAST = 2
        private const val ASKED_RELEVANCE = 0.05f
        private const val HINT_RELEVANCE = 0.5f
        private const val QUOTE_RELEVANCE = 0.6f

        /** Длиннее — уже поручение («напиши письмо с этими данными»), одной цитатой не ответить. */
        private const val SHORT_QUESTION = 90
    }
}
