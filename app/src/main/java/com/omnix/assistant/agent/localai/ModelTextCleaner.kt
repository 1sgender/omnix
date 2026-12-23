package com.omnix.assistant.agent.localai

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Чистит текст офлайн-модели от «сырых» токенов.
 *
 * Словарь Qwen хранит байты в виде печатных букв (таблица GPT-2: пробел — «Ġ»,
 * перевод строки — «Ċ», смайлик — «ðŁĺĬ»). Рантайм переводит их обратно не
 * всегда, и в чат уходило «Привет, Slide!ĠðŁĺĬ» (скриншот владельца 22.12).
 * Здесь такие куски собираются в байты и читаются как UTF-8; то, что не
 * читается, убирается.
 */
object ModelTextCleaner {

    /** Символ таблицы → байт. Обычные латинские буквы и знаки означают сами себя. */
    private val BYTE_OF: Map<Char, Int> = buildMap {
        val printable = ('!'.code..'~'.code) + (0xA1..0xAC) + (0xAE..0xFF)
        printable.forEach { put(it.toChar(), it) }
        var next = FIRST_SHIFTED
        for (byte in 0..0xFF) {
            if (byte !in printable) put((next++).toChar(), byte)
        }
    }

    private const val FIRST_SHIFTED = 0x100
    private const val DELETE_CHAR = 0x7F

    /** Кусок из одних букв таблицы за пределами ASCII: в нём и прячутся байты. */
    private val RAW_RUN = Regex("[\u00A1-\u00AC\u00AE-\u0143]+")

    /** Знаки, которых в живом тексте шести языков приложения не бывает. */
    private const val SPACE_MARK = '\u0120'
    private const val LINE_MARK = '\u010A'

    /** Буквы туркменского, турецкого, узбекского и европейских языков: это текст, а не байты. */
    private const val LIVE_LETTERS = "äçöüýğıâêîûéèàñóáíúßÄÇÖÜÝĞİ«»°№–"

    fun clean(text: String): String {
        if (text.none { it.code in 0xA1..0x143 }) return text
        return RAW_RUN.replace(text) { decodeRun(it.value) }
    }

    private fun decodeRun(run: String): String {
        val whole = decodeBytes(run)
        if (whole != null) return whole
        if (SPACE_MARK !in run && LINE_MARK !in run) return run
        // В куске есть явная метка токена, но целиком он не читается: переводим
        // метки, остальное разбираем по частям: живые буквы оставляем, обрывки байтов — нет.
        val parts = StringBuilder()
        val pending = StringBuilder()
        fun flush() {
            if (pending.isEmpty()) return
            parts.append(decodeBytes(pending.toString()) ?: pending.filter { it in LIVE_LETTERS })
            pending.setLength(0)
        }
        for (c in run) {
            when (c) {
                SPACE_MARK -> { flush(); parts.append(' ') }
                LINE_MARK -> { flush(); parts.append('\n') }
                else -> pending.append(c)
            }
        }
        flush()
        return parts.toString()
    }

    /** Буквы таблицы → байты → UTF-8; null, если это не байты, а обычные «ö», «ç», «ğ». */
    private fun decodeBytes(run: String): String? {
        val bytes = ByteArray(run.length)
        run.forEachIndexed { index, c -> bytes[index] = (BYTE_OF[c] ?: return null).toByte() }
        val decoded = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        // «ğ» по таблице — управляющий символ: значит, это буква, а не байт.
        val control = decoded.any { it.code < ' '.code && it != '\n' && it != '\t' || it.code == DELETE_CHAR }
        return decoded.takeUnless { control }
    }
}
