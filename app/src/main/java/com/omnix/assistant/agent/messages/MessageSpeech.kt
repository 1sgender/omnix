package com.omnix.assistant.agent.messages

/**
 * Как OMNIX произносит входящие сообщения.
 *
 * Подряд идущие сообщения одного чата объединяются («Мама в Telegram, 2 сообщения: …»),
 * длинный текст обрезается, после [MAX_SPOKEN] сообщений — «и ещё N».
 */
object MessageSpeech {

    const val MAX_SPOKEN = 6
    const val MAX_TEXT_CHARS = 220

    fun noNew(app: MessengerApp?, sender: String?): String = when {
        !sender.isNullOrBlank() && app != null -> "Новых сообщений от «$sender» в ${app.label} нет."
        !sender.isNullOrBlank() -> "Новых сообщений от «$sender» нет."
        app != null -> "Новых сообщений в ${app.label} нет."
        else -> "Новых сообщений нет."
    }

    /** Озвучка списка (старые первыми). */
    fun describe(messages: List<IncomingMessage>, announceCount: Boolean = true): String {
        if (messages.isEmpty()) return noNew(null, null)
        val spoken = messages.takeLast(MAX_SPOKEN)
        val skipped = messages.size - spoken.size
        val parts = ArrayList<String>()
        if (announceCount && messages.size > 1) parts += "${countPhrase(messages.size)}."
        if (skipped > 0) parts += "Последние ${spoken.size}."
        for (group in groupByChat(spoken)) parts += chatPhrase(group)
        return parts.joinToString(" ")
    }

    /** «Мама в Telegram: «Ты где?». Ответить?» — для озвучки без вопроса пользователя. */
    fun announce(messages: List<IncomingMessage>, offerReply: Boolean): String {
        val base = describe(messages, announceCount = false)
        return if (offerReply) "$base Ответить?" else base
    }

    fun countPhrase(n: Int): String = "$n ${plural(n, "новое сообщение", "новых сообщения", "новых сообщений")}"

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

    private fun groupByChat(messages: List<IncomingMessage>): List<List<IncomingMessage>> {
        val groups = ArrayList<MutableList<IncomingMessage>>()
        for (m in messages) {
            val last = groups.lastOrNull()?.lastOrNull()
            if (last != null && last.notificationKey == m.notificationKey && last.sender == m.sender) {
                groups.last().add(m)
            } else {
                groups.add(mutableListOf(m))
            }
        }
        return groups
    }

    private fun chatPhrase(group: List<IncomingMessage>): String {
        val first = group.first()
        val where = if (first.conversation != null) {
            "в группе «${first.conversation}», ${first.app.label}"
        } else {
            "в ${first.app.label}"
        }
        val count = if (group.size > 1) ", ${group.size} ${plural(group.size, "сообщение", "сообщения", "сообщений")}" else ""
        val texts = group.joinToString(" ") { "«${shorten(it.text)}»" }
        return "${first.sender} $where$count: $texts."
    }

    private fun shorten(text: String): String =
        if (text.length <= MAX_TEXT_CHARS) text.trimEnd('.', ' ')
        else text.take(MAX_TEXT_CHARS).substringBeforeLast(' ').trimEnd(',', '.', ' ') + "…"
}
