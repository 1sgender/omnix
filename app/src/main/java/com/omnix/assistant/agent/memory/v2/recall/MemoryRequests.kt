package com.omnix.assistant.agent.memory.v2.recall

/** Кто читает просьбу: облачный ИИ. null — не ответил. */
fun interface RequestInterpreter {
    suspend fun ask(prompt: String): String?
}

/**
 * Просьба к памяти выполнена.
 *
 * @param complete кроме просьбы в реплике ничего нет: можно ответить сразу, без ИИ.
 */
data class HandledRequest(val kind: RequestKind, val complete: Boolean, val found: Boolean)

/**
 * «Забудь …», «не запоминай», «пока не используй», «можешь снова».
 *
 * Просьбу понимает ИИ: он видит её и реплики, похожие на её предмет, и называет точные слова.
 * Телефон проверяет каждую цитату по своей истории. ИИ недоступен — работает [OfflineResolver],
 * а разбор повторяется, когда связь вернётся.
 *
 * @param facts записи памяти как реплики с отрицательным номером: их просьба закрывает целиком.
 */
class MemoryRequests(
    private val said: SaidMemory,
    private val hidden: HiddenMemory,
    private val interpreter: RequestInterpreter,
    private val facts: suspend () -> List<SaidTurn> = { emptyList() }
) {
    /** @return null, если в реплике нет просьбы к памяти. */
    suspend fun handle(turn: SaidTurn): HandledRequest? {
        if (MemoryRequestGate.asksToEraseAll(turn.text)) return null
        val ask = MemoryAsk.of(turn) ?: return null
        val resolved = resolve(ask)
        val kind = resolved.first.kind ?: return null
        val complete = ask.sentences.joinToString(" ").length + PUNCTUATION >= turn.text.trim().length &&
            turn.text.length <= if (kind == RequestKind.DO_NOT_KEEP) SHORT_ONLY else ONLY_REQUEST
        val before = hidden.holds().size
        hidden.update { HiddenRules.apply(it, ask, resolved.first, rough = resolved.second) }
        val found = if (kind == RequestKind.RELEASE) hidden.holds().size < before else resolved.first.hide.isNotEmpty()
        return HandledRequest(kind, complete, found)
    }

    /** Просьбы, разобранные без ИИ: спросить его теперь. */
    suspend fun refine() {
        val rough = hidden.load().spans.value.filter { it.rough }.map { it.requestTurnId }.distinct().filter { retries.getOrDefault(it, 0) < RETRIES }
        for (id in rough) {
            // Скрытая просьба в самой истории уже не видна, поэтому текст берётся из неё же.
            val span = hidden.spans.value.firstOrNull { it.requestTurnId == id } ?: continue
            val ask = MemoryAsk.of(SaidTurn(id, 0, span.createdAt, span.topic)) ?: continue
            retries.merge(id, 1, Int::plus)
            val (resolved, stillRough) = resolve(ask, retry = true)
            if (stillRough) return
            hidden.update { all -> HiddenRules.apply(all, ask, merged(resolved, all.filter { it.requestTurnId == id })) }
        }
    }

    /** ИИ видит историю уже без скрытого, поэтому найденное телефоном остаётся скрытым. */
    private fun merged(resolved: ResolvedRequest, hiddenNow: List<HiddenSpan>): ResolvedRequest =
        if (resolved.kind == null || resolved.kind == RequestKind.RELEASE) resolved
        else resolved.copy(hide = resolved.hide + hiddenNow.filter { it.turnId != it.requestTurnId }.map { it.turnId to it.quote })

    private suspend fun resolve(ask: MemoryAsk, retry: Boolean = false): Pair<ResolvedRequest, Boolean> {
        val history = said.turns().filter { it.id != ask.turn.id && it.atMs <= ask.turn.atMs }
        val known = facts()
        val found = (said.search(ask.topic).filter { it.segment.turn.id != ask.turn.id && it.segment.turn.atMs <= ask.turn.atMs } +
            SaidIndex(known).search(ask.topic)).sortedByDescending { it.relevance }.take(BEST)
        // Деньги, здоровье, документы в облако не отправляются: такие строки телефон закрывает сам.
        val secret = found.filter { SaidMemory.sensitive(it.segment.text) }
        val open = history.takeLast(RequestResolver.RECENT).filterNot { SaidMemory.sensitive(it.text) }
        val lines = RequestResolver.lines(ask.turn, open, found - secret.toSet())
        val holds = hidden.holds()
        val answer = interpreter.ask(RequestResolver.prompt(ask.wording, lines, holds))?.let { RequestResolver.parse(it, lines, holds) }
        if (answer == null) return (if (retry) ResolvedRequest(null) else OfflineResolver.resolve(ask, history, found)) to true
        if (answer.kind == null || answer.kind == RequestKind.RELEASE) return answer to false
        val spread = RequestResolver.spread(HiddenRules.settle(answer, ask, history, found), history + known)
        val covered = spread.hide.map { (id, quote) -> id to if (id < 0) "" else quote } + OfflineResolver.matching(secret, ask.topic).map { (id, quote) -> id to if (id < 0) "" else quote }
        return answer.copy(hide = covered.distinct()) to false
    }

    /** Просьба, которую ИИ не может разобрать, не должна уходить к нему после каждого ответа. */
    private val retries = java.util.concurrent.ConcurrentHashMap<Long, Int>()

    private companion object {
        const val RETRIES = 3
        const val PUNCTUATION = 2

        /** Столько похожих кусков заведомо больше, чем помещается в вопрос к ИИ. */
        const val BEST = 120
        const val ONLY_REQUEST = 90
        const val SHORT_ONLY = 45
    }
}
