package com.omnix.assistant.agent.memory.v2

import kotlinx.coroutines.runBlocking

/** Категории сценариев бенчмарка Memory 2.0. */
enum class BenchCategory(val title: String) {
    EXTRACTION("Извлечение фактов"),
    PARAPHRASE("Перефразирование"),
    MULTILINGUAL("Мультиязычность"),
    UPDATE("Обновление фактов"),
    CONTRADICTION("Противоречия"),
    HISTORY("Историческая память"),
    GRAPH("Связи (Memory Graph)"),
    SEMANTIC("Смысловой поиск"),
    OLD_EVENTS("Давние события"),
    DEDUP("Дедупликация"),
    DELETE("Удаление"),
    PRIVACY("Конфиденциальность"),
    NEGATIVE("Не запоминать лишнее"),
    FEEDBACK("Обратная связь"),
    BACKUP("Резервная копия"),
    OFFLINE("Без интернета"),
    PERFORMANCE("Производительность")
}

/** Вид проверки — для метрик. */
enum class CheckKind { FACT, NO_FACT, UPDATE, TEMPORAL, RELATION, RETRIEVAL, RETRIEVAL_NEGATIVE, PRIVACY, DELETE, FEEDBACK, BACKUP, PERF }

data class CheckResult(
    val scenario: String,
    val category: BenchCategory,
    val language: String,
    val kind: CheckKind,
    val passed: Boolean,
    val detail: String,
    /** Для поиска: язык вопроса отличается от языка сказанного. */
    val crossLingual: Boolean = false,
    /** Для поиска: доля найденных фактов, относящихся к ожидаемому (Precision@K). */
    val precision: Float? = null
)

/**
 * Сценарий: последовательность реплик и проверок над чистой памятью в
 * [InMemoryMemoryStore] с управляемыми часами.
 */
class Scenario(val id: String, val category: BenchCategory, val language: String) {
    internal val steps = ArrayList<suspend (Run) -> CheckResult?>()

    /** Настройки памяти в этом сценарии (выключенная память, без личного в облаке). */
    var preferences: MemoryPreferences = MemoryPreferences()

    /** Смысловые векторы; в бенчмарке JVM модели нет — проверяется и путь без неё. */
    var embeddings: EmbeddingSearch? = null

    /** Пользователь сказал (через [daysLater] дней после предыдущего шага). */
    fun say(text: String, daysLater: Int = 0) {
        steps += { run -> run.advanceDays(daysLater); run.memory.processTurn(text, run.history); run.history += text; null }
    }

    fun remember(text: String) {
        steps += { run -> run.memory.rememberExplicit(text); null }
    }

    fun active(predicate: String, contains: String, subject: String? = null, kind: CheckKind = CheckKind.FACT) {
        steps += { run -> run.check(kind, "ACTIVE $predicate~$contains") { hasFact(run, predicate, contains, subject, MemoryStore.CURRENT) } }
    }

    fun past(predicate: String, contains: String, subject: String? = null) {
        steps += { run -> run.check(CheckKind.TEMPORAL, "PAST $predicate~$contains") { hasFact(run, predicate, contains, subject, MemoryStore.PAST) } }
    }

    fun disputed(predicate: String, contains: String) {
        steps += { run -> run.check(CheckKind.UPDATE, "DISPUTED $predicate~$contains") { hasFact(run, predicate, contains, null, setOf(FactStatus.DISPUTED)) } }
    }

    fun none(predicate: String? = null) {
        steps += { run ->
            run.check(CheckKind.NO_FACT, "NONE ${predicate ?: "*"}") {
                val all = run.memory.store.find(null, predicate, MemoryStore.ALL_STATUSES)
                all.none { it.predicate != Predicates.FEEDBACK }
            }
        }
    }

    fun count(predicate: String, expected: Int, statuses: Set<FactStatus> = MemoryStore.CURRENT) {
        steps += { run -> run.check(CheckKind.FACT, "COUNT $predicate=$expected") { run.memory.store.find(null, predicate, statuses).size == expected } }
    }

    /** Вопрос: в контексте (облако + телефон) есть ожидаемое. */
    fun ask(query: String, expected: String, k: Int = 5) {
        steps += { run ->
            val ctx = run.memory.contexts(query)
            val top = ctx.facts.take(k)
            val hit = top.any { folded(it.text + " " + it.obj).contains(folded(expected)) }
            val relevant = top.count { folded(it.text + " " + it.obj).contains(folded(expected)) }
            run.result(
                CheckKind.RETRIEVAL, hit, "ASK «$query» → $expected",
                crossLingual = MemoryText.language(query) != run.lastFactLanguage(),
                precision = if (top.isEmpty()) 0f else relevant.toFloat() / top.size
            )
        }
    }

    /** Вопрос: ожидаемое — первым (актуальное впереди прежнего, прежнее — в вопросе о прошлом). */
    fun askTop(query: String, expected: String) {
        steps += { run ->
            val first = run.memory.contexts(query).facts.firstOrNull()
            run.result(CheckKind.TEMPORAL, first != null && folded(first.text + " " + first.obj).contains(folded(expected)), "TOP «$query» → $expected")
        }
    }

    /** Вопрос не тянет личное: контекст пуст или без запрещённого. */
    fun askNot(query: String, forbidden: String? = null) {
        steps += { run ->
            val ctx = run.memory.contexts(query)
            val ok = if (forbidden == null) ctx.facts.none { it.predicate != Predicates.INSTRUCTION } else
                ctx.facts.none { folded(it.text).contains(folded(forbidden)) }
            run.result(CheckKind.RETRIEVAL_NEGATIVE, ok, "ASK-NOT «$query»")
        }
    }

    /** Чувствительное не уходит в облако, но доступно модели на телефоне. */
    fun privateOnPhone(query: String, secret: String) {
        steps += { run ->
            val ctx = run.memory.contexts(query)
            val ok = !folded(ctx.cloud).contains(folded(secret)) && folded(ctx.localOnly).contains(folded(secret))
            run.result(CheckKind.PRIVACY, ok, "PRIVATE «$secret»")
        }
    }

    fun cloudHas(query: String, expected: String) {
        steps += { run -> run.check(CheckKind.PRIVACY, "CLOUD «$expected»") { folded(run.memory.contexts(query).cloud).contains(folded(expected)) } }
    }

    fun relation(type: RelationType, fromContains: String, toContains: String) {
        steps += { run ->
            run.check(CheckKind.RELATION, "REL $type $fromContains→$toContains") {
                run.memory.store.allRelations().any { r ->
                    r.type == type &&
                        folded(run.memory.store.get(r.fromId)?.obj.orEmpty()).contains(folded(fromContains)) &&
                        folded(run.memory.store.get(r.toId)?.obj.orEmpty()).contains(folded(toContains))
                }
            }
        }
    }

    /** Ручное удаление на экране «Память»: другого пути стереть запись нет. */
    fun deleteByHand(contains: String) {
        steps += { run ->
            run.memory.store.find(null, null, MemoryStore.ALL_STATUSES)
                .filter { folded(it.obj + " " + it.text).contains(folded(contains)) }
                .forEach { run.memory.delete(it.id) }
            null
        }
    }

    fun kept(contains: String) {
        steps += { run ->
            run.check(CheckKind.DELETE, "KEPT «$contains»") {
                run.memory.store.find(null, null, MemoryStore.ALL_STATUSES).any { folded(it.obj + " " + it.text).contains(folded(contains)) }
            }
        }
    }

    fun deleted(contains: String) {
        steps += { run ->
            run.check(CheckKind.DELETE, "DELETED «$contains»") {
                run.memory.store.find(null, null, MemoryStore.ALL_STATUSES).none { folded(it.obj + " " + it.text).contains(folded(contains)) } &&
                    run.memory.store.allRelations().all { r -> run.memory.store.get(r.fromId) != null && run.memory.store.get(r.toId) != null }
            }
        }
    }

    fun custom(kind: CheckKind, detail: String, block: suspend (Run) -> Boolean) {
        steps += { run -> run.check(kind, detail) { block(run) } }
    }

    private suspend fun hasFact(run: Run, predicate: String, contains: String, subject: String?, statuses: Set<FactStatus>): Boolean =
        run.memory.store.find(subject, predicate, statuses).any { folded(it.obj).contains(folded(contains)) || folded(it.text).contains(folded(contains)) }

    class Run(val scenario: Scenario) {
        var now = START
        val memory = OmniMemory2(
            InMemoryMemoryStore(),
            preferences = { scenario.preferences },
            embeddings = scenario.embeddings,
            nowMs = { now }
        )
        val history = ArrayList<String>()
        val results = ArrayList<CheckResult>()

        fun advanceDays(days: Int) {
            now += days * DAY + MINUTE
        }

        suspend fun lastFactLanguage(): String =
            memory.store.find(null, null, MemoryStore.ALL_STATUSES).lastOrNull()?.language ?: scenario.language

        suspend fun check(kind: CheckKind, detail: String, block: suspend () -> Boolean): CheckResult =
            result(kind, runCatching { block() }.getOrDefault(false), detail)

        fun result(kind: CheckKind, passed: Boolean, detail: String, crossLingual: Boolean = false, precision: Float? = null): CheckResult =
            CheckResult(scenario.id, scenario.category, scenario.language, kind, passed, detail, crossLingual, precision)
    }

    fun run(): List<CheckResult> = runBlocking {
        val r = Run(this@Scenario)
        for (step in steps) step(r)?.let { r.results += it }
        r.results
    }

    companion object {
        const val START = 1_797_336_000_000L // 15.12.2026 12:00 UTC
        const val DAY = 24L * 60 * 60 * 1000
        const val MINUTE = 60_000L

        fun folded(s: String): String = MemoryText.fold(MemoryText.normalize(s))
    }
}

/** Сборка сценариев: `scenario("EXT-RU-01", EXTRACTION, "ru") { say(…); active(…) }`. */
class ScenarioBook {
    val all = ArrayList<Scenario>()

    fun scenario(id: String, category: BenchCategory, language: String, block: Scenario.() -> Unit) {
        all += Scenario(id, category, language).apply(block)
    }
}

/** Метрики по результатам. */
object BenchmarkReport {

    data class Summary(val passed: Int, val total: Int) {
        val rate: Float get() = if (total == 0) 0f else passed.toFloat() / total
        override fun toString(): String = "$passed/$total (${"%.1f".format(java.util.Locale.ROOT, rate * 100)}%)"
    }

    fun summary(results: List<CheckResult>, filter: (CheckResult) -> Boolean): Summary {
        val list = results.filter(filter)
        return Summary(list.count { it.passed }, list.size)
    }

    fun markdown(results: List<CheckResult>, scenarios: Int, extraLines: List<String> = emptyList()): String {
        val sb = StringBuilder()
        val all = summary(results) { true }
        sb.appendLine("Сценариев: $scenarios · проверок: ${all.total} · пройдено: $all")
        sb.appendLine()
        sb.appendLine("| Метрика | Значение |")
        sb.appendLine("|---|---|")
        sb.appendLine("| Extraction Accuracy | ${summary(results) { it.kind == CheckKind.FACT || it.kind == CheckKind.NO_FACT }} |")
        sb.appendLine("| Update Accuracy | ${summary(results) { it.kind == CheckKind.UPDATE }} |")
        sb.appendLine("| Temporal Accuracy | ${summary(results) { it.kind == CheckKind.TEMPORAL }} |")
        sb.appendLine("| Relation Accuracy | ${summary(results) { it.kind == CheckKind.RELATION }} |")
        sb.appendLine("| Recall@5 (поиск) | ${summary(results) { it.kind == CheckKind.RETRIEVAL }} |")
        val precisions = results.mapNotNull { it.precision }
        val precision = if (precisions.isEmpty()) 0f else precisions.average().toFloat()
        sb.appendLine("| Precision@5 (средняя доля нужных фактов) | ${"%.2f".format(java.util.Locale.ROOT, precision)} |")
        sb.appendLine("| Cross-lingual Retrieval | ${summary(results) { it.kind == CheckKind.RETRIEVAL && it.crossLingual }} |")
        sb.appendLine("| Не тянет личное в общие вопросы | ${summary(results) { it.kind == CheckKind.RETRIEVAL_NEGATIVE }} |")
        sb.appendLine("| Privacy | ${summary(results) { it.kind == CheckKind.PRIVACY }} |")
        sb.appendLine("| Delete | ${summary(results) { it.kind == CheckKind.DELETE }} |")
        sb.appendLine("| Feedback | ${summary(results) { it.kind == CheckKind.FEEDBACK }} |")
        sb.appendLine("| Backup/Restore Integrity | ${summary(results) { it.kind == CheckKind.BACKUP }} |")
        sb.appendLine()
        sb.appendLine("| Язык | Пройдено |")
        sb.appendLine("|---|---|")
        for (lang in listOf("ru", "tk", "en", "mix")) {
            val s = summary(results) { it.language == lang }
            if (s.total > 0) sb.appendLine("| $lang | $s |")
        }
        sb.appendLine()
        sb.appendLine("| Категория | Пройдено |")
        sb.appendLine("|---|---|")
        for (c in BenchCategory.entries) {
            val s = summary(results) { it.category == c }
            if (s.total > 0) sb.appendLine("| ${c.title} | $s |")
        }
        extraLines.forEach { sb.appendLine(it) }
        val failed = results.filter { !it.passed }
        if (failed.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("Не пройдены:")
            failed.forEach { sb.appendLine("- ${it.scenario} [${it.language}] ${it.detail}") }
        }
        return sb.toString()
    }
}
