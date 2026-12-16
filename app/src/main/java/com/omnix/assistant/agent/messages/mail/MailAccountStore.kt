package com.omnix.assistant.agent.messages.mail

import android.content.Context
import android.content.SharedPreferences
import com.omnix.assistant.core.security.SecurePrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Подключённый почтовый ящик. [password] — пароль приложения, не основной пароль. */
data class MailAccount(val email: String, val password: String, val host: String, val port: Int = ImapClient.PORT) {
    /** Без пароля: для логов и экрана. */
    override fun toString(): String = "MailAccount($email @ $host:$port)"
}

/** Где лежит подключённый ящик (за интерфейсом — для JVM-тестов). */
interface MailAccountStore {
    fun load(): MailAccount?
    fun save(account: MailAccount)
    fun clear()

    /** Хранилище в памяти: тесты и сборки без телефона. */
    class InMemory(private var account: MailAccount? = null) : MailAccountStore {
        override fun load(): MailAccount? = account
        override fun save(account: MailAccount) {
            this.account = account
        }
        override fun clear() {
            account = null
        }
    }
}

/**
 * Ящик в зашифрованных настройках телефона (ключ — в хранилище ключей Android).
 * Пароль приложения уходит только на сервер почты ящика, на сервер OMNIX — никогда.
 */
@Singleton
class SecureMailAccountStore @Inject constructor(
    @ApplicationContext private val context: Context
) : MailAccountStore {

    private val prefs: SharedPreferences by lazy { SecurePrefs.open(context, PREFS) }

    override fun load(): MailAccount? {
        val email = prefs.getString(KEY_EMAIL, null)?.takeIf { it.isNotBlank() } ?: return null
        val password = prefs.getString(KEY_PASSWORD, null)?.takeIf { it.isNotEmpty() } ?: return null
        val host = prefs.getString(KEY_HOST, null)?.takeIf { it.isNotBlank() } ?: return null
        return MailAccount(email, password, host, prefs.getInt(KEY_PORT, ImapClient.PORT))
    }

    override fun save(account: MailAccount) {
        prefs.edit()
            .putString(KEY_EMAIL, account.email)
            .putString(KEY_PASSWORD, account.password)
            .putString(KEY_HOST, account.host)
            .putInt(KEY_PORT, account.port)
            .apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val PREFS = "omnix_mail_account"
        const val KEY_EMAIL = "email"
        const val KEY_PASSWORD = "app_password"
        const val KEY_HOST = "imap_host"
        const val KEY_PORT = "imap_port"
    }
}

/** IMAP-серверы известных почтовых служб по домену адреса. */
object MailProviders {

    private val EMAIL = Regex("^[^@\\s]+@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})$")

    private val HOSTS: Map<String, String> = buildMap {
        listOf("gmail.com", "googlemail.com").forEach { put(it, "imap.gmail.com") }
        listOf("mail.ru", "inbox.ru", "list.ru", "bk.ru", "internet.ru", "my.com").forEach { put(it, "imap.mail.ru") }
        listOf("yandex.ru", "ya.ru", "yandex.by", "yandex.kz", "yandex.ua", "narod.ru").forEach { put(it, "imap.yandex.ru") }
        put("yandex.com", "imap.yandex.com")
        listOf("icloud.com", "me.com", "mac.com").forEach { put(it, "imap.mail.me.com") }
        listOf("yahoo.com", "ymail.com").forEach { put(it, "imap.mail.yahoo.com") }
        listOf("rambler.ru", "lenta.ru", "ro.ru", "autorambler.ru").forEach { put(it, "imap.rambler.ru") }
        put("aol.com", "imap.aol.com")
        listOf("gmx.com", "gmx.net", "gmx.de").forEach { put(it, "imap.gmx.com") }
        put("zoho.com", "imap.zoho.com")
    }

    fun isValidEmail(email: String): Boolean = EMAIL.matches(email.trim())

    fun domainOf(email: String): String? = EMAIL.find(email.trim())?.groupValues?.get(1)?.lowercase()

    /** Известный сервер или null — тогда адрес сервера вводит пользователь. */
    fun knownHost(email: String): String? = domainOf(email)?.let { HOSTS[it] }

    /** Сервер по умолчанию для незнакомого домена: «imap.домен». */
    fun guessHost(email: String): String? = domainOf(email)?.let { HOSTS[it] ?: "imap.$it" }

    private val HOST = Regex("^[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)+$")

    fun isValidHost(host: String): Boolean = HOST.matches(host.trim())
}
