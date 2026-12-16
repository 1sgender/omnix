package com.omnix.assistant.agent.messages.mail

import com.omnix.assistant.agent.messages.MessageSpeech
import com.omnix.assistant.agent.messages.MessageText

/**
 * Как OMNIX читает письма: «2 новых письма. От Google: «Вход в аккаунт». …».
 * Одно письмо читается подробнее, несколько — тема и начало текста. Ссылки не
 * произносятся.
 */
object MailSpeech {

    const val SINGLE_TEXT_CHARS = 600
    const val MANY_TEXT_CHARS = 140

    const val NOT_CONNECTED_HINT =
        "Чтобы я читал весь почтовый ящик, подключите почту: Настройки → Голос → Почта."

    fun noNew(sender: String?, important: Boolean): String = when {
        !sender.isNullOrBlank() -> "Новых писем от «$sender» нет."
        important -> "Новых важных писем нет."
        else -> "Новых писем нет."
    }

    fun noRecent(sender: String?): String =
        if (!sender.isNullOrBlank()) "Писем от «$sender» за последний месяц нет." else "Писем за последний месяц нет."

    fun failed(kind: MailException.Kind): String = when (kind) {
        MailException.Kind.AUTH ->
            "Почта не приняла пароль приложения. Создайте новый пароль приложения и подключите почту заново: Настройки → Голос → Почта."
        MailException.Kind.NETWORK -> "Почтовый сервер не отвечает. Проверьте интернет или включите VPN."
        MailException.Kind.PROTOCOL -> "Почтовый сервер ответил ошибкой. Попробуйте позже."
    }

    /** Письма старые первыми. */
    fun describe(messages: List<MailMessage>, newOnly: Boolean, important: Boolean = false, skippedBulk: Int = 0): String {
        if (messages.isEmpty()) return noNew(null, important)
        // Рассылки пропущены — значит, прочитанное выбрано как важное.
        if (skippedBulk > 0) {
            val n = skippedBulk
            val rest = "Ещё $n ${MessageSpeech.plural(n, "рассылка", "рассылки", "рассылок")} — их не читаю."
            return describe(messages, newOnly, important = true) + " " + rest
        }
        val n = messages.size
        val head = when {
            n == 1 && newOnly -> if (important) "Новое важное письмо." else "Новое письмо."
            n == 1 -> "Последнее письмо."
            newOnly -> "$n ${MessageSpeech.plural(n, if (important) "новое важное письмо" else "новое письмо", if (important) "новых важных письма" else "новых письма", if (important) "новых важных писем" else "новых писем")}."
            else -> "Последние $n ${MessageSpeech.plural(n, "письмо", "письма", "писем")}."
        }
        val limit = if (n == 1) SINGLE_TEXT_CHARS else MANY_TEXT_CHARS
        val parts = messages.map { letter(it, limit) }
        return (listOf(head) + parts).joinToString(" ")
    }

    private fun letter(message: MailMessage, limit: Int): String {
        val subject = clean(message.subject).ifEmpty { "без темы" }
        val text = shorten(clean(message.text), limit)
        val body = if (text.isEmpty() || text.equals(subject, ignoreCase = true)) "" else " $text"
        return "От ${clean(message.sender).ifEmpty { message.address }}: «${subject.trimEnd('.', ' ')}».$body"
    }

    /** Без ссылок, эмодзи и переносов строк. */
    fun clean(text: String): String = MessageText.clean(text.replace(URL, " ").replace('\n', ' '))

    private fun shorten(text: String, limit: Int): String = when {
        text.isEmpty() -> ""
        text.length <= limit -> text.trimEnd() + if (text.trimEnd().last() in ".!?…") "" else "."
        else -> text.take(limit).substringBeforeLast(' ').trimEnd(',', '.', ' ', ':', ';', '-') + "…"
    }

    private val URL = Regex("(https?://|www\\.)\\S+", RegexOption.IGNORE_CASE)
}
