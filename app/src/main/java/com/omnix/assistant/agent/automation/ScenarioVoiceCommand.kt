package com.omnix.assistant.agent.automation

import com.omnix.assistant.agent.reminder.ReminderVoiceCommand

/**
 * Сценарии словами: «какие у меня сценарии», «выключи сценарий про музыку», «удали утренний
 * сценарий». Прежние названия («протокол», «автоматизация») тоже понимаются. Языки: русский,
 * английский, туркменский, турецкий, узбекский (латиница), казахский.
 *
 * Берём только фразу целиком; остальное решает ИИ. Чистая логика без Android.
 */
object ScenarioVoiceCommand {

    const val TOOL_ID = "productivity.scenarios"

    /** Отдельно от остального: удаление всегда спрашивает подтверждение (категория DELETE). */
    const val DELETE_TOOL_ID = "productivity.scenario_delete"

    const val ARG_ACTION = "action"
    const val ARG_ABOUT = "about"
    const val ARG_ALL = "all"
    const val ARG_TARGET = "target"
    const val ACTION_LIST = "list"
    const val ACTION_ON = "on"
    const val ACTION_OFF = "off"

    /** [about] — о каком сценарии речь, словами человека; пусто — не уточнил. */
    sealed interface Command {
        data object ShowAll : Command
        data class TurnOn(val about: String) : Command
        data class TurnOff(val about: String, val all: Boolean) : Command
        data class Delete(val about: String) : Command
    }

    private enum class Verb { ON, OFF, DELETE }

    private const val L0 = "(?<![\\p{L}\\p{N}])"
    private const val L1 = "(?![\\p{L}\\p{N}])"
    private const val NOUN = "(?:сценари\\p{L}*|протокол\\p{L}*|автоматизаци\\p{L}*|routines?|scenarios?|automations?|rutin\\p{L}*|senaryo\\p{L}*|ssenari\\p{L}*)"
    private val NOUN_WORD = Regex("$L0$NOUN$L1")

    /** Слова, с которыми это просьба показать список; остальные — общие с напоминаниями. */
    private val LIST_WORDS = setOf(
        "открой", "включены", "включено", "выключены", "работают", "работает", "созданы", "настроены", "сделаны",
        "open", "enabled", "disabled", "on", "off", "running"
    )

    private val ALL_WORDS = setOf("все", "всё", "all", "ähli", "hemme", "tüm", "bütün", "barcha", "hamma", "барлық")

    /** Не помогают найти сценарий: «мой», «этот». */
    private val POINTING_WORDS = setOf(
        "мой", "мои", "моего", "свой", "свои", "этот", "эти", "тот", "мне", "пожалуйста",
        "my", "the", "this", "that", "please", "meniň", "bu", "şu", "benim", "şo", "mening", "менің", "бұл"
    )

    /** Глагол впереди, между ним и словом «сценарий» — не больше двух слов: «выключи мой утренний сценарий». */
    private val VERB_FIRST = listOf(
        Verb.ON to "(?:включи|активируй|верни|turn on|enable|activate)",
        Verb.OFF to "(?:выключи|отключи|останови|turn off|disable|stop)",
        Verb.DELETE to "(?:удали|убери|сотри|delete|remove)"
    ).map { (verb, words) -> verb to Regex("^$words(?:те)?\\s+((?:\\p{L}+\\s+){0,2}?)$NOUN$L1(?:\\s+(.*))?$") }

    /** Глагол в конце, о чём — перед словом «сценарий». */
    private val VERB_LAST = listOf(
        Verb.ON to "(?:ýak|aç|işjeňleşdir|etkinleştir|yoq|yoqib\\s+qoy|қос)",
        Verb.OFF to "(?:öçür|ýap|duruz|kapat|durdur|devre\\s+dışı\\s+bırak|ochir|ochirib\\s+qoy|toxtat|өшір|тоқтат)",
        Verb.DELETE to "(?:poz|aýyr|sil|kaldır|olib\\s+tashla|жой)"
    ).map { (verb, words) -> verb to Regex("^(.*?)$L0$NOUN\\s+$words$") }

    /** «Включи песню „Сценарий“» и «включи сценарий любви» — это музыка. */
    private val SOMETHING_TO_PLAY = Regex("$L0(?:песн\\p{L}*|трек\\p{L}*|музык\\p{L}*|фильм\\p{L}*|видео|клип\\p{L}*|альбом\\p{L}*|song|track|movie|video|album)$L1")
    private val EXPLAINED = Regex("^(?:про|о|об|обо|для|когда|если|при|с|со|на|по|в|about|for|when|if|with|on)$L1")

    fun parse(text: String): Command? {
        val q = ReminderVoiceCommand.normalize(text)
        if (q.isEmpty()) return null
        VERB_FIRST.forEach { (verb, regex) ->
            val match = regex.find(q) ?: return@forEach
            val (before, after) = match.destructured
            val music = SOMETHING_TO_PLAY.containsMatchIn(before) || (after.isNotEmpty() && !EXPLAINED.containsMatchIn(after))
            return if (verb == Verb.ON && music) null else command(verb, "$before $after")
        }
        VERB_LAST.forEach { (verb, regex) -> regex.find(q)?.let { return command(verb, it.groupValues[1]) } }
        val noun = NOUN_WORD.find(q) ?: return null
        val around = q.removeRange(noun.range).split(' ').filter { it.isNotEmpty() }
        return Command.ShowAll.takeIf { around.all { word -> word in LIST_WORDS || word in ReminderVoiceCommand.LIST_FILLER } }
    }

    /** Слово «сценарий» само по себе ни о чём не говорит. */
    fun withoutNoun(about: String): String = about.replace(NOUN_WORD, " ").trim()

    private fun command(verb: Verb, about: String): Command {
        val words = about.split(' ').filter { it.isNotEmpty() }
        val named = words.filter { it !in ALL_WORDS && it !in POINTING_WORDS }.joinToString(" ")
        return when (verb) {
            Verb.ON -> Command.TurnOn(named)
            Verb.OFF -> Command.TurnOff(named, all = named.isEmpty() && words.any { it in ALL_WORDS })
            Verb.DELETE -> Command.Delete(named)
        }
    }
}
