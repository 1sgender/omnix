package com.omnix.assistant.agent.tools.accessibility.screen

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.tools.accessibility.OmnixAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/** Выполняет шаги на экране и честно говорит, что вышло. Экран один — и работа на нём одна. */
@Singleton
class ScreenHands @Inject constructor(
    @ApplicationContext private val context: Context,
    port: AccessibilityScreenPort,
    progress: ScreenProgress
) {
    private val runner = ScreenRunner(port, progress, SystemClock::elapsedRealtime)
    private val mutex = Mutex()

    suspend fun run(steps: List<ScreenStep>): ToolExecutionResult {
        if (!OmnixAccessibilityService.isServiceRunning()) return askToEnable()
        val result = mutex.withLock { withContext(Dispatchers.Default) { runner.run(steps) } }
        return when (result) {
            is ScreenRunResult.Done -> {
                Log.i(TAG, "screen run | steps=${steps.size} | ms=${result.tookMs}")
                ToolExecutionResult.success(
                    summary = ScreenWords.done(steps),
                    data = buildJsonObject {
                        put("steps", steps.size)
                        put("took_ms", result.tookMs)
                    }
                )
            }
            is ScreenRunResult.Stopped -> {
                Log.i(TAG, "screen run stopped | done=${result.done}/${steps.size} | ${result.reason.javaClass.simpleName}")
                stopped(result, steps.size)
            }
        }
    }

    private fun stopped(result: ScreenRunResult.Stopped, total: Int): ToolExecutionResult {
        val reason = result.reason
        val said = ScreenWords.why(reason)
        val summary = if (result.done == 0) said else "Сделал ${result.done} из $total. $said"
        val data = buildJsonObject {
            put("done", result.done)
            put("steps", total)
            if (reason is ScreenRunResult.Reason.Private) put("blocked_reason", reason.decision.reason.name)
        }
        return when (reason) {
            is ScreenRunResult.Reason.NeedsPerson ->
                ToolExecutionResult.userActionRequired(summary, "SCREEN_NEEDS_PERSON", data)
            ScreenRunResult.Reason.Password ->
                ToolExecutionResult.userActionRequired(summary, "PASSWORD_FIELD_USER_INPUT_REQUIRED", data)
            else -> ToolExecutionResult.failure(summary, ScreenWords.code(reason), data = data)
        }
    }

    private fun askToEnable(): ToolExecutionResult {
        val opened = try {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        return ToolExecutionResult.userActionRequired(
            summary = "Чтобы нажимать за вас в других приложениях, OMNIX нужны специальные возможности. " +
                if (opened) "Открыл настройки — включите там OMNIX." else "Включите OMNIX в настройках телефона.",
            reason = "ACCESSIBILITY_SERVICE_DISABLED",
            data = buildJsonObject { put("opened_settings", opened) }
        )
    }

    private companion object {
        const val TAG = "OmnixScreen"
    }
}
