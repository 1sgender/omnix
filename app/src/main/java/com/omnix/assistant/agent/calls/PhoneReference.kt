package com.omnix.assistant.agent.calls

/**
 * Человек, которого назвали не именем, а событием в телефоне: «последнему звонившему», «тому, кто
 * написал последнюю смс». Кто это, знает журнал звонков, поэтому переспрашивать номер незачем
 * (28.12: на «добавь в контакты последнего позвонившего» OMNIX просил номер).
 */
enum class PhoneReference {
    LAST_CALLER, LAST_MISSED, LAST_DIALED, LAST_SMS_SENDER;

    companion object {
        private const val MAX_WORDS = 9
        private val NOT_LETTERS = Regex("[^\\p{L}\\p{N}'‘’]+")

        private val SMS = Regex("смс|sms|эсэмэс|сообщени|написа|писал|texted|ýazan|yazan|жазған|yozgan")
        private val MISSED = Regex("пропущенн|missed|cevapsız|jogapsyz")
        private val DIALED = Regex(
            "(?:кому|которому|которой|кого)\\s+(?:я\\s+)?(?:последн\\p{L}*\\s+)?(?:раз\\s+)?(?:я\\s+)?(?:зво|позво|наб)|я\\s+(?:последн\\p{L}*\\s+)?(?:раз\\s+)?(?:зво|позво|набира|набра)|" +
                "набранн|исходящ|dialed|dialled|outgoing|i called|called last by me"
        )
        private val CALLED = Regex(
            "звонивш|звонил|звонящ|входящ|звонок|звонка|вызов|\\bcall|caller|arayan|jaň eden|jan eden|qo.?ng.?iroq|қоңырау"
        )
        private val LAST = Regex("последн|крайн|только что|сейчас|недавно|\\blast\\b|latest|\\bson\\b|soňky|sonky|oxirgi|соңғы")
        private val WHO_CALLED = Regex("^(?:то\\p{L}{1,2}\\s+)?(?:человек\\p{L}*\\s+)?(?:кто|который|которая|котор\\p{L}+)\\s+(?:мне\\s+|нам\\s+)?(?:зво|позво)нил")

        fun parse(words: String): PhoneReference? {
            val q = words.lowercase().replace('ё', 'е').replace('_', ' ').split(NOT_LETTERS).filter { it.isNotEmpty() }
                .takeIf { it.size in 2..MAX_WORDS }?.joinToString(" ") ?: return null
            if (!LAST.containsMatchIn(q)) return if (WHO_CALLED.containsMatchIn(q)) LAST_CALLER else null
            return when {
                MISSED.containsMatchIn(q) -> LAST_MISSED
                DIALED.containsMatchIn(q) -> LAST_DIALED
                SMS.containsMatchIn(q) -> LAST_SMS_SENDER
                CALLED.containsMatchIn(q) -> LAST_CALLER
                else -> null
            }
        }
    }
}
