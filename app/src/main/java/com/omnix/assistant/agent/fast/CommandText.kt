package com.omnix.assistant.agent.fast

/**
 * Подготовка фразы к разбору быстрыми командами (роутер, SMS, мессенджеры, дневник).
 *
 *  - Обращение в начале: «Омни, позвони маме» — владелец зовёт ассистента «Омни»,
 *    и раньше такая фраза не узнавалась ни одной командой (аудит 13.12).
 *  - Точка и «!» в конце от распознавания речи: «Стоп.», «Громче!». «?» остаётся —
 *    по нему видно вопрос.
 *  - Числа словами в просьбах о времени: «разбуди в семь» → «разбуди в 7»,
 *    «таймер на двадцать пять минут» → «таймер на 25 минут».
 *  - Даты словами: «двадцать пятого декабря» → «25 декабря».
 *
 * Регистр сохраняется: текст SMS и ответа в чат берётся из этой же строки.
 */
object CommandText {

    fun normalize(raw: String): String {
        var t = raw.trim().replace(SPACES, " ")
        t = WAKE_PREFIX.replace(t, "").trim()
        // «А включи музыку», «ну что по почте», «слушай, позвони маме» — частица не часть команды.
        t = LEADING_PARTICLE.replace(t, "").trim()
        t = t.trimEnd('.', '!', '…', ' ')
        if (TIME_CONTEXT.containsMatchIn(t)) {
            t = numbersToDigits(datesToDigits(t))
        }
        return t
    }

    /**
     * «Включи на моём телефоне музыку» → «включи музыку»: команда и так для этого телефона. Лишние слова
     * мешали её узнать, и «Локально» отказывало (26.12). Вопросы («сколько памяти на телефоне») не меняются.
     */
    fun withoutThisPhone(q: String): String {
        val turkic = TURKIC_PHONE.find(q)
        if (turkic != null) return q.substring(turkic.range.last + 1)
        if (q.endsWith('?') || !STARTS_WITH_ORDER.containsMatchIn(q)) return q
        return q.replace(ORDER_ON_PHONE, "$1 ").replace(ON_MY_PHONE, "").replace(ON_PHONE_LAST, "").trim()
    }

    private fun datesToDigits(text: String): String = DATE_WORDS.replace(text) { m ->
        val ten = m.groupValues[1].lowercase()
        val day = DAY_ORDINALS.indexOf(m.groupValues[2].lowercase().replace('ё', 'е')) + 1
        val number = when (ten) {
            "двадцать" -> day + 20
            "тридцать" -> day + 30
            else -> day.takeIf { it > 0 } ?: if (m.groupValues[2].startsWith("д", ignoreCase = true)) 20 else 30
        }
        "$number${m.groupValues[3]}"
    }

    private fun numbersToDigits(text: String): String {
        var t = COMPOUND.replace(text) { m ->
            ((TENS[m.groupValues[1].lowercase()] ?: 0) + (UNITS[m.groupValues[2].lowercase()] ?: 0)).toString()
        }
        t = SINGLE.replace(t) { m ->
            val w = m.value.lowercase()
            (TENS[w] ?: UNITS[w] ?: TEENS[w])?.toString() ?: m.value
        }
        return t
    }

    private val SPACES = Regex("\\s+")

    private const val ORDER = "(?:включи|включить|выключи|выключить|отключи|поставь|запусти|открой|открыть|вруби|выруби|останови|" +
        "сделай|убавь|прибавь|увеличь|уменьши|play|open|turn|start|stop|set)"
    private const val AT_MINE = "(?:у\\s+меня\\s+)?"
    private val STARTS_WITH_ORDER = Regex("^$ORDER(?!\\p{L})")
    private val ORDER_ON_PHONE = Regex("^($ORDER)\\s+${AT_MINE}на\\s+(?:телефоне|смартфоне)\\s+")
    private val ON_MY_PHONE =
        Regex("\\s+$AT_MINE(?:на|в)\\s+(?:мо[её]м|этом|сво[её]м)\\s+(?:телефоне|смартфоне)(?!\\p{L})|\\s+on\\s+(?:my|this|the)\\s+phone(?!\\p{L})")
    private val ON_PHONE_LAST = Regex("\\s+${AT_MINE}на\\s+(?:телефоне|смартфоне)$")
    private val TURKIC_PHONE = Regex("^(?:(?:meni[ňn]|benim|mening|менің)\\s+)?(?:telefon[yui]mda|телефонымда)\\s+")
    private val LEADING_PARTICLE = Regex("^(?:(?:а|ну|так|ладно|слушай|эй)(?:[,\\s]+|$))+", RegexOption.IGNORE_CASE)

    private val WAKE_PREFIX = Regex(
        "^(?:эй\\s+|hey\\s+)?(?:омни|омникс|омнекс|omni|omnix|джарвис|жарвис)(?!\\p{L})[\\s,.!:—-]*",
        RegexOption.IGNORE_CASE
    )

    private val TIME_CONTEXT = Regex(
        "(?<!\\p{L})(?:будильник\\p{L}*|разбуди\\p{L}*|таймер\\p{L}*|засеки|напомни\\p{L}*|напоминай\\p{L}*)",
        RegexOption.IGNORE_CASE
    )

    private val UNITS = mapOf(
        "один" to 1, "одну" to 1, "одна" to 1, "два" to 2, "две" to 2, "три" to 3, "четыре" to 4,
        "пять" to 5, "шесть" to 6, "семь" to 7, "восемь" to 8, "девять" to 9
    )
    private val TEENS = mapOf(
        "десять" to 10, "одиннадцать" to 11, "двенадцать" to 12, "тринадцать" to 13, "четырнадцать" to 14,
        "пятнадцать" to 15, "шестнадцать" to 16, "семнадцать" to 17, "восемнадцать" to 18, "девятнадцать" to 19
    )
    private val TENS = mapOf("двадцать" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50)

    private val COMPOUND = Regex(
        "(?<!\\p{L})(${TENS.keys.joinToString("|")})\\s+(${UNITS.keys.joinToString("|")})(?!\\p{L})",
        RegexOption.IGNORE_CASE
    )
    private val SINGLE = Regex(
        "(?<!\\p{L})(?:${(TENS.keys + TEENS.keys + UNITS.keys).joinToString("|")})(?!\\p{L})",
        RegexOption.IGNORE_CASE
    )

    private val DAY_ORDINALS = listOf(
        "первого", "второго", "третьего", "четвертого", "пятого", "шестого", "седьмого", "восьмого", "девятого",
        "десятого", "одиннадцатого", "двенадцатого", "тринадцатого", "четырнадцатого", "пятнадцатого",
        "шестнадцатого", "семнадцатого", "восемнадцатого", "девятнадцатого"
    )

    /** «двадцать пятого декабря», «первого числа»: порядковое только рядом с месяцем или словом «числа». */
    private val DATE_WORDS = Regex(
        "(?<!\\p{L})(?:(двадцать|тридцать)\\s+)?(${DAY_ORDINALS.joinToString("|").replace("четверт", "четв[её]рт")}|двадцатого|тридцатого)" +
            "(\\s+(?:числа|января|февраля|марта|апреля|мая|июня|июля|августа|сентября|октября|ноября|декабря))(?!\\p{L})",
        RegexOption.IGNORE_CASE
    )
}
