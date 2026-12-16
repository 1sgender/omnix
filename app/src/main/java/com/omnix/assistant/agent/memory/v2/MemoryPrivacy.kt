package com.omnix.assistant.agent.memory.v2

/**
 * Memory Privacy Engine: чувствительность записи и что из памяти можно
 * показать облачной модели.
 *
 * SENSITIVE (здоровье, деньги, документы, пароли, коды, номера карт) остаётся
 * на телефоне: локальная модель видит, облачная — никогда. PERSONAL уходит в
 * облако только если нужен для ответа и пользователь не выключил это.
 */
object MemoryPrivacy {

    private const val NB = "(?<!\\p{L})"
    private const val NA = "(?!\\p{L})"

    private val SECRET = Regex(
        "(?iu)(парол|пин-?код|${NB}pin$NA|${NB}cvv$NA|${NB}cvc$NA|код из смс|код подтверждения|password|passcode|${NB}parol|açar söz|acar soz|" +
            "паспорт|passport|pasport|снилс|${NB}инн$NA|${NB}iban$NA|${NB}swift$NA|номер карты|card number|kart belgisi|" +
            "банковск\\p{L}* сч|bank account|seed phrase|сид-фраз|private key|секретн\\p{L}* ключ)"
    )
    private val CARD = Regex("(?<!\\d)(?:\\d[ -]?){13,19}(?!\\d)")
    private val MONEY = Regex(
        "(?iu)(зарплат|${NB}долг(?:а|и|ов|у|ом)?$NA|${NB}кредит|ипотек|salary|${NB}debts?$NA|${NB}loans?$NA|mortgage|" +
            "${NB}a[ýy]lyk$NA|${NB}karz|${NB}bergi)"
    )
    private val HEALTH = Regex(
        "(?iu)(диабет|астм|аллерги|гипертони|давлени|мигрен|гастрит|депресси|бессонниц|беременн|онколог|${NB}вич$NA|" +
            "diabet|asthma|allerg|hypertension|blood pressure|migraine|depression|insomnia|pregnan|${NB}hiv$NA|${NB}kesel|derman|lukman)"
    )

    fun classify(predicate: String, obj: String, text: String): Sensitivity {
        val spec = Predicates.spec(predicate)
        if (spec.sensitivity == Sensitivity.SENSITIVE) return Sensitivity.SENSITIVE
        val all = "$obj $text"
        if (SECRET.containsMatchIn(all) || CARD.containsMatchIn(all) || HEALTH.containsMatchIn(all) || MONEY.containsMatchIn(all)) {
            return Sensitivity.SENSITIVE
        }
        return spec.sensitivity
    }

    /** Может ли факт попасть в контекст облачной модели. */
    fun cloudAllowed(fact: MemoryFact, personalAllowed: Boolean): Boolean = when (fact.sensitivity) {
        Sensitivity.PUBLIC -> true
        Sensitivity.PERSONAL -> personalAllowed
        Sensitivity.SENSITIVE -> false
    }
}
