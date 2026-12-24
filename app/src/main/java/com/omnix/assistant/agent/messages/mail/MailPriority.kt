package com.omnix.assistant.agent.messages.mail

/**
 * Личное письмо или рассылка. На «проверь почту» OMNIX читает письма от людей,
 * а рассылки, уведомления сервисов и автоответы только считает: владелец
 * не должен слушать пять рекламных писем, чтобы услышать одно важное.
 *
 * Признаки рассылки — стандартные заголовки (RFC 2369, RFC 3834, Precedence)
 * и служебный адрес отправителя. Обычные адреса вроде info@ или support@
 * рассылкой не считаются: на них часто пишут живые люди.
 */
internal object MailPriority {

    /** Заголовки, которые нужно запросить у сервера, чтобы отличить рассылку. */
    const val HEADER_FIELDS = "LIST-UNSUBSCRIBE LIST-ID PRECEDENCE AUTO-SUBMITTED"

    private val BULK_PRECEDENCE = setOf("bulk", "list", "junk")

    private val ROBOT_ADDRESS = Regex(
        "^(?:no-?reply|do-?not-?reply|donotreply|notifications?|notify|newsletters?|news|marketing|promo|" +
            "mailer-daemon|postmaster|bounces?)(?:[+._-].*)?$"
    )

    /** [headers] — разобранные [MimeText.headers], имена в нижнем регистре. */
    fun isBulk(headers: Map<String, String>): Boolean {
        if (!headers["list-unsubscribe"].isNullOrBlank()) return true
        if (!headers["list-id"].isNullOrBlank()) return true
        if (headers["precedence"]?.trim()?.lowercase() in BULK_PRECEDENCE) return true
        val auto = headers["auto-submitted"]?.trim()?.lowercase()
        if (!auto.isNullOrEmpty() && auto != "no") return true
        val local = MimeText.senderAddress(headers["from"].orEmpty()).substringBefore('@').lowercase()
        return ROBOT_ADDRESS.matches(local)
    }
}
