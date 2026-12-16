package com.omnix.assistant.agent.messages.mail

/**
 * Подключение почты в несколько касаний: где у почтового сервиса создаётся пароль
 * приложения и как узнать такой пароль в буфере обмена, когда человек вернулся
 * в OMNIX, скопировав его.
 */
object MailSetup {

    private const val GOOGLE_APP_PASSWORDS = "https://myaccount.google.com/apppasswords"
    private const val GOOGLE_TWO_STEP = "https://myaccount.google.com/signinoptions/twosv"
    private const val MAILRU_APP_PASSWORDS = "https://account.mail.ru/user/2-step-auth/passwords"
    private const val YANDEX_APP_PASSWORDS = "https://id.yandex.ru/security/app-passwords"

    enum class Provider { GMAIL, MAILRU, YANDEX, OTHER }

    fun providerOf(email: String): Provider = when (MailProviders.knownHost(email)) {
        "imap.gmail.com" -> Provider.GMAIL
        "imap.mail.ru" -> Provider.MAILRU
        "imap.yandex.ru", "imap.yandex.com" -> Provider.YANDEX
        else -> Provider.OTHER
    }

    /** Страница, где создаётся пароль приложения; null — сервис незнакомый. */
    fun appPasswordUrl(email: String): String? = when (providerOf(email)) {
        Provider.GMAIL -> GOOGLE_APP_PASSWORDS
        Provider.MAILRU -> MAILRU_APP_PASSWORDS
        Provider.YANDEX -> YANDEX_APP_PASSWORDS
        Provider.OTHER -> null
    }

    /** Google не показывает пароли приложений без двухэтапной проверки. */
    fun twoStepUrl(email: String): String? = if (providerOf(email) == Provider.GMAIL) GOOGLE_TWO_STEP else null

    private val GMAIL_SHAPE = Regex("[a-z]{16}")
    private val YANDEX_SHAPE = Regex("[a-z]{16}")
    private val GENERIC_SHAPE = Regex("[A-Za-z0-9]{12,32}")
    private const val MAX_CLIP_CHARS = 48

    /**
     * Пароль приложения из буфера обмена или null, если там что-то другое (ссылка,
     * текст, номер). Пробелы между группами букв («abcd efgh ijkl mnop») убираются.
     */
    fun appPasswordFromClipboard(clip: String?, email: String): String? {
        val text = clip?.trim() ?: return null
        if (text.isEmpty() || text.length > MAX_CLIP_CHARS || '\n' in text) return null
        val compact = text.filterNot { it.isWhitespace() }
        val shape = when (providerOf(email)) {
            Provider.GMAIL -> GMAIL_SHAPE
            Provider.YANDEX -> YANDEX_SHAPE
            Provider.MAILRU, Provider.OTHER -> GENERIC_SHAPE
        }
        if (!shape.matches(compact)) return null
        // Обычное слово или адрес из буфера — не пароль: в пароле Mail.ru есть и буквы, и цифры.
        if (shape == GENERIC_SHAPE && (compact.none { it.isDigit() } || compact.none { it.isLetter() })) return null
        return compact
    }
}
