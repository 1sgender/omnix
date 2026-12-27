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
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CalendarTool @Inject constructor(
    @ApplicationContext private val context: Context
) : OmniTool {

    override val toolId: String = "productivity.calendar"
    override val description: String = "Добавляет событие или напоминание в системный календарь Google/Samsung"
    override val category: ToolCategory = ToolCategory.PRODUCTIVITY
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true
    override val mayDiscloseUserContentExternally: Boolean = true
    override val requiresForeground: Boolean = true
    override val executionTimeoutMs: Long = BackgroundLaunchPolicy.BUDGET_MS

    private val launcher = ScreenLauncher(context)

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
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
        put("required", buildJsonArray { add("title") })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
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

    private companion object {
        const val DEFAULT_MINUTES = 60
        const val MAX_MINUTES = 24 * 60
        const val MINUTE_MS = 60_000L
        const val DAY_MS = 24 * 60 * MINUTE_MS
    }
}
