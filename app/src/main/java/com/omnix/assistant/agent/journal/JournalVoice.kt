package com.omnix.assistant.agent.journal

import com.omnix.assistant.agent.reminder.ReminderTimeParser
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Голосовые команды дневника без облака:
 *  - «запиши в дневник: встретился с Ахмедом», «в дневник: …», «add to my journal …»;
 *  - «что я сегодня делал», «итог дня», «прочитай дневник за вчера»;
 *  - «удали последнюю запись в дневнике».
 */
object JournalVoiceCommand {

    const val TOOL_ID = "productivity.journal"
    const val DELETE_TOOL_ID = "productivity.journal_delete_last"
    const val ARG_ACTION = "action"
    const val ARG_TEXT = "text"
    const val ARG_DAY = "day"
    const val ACTION_ADD = "add"
    const val ACTION_READ = "read"
    const val DAY_TODAY = "today"
    const val DAY_YESTERDAY = "yesterday"

    sealed interface Command {
        data class Add(val text: String) : Command
        data class Read(val yesterday: Boolean) : Command
        data object DeleteLast : Command
    }

    private const val B = "(?![\\p{L}\\p{N}])"
    private const val SEP = "[\\s,:—-]*"

    private val ADD = listOf(
        Regex("^(запиши|записать|занеси|добавь|отметь|сохрани)\\s+(мне\\s+)?(в|во)\\s+(мой\\s+)?(дневник|журнал)\\p{L}*$B$SEP(.*)$"),
        Regex("^(в\\s+)?дневник$B[\\s,:—-]+(.+)$"),
        Regex("^(add|write|note|put)\\s+(this\\s+)?(to|in|into)\\s+(my\\s+)?(journal|diary)$B$SEP(.*)$"),
        Regex("^(gündelige|gundelige)\\s+(ýaz|yaz|bellik et|goş|gos)$B$SEP(.*)$"),
        Regex("^(ýaz|yaz)\\s+(gündelige|gundelige)$B$SEP(.*)$")
    )

    private val READ_TODAY = listOf(
        Regex("^что\\s+я\\s+(сегодня\\s+)?(делал|делала|сделал|сделала)(\\s+сегодня)?$"),
        Regex("^(подведи\\s+)?(итог|итоги)\\s+(дня|сегодняшнего дня)$"),
        Regex("^(прочитай|прочти|открой|покажи)\\s+(мой\\s+)?дневник(\\s+за\\s+сегодня)?$"),
        Regex("^что\\s+(у меня\\s+)?в\\s+дневнике(\\s+за\\s+сегодня)?$"),
        Regex("^(how was my day|what did i do today|read my (journal|diary))$"),
        Regex("^дневник(\\s+за\\s+сегодня)?$"),
        Regex("^(şu gün|su gun)\\s+(näme|name)\\s+(etdim|etdim\\?)$"),
        Regex("^(günüň|gunun)\\s+(jemi|netijesi)$")
    )

    private val READ_YESTERDAY = listOf(
        Regex("^что\\s+я\\s+(делал|делала|сделал|сделала)\\s+вчера$"),
        Regex("^что\\s+я\\s+вчера\\s+(делал|делала|сделал|сделала)$"),
        Regex("^(прочитай|прочти|открой|покажи)\\s+(мой\\s+)?дневник\\s+за\\s+вчера$"),
        Regex("^(итог|итоги)\\s+(вчерашнего дня|за вчера)$"),
        Regex("^(what did i do yesterday|read my (journal|diary) for yesterday)$"),
        Regex("^дневник\\s+за\\s+вчера$"),
        Regex("^(düýn|duyn)\\s+(näme|name)\\s+etdim$")
    )

    private val DELETE = listOf(
        Regex("^(удали|сотри|убери|отмени)\\s+(последнюю\\s+)?запись(\\s+(в|из)\\s+дневник\\p{L}*)?$"),
        Regex("^(удали|сотри|убери)\\s+последнее\\s+из\\s+дневника$"),
        Regex("^(delete|remove|undo)\\s+(the\\s+)?last\\s+(journal\\s+|diary\\s+)?entry$")
    )

    fun parse(rawText: String): Command? {
        val original = rawText.trim().trimEnd('?', '!', '.').trim()
        val q = original.lowercase().replace('ё', 'е')
        if (q.isEmpty()) return null
        // Чтение и удаление — раньше записи: «дневник за вчера» не запись «за вчера».
        if (DELETE.any { it.matches(q) }) return Command.DeleteLast
        if (READ_YESTERDAY.any { it.matches(q) }) return Command.Read(yesterday = true)
        if (READ_TODAY.any { it.matches(q) }) return Command.Read(yesterday = false)
        for (regex in ADD) {
            val m = regex.find(q) ?: continue
            val group = m.groups[m.groups.size - 1]
            val range = group?.range
            // Текст записи — в регистре оригинала («встретился с Ахмедом»).
            val text = if (range != null && original.length == q.length) {
                original.substring(range.first, range.last + 1)
            } else {
                group?.value.orEmpty()
            }
            return Command.Add(text.trim().trim(',', ':', '—', '-').trim())
        }
        return null
    }
}

/** Обещания в записях: «обещал позвонить Ахмеду завтра в 10» → напоминание. */
object JournalPromises {

    private val MARKERS = Regex(
        "(обещал|пообещал|надо|нужно|должен|должна|не забыть|договорились|договорился|договорилась|" +
            "promised|need to|have to|must|söz berdim|soz berdim|etmeli|gerek)",
        RegexOption.IGNORE_CASE
    )

    fun isPromise(text: String): Boolean = MARKERS.containsMatchIn(text)

    /** Обещание со временем — его можно поставить напоминанием. */
    fun reminderFor(text: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): JournalStore.PendingPromise? {
        if (!isPromise(text)) return null
        val parsed = ReminderTimeParser.parse("напомни $text", nowMs, zone) as? ReminderTimeParser.Result.Ok ?: return null
        return JournalStore.PendingPromise(text = text, triggerAt = parsed.triggerAt)
    }
}

/** Как OMNIX произносит дневник. */
object JournalSpeech {

    const val MAX_SPOKEN = 8
    private val TIME = DateTimeFormatter.ofPattern("H:mm")
    private val DATE = DateTimeFormatter.ofPattern("d.MM")

    fun day(entries: List<JournalEntry>, yesterday: Boolean, zone: ZoneId = ZoneId.systemDefault()): String {
        val dayWord = if (yesterday) "Вчера" else "Сегодня"
        if (entries.isEmpty()) {
            return if (yesterday) "За вчера записей нет." else "За сегодня записей нет. Скажите: «запиши в дневник …»."
        }
        val parts = ArrayList<String>()
        parts += "$dayWord ${entries.size} ${plural(entries.size, "запись", "записи", "записей")}."
        val spoken = entries.takeLast(MAX_SPOKEN)
        if (spoken.size < entries.size) parts += "Последние ${spoken.size}."
        for (entry in spoken) parts += "В ${timeOf(entry.at, zone)} — ${entry.text.trimEnd('.')}."
        val promises = entries.filter { JournalPromises.isPromise(it.text) }
        if (promises.isNotEmpty()) {
            parts += "Не забудьте: ${promises.joinToString("; ") { it.text.trimEnd('.') }}."
        }
        return parts.joinToString(" ")
    }

    fun added(promise: JournalStore.PendingPromise?, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        if (promise == null) "Записал в дневник." else "Записал. Напомнить ${whenText(promise.triggerAt, nowMs, zone)}?"

    fun whenText(at: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val time = timeOf(at, zone)
        return when (day) {
            today -> "сегодня в $time"
            today.plusDays(1) -> "завтра в $time"
            else -> "${day.format(DATE)} в $time"
        }
    }

    fun dayOf(yesterday: Boolean, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return if (yesterday) today.minusDays(1) else today
    }

    private fun timeOf(at: Long, zone: ZoneId): String = Instant.ofEpochMilli(at).atZone(zone).toLocalTime().format(TIME)

    fun plural(n: Int, one: String, few: String, many: String): String {
        val mod100 = n % 100
        val mod10 = n % 10
        return when {
            mod100 in 11..14 -> many
            mod10 == 1 -> one
            mod10 in 2..4 -> few
            else -> many
        }
    }
}
