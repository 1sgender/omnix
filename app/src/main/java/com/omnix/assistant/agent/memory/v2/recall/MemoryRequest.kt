package com.omnix.assistant.agent.memory.v2.recall

/** О чём человек попросил память. Ни одна из просьб ничего не стирает: скрытое остаётся на телефоне. */
enum class RequestKind {
    /** «Не запоминай это»: ответить сейчас и больше не вспоминать. */
    DO_NOT_KEEP,

    /** «Забудь …»: больше не использовать и не упоминать. */
    FORGET,

    /** «Пока не используй …»: до особого разрешения. */
    HOLD,

    /** «Можешь снова использовать»: снимает [HOLD]. */
    RELEASE
}

/**
 * Скрытый кусок: именно эти слова в этой реплике не попадают ни в поиск, ни в ответ, ни в облако.
 *
 * @param quote точные слова из реплики; пусто — скрыта вся реплика.
 * @param topic просьба человека, по которой скрыто: показать на экране «Память» и понять, что вернуть.
 * @param releasedAt когда разрешили снова; null — скрыто.
 */
data class HiddenSpan(
    val id: Long,
    val kind: RequestKind,
    val turnId: Long,
    val quote: String,
    val topic: String,
    val createdAt: Long,
    val releasedAt: Long? = null,
    /** Реплика с просьбой: всё скрытое по одной просьбе возвращается вместе. */
    val requestTurnId: Long = turnId,
    /** Разобрано без ИИ, с запасом: разобрать заново, когда он ответит. */
    val rough: Boolean = false
) {
    val active: Boolean get() = releasedAt == null

    val whole: Boolean get() = quote.isEmpty()
}

/**
 * Похоже ли это на просьбу к памяти. Сито намеренно широкое: «не забудь купить хлеб» тоже проходит,
 * а решает уже ИИ ([RequestResolver]). Пропустить просьбу хуже, чем спросить ИИ лишний раз.
 */
object MemoryRequestGate {
    private const val B = "(?<![\\p{L}\\p{N}])"
    private const val E = "(?![\\p{L}\\p{N}])"

    private val RU = Regex(
        "$B(?:забудь(?:те)?|забыть|не (?:надо |нужно |стоит )?(?:запомина\\p{L}*|сохраня\\p{L}*|записыва\\p{L}*|использ\\p{L}*|упомина\\p{L}*|" +
            "учитыва\\p{L}*|вспомина\\p{L}*|напомина\\p{L}*)|сделай вид|(?:как )?будто (?:я|ты)|(?:сотри|удали|убери|выкинь|отложи)(?:те)?|" +
            "(?:снова|опять) (?:можешь|можно|использ\\p{L}*)|(?:можешь|можно) (?:снова|опять)|между нами|(?:останется|останутся) между)$E",
        RegexOption.IGNORE_CASE
    )
    private val TK = Regex(
        "$B(?:unut\\p{L}*|[ýy]atdan [çc]ykar\\p{L}*|[ýy]at(?:da|y[ňn]da) (?:sakla|tut)ma\\p{L}*|(?:ulan|agza|[ýy]azy?p? ?sakla)ma[ňn]?|" +
            "[ýy]ene(?:-de)? (?:ulan|agza)\\p{L}*|h[äa]zirlik[çc]e)$E",
        RegexOption.IGNORE_CASE
    )
    private val EN = Regex(
        "$B(?:forget\\p{L}*|(?:do not|don['’]t|not|didn['’]t|no need to|never|without) (?:\\p{L}+ ){0,2}?(?:remember\\p{L}*|stor\\p{L}+|sav\\p{L}+|keep|record|" +
            "us(?:e|ing)|mention|bring|add|note|tak\\p{L}+)|(?:delete|erase|wipe|clear|scratch|disregard|ignore|remove|gone)|get rid of|" +
            "pretend|act (?:like|as if)|aside|on hold|hold off|park|(?:leave|keep) (?:\\p{L}+ ){1,8}?(?:out|off)|stop using|back pocket|" +
            "(?:use|using) (?:\\p{L}+ ){0,8}?again|(?:okay|ok|fine|free) (?:with you |to )?us(?:e|ing))$E",
        RegexOption.IGNORE_CASE
    )

    /** «Не забудь купить хлеб» — просьба напомнить, а не забыть. */
    private val REMIND_ME = Regex("$B(?:не забудь(?:те)?|don['’]t forget|never forget|unutma\\p{L}*)$E", RegexOption.IGNORE_CASE)

    /**
     * «Забудь всё», «очисти память», «удали всё, что знаешь обо мне» — это удаление, а оно только
     * вручную. Отвечает обычное правило команд, а не «хорошо, забыл».
     */
    private val ERASE_ALL = Regex(
        "^(?:омни,?\\s+)?(?:пожалуйста,?\\s+)?(?:(?:забудь|удали|сотри|очисти|обнули|сбрось)(?:те)?\\s+(?:вообще\\s+)?" +
            "(?:вс[её]|(?:всю\\s+|свою\\s+)*память|все\\s+(?:данные|воспоминания))(?:\\s+(?:обо мне|про меня)|,?\\s+что\\s+(?:ты\\s+)?(?:обо мне\\s+|про меня\\s+)?" +
            "(?:помнишь|знаешь|запомнил\\p{L}*)(?:\\s+(?:обо мне|про меня))?)?|" +
            "(?:forget|erase|delete|wipe|clear)\\s+(?:everything|all|your memory|the memory)(?:\\s+(?:about me|(?:that\\s+)?you (?:know|remember)(?: about me)?))?|" +
            "hemmesini\\s+unut\\p{L}*|hemme zady\\s+unut\\p{L}*)\\s*[.!?]*$",
        RegexOption.IGNORE_CASE
    )

    fun asksToEraseAll(text: String): Boolean = ERASE_ALL.matches(text.trim())

    /** Предложения реплики, в которых есть просьба; пусто — просьбы нет. */
    fun sentences(text: String): List<String> = split(text).filter { isRequest(it) }

    /**
     * Просьба вместе с предложением перед ней: «Кажется, я говорил про зарплату. Забудь это» —
     * без первого предложения не понять, о чём речь.
     */
    fun wording(text: String): String {
        val all = split(text)
        val asked = all.indices.filter { isRequest(all[it]) }
        return all.filterIndexed { i, _ -> i in asked || i + 1 in asked }.joinToString(" ")
    }

    private fun split(text: String): List<String> = text.split(SENTENCE).map { it.trim() }.filter { it.isNotEmpty() }

    private fun isRequest(sentence: String): Boolean {
        val rest = sentence.replace(REMIND_ME, " ")
        return RU.containsMatchIn(rest) || TK.containsMatchIn(rest) || EN.containsMatchIn(rest)
    }

    private val SENTENCE = Regex("(?<=[.!?…;])\\s+|\\n+")
}
