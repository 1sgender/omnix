package com.omnix.assistant.agent.memory.v2.recall

import com.omnix.assistant.agent.memory.v2.HiddenFact
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Где лежит список скрытого. null при чтении — файл есть, но прочитать его нельзя. */
interface HiddenStorage {
    fun load(): List<HiddenSpan>?
    fun save(spans: List<HiddenSpan>)
}

/** Одна просьба человека и сколько мест она закрыла — строка экрана «Память». */
data class HiddenRequest(val requestTurnId: Long, val kind: RequestKind, val topic: String, val createdAt: Long, val places: Int)

/**
 * Что человек попросил не вспоминать. Скрытое не удаляется: запись лежит на телефоне,
 * вернуть её можно на экране «Память» (правило владельца 23.12 — память не удаляет никто сам).
 */
class HiddenMemory(private val storage: HiddenStorage) {
    private val lock = Any()
    private val _spans = MutableStateFlow<List<HiddenSpan>>(emptyList())
    val spans: StateFlow<List<HiddenSpan>> = _spans.asStateFlow()

    /**
     * false — список скрытого не читается. Тогда прошлые разговоры не используются совсем:
     * лучше не вспомнить, чем упомянуть то, о чём просили молчать.
     */
    @Volatile
    var readable: Boolean = false
        private set
    private var loaded = false

    @Volatile
    private var restoring = false

    /** Можно ли сейчас вспоминать: список читается и память не возвращается из копии. */
    val usable: Boolean get() = readable && !restoring

    /** Пока из копии возвращаются записи, скрытые среди них ещё не отмечены — памятью не пользуемся. */
    suspend fun <T> whileRestoring(block: suspend () -> T): T {
        restoring = true
        return try {
            block()
        } finally {
            restoring = false
        }
    }

    fun load(): HiddenMemory {
        synchronized(lock) {
            if (loaded) return this
            loaded = true
            val stored = storage.load()
            readable = stored != null
            _spans.value = stored.orEmpty()
        }
        return this
    }

    fun words(): HiddenWords = HiddenWords(load().spans.value)

    /** Факты памяти, которые сейчас нельзя использовать; null — список не читается, нельзя никакие. */
    fun facts(): Set<Long>? = if (load().usable) factIds() else null

    private fun factIds(): Set<Long> = spans.value.filter { it.active && it.turnId < 0 }.mapTo(HashSet()) { -it.turnId }

    /** Скрытые записи памяти для копии; null — список не читается: копия без него раскрыла бы скрытое. */
    fun factsToCopy(): List<HiddenFact>? = if (!load().readable) null else
        spans.value.filter { it.active && it.turnId < 0 }.distinctBy { it.turnId }
            .map { HiddenFact(-it.turnId, it.kind, it.topic, it.createdAt, it.requestTurnId) }

    /** Скрытое в разговорах — для копии; null, как и у [factsToCopy]: без списка копия раскрыла бы скрытое. */
    fun talksToCopy(): List<HiddenSpan>? = if (!load().readable) null else spans.value.filter { it.active && it.turnId > 0 }

    /** Скрытое из копии: номера реплик и записей — уже этого телефона. */
    fun hideCopied(spans: List<HiddenSpan>) {
        if (spans.isEmpty()) return
        update { all ->
            var id = all.maxOfOrNull { it.id } ?: 0L
            all + spans.map { it.copy(id = ++id) }
        }
    }

    /** Отложенные «на потом»: по одной записи на просьбу. */
    fun holds(): List<HiddenSpan> = load().spans.value.filter { it.active && it.kind == RequestKind.HOLD }.distinctBy { it.requestTurnId }

    fun requests(): List<HiddenRequest> = load().spans.value.filter { it.active }.groupBy { it.requestTurnId }.map { (request, spans) ->
        val first = spans.first()
        HiddenRequest(request, first.kind, first.topic, first.createdAt, spans.count { it.turnId != request }.coerceAtLeast(1))
    }.sortedByDescending { it.createdAt }

    /**
     * [change] получает текущий список и возвращает новый. Запись на диск — внутри; нечитаемый
     * файл не перезаписывается: ключ может вернуться, а с ним и прежние просьбы.
     */
    fun update(change: (List<HiddenSpan>) -> List<HiddenSpan>) {
        load()
        synchronized(lock) {
            val next = change(_spans.value)
            if (next == _spans.value) return
            if (readable) storage.save(next)
            _spans.value = next
        }
    }

    /** «Вернуть» на экране «Память». */
    fun restore(requestTurnId: Long) = update { all -> all.filterNot { it.requestTurnId == requestTurnId } }

    /** Человек сам снова рассказал о факте — значит, запрет на него снят. */
    fun retoldFacts(factIds: Set<Long>) {
        if (factIds.isEmpty() || factIds().none { it in factIds }) return
        update { all -> all.filterNot { it.turnId < 0 && -it.turnId in factIds } }
    }

    /** Реплики удалили из истории — их слова не должны жить и здесь. */
    fun forgetTurns(gone: Set<Long>) {
        if (gone.isEmpty()) return
        update { all -> all.filterNot { it.turnId in gone || it.requestTurnId in gone && it.turnId == it.requestTurnId } }
    }

    /** Факты стёрли все разом — прятать среди них больше нечего. Заодно список снова читается. */
    fun forgetFacts() = reset { it.turnId < 0 }

    /** Историю чата стёрли целиком. */
    fun forgetTalks() = reset { it.turnId > 0 }

    private fun reset(gone: (HiddenSpan) -> Boolean) {
        load()
        synchronized(lock) {
            val next = _spans.value.filterNot(gone)
            storage.save(next)
            readable = true
            _spans.value = next
        }
    }
}
