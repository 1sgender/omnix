package com.omnix.assistant.agent.messages.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import android.util.Log
import androidx.core.content.ContextCompat
import com.omnix.assistant.agent.messages.IncomingMessage
import com.omnix.assistant.agent.messages.MessageText
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.NameMatch
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Одно SMS из входящих телефона. */
data class SmsEntry(
    val id: Long,
    val address: String,
    /** Имя из контактов, иначе номер или имя отправителя («TMCELL»). */
    val sender: String,
    val body: String,
    val dateMs: Long,
    val read: Boolean
)

/** SMS от людей и число пропущенных сервисных (баланс, банк, коды). */
data class ImportantSms(val messages: List<SmsEntry>, val skippedService: Int)

/** Входящие SMS телефона (за интерфейсом — для JVM-тестов). */
interface SmsInboxSource {
    /** Выдано ли разрешение READ_SMS. */
    fun hasAccess(): Boolean

    /** Последние [limit] входящих, новые первыми. */
    fun latest(limit: Int): List<SmsEntry>

    companion object {
        /** Без доступа к SMS: тесты и сборки без телефона. */
        val NONE: SmsInboxSource = object : SmsInboxSource {
            override fun hasAccess(): Boolean = false
            override fun latest(limit: Int): List<SmsEntry> = emptyList()
        }
    }
}

/**
 * Входящие SMS из системного хранилища Android (Telephony.Sms.Inbox): весь ящик,
 * а не только уведомления. Нужен доступ «SMS» (READ_SMS), его спрашивает сам OMNIX.
 * Читается только на телефоне; текст никуда не отправляется.
 */
@Singleton
class AndroidSmsInboxSource @Inject constructor(
    @ApplicationContext private val context: Context
) : SmsInboxSource {

    private val names = HashMap<String, String>()

    override fun hasAccess(): Boolean = granted(Manifest.permission.READ_SMS)

    override fun latest(limit: Int): List<SmsEntry> {
        if (!hasAccess()) return emptyList()
        val result = ArrayList<SmsEntry>()
        try {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                PROJECTION,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(Telephony.Sms._ID)
                val addressCol = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyCol = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val dateCol = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val readCol = cursor.getColumnIndexOrThrow(Telephony.Sms.READ)
                while (result.size < limit && cursor.moveToNext()) {
                    val address = cursor.getString(addressCol)?.trim().orEmpty()
                    val body = cursor.getString(bodyCol).orEmpty()
                    if (address.isEmpty() || body.isBlank()) continue
                    result += SmsEntry(
                        id = cursor.getLong(idCol),
                        address = address,
                        sender = nameOf(address),
                        body = body,
                        dateMs = cursor.getLong(dateCol),
                        read = cursor.getInt(readCol) != 0
                    )
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "sms inbox denied")
        } catch (e: IllegalArgumentException) {
            // Прошивка без привычных колонок: лучше пусто, чем падение.
            Log.w(TAG, "sms inbox columns: ${e.javaClass.simpleName}")
        }
        return result
    }

    /** Имя контакта по номеру; без доступа к контактам — сам номер. */
    private fun nameOf(address: String): String {
        if (!address.any { it.isDigit() } || !granted(Manifest.permission.READ_CONTACTS)) return address
        synchronized(names) { names[address]?.let { return it } }
        val name = try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address))
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }?.takeIf { it.isNotBlank() } ?: address
        synchronized(names) {
            if (names.size > MAX_NAMES) names.clear()
            names[address] = name
        }
        return name
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "OmnixSmsInbox"
        const val MAX_NAMES = 500
        val PROJECTION = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.READ
        )
    }
}

/**
 * Все входящие SMS для голосовых команд: «прочитай смс», «что мама написала в смс».
 *
 * «Новые» — непрочитанные в приложении SMS и ещё не озвученные OMNIX (отметку
 * «прочитано» в системе меняет только приложение SMS по умолчанию, OMNIX её не трогает).
 */
@Singleton
class SmsInbox @Inject constructor(private val source: SmsInboxSource) {

    private val heard = LinkedHashSet<Long>()

    fun hasAccess(): Boolean = source.hasAccess()

    /** Непрочитанные и не озвученные, старые первыми. */
    fun unheard(sender: String? = null): List<SmsEntry> {
        val skip = synchronized(heard) { heard.toSet() }
        return bySender(source.latest(SCAN_LIMIT), sender)
            .filter { !it.read && it.id !in skip }
            .take(MAX_UNREAD)
            .reversed()
    }

    /** Последние [limit] (в том числе прочитанные), старые первыми. */
    fun recent(sender: String? = null, limit: Int = RECENT_LIMIT): List<SmsEntry> =
        bySender(source.latest(SCAN_LIMIT), sender).take(limit).reversed()

    /**
     * «Какие важные SMS пришли»: SMS от людей за последние [days] дней (прочитанные тоже),
     * старые первыми, и сколько сервисных SMS за то же время пропущено.
     */
    fun important(nowMs: Long, days: Int = IMPORTANT_DAYS, limit: Int = RECENT_LIMIT): ImportantSms {
        val since = nowMs - days * DAY_MS
        val window = source.latest(SCAN_LIMIT).filter { it.dateMs >= since }
        val (personal, service) = window.partition { SmsPriority.isPersonal(it) }
        return ImportantSms(personal.take(limit).reversed(), service.size)
    }

    /** Есть ли SMS от человека с таким именем (или номером). */
    fun knowsSender(who: String): Boolean =
        source.hasAccess() && source.latest(SCAN_LIMIT).any { matches(it, who) }

    /** Совпавшие по имени; если есть точные («Мама» на «маме»), то только они, без «Мамедова». */
    private fun bySender(entries: List<SmsEntry>, who: String?): List<SmsEntry> {
        if (who.isNullOrBlank()) return entries
        val loose = entries.filter { matches(it, who) }
        val exact = loose.filter { NameMatch.matchesExactly(who, it.sender) }
        return exact.ifEmpty { loose }
    }

    fun markHeard(ids: Collection<Long>) = synchronized(heard) {
        heard.addAll(ids)
        while (heard.size > MAX_HEARD) heard.remove(heard.first())
    }

    private fun matches(entry: SmsEntry, who: String?): Boolean {
        if (who.isNullOrBlank()) return true
        val digits = who.filter { it.isDigit() }
        if (digits.length >= MIN_NUMBER_DIGITS) return entry.address.filter { it.isDigit() }.endsWith(digits)
        return NameMatch.matches(who, entry.sender) || NameMatch.matches(who, entry.address)
    }

    companion object {
        const val SCAN_LIMIT = 300
        const val MAX_UNREAD = 20
        const val RECENT_LIMIT = 3
        const val IMPORTANT_DAYS = 7
        private const val DAY_MS = 24L * 60 * 60 * 1000
        const val MAX_HEARD = 1_000
        private const val MIN_NUMBER_DIGITS = 4

        /** Для озвучки тем же [com.omnix.assistant.agent.messages.MessageSpeech], что и мессенджеры. */
        fun toSpoken(entries: List<SmsEntry>): List<IncomingMessage> = entries.map { e ->
            IncomingMessage(
                id = e.id,
                notificationKey = "sms:${e.address}",
                app = MessengerApp.SMS,
                sender = e.sender,
                conversation = null,
                text = MessageText.clean(e.body),
                postedAt = e.dateMs,
                heard = e.read
            )
        }
    }
}
