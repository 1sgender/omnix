package com.omnix.assistant.agent.contacts

import com.omnix.assistant.voice.bargein.BargeInPhrases
import javax.inject.Inject
import javax.inject.Singleton

/** Номер телефон нашёл сам, не хватает только имени: «Как записать этот номер?». Следующая фраза — имя. */
@Singleton
class NewContactDialog @Inject constructor() {

    sealed interface Answer {
        data class Name(val number: String, val name: String) : Answer
        data object Cancelled : Answer
    }

    private var number: String? = null
    private var until = 0L

    @Synchronized
    fun ask(number: String, nowMs: Long = System.currentTimeMillis()) {
        this.number = number
        until = nowMs + TTL_MS
    }

    @Synchronized
    fun isWaiting(nowMs: Long = System.currentTimeMillis()): Boolean = number != null && nowMs < until

    /**
     * Забирает вопрос: следующая фраза отвечает на него либо он больше не нужен. null — это не имя.
     * @param isOtherCommand фраза — команда («включи музыку»), а не имя.
     */
    @Synchronized
    fun take(text: String, isOtherCommand: Boolean, nowMs: Long = System.currentTimeMillis()): Answer? {
        val asked = number?.takeIf { nowMs < until }
        number = null
        if (asked == null || isOtherCommand) return null
        val said = text.trim().trimEnd('.', '!').trim()
        if (BargeInPhrases.isCancel(said) || CANCEL.matches(said.lowercase())) return Answer.Cancelled
        if (said.endsWith('?') || said.contains('\n')) return null
        val name = said.replace(LEAD, "").trim(' ', ',', '«', '»', '"')
        if (name.isEmpty() || name.split(' ').size > MAX_NAME_WORDS || name.none { it.isLetter() }) return null
        return Answer.Name(asked, name.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) })
    }

    private companion object {
        const val TTL_MS = 60_000L
        const val MAX_NAME_WORDS = 4
        val LEAD = Regex("^(?:(?:запиши|сохрани|назови|добавь)(?:\\s+(?:его|её|ее|этот номер|номер))?(?:\\s+(?:как|под именем))?|как|это|его зовут|её зовут|ее зовут|под именем|имя)[\\s,:—-]+", RegexOption.IGNORE_CASE)
        val CANCEL = Regex("(?:не надо|не нужно|отмена|отмени|никак|не записывай|не сохраняй|забудь|нет)")
    }
}
