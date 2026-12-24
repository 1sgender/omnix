package com.omnix.assistant.agent.memory.copy

import java.security.SecureRandom

/**
 * Код копии памяти. OMNIX придумывает его сам, чтобы копия работала сразу после установки;
 * человек записывает его или ставит вместо него свой пароль.
 */
object CopyCode {
    /** Без похожих знаков: 0 и O, 1, I и L. */
    private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    private const val GROUPS = 4
    private const val IN_GROUP = 4

    /** 16 знаков — 79 бит: перебрать нельзя, записать на бумагу легко. */
    fun create(random: SecureRandom = SecureRandom()): String =
        grouped(CharArray(GROUPS * IN_GROUP) { ALPHABET[random.nextInt(ALPHABET.length)] }.concatToString())

    /** Код, набранный строчными, с пробелами или без чёрточек. null — это не код, а свой пароль. */
    fun normalize(typed: String): String? {
        val plain = typed.filterNot { it.isWhitespace() || it == '-' || it == '–' || it == '—' }.uppercase()
        return if (plain.length == GROUPS * IN_GROUP && plain.all { it in ALPHABET }) grouped(plain) else null
    }

    private fun grouped(plain: String): String = plain.chunked(IN_GROUP).joinToString("-")
}
