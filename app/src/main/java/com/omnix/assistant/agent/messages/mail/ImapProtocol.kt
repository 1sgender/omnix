package com.omnix.assistant.agent.messages.mail

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Ошибка почты: [kind] решает, что сказать пользователю. */
class MailException(message: String, val kind: Kind) : Exception(message) {
    enum class Kind {
        /** Сервер отверг адрес или пароль приложения. */
        AUTH,

        /** Сервер не отвечает: нет сети, сервер закрыт, таймаут. */
        NETWORK,

        /** Сервер ответил не по протоколу. */
        PROTOCOL
    }
}

/**
 * Один ответ сервера IMAP: строка с метками литералов `{n}` и сами литералы по
 * порядку (RFC 3501 §4.3). Литерал — тело письма или заголовки, байты как есть.
 */
internal class ImapResponse(val line: String, val literals: List<ByteArray>) {

    /** Метка ответа: «*», «+» или тег команды («a3»). */
    val tag: String get() = line.substringBefore(' ')

    /** Второе слово: OK, NO, BAD, BYE, номер сообщения, SEARCH, CAPABILITY. */
    val word: String get() = line.substringAfter(' ', "").substringBefore(' ').uppercase()

    /** Разбор в значения: строка, байты литерала, список или null (NIL). */
    fun values(): List<Any?> = ImapTokenizer(line, literals).parseAll()
}

/** Чтение ответов IMAP из потока: строки до CRLF и литералы после `{n}`. */
internal class ImapReader(private val input: InputStream) {

    fun read(): ImapResponse {
        val line = StringBuilder()
        val literals = ArrayList<ByteArray>()
        var total = 0L
        while (true) {
            val part = readLine()
            line.append(part)
            val size = literalSize(part) ?: return ImapResponse(line.toString(), literals)
            total += size
            if (size > MAX_LITERAL || total > MAX_RESPONSE) {
                throw MailException("IMAP literal too large", MailException.Kind.PROTOCOL)
            }
            literals += readExactly(size.toInt())
        }
    }

    private fun readLine(): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw MailException("IMAP connection closed", MailException.Kind.NETWORK)
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
            if (out.size() > MAX_LINE) throw MailException("IMAP line too long", MailException.Kind.PROTOCOL)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun readExactly(size: Int): ByteArray {
        val buffer = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val n = input.read(buffer, offset, size - offset)
            if (n < 0) throw MailException("IMAP connection closed", MailException.Kind.NETWORK)
            offset += n
        }
        return buffer
    }

    companion object {
        private const val MAX_LINE = 1 shl 20
        private const val MAX_LITERAL = 4L shl 20
        private const val MAX_RESPONSE = 16L shl 20
        // «}» экранирована: регулярки Android (ICU) не принимают голую «}», в отличие от JVM —
        // приложение падало при первом обращении к почте (17.12).
        private val LITERAL_TAIL = Regex("\\{(\\d{1,9})\\+?\\}$")

        fun literalSize(line: String): Long? = LITERAL_TAIL.find(line)?.groupValues?.get(1)?.toLongOrNull()
    }
}

/**
 * Разбор строки ответа IMAP в значения. Атом с квадратными скобками
 * («BODY[HEADER.FIELDS (FROM SUBJECT)]», «[UIDVALIDITY 5]») читается целиком,
 * вместе с пробелами и скобками внутри. Незакрытый список не роняет разбор.
 */
internal class ImapTokenizer(private val s: String, private val literals: List<ByteArray>) {
    private var pos = 0
    private var literal = 0

    fun parseAll(): List<Any?> {
        val out = ArrayList<Any?>()
        while (true) {
            skipSpaces()
            if (pos >= s.length) return out
            out += value()
        }
    }

    private fun value(): Any? = when (s[pos]) {
        '(' -> list()
        '"' -> quoted()
        '{' -> literalOrAtom()
        else -> atom()
    }

    private fun list(): List<Any?> {
        pos++
        val out = ArrayList<Any?>()
        while (true) {
            skipSpaces()
            if (pos >= s.length) return out
            if (s[pos] == ')') {
                pos++
                return out
            }
            out += value()
        }
    }

    private fun quoted(): String {
        pos++
        val sb = StringBuilder()
        while (pos < s.length) {
            val c = s[pos++]
            when {
                c == '\\' && pos < s.length -> sb.append(s[pos++])
                c == '"' -> return sb.toString()
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun literalOrAtom(): Any? {
        val close = s.indexOf('}', pos)
        val size = if (close > pos) s.substring(pos + 1, close).trimEnd('+').toIntOrNull() else null
        if (size == null) return atom()
        pos = close + 1
        return literals.getOrNull(literal++) ?: ByteArray(0)
    }

    private fun atom(): String? {
        val start = pos
        var depth = 0
        while (pos < s.length) {
            val c = s[pos]
            if (c == '[') depth++
            if (c == ']' && depth > 0) depth--
            if (depth == 0 && (c == ' ' || c == ')' || c == '(')) break
            pos++
        }
        if (pos == start) {
            // Одинокая «)» вне списка: пропускаем, чтобы не зациклиться.
            pos++
            return null
        }
        val text = s.substring(start, pos)
        return if (text.equals("NIL", ignoreCase = true)) null else text
    }

    private fun skipSpaces() {
        while (pos < s.length && s[pos] == ' ') pos++
    }
}

/** Строка в кавычках IMAP: только печатный ASCII, иначе пароль не уйдёт как есть. */
internal object ImapQuote {
    fun quote(value: String): String {
        require(value.all { it in ' '..'~' }) { "IMAP quoted string must be printable ASCII" }
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}
