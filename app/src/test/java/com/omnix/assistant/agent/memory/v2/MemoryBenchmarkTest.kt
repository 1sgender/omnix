package com.omnix.assistant.agent.memory.v2

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Бенчмарк Memory 2.0: все сценарии RU/TK/EN, метрики и отчёт
 * `app/build/reports/memory2/benchmark.md`. Цифры — из этого прогона, не
 * подставленные. Порог ловит регрессии.
 */
class MemoryBenchmarkTest {

    @Test
    fun `memory 2 benchmark`() {
        val book = ScenarioBook()
        ScenariosExtraction.register(book)
        ScenariosTemporal.register(book)
        ScenariosRetrieval.register(book)
        MemoryBackupScenarios.register(book)
        val holdout = ScenarioBook().also { ScenariosHoldout.register(it) }
        val holdout2 = ScenarioBook().also { ScenariosHoldout2.register(it) }

        val results = book.all.flatMap { it.run() }
        val holdoutResults = holdout.all.flatMap { it.run() }
        val holdout2Results = holdout2.all.flatMap { it.run() }
        val perf = performance()
        val holdoutLines = listOf(
            "",
            "Holdout-1 (первый прогон 19/30 = 63% записан в отчёт; после него правила расширены — уже не отложенный): " +
                BenchmarkReport.summary(holdoutResults) { true },
            ""
        ) + holdoutResults.filter { !it.passed }.map { "- ${it.scenario} [${it.language}] ${it.detail}" } + listOf(
            "",
            "Holdout-2 (первый прогон 21/30 = 70% записан в отчёт; после него правила расширены — уже не отложенный): " + BenchmarkReport.summary(holdout2Results) { true },
            ""
        ) + holdout2Results.filter { !it.passed }.map { "- ${it.scenario} [${it.language}] ${it.detail}" }
        val report = BenchmarkReport.markdown(results, book.all.size, perf + holdoutLines)
        println(report)
        val dir = File("build/reports/memory2").apply { mkdirs() }
        File(dir, "benchmark.md").writeText(report)

        assertTrue("сценариев меньше 200: ${book.all.size}", book.all.size >= MIN_SCENARIOS)
        val rate = results.count { it.passed }.toFloat() / results.size
        assertTrue("доля пройденных проверок упала: $rate\n$report", rate >= MIN_PASS_RATE)
    }

    /** Задержки на JVM (не телефон): обработка реплики и поиск при 2000 фактов. */
    private fun performance(): List<String> = runBlocking {
        var now = Scenario.START
        val memory = OmniMemory2(InMemoryMemoryStore(), nowMs = { now })
        val subjects = listOf("плов", "чай", "кофе", "футбол", "шахматы", "кино", "музыку", "книги", "горы", "море")
        val turnTimes = ArrayList<Long>()
        repeat(FACTS) { i ->
            now += Scenario.MINUTE
            val t0 = System.nanoTime()
            memory.processTurn("Я люблю ${subjects[i % subjects.size]} номер $i")
            turnTimes += System.nanoTime() - t0
        }
        val queries = listOf("Что я люблю?", "Как мне наладить режим сна?", "Где я живу?", "Что мне приготовить на ужин?")
        val searchTimes = ArrayList<Long>()
        repeat(SEARCHES) { i ->
            val t0 = System.nanoTime()
            memory.contexts(queries[i % queries.size])
            searchTimes += System.nanoTime() - t0
        }
        listOf(
            "",
            "Производительность (JVM, не телефон; ${FACTS} фактов в памяти):",
            "",
            "| Операция | Среднее, мс | p95, мс |",
            "|---|---|---|",
            "| Memory Processing (реплика → факт) | ${ms(turnTimes.average())} | ${ms(p95(turnTimes))} |",
            "| Retrieval (вопрос → контекст) | ${ms(searchTimes.average())} | ${ms(p95(searchTimes))} |"
        )
    }

    private fun p95(list: List<Long>): Double = list.sorted()[(list.size * 0.95).toInt().coerceAtMost(list.size - 1)].toDouble()
    private fun ms(nanos: Double): String = "%.2f".format(java.util.Locale.ROOT, nanos / 1_000_000.0)

    private companion object {
        const val MIN_SCENARIOS = 200
        const val MIN_PASS_RATE = 0.85f
        const val FACTS = 2000
        const val SEARCHES = 200
    }
}
