package com.omnix.assistant.agent.media.player

/**
 * Ссылка на звук живёт недолго, поэтому берётся прямо перед песней. Для следующей песни её можно
 * взять заранее, чтобы между песнями не было тишины, но старше [TTL_MS] она не используется.
 */
internal class StreamLinks(
    private val fetch: suspend (trackId: String) -> MusicResult<String>,
    private val nowMs: () -> Long
) {
    private class Prepared(val trackId: String, val url: String, val takenAt: Long)

    private var prepared: Prepared? = null

    /** Взять ссылку заранее; не вышло — её возьмёт [open]. */
    suspend fun prepare(trackId: String) {
        if (ready(trackId) != null) return
        val link = fetch(trackId) as? MusicResult.Ok ?: return
        prepared = Prepared(trackId, link.value, nowMs())
    }

    /**
     * Открыть звук песни: [start] получает ссылку и отвечает, заиграла ли она. null — играет.
     * Заготовленная ссылка не открылась — берём новую: старая могла протухнуть раньше срока.
     */
    suspend fun open(trackId: String, start: suspend (url: String) -> Boolean): MusicFailure? {
        val ready = ready(trackId)
        prepared = null
        if (ready != null && start(ready)) return null
        return when (val link = fetch(trackId)) {
            is MusicResult.Failed -> link.reason
            is MusicResult.Ok -> if (start(link.value)) null else MusicFailure.SOUND
        }
    }

    fun forget() {
        prepared = null
    }

    private fun ready(trackId: String): String? =
        prepared?.takeIf { it.trackId == trackId && nowMs() - it.takenAt < TTL_MS }?.url

    companion object {
        const val TTL_MS = 120_000L
    }
}

/**
 * Пробует песни подряд, начиная с [from]: у одной звук может не отдаться, но очередь целиком не
 * перебираем. null — играет, иначе причина последней неудачи.
 *
 * [isCurrent] — человек ещё ждёт эту музыку, а не включил тем временем другую.
 */
internal suspend fun playFirstPossible(
    from: Int,
    size: Int,
    nowMs: () -> Long,
    isCurrent: () -> Boolean,
    open: suspend (position: Int) -> MusicFailure?
): MusicFailure? {
    val startedAt = nowMs()
    var failure = MusicFailure.UNAVAILABLE
    for (position in from until minOf(size, from + MAX_ATTEMPTS)) {
        failure = open(position) ?: return null
        if (failure.stopsQueue || !isCurrent() || nowMs() - startedAt > LAST_ATTEMPT_MS) break
    }
    return failure
}

internal const val MAX_ATTEMPTS = 3

/** Позже новую песню не начинаем: вместе с поиском это должно уложиться в 50 с музыкального инструмента. */
internal const val LAST_ATTEMPT_MS = 15_000L
