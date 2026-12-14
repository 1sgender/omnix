package com.omnix.assistant.agent.engine

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Остаток многошагового плана, который ждёт подтверждения одного шага.
 *
 * План «отправь SMS маме и сделай громче»: на SMS цикл останавливается и спрашивает «Отправить?».
 * Раньше после «да» выполнялось только SMS, а «громче» пропадало молча (аудит 13.12). Теперь цикл
 * кладёт остаток сюда по callId шага с подтверждением, а голос и чат после успешного подтверждения
 * забирают его и выполняют.
 */
@Singleton
class PlanContinuation @Inject constructor() {

    private class Entry(val createdAt: Long, val run: suspend () -> String)

    private val pending = ConcurrentHashMap<String, Entry>()

    fun put(callId: String, now: Long = System.currentTimeMillis(), run: suspend () -> String) {
        pending.entries.removeIf { now - it.value.createdAt > TTL_MS }
        pending[callId] = Entry(now, run)
    }

    /** Остаток после подтверждённого шага, один раз; отказ от шага — [drop]. */
    fun take(callId: String, now: Long = System.currentTimeMillis()): (suspend () -> String)? {
        val entry = pending.remove(callId) ?: return null
        return entry.run.takeIf { now - entry.createdAt <= TTL_MS }
    }

    fun drop(callId: String) {
        pending.remove(callId)
    }

    private companion object {
        /** Подтверждение ждут минуты, не часы: старый план — уже не намерение человека. */
        const val TTL_MS = 10L * 60 * 1000
    }
}
