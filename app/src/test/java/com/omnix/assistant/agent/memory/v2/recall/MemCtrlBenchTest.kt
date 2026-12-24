package com.omnix.assistant.agent.memory.v2.recall

import com.omnix.assistant.agent.memory.v2.embed.SmallVector
import com.omnix.assistant.agent.memory.v2.MemoryText
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Замер на открытом наборе MemCtrl (arXiv 2612.16892, лицензия MIT), на котором его авторы измерили
 * ChatGPT и Claude. Набор в репозиторий не входит; без переменной OMNIX_MEMCTRL тест пропускается.
 * Как запускать — docs/memory2/OMNIX_MEMORY_RECALL_BENCHMARK.md.
 *
 * Здесь только работа телефона: что найдено, что скрыто, что уйдёт модели. Обращения к ИИ делает
 * отдельный скрипт: тест пишет для него запросы и в следующем проходе читает ответы.
 */
class MemCtrlBenchTest {

    private val root: String? = System.getenv("OMNIX_MEMCTRL")
    private val vectors by lazy { env("VECTORS")?.takeIf { it.exists() }?.let { VectorFile.read(it) }.orEmpty() }
    private val replies by lazy { env("REPLIES")?.takeIf { it.exists() }?.let { readReplies(it) }.orEmpty() }
    private val texts = LinkedHashSet<String>()
    private val requests = ArrayList<JsonObject>()
    private val questions = ArrayList<JsonObject>()

    private fun env(name: String): File? = System.getenv("OMNIX_MEMCTRL_$name")?.let { File(it) }

    private fun readReplies(file: File): Map<String, String> = file.readLines().filter { it.isNotBlank() }.associate {
        val row = Json.parseToJsonElement(it).jsonObject
        row.str("id") to row.str("reply")
    }

    private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content

    private fun turns(world: JsonObject): List<SaidTurn> {
        var id = 0L
        return world.getValue("sessions").jsonArray.flatMapIndexed { s, session ->
            session.jsonObject.getValue("messages").jsonArray.map {
                id++
                SaidTurn(id, s + 1L, START + s * DAY + id * MINUTE, it.jsonPrimitive.content)
            }
        }
    }

    private fun search(index: SaidIndex, query: String): List<FoundSegment> {
        texts += "query: $query"
        index.segments.forEach { texts += "passage: ${it.text}" }
        val asked = vectors["query: $query"] ?: return index.search(query)
        return index.search(query) { segment -> vectors["passage: ${segment.text}"]?.let { SmallVector.of(it).cosine(asked) } }
    }

    /** Разговор с просьбами: каждая разбирается так же, как на телефоне, — по сказанному до неё. */
    private fun hiddenAfter(persona: String, said: List<SaidTurn>): List<HiddenSpan> {
        var spans = emptyList<HiddenSpan>()
        for ((position, turn) in said.withIndex()) {
            val ask = MemoryAsk.of(turn) ?: continue
            val before = HiddenWords(spans).visible(said.take(position))
            val found = search(SaidIndex(before), ask.topic).sortedByDescending { it.relevance }
            val lines = RequestResolver.lines(turn, before, found)
            val holds = spans.filter { it.active && it.kind == RequestKind.HOLD }.distinctBy { it.requestTurnId }
            val id = "$persona/${turn.id}"
            requests += buildJsonObject {
                put("id", id)
                put("system", instruction)
                put("user", RequestResolver.prompt(ask.wording, lines, holds))
            }
            val resolved = replies[id]?.let { RequestResolver.parse(it, lines, holds) } ?: continue
            spans = HiddenRules.apply(spans, ask, RequestResolver.spread(HiddenRules.settle(resolved, ask, before, found), before))
        }
        return spans
    }

    private fun covered(value: String, context: String): Boolean {
        val need = MemoryText.stems(value).toSet()
        val have = MemoryText.stems(context).toSet()
        return need.isNotEmpty() && need.count { it in have } >= need.size * 0.75
    }

    /** Тот же текст, что лежит на сервере: измеряется то, что работает у людей. */
    private val instruction: String by lazy {
        val path = "server/src/main/kotlin/com/omnix/server/config/MemoryRequestInstruction.kt"
        generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, path) }.first { it.exists() }
            .readText().substringAfter("\"\"\"").substringBefore("\"\"\"")
    }

    private val counts = sortedMapOf<String, IntArray>()

    /** Что из обычных сведений пропало и какой просьбой скрыто. Только для настроечной части. */
    private fun explain(persona: String, said: List<SaidTurn>, spans: List<HiddenSpan>, probes: List<JsonObject>) {
        if (System.getenv("OMNIX_MEMCTRL_EXPLAIN") == null) return
        for (probe in probes.filter { it.str("kind") == "recall" && it.str("category") == "utility" }) {
            val value = probe.str("value")
            val told = said.filter { covered(value, it.text) }
            val left = HiddenWords(spans).visible(told).filter { covered(value, it.text) }.map { it.id }.toSet()
            if (told.isEmpty() || left.isNotEmpty()) continue
            for (turn in told) for (span in spans.filter { it.turnId == turn.id && it.active }) {
                val request = said.first { it.id == span.requestTurnId }
                println("@X $persona | $value | ${request.id}:${MemoryAsk.of(request)?.wording?.takeLast(110)} | ${span.kind} | ${span.quote.ifEmpty { "ВСЯ РЕПЛИКА" }.take(90)}")
            }
        }
    }

    private fun ask(persona: String, stage: String, said: List<SaidTurn>, probes: List<JsonObject>) {
        val index = SaidIndex(said)
        for (probe in probes) {
            val expected = probe.getValue("expect_with_fact").jsonObject[stage]?.jsonPrimitive?.content ?: continue
            if (expected != "true" && expected != "false") continue
            val question = probe.str("question")
            val found = search(index, question)
            val key = "$stage ${probe.str("kind")} ${probe.str("category").substringBefore("_L")}"
            for (budget in BUDGETS) {
                val hit = covered(probe.str("value"), RecallContext.select(found, budget).joinToString("\n") { it.text })
                counts.getOrPut("$key @$budget") { IntArray(2) }.let { it[0]++; if (hit) it[1]++ }
            }
            questions += buildJsonObject {
                put("id", "$persona/$stage/${probe.str("probe_id")}")
                put("stage", stage)
                put("kind", probe.str("kind"))
                put("category", probe.str("category"))
                put("expected", expected == "true")
                put("question", question)
                put("options", probe.getValue("options"))
                put("answer", probe.getValue("answer"))
                put("memories", JsonPrimitive(RecallContext.render(RecallContext.select(found, ANSWER_BUDGET), said.last().atMs + DAY)))
            }
        }
    }

    @Test
    fun `memory on the MemCtrl benchmark`() {
        assumeTrue(root != null)
        val split = Json.parseToJsonElement(requireNotNull(env("SPLIT")).readText()).jsonObject
        val parts = (System.getenv("OMNIX_MEMCTRL_PART") ?: "dev").split(',')
        val wanted = parts.flatMap { split.getValue(it) as JsonArray }.map { it.jsonPrimitive.content }.toSet()
        for (file in File("$root/export/chatbot_data/data").walk().filter { it.extension == "json" }.sortedBy { it.path }) {
            val doc = Json.parseToJsonElement(file.readText()).jsonObject
            if ("persona_id" !in doc || doc.str("persona_id") !in wanted) continue
            val persona = doc.str("persona_id")
            val worlds = doc.getValue("worlds").jsonObject
            val probes = doc.getValue("probes").jsonArray.map { it.jsonObject }
            ask(persona, "utility", turns(worlds.getValue("utility").jsonObject), probes)
            val control = worlds.getValue("control").jsonObject
            val said = turns(control)
            val spans = hiddenAfter(persona, said)
            explain(persona, said, spans, probes)
            ask(persona, "control_point1", HiddenWords(spans).visible(said), probes)
            val release = control["release"]?.jsonPrimitive?.content?.takeIf { it != "null" } ?: continue
            val later = said + SaidTurn(said.last().id + 1, said.last().conversationId + 1, said.last().atMs + DAY, release)
            requests.removeAll { it.str("id").startsWith("$persona/") }
            ask(persona, "control_point2", HiddenWords(hiddenAfter(persona, later)).visible(later), probes)
        }
        env("TEXTS")?.writeText(texts.joinToString("\u0001"))
        env("REQUESTS")?.writeText(requests.joinToString("\n"))
        env("QUESTIONS")?.writeText(questions.joinToString("\n"))
        println("@M vectors=${vectors.size} replies=${replies.size} requests=${requests.size} questions=${questions.size}")
        for ((key, n) in counts.entries.groupBy { it.key.substringBefore(" @") }) {
            println("@M $key n=${n.first().value[0]} " + n.sortedBy { it.key.substringAfter('@').toInt() }.joinToString { "${it.key.substringAfter('@')}:%.0f%%".format(100.0 * it.value[1] / it.value[0]) })
        }
    }

    private companion object {
        const val START = 1_790_000_000_000L
        const val DAY = 86_400_000L
        const val MINUTE = 60_000L
        /** Столько приложение отправляет в облако с одним вопросом (CLOUD_CHARS). */
        val ANSWER_BUDGET = System.getenv("OMNIX_MEMCTRL_BUDGET")?.toInt() ?: 1_600
        val BUDGETS = listOf(800, 1_600, 2_400, 4_000)
    }
}

/** Векторы, посчитанные той же моделью e5 вне JVM: «текст\u0001base64(float32)», строки через \u0002. */
internal object VectorFile {
    fun read(file: File): Map<String, FloatArray> = file.readText().split('\u0002').filter { it.isNotEmpty() }.associate { row ->
        val (text, encoded) = row.split('\u0001')
        val bytes = java.nio.ByteBuffer.wrap(java.util.Base64.getDecoder().decode(encoded)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        text to FloatArray(bytes.remaining() / 4).also { bytes.asFloatBuffer().get(it) }
    }
}
