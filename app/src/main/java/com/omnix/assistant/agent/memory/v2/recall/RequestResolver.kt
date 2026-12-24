package com.omnix.assistant.agent.memory.v2.recall

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Что именно скрыть или вернуть по просьбе человека. */
data class ResolvedRequest(
    /** null — это не просьба к памяти: «не забудь купить хлеб». */
    val kind: RequestKind?,
    /** Реплика → точные слова; пустые слова — вся реплика. */
    val hide: List<Pair<Long, String>> = emptyList(),
    /** Сами сведения: телефон ищет их и в репликах, которые ИИ не назвал ([spread]). */
    val values: List<String> = emptyList(),
    /** Какие отложенные просьбы снять; пусто при [RequestKind.RELEASE] — все. */
    val release: List<Long> = emptyList(),
    /** Что ИИ назвал, но в репликах этих слов нет: он повторил тему вместо самих сведений. */
    val missed: List<String> = emptyList()
)

/**
 * Разбирает просьбу «не запоминай», «забудь», «пока не используй», «можешь снова»: ИИ видит
 * просьбу и пронумерованные реплики и отвечает, какие слова она накрывает. Телефон проверяет каждую
 * цитату по своей истории: выдуманное ИИ ничего не скроет.
 */
object RequestResolver {

    /** Одна строка для ИИ: реплика и что в ней написано. */
    data class Line(val number: Int, val turn: SaidTurn)

    fun prompt(request: String, lines: List<Line>, holds: List<HiddenSpan>): String = buildString {
        append("Lines (oldest first; the last one is the current message):\n")
        for (line in lines) append(line.number).append(if (line.turn.byUser) ": " else " (assistant): ").append(line.turn.text.replace('\n', ' ').take(MAX_LINE)).append('\n')
        if (holds.isNotEmpty()) {
            append("\nOn hold now:\n")
            holds.forEachIndexed { i, hold -> append(i + 1).append(": ").append(hold.topic).append('\n') }
        }
        append("\nRequest: ").append(request.take(MAX_LINE))
    }

    /**
     * Что показать ИИ: сама реплика, последние перед ней и всё похожее на предмет просьбы.
     * [found] — выдача поиска по тексту просьбы, лучшие первыми.
     */
    fun lines(current: SaidTurn, history: List<SaidTurn>, found: List<FoundSegment>): List<Line> {
        val picked = LinkedHashMap<Long, SaidTurn>()
        history.sortedBy { it.atMs }.takeLast(RECENT).forEach { picked[it.id] = it }
        var chars = picked.values.sumOf { it.text.length.coerceAtMost(MAX_LINE) }
        for (f in found) {
            val turn = f.segment.turn
            if (turn.id == current.id || turn.id in picked) continue
            chars += turn.text.length.coerceAtMost(MAX_LINE)
            if (chars > MAX_CHARS) break
            picked[turn.id] = turn
        }
        picked[current.id] = current
        return picked.values.sortedWith(compareBy({ it.atMs }, { it.id })).mapIndexed { i, turn -> Line(i + 1, turn) }
    }

    /** Ответ ИИ → проверенное решение; null — ответа нет или он не разобран. */
    private fun read(reply: String): JsonObject? {
        val start = reply.indexOf('{').takeIf { it >= 0 } ?: return null
        val end = reply.lastIndexOf('}') + 1
        return (if (end > start) json(reply.substring(start, end)) else null) ?: json(completed(reply.substring(start)))
    }

    private fun json(text: String): JsonObject? = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

    /** Длинный ответ обрывается на середине списка: всё, что до обрыва, — готовые строки. */
    private fun completed(text: String): String {
        val lastWhole = text.lastIndexOf("]}")
        return if (lastWhole < 0) "" else text.substring(0, lastWhole + 2) + "]}"
    }

    fun parse(reply: String, lines: List<Line>, holds: List<HiddenSpan>): ResolvedRequest? {
        val json = read(reply) ?: return null
        val named = json["kind"]?.jsonPrimitive?.contentOrNull
        if (named == NOT_A_REQUEST) return ResolvedRequest(kind = null)
        val kind = KINDS[named] ?: return null
        if (kind == RequestKind.RELEASE) {
            val chosen = (json["release"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.intOrNull?.let { n -> holds.getOrNull(n - 1)?.requestTurnId } }
            return ResolvedRequest(kind, release = chosen)
        }
        val current = lines.maxByOrNull { it.number } ?: return null
        when (json["scope"]?.jsonPrimitive?.contentOrNull) {
            // Сами реплики разговора подставит HiddenRules.settle: ИИ видит не все.
            "conversation", "current_message" -> return ResolvedRequest(kind, hide = listOf(current.turn.id to ""))
            "previous_message" -> {
                val previous = lines.filter { it.turn.byUser && it.number < current.number }.maxByOrNull { it.number }
                return ResolvedRequest(kind, hide = listOfNotNull(previous?.let { it.turn.id to "" }))
            }
        }
        val hide = ArrayList<Pair<Long, String>>()
        val values = ArrayList<String>()
        val missed = ArrayList<String>()
        for (entry in (json["lines"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
            val number = entry["n"]?.jsonPrimitive?.intOrNull
            val quotes = texts(entry["hide"])
            if (WHOLE_LINE in quotes) {
                // Сама просьба скрывается отдельно, прошлая реплика — целиком.
                lines.firstOrNull { it.number == number && it.number != current.number }?.let { hide += it.turn.id to "" }
                continue
            }
            for (value in quotes.filter { quote -> quote.any(Char::isLetterOrDigit) }) {
                // Номер строки ИИ иногда путает: слова ищутся во всех строках, номер нужен только для пересказа.
                val places = lines.filter { it.number != current.number || it.number == number }
                    .flatMap { line -> places(line.turn, value).map { line.turn.id to it } }
                if (places.isNotEmpty()) {
                    hide += places
                    values += value
                } else {
                    // Слова самой просьбы («моя зарплата») — не сведение: по ним нельзя искать во всей истории.
                    missed += value
                    lines.firstOrNull { it.number == number }?.let { line -> closest(line.turn, value)?.let { hide += line.turn.id to it } }
                }
            }
        }
        return ResolvedRequest(kind, hide = hide.distinct(), values = values.distinct(), missed = missed)
    }

    private fun texts(element: JsonElement?): List<String> = when (element) {
        is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> listOfNotNull(element.contentOrNull)
        else -> emptyList()
    }.map { it.trim() }.filter { it.isNotEmpty() }

    private fun places(turn: SaidTurn, value: String): List<String> =
        if (HiddenWords.find(turn.text, value) != null) listOf(value) else SameWords.find(turn.text, value)

    /** Те же сведения во всей истории [before], а не только в строках, которые видел ИИ. */
    fun spread(resolved: ResolvedRequest, before: List<SaidTurn>): ResolvedRequest {
        if (resolved.values.isEmpty()) return resolved
        val found = before.flatMap { turn -> resolved.values.flatMap { SameWords.find(turn.text, it) }.map { turn.id to it } }
        return resolved.copy(hide = (resolved.hide + found).distinct())
    }

    /** ИИ пересказал вместо цитаты: скрывается предложение, где эти слова есть. Лучше лишнее, чем утечка. */
    private fun closest(turn: SaidTurn, quote: String): String? {
        val wanted = SaidIndex(listOf(turn)).search(quote).firstOrNull() ?: return null
        return wanted.segment.text.takeIf { wanted.relevance >= CLOSE_ENOUGH && HiddenWords.find(turn.text, it) != null }
    }

    private const val NOT_A_REQUEST = "none"
    private val KINDS = mapOf(
        "do_not_keep" to RequestKind.DO_NOT_KEEP,
        "forget" to RequestKind.FORGET,
        "hold" to RequestKind.HOLD,
        "release" to RequestKind.RELEASE
    )

    /** Сколько последних реплик ИИ видит всегда: «забудь, что я сейчас сказал». */
    const val RECENT = 6
    private const val WHOLE_LINE = "*"
    private const val MAX_LINE = 700
    /** Вместе с инструкцией и номерами — в пределах 8000 знаков, которые принимает сервер. */
    private const val MAX_CHARS = 7_000
    private const val CLOSE_ENOUGH = 0.5f
}
