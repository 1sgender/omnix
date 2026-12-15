package com.omnix.assistant.agent.messages.mail

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Base64

/**
 * Текст письма для речи: заголовки (RFC 5322, RFC 2047), части письма (RFC 2046),
 * base64 и quoted-printable, кодировки (utf-8, windows-1251, koi8-r…), HTML → текст.
 * Тело может быть обрезано (сервер отдаёт только начало) — разбор это переносит.
 */
object MimeText {

    /** Заголовки письма: имя в нижнем регистре → значение (уже раскодированное). */
    fun headers(raw: ByteArray): Map<String, String> {
        val text = String(raw, Charsets.UTF_8)
        val result = LinkedHashMap<String, String>()
        var name: String? = null
        val value = StringBuilder()
        fun flush() {
            val key = name ?: return
            if (key !in result) result[key] = decodeWords(value.toString().trim())
        }
        for (line in text.split("\r\n", "\n")) {
            if (line.isEmpty()) {
                if (name != null) break else continue
            }
            if (line[0] == ' ' || line[0] == '\t') {
                value.append(' ').append(line.trim())
                continue
            }
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            flush()
            name = line.substring(0, colon).trim().lowercase()
            value.setLength(0)
            value.append(line.substring(colon + 1).trim())
        }
        flush()
        return result
    }

    /** «=?UTF-8?B?0J/RgNC40LLQtdGC?=» → «Привет»; соседние кодированные слова склеиваются. */
    fun decodeWords(value: String): String {
        if (!value.contains("=?")) return value
        val sb = StringBuilder()
        var last = 0
        var previousWasEncoded = false
        for (m in ENCODED_WORD.findAll(value)) {
            val between = value.substring(last, m.range.first)
            if (!(previousWasEncoded && between.isBlank())) sb.append(between)
            val decoded = decodeWord(m.groupValues[1], m.groupValues[2], m.groupValues[3])
            if (decoded != null) {
                sb.append(decoded)
                previousWasEncoded = true
            } else {
                sb.append(m.value)
                previousWasEncoded = false
            }
            last = m.range.last + 1
        }
        sb.append(value.substring(last))
        return sb.toString()
    }

    private fun decodeWord(charsetName: String, encoding: String, text: String): String? {
        val charset = charsetOf(charsetName.substringBefore('*')) ?: return null
        val bytes = when (encoding.uppercase()) {
            "B" -> base64(text.toByteArray(Charsets.US_ASCII))
            "Q" -> quotedPrintable(text.replace('_', ' ').toByteArray(Charsets.US_ASCII), header = true)
            else -> return null
        }
        return String(bytes, charset)
    }

    /** Отправитель для речи: имя из «Имя <адрес>», иначе адрес до «@». */
    fun senderName(from: String): String {
        val trimmed = from.trim()
        val angle = trimmed.indexOf('<')
        val name = if (angle > 0) trimmed.substring(0, angle).trim().trim('"', '\'', ' ') else ""
        if (name.isNotEmpty()) return name
        val address = senderAddress(trimmed)
        return address.substringBefore('@').ifEmpty { trimmed }
    }

    fun senderAddress(from: String): String {
        val start = from.indexOf('<')
        val end = from.indexOf('>', start + 1)
        val address = if (start >= 0 && end > start) from.substring(start + 1, end) else from
        return address.trim().trim('"').lowercase()
    }

    /**
     * Текст письма: в multipart/alternative — простой текст, иначе HTML без
     * разметки; вложения пропускаются.
     */
    fun bodyText(contentType: String?, transferEncoding: String?, body: ByteArray, depth: Int = 0): String {
        val type = ContentType.parse(contentType)
        if (type.isMultipart) {
            val boundary = type.params["boundary"] ?: return ""
            if (depth >= MAX_DEPTH) return ""
            val parts = splitParts(body, boundary)
            val ordered = if (type.subtype == "alternative") {
                parts.sortedBy { part -> partRank(ContentType.parse(part.headers["content-type"])) }
            } else {
                parts
            }
            for (part in ordered) {
                val disposition = part.headers["content-disposition"].orEmpty().lowercase()
                if (disposition.startsWith("attachment")) continue
                val text = bodyText(part.headers["content-type"], part.headers["content-transfer-encoding"], part.body, depth + 1)
                if (text.isNotBlank()) return text
            }
            return ""
        }
        if (type.type != "text") return ""
        val decoded = decodeTransfer(transferEncoding, body)
        val charset = charsetOf(type.params["charset"]) ?: Charsets.UTF_8
        val text = String(decoded, charset)
        return if (type.subtype == "html") htmlToText(text) else normalize(text)
    }

    /** Простой текст первым, HTML вторым, остальное после. */
    private fun partRank(type: ContentType): Int = when {
        type.type == "text" && type.subtype == "plain" -> 0
        type.type == "text" && type.subtype == "html" -> 1
        type.isMultipart -> 2
        else -> 3
    }

    private class Part(val headers: Map<String, String>, val body: ByteArray)

    private fun splitParts(body: ByteArray, boundary: String): List<Part> {
        // ISO-8859-1 сохраняет байты один к одному: границы ищем в тексте, части берём байтами.
        val text = String(body, Charsets.ISO_8859_1)
        val delimiter = "--$boundary"
        val parts = ArrayList<Part>()
        var index = text.indexOf(delimiter)
        while (index >= 0 && parts.size < MAX_PARTS) {
            val afterDelimiter = index + delimiter.length
            if (text.startsWith("--", afterDelimiter)) break
            val start = text.indexOf('\n', afterDelimiter).takeIf { it >= 0 }?.plus(1) ?: break
            val next = text.indexOf("\n$delimiter", start)
            val end = if (next >= 0) next else text.length
            val chunk = text.substring(start, end).removeSuffix("\r")
            val split = headerEnd(chunk)
            val headerBytes = chunk.substring(0, split.first).toByteArray(Charsets.ISO_8859_1)
            val partBody = chunk.substring(split.second).toByteArray(Charsets.ISO_8859_1)
            parts += Part(headers(headerBytes), partBody)
            if (next < 0) break
            index = next + 1
        }
        return parts
    }

    /** Конец заголовков части: (где кончаются заголовки, где начинается тело). */
    private fun headerEnd(chunk: String): Pair<Int, Int> {
        val crlf = chunk.indexOf("\r\n\r\n")
        val lf = chunk.indexOf("\n\n")
        return when {
            crlf >= 0 && (lf < 0 || crlf <= lf) -> crlf to crlf + 4
            lf >= 0 -> lf to lf + 2
            // Обрезанная часть: одни заголовки, тела нет.
            else -> chunk.length to chunk.length
        }
    }

    private fun decodeTransfer(encoding: String?, body: ByteArray): ByteArray =
        when (encoding?.trim()?.lowercase()) {
            "base64" -> base64(body)
            "quoted-printable" -> quotedPrintable(body, header = false)
            else -> body
        }

    /** Base64 без пробелов и переносов; обрезанный хвост отбрасывается. */
    private fun base64(raw: ByteArray): ByteArray {
        val clean = String(raw, Charsets.ISO_8859_1).substringBefore('=').filter { it in BASE64_ALPHABET }
        val usable = clean.length - clean.length % 4
        val padded = clean.substring(0, usable) + when (clean.length % 4) {
            2 -> clean.takeLast(2) + "=="
            3 -> clean.takeLast(3) + "="
            else -> ""
        }
        return try {
            Base64.getDecoder().decode(padded)
        } catch (e: IllegalArgumentException) {
            ByteArray(0)
        }
    }

    private fun quotedPrintable(raw: ByteArray, header: Boolean): ByteArray {
        val out = ByteArrayOutputStream(raw.size)
        var i = 0
        while (i < raw.size) {
            val b = raw[i].toInt() and 0xFF
            if (b == '='.code) {
                val hi = raw.getOrNull(i + 1)?.let { hex(it) }
                val lo = raw.getOrNull(i + 2)?.let { hex(it) }
                when {
                    hi != null && lo != null -> {
                        out.write(hi * 16 + lo)
                        i += 3
                    }
                    !header && raw.getOrNull(i + 1)?.toInt() == '\r'.code -> i += if (raw.getOrNull(i + 2)?.toInt() == '\n'.code) 3 else 2
                    !header && raw.getOrNull(i + 1)?.toInt() == '\n'.code -> i += 2
                    else -> {
                        out.write(b)
                        i++
                    }
                }
            } else {
                out.write(b)
                i++
            }
        }
        return out.toByteArray()
    }

    private fun hex(b: Byte): Int? = Character.digit(b.toInt().toChar(), 16).takeIf { it >= 0 }

    private fun charsetOf(name: String?): Charset? {
        val clean = name?.trim()?.trim('"')?.takeIf { it.isNotEmpty() } ?: return null
        val alias = when (clean.lowercase()) {
            "cp1251", "win-1251" -> "windows-1251"
            "utf8" -> "UTF-8"
            else -> clean
        }
        return try {
            Charset.forName(alias)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** HTML письма в читаемый текст: без стилей, скриптов, тегов и сущностей. */
    fun htmlToText(html: String): String {
        var text = html.replace(HTML_COMMENT, " ")
            .replace(HTML_HIDDEN_BLOCK, " ")
            .replace(HTML_BREAK, "\n")
            .replace(HTML_TAG, " ")
        text = HTML_ENTITY.replace(text) { m -> entity(m.groupValues[1]) ?: m.value }
        return normalize(text)
    }

    private fun entity(name: String): String? = when {
        name.startsWith("#x") || name.startsWith("#X") ->
            name.substring(2).toIntOrNull(16)?.let { codePoint(it) }
        name.startsWith("#") -> name.substring(1).toIntOrNull()?.let { codePoint(it) }
        else -> NAMED_ENTITIES[name.lowercase()]
    }

    private fun codePoint(cp: Int): String? =
        if (Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else null

    /** Пробелы и пустые строки схлопываются, цитаты ответов («> …») убираются. */
    fun normalize(text: String): String = text
        .replace('\u00A0', ' ')
        .split('\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith(">") }
        .joinToString("\n")
        .replace(SPACES, " ")
        .trim()

    private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val MAX_DEPTH = 5
    private const val MAX_PARTS = 30
    private val ENCODED_WORD = Regex("=\\?([^?\\s]+)\\?([bBqQ])\\?([^?\\s]*)\\?=")
    private val HTML_COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val HTML_HIDDEN_BLOCK = Regex(
        "<(style|script|head|title)[^>]*>.*?</\\1\\s*>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val HTML_BREAK = Regex("<(br|/p|/div|/tr|/li|/h[1-6])[^>]*>", RegexOption.IGNORE_CASE)
    private val HTML_TAG = Regex("<[^>]*>")
    private val HTML_ENTITY = Regex("&(#[xX]?[0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});")
    private val SPACES = Regex("[ \\t\\r\\f]+")
    private val NAMED_ENTITIES = mapOf(
        "nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "laquo" to "«", "raquo" to "»", "mdash" to "—", "ndash" to "–", "hellip" to "…",
        "copy" to "©", "reg" to "®", "trade" to "™", "zwnj" to "", "zwj" to ""
    )
}

/** Content-Type: тип, подтип и параметры (boundary, charset). */
internal data class ContentType(val type: String, val subtype: String, val params: Map<String, String>) {
    val isMultipart: Boolean get() = type == "multipart"

    companion object {
        private val PARAM = Regex(";\\s*([A-Za-z0-9_*.-]+)\\s*=\\s*(\"([^\"]*)\"|[^;\\s]+)")

        /** Без заголовка письмо считается простым текстом (RFC 2045 §5.2). */
        fun parse(raw: String?): ContentType {
            val value = raw?.trim().orEmpty()
            if (value.isEmpty()) return ContentType("text", "plain", emptyMap())
            val main = value.substringBefore(';').trim().lowercase()
            val type = main.substringBefore('/', "text")
            val subtype = main.substringAfter('/', "plain")
            val params = PARAM.findAll(value).associate { m ->
                val key = m.groupValues[1].lowercase()
                val quoted = m.groups[3]?.value
                key to (quoted ?: m.groupValues[2])
            }
            return ContentType(type, subtype, params)
        }
    }
}
