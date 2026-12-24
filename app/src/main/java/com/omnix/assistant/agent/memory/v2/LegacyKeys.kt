package com.omnix.assistant.agent.memory.v2

/**
 * Ключи прежней памяти и инструмента `memory.remember` («user.name», «user.city»,
 * «family.mother», «sleep.time»…) → субъект и предикат Memory 2.0.
 */
object LegacyKeys {

    fun structured(key: String, value: String): Pair<String, String>? = when (key.trim().lowercase()) {
        "user.name", "name" -> Subjects.USER to Predicates.NAME
        "user.city", "city", "user.location" -> Subjects.USER to Predicates.LIVES_IN
        "user.car" -> Subjects.USER to Predicates.OWNS
        "user.wishlist" -> Subjects.USER to Predicates.WANTS
        "user.job", "user.profession" -> Subjects.USER to Predicates.WORKS_AS
        "user.company", "user.work" -> Subjects.USER to Predicates.WORKS_AT
        "user.birthday", "birthday" -> Subjects.USER to Predicates.BIRTHDAY
        "sleep.time" -> Subjects.USER to Predicates.SLEEP_TIME
        "wake.time" -> Subjects.USER to Predicates.WAKE_TIME
        "family.mother" -> Subjects.person("mother") to Predicates.NAME
        "family.father" -> Subjects.person("father") to Predicates.NAME
        "family.wife" -> Subjects.person("wife") to Predicates.NAME
        "family.husband" -> Subjects.person("husband") to Predicates.NAME
        "family.son" -> Subjects.person("son") to Predicates.NAME
        "family.daughter" -> Subjects.person("daughter") to Predicates.NAME
        "macro.custom" -> Subjects.USER to Predicates.SCENARIO
        else -> null
    }?.takeIf { value.isNotBlank() }

    /** «7», «23.30» → «07:00», «23:30». */
    fun time(value: String): String {
        val m = Regex("(\\d{1,2})(?:[:.](\\d{2}))?").find(value) ?: return value
        return "${m.groupValues[1].padStart(2, '0')}:${m.groupValues[2].ifEmpty { "00" }}"
    }
}
