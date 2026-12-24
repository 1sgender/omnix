package com.omnix.assistant.agent.memory.v2.recall

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Отбирает найденное в пределах объёма и превращает в текст для модели. */
object RecallContext {

    const val HEADER = "Из прошлых разговоров (слова человека; если противоречат друг другу, верно более позднее):"

    /** Лучшие куски, пока помещаются; слишком длинный пропускается, а не обрывает список. */
    fun select(found: List<FoundSegment>, budget: Int, minRelevance: Float = 0f): List<SaidSegment> {
        val picked = ArrayList<SaidSegment>()
        val seen = HashSet<String>()
        var left = budget
        for (f in found) {
            val text = f.segment.text
            if (f.relevance < minRelevance || text.length + LINE_OVERHEAD > left || !seen.add(text.lowercase())) continue
            picked += f.segment
            left -= text.length + LINE_OVERHEAD
            if (left < SHORTEST) break
        }
        return picked
    }

    /** По порядку разговора, с датой у каждой реплики: модель видит, что было раньше, а что позже. */
    fun render(segments: List<SaidSegment>, nowMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
        if (segments.isEmpty()) return ""
        val lines = segments.groupBy { it.turn.id }.values
            .sortedWith(compareBy({ it.first().turn.atMs }, { it.first().turn.id }))
            .map { parts ->
                val turn = parts.first().turn
                val said = parts.sortedBy { it.index }.fold("" to -1) { (text, last), part ->
                    val joint = if (last < 0) "" else if (part.index == last + 1) " " else " … "
                    text + joint + part.text to part.index
                }.first
                "• ${date(turn.atMs, nowMs, zone)}${if (turn.byUser) "" else ", ответ OMNIX"}: $said"
            }
        return (listOf(HEADER) + lines).joinToString("\n")
    }

    fun date(atMs: Long, nowMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val then = Calendar.getInstance(zone).apply { timeInMillis = atMs }
        val now = Calendar.getInstance(zone).apply { timeInMillis = nowMs }
        val day = "%02d.%02d".format(Locale.ROOT, then.get(Calendar.DAY_OF_MONTH), then.get(Calendar.MONTH) + 1)
        return if (then.get(Calendar.YEAR) == now.get(Calendar.YEAR)) day else "$day.${then.get(Calendar.YEAR)}"
    }

    /** «• 24.12: » и перевод строки. */
    private const val LINE_OVERHEAD = 10
    private const val SHORTEST = 30
}
