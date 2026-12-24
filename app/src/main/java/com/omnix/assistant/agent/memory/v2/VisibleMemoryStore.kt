package com.omnix.assistant.agent.memory.v2

/**
 * Память без записей, которые человек попросил не вспоминать. Через неё идут поиск и контекст
 * для модели; экран «Память» и сами правила записи видят всё — ничего не удалено.
 *
 * @param hidden номера скрытых записей; null — список не прочитан, тогда не показывается ничего.
 */
class VisibleMemoryStore(private val all: MemoryStore, private val hidden: () -> Set<Long>?) : MemoryStore by all {

    override suspend fun get(id: Long): MemoryFact? = hidden()?.let { if (id in it) null else all.get(id) }

    override suspend fun find(subject: String?, predicate: String?, statuses: Set<FactStatus>): List<MemoryFact> {
        val skip = hidden() ?: return emptyList()
        val found = all.find(subject, predicate, statuses)
        return if (skip.isEmpty()) found else found.filterNot { it.id in skip }
    }

    /** Страница остаётся полной: неполную поиск считает последней. */
    override suspend fun page(statuses: Set<FactStatus>, afterId: Long, limit: Int): List<MemoryFact> {
        val skip = hidden() ?: return emptyList()
        if (skip.isEmpty()) return all.page(statuses, afterId, limit)
        val result = ArrayList<MemoryFact>(limit)
        var after = afterId
        while (result.size < limit) {
            val page = all.page(statuses, after, limit)
            if (page.isEmpty()) break
            page.filterNotTo(result) { it.id in skip }
            after = page.last().id
        }
        return result.take(limit)
    }
}
