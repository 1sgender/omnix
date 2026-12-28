package com.omnix.assistant.agent.messages.autochat

import com.omnix.assistant.agent.calls.PhoneReference
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.MessengerReplyPlanner
import com.omnix.assistant.agent.messages.MessengerVoiceCommand

/**
 * «Напиши Давуту привет, и если он ответит, веди с ним диалог сам» (28.12): раньше уходило одно
 * сообщение, а вторая половина просьбы терялась. Первый текст — слова человека, без него OMNIX здоровается сам.
 */
internal object WriteAndChatCommand {

    private const val END = "(?![\\p{L}\\p{N}])"
    private const val HEAD_WORDS = 5
    private const val MAX_NAME_WORDS = 3
    private const val MAX_REFERENCE_WORDS = 6

    private val WRITE = Regex(
        "^(?:напиши|напишите|отправь|отправьте|пошли|скинь|write|text|message|send)$END\\s+" +
            "(?:(?:сообщение|смс|sms|to|a message to)\\s+)?(.+)$"
    )

    /** «…и если ответит, …»: дальше должно стоять, что переписку продолжает OMNIX. */
    private val IF_ANSWERS = Regex(
        "[\\s,.;:—-]+(?:(?:и|а|но|потом|затем|дальше|and|then)[\\s,]+)*(?:если|когда|как только|после того как|if|when|once)$END" +
            ".{0,40}?(?:ответ|отвеч|напиш|отпиш|repl|answer|respond|writes)\\p{L}*(.*)$"
    )
    private val AND_THEN = Regex("[\\s,.;:—-]+(?:и|а|потом|затем|дальше|and|then)[\\s,]+(.*)$")
    private val KEEP_TALKING = Regex(
        "(?:веди|вести|продолж|общай|пообщай|переписывай|отвечай|поддерж|болтай|разговаривай|поговори|говори|keep|continue|carry on|chat|talk|handle|reply)"
    )
    private val BY_YOURSELF = Regex(
        "(?<!\\p{L})(?:сам|сама|само\\p{L}*тельно|за меня|вместо меня|с ним|с ней|с ними|сним|диалог|переписк|разговор|бесед|общени|общать|" +
            "yourself|for me|with him|with her|with them|the conversation|the chat)"
    )
    private val GREETING = setOf("привет", "здравствуй", "здравствуйте", "салам", "алло", "добрый", "доброе", "hi", "hello", "hey")
    private val PRONOUNS = setOf("ему", "ей", "им", "мне", "себе", "него", "неё", "нее", "him", "her", "them", "me", "it")
    private val AFTER_NAME = setOf("что", "чтобы", "про", "о", "об", "that", "about")
    private val REFERENCE_TAIL = setOf("человеку", "контакту", "номеру", "мне", "сейчас")
    private val SMS_WORD = Regex("^(?:отправь|отправьте|пошли|напиши|send)\\s+(?:смс|sms)$END")

    /** @param original фраза человека; [q] — она же строчными буквами, той же длины. */
    fun parse(original: String, q: String): AutoChatRequest? {
        val body = WRITE.find(q)?.groups?.get(1) ?: return null
        val tail = (IF_ANSWERS.find(q) ?: AND_THEN.findAll(q).lastOrNull { continues(it.groupValues[1]) }) ?: return null
        if (!continues(tail.groupValues[1]) || tail.range.first <= body.range.first) return null

        val words = original.substring(body.range.first, tail.range.first).split(' ').filter { it.isNotEmpty() }
        val app = (MessengerApp.fromSpoken(words.take(HEAD_WORDS).joinToString(" "))
            ?: MessengerApp.fromSpoken(words.takeLast(2).joinToString(" "))
            ?: MessengerApp.fromSpoken(tail.value))
        val nameSize = nameSize(words) ?: return null
        val name = words.take(nameSize).joinToString(" ").trim(',', ':', '«', '»', '"')
        val rest = MessengerVoiceCommand.stripApp(words.drop(nameSize).joinToString(" "), HEAD_WORDS).let { text ->
            val last = text.split(' ').takeLast(2)
            if (last.size == 2 && MessengerApp.fromSpoken(last[1]) != null) text.substringBeforeLast(last[0]).trim() else text
        }
        val firstText = MessengerReplyPlanner.cleanMessage(rest).trimEnd(',', ' ').takeIf { it.isNotEmpty() }
        return AutoChatRequest(
            contact = name,
            // SMS платные, и переписку в них OMNIX не ведёт: спросит, где общаться.
            app = app?.takeIf { it in AutoChatCommand.APPS },
            topic = null,
            firstText = firstText,
            writesFirst = !SMS_WORD.containsMatchIn(q) && app != MessengerApp.SMS
        )
    }

    private fun continues(tail: String) = KEEP_TALKING.containsMatchIn(tail) && BY_YOURSELF.containsMatchIn(tail)

    /** Сколько первых слов — имя: до мессенджера, до «что», иначе одно слово и фамилия с большой буквы. */
    private fun nameSize(words: List<String>): Int? {
        referenceSize(words)?.let { return it }
        val first = words.firstOrNull()?.lowercase()?.trim(',', ':') ?: return null
        if (first in PRONOUNS || first.none { it.isLetterOrDigit() } || MessengerApp.fromSpoken(first) != null || first in AFTER_NAME) return null
        if (first in setOf("в", "во", "on", "in")) return null
        if (words[0].last() in ",:") return 1
        val end = words.indices.firstOrNull { i ->
            i > 0 && (words[i].lowercase() in AFTER_NAME || isApp(words, i))
        }
        if (end != null && end <= MAX_NAME_WORDS) return end
        val surname = words.getOrNull(1)
        val hasSurname = surname != null && surname.first().isUpperCase() && words[0].first().isUpperCase() &&
            surname.lowercase().trim(',', '.', '!') !in GREETING
        return if (hasSurname) 2 else 1
    }

    private fun isApp(words: List<String>, i: Int): Boolean =
        MessengerApp.fromSpoken(words[i]) != null ||
            (words[i].lowercase() in setOf("в", "во", "через", "on", "in") && words.getOrNull(i + 1)?.let(MessengerApp::fromSpoken) != null)

    /** «последнему звонившему мне человеку»: самое короткое начало, которое понятно телефону, и его хвост. */
    private fun referenceSize(words: List<String>): Int? {
        val size = (2..minOf(MAX_REFERENCE_WORDS, words.size))
            .firstOrNull { PhoneReference.parse(words.take(it).joinToString(" ")) != null } ?: return null
        return size + words.drop(size).takeWhile { it.lowercase().trim(',') in REFERENCE_TAIL }.size
    }
}
