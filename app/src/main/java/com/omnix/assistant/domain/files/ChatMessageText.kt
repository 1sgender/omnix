package com.omnix.assistant.domain.files

/**
 * Текст сообщения пользователя без служебных блоков: картинка и файл лежат
 * внутри текста маркерами ([ChatImageCodec], [ChatAttachmentCodec]), а
 * копируют, выделяют и правят только написанные слова.
 */
object ChatMessageText {

    /** Что написал человек; пусто — отправлен только файл или фото. */
    fun visible(text: String): String =
        ChatAttachmentCodec.decode(ChatImageCodec.decode(text).question).question

    /** То же сообщение с новыми словами: приложенные файл и фото остаются. */
    fun withWords(text: String, words: String): String {
        val old = visible(text)
        val attached = if (text.endsWith(old)) text.dropLast(old.length) else ""
        return (attached + words.trim()).trim()
    }

    /** Ссылки из текста по порядку, без повторов. */
    fun links(text: String, limit: Int = MAX_LINKS): List<String> =
        LINK.findAll(text)
            .map { it.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '»', '"', '\'', '*', '_') }
            .distinct()
            .take(limit)
            .toList()

    private val LINK = Regex("""https?://[^\s<>|]+""", RegexOption.IGNORE_CASE)
    private const val MAX_LINKS = 3
}
