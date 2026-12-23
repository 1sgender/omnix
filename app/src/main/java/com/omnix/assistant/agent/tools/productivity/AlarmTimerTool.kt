package com.omnix.assistant.agent.tools.productivity

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolExecutionStatus
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.verification.ExecutionVerification
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Будильники/таймеры по единому контракту (execute → verify → SUCCESS).
 *
 * Фазы: [execute] доставляет интент; [verify] подтверждает результат.
 * [AlarmClock.ACTION_SET_ALARM] с EXTRA_SKIP_UI — fire-and-forget: startActivity
 * проходит, а приложение часов МОЖЕТ молча не сохранить будильник (права,
 * политика приложения). Для будильника, на который пользователь рассчитывает
 * проснуться, «не подтвердилось» ≠ «готово»:
 *
 *  - будильник: после отправки интента читается [AlarmManager.nextAlarmClock]
 *    (read-back); SUCCESS только если следующий будильник системы стоит на
 *    запрошенный час. Иначе — USER_ACTION_REQUIRED «проверьте в часах»;
 *  - таймер: публичного API для верификации системного таймера НЕТ, поэтому
 *    формулировка честно ограничена сделанным действием: «отправлен в
 *    приложение часов» (проверить сохранение можно только в UI часов).
 */
@Singleton
class AlarmTimerTool @Inject constructor(
    @ApplicationContext private val context: Context
) : OmniTool {

    override val toolId: String = "productivity.alarm_timer"
    override val description: String = "Ставит таймер или будильник на точное время; action=cancel выключает будильник"
    override val category: ToolCategory = ToolCategory.PRODUCTIVITY
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true
    override val mayDiscloseUserContentExternally: Boolean = true
    override val supportsParallel: Boolean = true
    override val executionTimeoutMs: Long = 6_000L

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("type") {
                put("type", "string")
                put("description", "timer (таймер) или alarm (будильник)")
            }
            putJsonObject("action") {
                put("type", "string")
                put("description", "set — поставить (по умолчанию), cancel — выключить; без value выключает ближайший будильник")
            }
            putJsonObject("value") {
                put("type", "number")
                put("description", "Для таймера: минуты (например 5, 10, 30). Для будильника: час (например 7, 8, 14)")
            }
            putJsonObject("minute") {
                put("type", "number")
                put("description", "Для будильника: минуты 0..59 (например 30 для 6:30). По умолчанию 0")
            }
            putJsonObject("seconds") {
                put("type", "number")
                put("description", "Для таймера: длительность в секундах (например 30). Если задано, заменяет value")
            }
            putJsonObject("label") {
                put("type", "string")
                put("description", "Название или метка таймера/будильника")
            }
        }
        put("required", buildJsonArray { add("type") })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val type = arguments["type"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "timer"
        val value = arguments["value"]?.jsonPrimitive?.intOrNull ?: 5
        val label = arguments["label"]?.jsonPrimitive?.contentOrNull?.take(100) ?: "OMNIX"
        val isAlarm = type == "alarm" || type == "будильник"
        val isTimer = type == "timer" || type == "таймер"

        if (!isAlarm && !isTimer) {
            return ToolExecutionResult.failure("Неизвестный тип: $type", "INVALID_TYPE")
        }
        if (isCancel(arguments)) {
            return if (isAlarm) cancelAlarmDraft(arguments) else openClock(AlarmClock.ACTION_SHOW_TIMERS, "таймеры", "остановите")
        }
        val minute = arguments["minute"]?.jsonPrimitive?.intOrNull ?: 0
        // Длительность таймера в секундах: «таймер на 30 секунд» раньше
        // становился 30 минутами, потому что value — всегда минуты.
        val timerSeconds = arguments["seconds"]?.jsonPrimitive?.intOrNull ?: (value * SECONDS_PER_MINUTE)
        if (isAlarm && value !in 0..23) {
            return ToolExecutionResult.failure("Час будильника должен быть от 0 до 23", "INVALID_ALARM_HOUR")
        }
        if (isAlarm && minute !in 0..59) {
            return ToolExecutionResult.failure("Минуты будильника должны быть от 0 до 59", "INVALID_ALARM_MINUTE")
        }
        if (isTimer && timerSeconds !in 1..MAX_TIMER_SECONDS) {
            return ToolExecutionResult.failure("Таймер должен быть от 1 секунды до 24 часов", "INVALID_TIMER_DURATION")
        }

        return try {
            if (isAlarm) setAlarmDraft(value, minute, label) else setHonestTimer(timerSeconds, label)
        } catch (e: android.content.ActivityNotFoundException) {
            ToolExecutionResult.failure("Приложение часов не найдено на этом устройстве", "CLOCK_APP_NOT_FOUND")
        } catch (e: Exception) {
            ToolExecutionResult.failure("Не удалось установить $type: ${e.localizedMessage}", "ALARM_TIMER_ERROR")
        }
    }

    /**
     * Будильник — фаза Execution: интент доставлен приложению часов, draft
     * SUCCESS. Финальный вердикт — [verify] по read-back nextAlarmClock.
     */
    private fun setAlarmDraft(hour: Int, minute: Int, label: String): ToolExecutionResult {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            // Раньше минуты всегда были 0: «разбуди в 6:30» ставило 6:00.
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        // Разрешение проверяется через PackageManager напрямую (а не
        // Intent.resolveActivity): семантика та же, но вызов верифицируем
        // в JVM-тестах, где тела android-заглушек вырезаны.
        if (context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) == null) {
            return ToolExecutionResult.failure(
                "Приложение часов не найдено — будильник установить некому",
                "CLOCK_APP_NOT_FOUND"
            )
        }

        context.startActivity(intent)
        return ToolExecutionResult.success(
            summary = "Устанавливаю будильник на ${clockText(hour, minute)}",
            data = buildJsonObject {
                put("hour", hour)
                put("minute", minute)
                put("label", label)
            }
        )
    }

    // ------------------------------------------------------------ cancel

    private fun isCancel(arguments: JsonObject): Boolean =
        arguments["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() == "cancel"

    private fun nextAlarm(): Long? =
        (context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager)?.nextAlarmClock?.triggerTime

    /** Просит часы выключить будильник; что он выключен, подтверждает [verifyCancelled]. */
    private fun cancelAlarmDraft(arguments: JsonObject): ToolExecutionResult {
        val hour = arguments["value"]?.jsonPrimitive?.intOrNull
        val minute = arguments["minute"]?.jsonPrimitive?.intOrNull ?: 0
        if ((hour != null && hour !in 0..23) || minute !in 0..59) {
            return ToolExecutionResult.failure("Такого времени не бывает: ${clockText(hour ?: 0, minute)}", "INVALID_ALARM_HOUR")
        }
        val before = nextAlarm()
        val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM).apply {
            if (hour == null) {
                putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT)
            } else {
                putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_TIME)
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) == null) {
            return openClock(AlarmClock.ACTION_SHOW_ALARMS, "будильники", "выключите")
        }
        context.startActivity(intent)
        return ToolExecutionResult.success(
            summary = "Выключаю будильник",
            data = buildJsonObject {
                put("hour", hour)
                put("minute", minute)
                put("before_ms", before)
            }
        )
    }

    /** Выключить за человека нельзя: открываем нужный экран часов и говорим об этом прямо. */
    private fun openClock(action: String, what: String, verb: String): ToolExecutionResult {
        val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        if (context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) == null) {
            return ToolExecutionResult.failure("Приложение часов не найдено на этом устройстве", "CLOCK_APP_NOT_FOUND")
        }
        context.startActivity(intent)
        return ToolExecutionResult.userActionRequired("Открыл $what: $verb нужный там", "CLOCK_OPENED")
    }

    private suspend fun verifyCancelled(draft: ToolExecutionResult): ToolExecutionResult {
        val hour = draft.data?.get("hour")?.jsonPrimitive?.intOrNull
        val minute = draft.data?.get("minute")?.jsonPrimitive?.intOrNull ?: 0
        val before = draft.data?.get("before_ms")?.jsonPrimitive?.longOrNull
        val now = System.currentTimeMillis()
        val wasNext = before != null &&
            (hour == null || ExecutionVerification.nextAlarmMatchesHour(before, now, hour, requestedMinute = minute))
        val name = if (hour == null) "Ближайший будильник" else "Будильник на ${clockText(hour, minute)}"
        // Системе виден только ближайший будильник: о других честно просим взглянуть на экран.
        val gone = wasNext && ExecutionVerification.pollFor(
            attempts = ALARM_VERIFY_ATTEMPTS,
            stepMs = ALARM_VERIFY_STEP_MS,
            read = { nextAlarm() },
            satisfied = { it != before }
        ) != before
        return if (gone) {
            ToolExecutionResult.success("$name выключен", data = draft.data)
        } else {
            ToolExecutionResult.userActionRequired(
                summary = "Попросил часы выключить будильник, но они этого не подтвердили. Проверьте на экране часов.",
                reason = "ALARM_UNVERIFIED",
                data = draft.data
            )
        }
    }

    // ------------------------------------------------------------ verify

    override suspend fun verify(arguments: JsonObject, draft: ToolExecutionResult): ToolExecutionResult {
        val type = arguments["type"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "timer"
        val isAlarm = type == "alarm" || type == "будильник"

        // Таймер: публичного API верификации системного таймера НЕТ —
        // формулировка execute() уже честно ограничена сделанным действием
        // («отправлен в приложение часов»), pass-through.
        if (!isAlarm || draft.status != ToolExecutionStatus.SUCCESS) return draft
        if (isCancel(arguments)) return verifyCancelled(draft)

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return ToolExecutionResult.failure("Служба будильников недоступна", "NO_ALARM_SERVICE")
        val hour = draft.data?.get("hour")?.jsonPrimitive?.intOrNull
            ?: return ToolExecutionResult.failure(
                "Не удалось подтвердить будильник: нет целевого часа",
                "ALARM_VERIFY_FAILED"
            )
        val minute = draft.data?.get("minute")?.jsonPrimitive?.intOrNull ?: 0
        val label = draft.data?.get("label")?.jsonPrimitive?.contentOrNull ?: "OMNIX"
        val time = clockText(hour, minute)

        // ---------------------------------------------------------- VERIFY
        // Приложению часов нужно время применить будильник — поллинг read-back.
        val now = System.currentTimeMillis()
        val verifiedTrigger: Long? = ExecutionVerification.pollFor(
            attempts = ALARM_VERIFY_ATTEMPTS,
            stepMs = ALARM_VERIFY_STEP_MS,
            read = { alarmManager.nextAlarmClock?.triggerTime },
            satisfied = { ExecutionVerification.nextAlarmMatchesHour(it, now, hour, requestedMinute = minute) }
        )
        val verified = ExecutionVerification.nextAlarmMatchesHour(verifiedTrigger, now, hour, requestedMinute = minute)

        val data = buildJsonObject {
            put("hour", hour)
            put("minute", minute)
            put("label", label)
            put("verified", verified)
            put("next_trigger_ms", verifiedTrigger)
        }

        return if (verified) {
            ToolExecutionResult.success("Будильник установлен на $time", data = data)
        } else {
            // Честный исход: отправлено, но система не подтвердила. Для будильника,
            // на который рассчитывают проснуться, это USER_ACTION_REQUIRED.
            ToolExecutionResult.userActionRequired(
                summary = "Будильник на $time отправлен в приложение часов, но система его не подтвердила. Проверьте будильник в часах.",
                reason = "ALARM_UNVERIFIED",
                data = data
            )
        }
    }

    /**
     * Таймер: публичного API верификации системного таймера нет. Формулировка
     * честно ограничена действием (интент доставлен приложению часов), а не
     * неподтверждаемым результатом.
     */
    private fun setHonestTimer(seconds: Int, label: String): ToolExecutionResult {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) == null) {
            return ToolExecutionResult.failure(
                "Приложение часов не найдено — таймер установить некому",
                "CLOCK_APP_NOT_FOUND"
            )
        }
        context.startActivity(intent)
        return ToolExecutionResult.success(
            summary = "Таймер на ${timerDurationText(seconds)} отправлен в приложение часов",
            data = buildJsonObject {
                put("minutes", seconds / SECONDS_PER_MINUTE)
                put("seconds", seconds)
                put("label", label)
                put("verified", false)
            }
        )
    }

    private companion object {
        /**
         * До 4 с, меньше tool-таймаута 6 с. На Alcatel 3L часы ставят будильник дольше полсекунды, и человек
         * читал «система его не подтвердила» о поставленном будильнике (23.12). Успех отвечает сразу.
         */
        const val ALARM_VERIFY_ATTEMPTS = 26
        const val ALARM_VERIFY_STEP_MS = 160L
        const val SECONDS_PER_MINUTE = 60
        /** Таймер не длиннее суток. */
        const val MAX_TIMER_SECONDS = 86_400
    }
}

/** «6:30», «7:00». */
internal fun clockText(hour: Int, minute: Int): String = "$hour:${minute.toString().padStart(2, '0')}"

/** Длительность таймера по-русски: «30 секунд», «1 минуту», «1 час 30 минут». */
internal fun timerDurationText(totalSeconds: Int): String {
    val hours = totalSeconds / 3_600
    val minutes = totalSeconds % 3_600 / 60
    val seconds = totalSeconds % 60
    val parts = buildList {
        if (hours > 0) add("$hours ${russianPlural(hours, "час", "часа", "часов")}")
        if (minutes > 0) add("$minutes ${russianPlural(minutes, "минуту", "минуты", "минут")}")
        if (seconds > 0 || isEmpty()) add("$seconds ${russianPlural(seconds, "секунду", "секунды", "секунд")}")
    }
    return parts.joinToString(" ")
}

private fun russianPlural(n: Int, one: String, few: String, many: String): String {
    val mod100 = n % 100
    val mod10 = n % 10
    return when {
        mod100 in 11..14 -> many
        mod10 == 1 -> one
        mod10 in 2..4 -> few
        else -> many
    }
}
