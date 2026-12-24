package com.omnix.assistant.agent.memory.v2.recall

/**
 * Рассказал или поручил. На «какая у меня зарплата?» отвечает «получаю 14 тысяч», а не прошлое
 * «составь письмо о зарплате», хотя слова в них те же.
 */
object Telling {
    private const val B = "(?<![\\p{L}\\p{N}])"
    private const val E = "(?![\\p{L}\\p{N}])"
    private val SENTENCE_END = Regex("(?<=[.!?…;])\\s+|\\n+")

    /** Человек говорит о себе. */
    private val ABOUT_ME = Regex(
        "$B(?:i|i['’](?:m|ve|ll|d)|my|mine|we|we['’](?:re|ve)|our|я|мы|у меня|у нас|мне|меня|нам|нас|мо[йяёеиюг]\\p{L}*|наш\\p{L}*|" +
            "men|meni[ňn]|ma[ňn]a|mende|biz|bizi[ňn]|bizde|ben|benim|bende|mening|menda|bizning|мен|менің|менде|біз|біздің)$E",
        RegexOption.IGNORE_CASE
    )

    /** Поручение: повелительное наклонение в начале, в туркменском — в конце. */
    private val INSTRUCTION = Regex(
        "^(?:(?:please|then|also|now|and|next|пожалуйста|потом|затем|теперь|ещё|еще|а|и|омни|omni)[, ]+)*" +
            "(?:(?:can|could|would|will) you|please|give|draft|show|tell|explain|help|make|create|compare|include|list|suggest|write|design|turn|use|add|" +
            "build|cover|separate|factor|ask|set|rank|describe|calculate|prepare|check|keep|state|recommend|provide|summari[sz]e|translate|find|open|call|" +
            "play|remind|start|stop|send|search|emphasi[sz]e|let['’]?s|" +
            "дай|покажи|расскажи|объясни|помоги|сделай|создай|сравни|напиши|составь|предложи|переведи|найди|открой|закрой|позвони|включи|выключи|поставь|" +
            "напомни|посчитай|добавь|удали|проверь|подскажи|скажи|отправь|прочитай|запусти|придумай|давай)(?:те)?$E|" +
            "$B(?:görkez|gorkez|aç|ac|ýap|ýaz|yaz|düşündir|dusundir|aýt|ayt|tap|goý|goy|öçür|ocur|ýak|jaň et|jan et|terjime et|kömek et|komek et|ýatlat)[.!]?$",
        RegexOption.IGNORE_CASE
    )

    /** Во сколько раз поднять или опустить кусок в выдаче. */
    fun weight(text: String): Float {
        val sentences = text.split(SENTENCE_END).filter { it.isNotBlank() }
        val told = sentences.filterNot { it.trimEnd().endsWith('?') || INSTRUCTION.containsMatchIn(it.trim()) }
        return when {
            told.any { ABOUT_ME.containsMatchIn(it) } -> TOLD
            sentences.any { it.any(Char::isDigit) } -> WITH_NUMBER
            told.isEmpty() -> ASKED
            else -> 1f
        }
    }

    private const val TOLD = 1.5f
    private const val WITH_NUMBER = 1f
    private const val ASKED = 0.5f
}
