package com.omnix.assistant.agent.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

enum class CallKind { INCOMING, MISSED, OUTGOING }

/** Один звонок из журнала телефона. [number] пуст, если звонивший скрыл номер. */
data class CallEntry(val number: String, val name: String?, val kind: CallKind, val atMs: Long) {
    /** Кого назвать человеку: имя из контактов, иначе номер. */
    val who: String get() = name ?: number.ifEmpty { HIDDEN }

    companion object {
        const val HIDDEN = "скрытый номер"
    }
}

/** Журнал звонков телефона (за интерфейсом — для JVM-тестов). */
interface CallLogSource {
    fun hasAccess(): Boolean

    /** Последние [limit] звонков, новые первыми. */
    fun latest(limit: Int): List<CallEntry>
}

/** Журнал звонков Android. Читается только на телефоне и только по просьбе человека. */
@Singleton
class AndroidCallLogSource @Inject constructor(
    @ApplicationContext private val context: Context
) : CallLogSource {

    override fun hasAccess(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    override fun latest(limit: Int): List<CallEntry> {
        if (!hasAccess()) return emptyList()
        val calls = ArrayList<CallEntry>()
        try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI, PROJECTION, null, null, "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                while (calls.size < limit && cursor.moveToNext()) {
                    val kind = kindOf(cursor.getInt(TYPE)) ?: continue
                    val shown = cursor.getInt(PRESENTATION) == CallLog.Calls.PRESENTATION_ALLOWED
                    calls += CallEntry(
                        number = if (shown) cursor.getString(NUMBER)?.trim().orEmpty() else "",
                        name = cursor.getString(NAME)?.trim()?.takeIf { it.isNotEmpty() },
                        kind = kind,
                        atMs = cursor.getLong(DATE)
                    )
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "call log denied")
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "call log columns: ${e.javaClass.simpleName}")
        }
        return calls
    }

    /** Отклонённый звонок — входящий: человек звонил, и трубку не взяли нарочно. */
    private fun kindOf(type: Int): CallKind? = when (type) {
        CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE, CallLog.Calls.REJECTED_TYPE -> CallKind.INCOMING
        CallLog.Calls.MISSED_TYPE -> CallKind.MISSED
        CallLog.Calls.OUTGOING_TYPE -> CallKind.OUTGOING
        else -> null
    }

    private companion object {
        const val TAG = "OmnixCallLog"
        val PROJECTION = arrayOf(
            CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE,
            CallLog.Calls.DATE, CallLog.Calls.NUMBER_PRESENTATION
        )
        const val NUMBER = 0
        const val NAME = 1
        const val TYPE = 2
        const val DATE = 3
        const val PRESENTATION = 4
    }
}

/** Когда это было, словами: «в 14:20», «вчера в 18:05», «25 декабря в 10:00». */
object PastMoment {
    private val TIME = DateTimeFormatter.ofPattern("H:mm")
    private val DAY = DateTimeFormatter.ofPattern("d MMMM", Locale("ru"))

    fun say(atMs: Long, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        val moment = Instant.ofEpochMilli(atMs).atZone(zone)
        val today: LocalDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val time = "в ${TIME.format(moment)}"
        return when (moment.toLocalDate()) {
            today -> time
            today.minusDays(1) -> "вчера $time"
            else -> "${DAY.format(moment)} $time"
        }
    }
}
