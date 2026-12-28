package com.omnix.assistant.agent.tools.productivity

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** Событие календаря телефона. У события на весь день [startMs] и [endMs] — полночь по UTC. */
data class CalendarEntry(val title: String, val startMs: Long, val endMs: Long, val allDay: Boolean, val place: String? = null)

data class NewCalendarEvent(val title: String, val note: String, val startMs: Long, val endMs: Long, val allDay: Boolean)

/** Календарь телефона (за интерфейсом — для JVM-тестов). */
interface CalendarBook {
    fun hasAccess(): Boolean

    /** События, которые идут между [fromMs] и [toMs], по порядку. */
    fun between(fromMs: Long, toMs: Long): List<CalendarEntry>

    /** @return false — записать некуда или система отказала. */
    fun add(event: NewCalendarEvent): Boolean
}

@Singleton
class AndroidCalendarBook @Inject constructor(@ApplicationContext private val context: Context) : CalendarBook {

    override fun hasAccess(): Boolean = PERMISSIONS.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun between(fromMs: Long, toMs: Long): List<CalendarEntry> {
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .also { ContentUris.appendId(it, fromMs) }
            .also { ContentUris.appendId(it, toMs) }
            .build()
        val events = ArrayList<CalendarEntry>()
        guarded("read") {
            context.contentResolver.query(
                uri,
                arrayOf(
                    CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION
                ),
                "${CalendarContract.Instances.VISIBLE} = 1", null, "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    events += CalendarEntry(
                        title = cursor.getString(0)?.trim().orEmpty().ifEmpty { "без названия" },
                        startMs = cursor.getLong(1),
                        endMs = cursor.getLong(2),
                        allDay = cursor.getInt(3) != 0,
                        place = cursor.getString(4)?.trim()?.takeIf { it.isNotEmpty() }
                    )
                }
            }
        }
        // Один праздник бывает сразу в двух подключённых календарях.
        return events.distinctBy { it.title to it.startMs }
    }

    override fun add(event: NewCalendarEvent): Boolean = guarded("write") {
        val calendar = writableCalendar() ?: return@guarded false
        val row = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendar)
            put(CalendarContract.Events.TITLE, event.title)
            put(CalendarContract.Events.DESCRIPTION, event.note)
            put(CalendarContract.Events.DTSTART, event.startMs)
            put(CalendarContract.Events.DTEND, event.endMs)
            put(CalendarContract.Events.ALL_DAY, if (event.allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (event.allDay) "UTC" else ZoneId.systemDefault().id)
        }
        val saved = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, row) ?: return@guarded false
        if (!event.allDay) {
            context.contentResolver.insert(
                CalendarContract.Reminders.CONTENT_URI,
                ContentValues().apply {
                    put(CalendarContract.Reminders.EVENT_ID, ContentUris.parseId(saved))
                    put(CalendarContract.Reminders.MINUTES, REMIND_MINUTES)
                    put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                }
            )
        }
        true
    } ?: false

    /** Основной календарь человека, а не «Праздники» и не чужой, открытый только для чтения. */
    private fun writableCalendar(): Long? = context.contentResolver.query(
        CalendarContract.Calendars.CONTENT_URI,
        arrayOf(CalendarContract.Calendars._ID),
        "${CalendarContract.Calendars.VISIBLE} = 1 AND ${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
        arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
        "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars._ID} ASC"
    )?.use { if (it.moveToFirst()) it.getLong(0) else null }

    private fun <T> guarded(what: String, act: () -> T): T? = try {
        act()
    } catch (e: SecurityException) {
        Log.w(TAG, "$what denied")
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "$what: ${e.javaClass.simpleName}")
        null
    }

    companion object {
        val PERMISSIONS = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        const val REMIND_MINUTES = 10
        private const val TAG = "OmnixCalendar"
    }
}
