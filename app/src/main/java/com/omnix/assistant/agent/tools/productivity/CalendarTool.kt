package com.omnix.assistant.agent.tools.productivity

import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.device.BackgroundLaunchPolicy
import com.omnix.assistant.agent.tools.device.ScreenLauncher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** Календарь телефона: говорит, что запланировано, и записывает событие сам, без формы. */
@Singleton
class CalendarTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val calendar: CalendarBook
) : OmniTool {

    override val toolId: String = TOOL_ID
    override val description: String =
        "Календарь телефона: что запланировано (action=list, day) и новое событие (action=add, title, start_time)"
    override val category: ToolCategory = ToolCategory.PRODUCTIVITY
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true
    override val mayDiscloseUserContentExternally: Boolean = true
    override val requiresForeground: Boolean = true
    override val executionTimeoutMs: Long = BackgroundLaunchPolicy.BUDGET_MS

    private val launcher = ScreenLauncher(context)

    /** Доступ уже просили и не получили: дальше не пристаём, а открываем форму календаря, как раньше. */
    @Volatile
    private var accessAsked = false

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(ARG_ACTION) {
                put("type", "string")
                put("description", "list — что в календаре, add — записать событие")
            }
            putJsonObject(ARG_DAY) {
                put("type", "string")
                put("description", "Для list: сегодня, завтра, неделя, день недели или «2026-12-29»")
            }
            putJsonObject("title") {
                put("type", "string")
                put("description", "Название события (например: Встреча с инвестором, Тренировка)")
            }
            putJsonObject("description") {
                put("type", "string")
                put("description", "Описание или заметки к встрече")
            }
            putJsonObject("start_time") {
                put("type", "string")
                put(
                    "description",
                    "Когда событие: «2026-12-15 15:00», «2026-12-15» (на весь день) или как сказал " +
                        "пользователь: «завтра в 15:00». Не указывай, если время не названо"
                )
            }
            putJsonObject("duration_minutes") {
                put("type", "integer")
                put("description", "Длительность в минутах, по умолчанию 60")
            }
        }
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val action = arguments[ARG_ACTION]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
        return if (action == ACTION_LIST || (action == null && ARG_DAY in arguments)) list(arguments) else add(arguments)
    }

    private fun list(arguments: JsonObject): ToolExecutionResult {
        if (!calendar.hasAccess()) return accessNeeded()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val period = CalendarPeriod.parse(arguments[ARG_DAY]?.jsonPrimitive?.contentOrNull.orEmpty(), today)
            ?: return ToolExecutionResult.failure(
                "Не понял, за какой день посмотреть календарь. Скажите, например, «завтра».",
                "MISSING_PARAM"
            )
        val events = calendar.between(period.startMs(zone), period.endMs(zone) - 1).filter { period.holds(it, zone) }
        return ToolExecutionResult.success(CalendarSpeech.describe(events, period, today, zone)).copy(staysOnPhone = true)
    }

    private fun accessNeeded(): ToolExecutionResult {
        accessAsked = true
        return ToolExecutionResult.permissionRequired(
            "Чтобы я сам смотрел календарь и записывал в него, разрешите доступ в окне на экране. Записи остаются на телефоне.",
            AndroidCalendarBook.PERMISSIONS
        )
    }

    private suspend fun add(arguments: JsonObject): ToolExecutionResult {
        val title = arguments["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val desc = arguments["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        if (title.isEmpty()) {
            return ToolExecutionResult.failure("Укажите название события", "MISSING_TITLE")
        }

        // Раньше время не передавалось вовсе: «встреча завтра в 15:00» открывала форму на «сейчас».
        val rawTime = arguments["start_time"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val time = if (rawTime.isEmpty()) {
            null
        } else {
            CalendarEventTime.parse(rawTime, System.currentTimeMillis())
        }
        if (time == CalendarEventTime.Result.Invalid) {
            return ToolExecutionResult.failure(
                "Не понял, когда событие «$title». Скажите дату и время, например «завтра в 15:00».",
                "MISSING_PARAM"
            )
        }
        val minutes = (arguments["duration_minutes"]?.jsonPrimitive?.intOrNull ?: DEFAULT_MINUTES)
            .coerceIn(1, MAX_MINUTES)

        if (time != null) {
            if (!calendar.hasAccess() && !accessAsked) return accessNeeded()
            save(title, desc, time, minutes)?.let { return it }
        }

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.Events.DESCRIPTION, desc)
            when (time) {
                is CalendarEventTime.Result.At -> {
                    putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, time.startMillis)
                    putExtra(CalendarContract.EXTRA_EVENT_END_TIME, time.startMillis + minutes * MINUTE_MS)
                }
                is CalendarEventTime.Result.AllDay -> {
                    putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
                    putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, time.startMillis)
                    putExtra(CalendarContract.EXTRA_EVENT_END_TIME, time.startMillis + DAY_MS)
                }
                else -> Unit
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return launcher.open(intent, "календарь") {
            ToolExecutionResult.success(
                "Открываю добавление события «$title» в календарь — проверьте и сохраните",
                actionRequiresUser = true
            )
        }
    }

    /** Записывает сам; null — не вышло, и тогда человек сохранит событие в форме календаря. */
    private fun save(title: String, note: String, time: CalendarEventTime.Result, minutes: Int): ToolExecutionResult? {
        if (!calendar.hasAccess()) return null
        val event = when (time) {
            is CalendarEventTime.Result.At ->
                NewCalendarEvent(title, note, time.startMillis, time.startMillis + minutes * MINUTE_MS, allDay = false)
            is CalendarEventTime.Result.AllDay ->
                NewCalendarEvent(title, note, time.startMillis, time.startMillis + DAY_MS, allDay = true)
            CalendarEventTime.Result.Invalid -> return null
        }
        if (!calendar.add(event)) return null
        val zone = ZoneId.systemDefault()
        val moment = CalendarSpeech.moment(event.startMs, event.allDay, LocalDate.now(zone), zone)
        val alert = if (event.allDay) "" else " Календарь напомнит за ${AndroidCalendarBook.REMIND_MINUTES} минут."
        return ToolExecutionResult.success("Записал в календарь: «$title», $moment.$alert")
    }

    companion object {
        const val TOOL_ID = "productivity.calendar"
        const val ARG_ACTION = "action"
        const val ARG_DAY = "day"
        const val ACTION_LIST = "list"
        private const val DEFAULT_MINUTES = 60
        private const val MAX_MINUTES = 24 * 60
        private const val MINUTE_MS = 60_000L
        private const val DAY_MS = 24 * 60 * MINUTE_MS
    }
}
