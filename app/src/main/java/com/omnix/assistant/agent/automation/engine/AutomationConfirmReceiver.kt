package com.omnix.assistant.agent.automation.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.omnix.assistant.R
import com.omnix.assistant.agent.executor.ToolExecutor
import com.omnix.assistant.agent.model.ToolExecutionStatus
import com.omnix.assistant.agent.policy.ActionOrigin
import com.omnix.assistant.voice.tts.TextToSpeechManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@EntryPoint
@InstallIn(SingletonComponent::class)
interface AutomationConfirmEntryPoint {
    fun toolExecutor(): ToolExecutor
    fun automationNotifier(): AutomationNotifier
    fun textToSpeech(): TextToSpeechManager
    fun automationRunner(): AutomationRunner
}

/**
 * Кнопки уведомления протокола «Подтвердить» / «Отмена». Нажатие на кнопку и есть
 * подтверждение пользователя: только после него звонок или сообщение из протокола
 * выполняется (S-3: автоматизация сама коммуникации не совершает).
 */
class AutomationConfirmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val callId = intent.getStringExtra(EXTRA_CALL_ID) ?: return
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, AutomationConfirmEntryPoint::class.java)
        val notifier = entry.automationNotifier()
        notifier.cancel(callId)
        val pending = notifier.take(callId)
        if (intent.action != ACTION_CONFIRM) return
        if (pending == null) {
            notifier.reportFailure("", context.getString(R.string.omnix_protocol_notif_expired))
            return
        }
        // Без 9-секундного лимита ресивера: SMS ждёт отчёт модема до 30 с, и раньше подтверждённое
        // сообщение «отменялось» молча, хотя уже ушло (аудит 13.12).
        val appContext = context.applicationContext
        entry.automationRunner().launch("confirmed ${pending.call.toolId}") {
            try {
                val executor = entry.toolExecutor()
                var outcome = executor.execute(pending.call, ActionOrigin.USER_REQUEST)
                if (outcome.status == ToolExecutionStatus.REQUIRES_USER_CONFIRMATION) {
                    // Пользователь уже подтвердил кнопкой — одноразовый токен этого же вызова.
                    outcome = executor.executeWithBypass(
                        pending.call,
                        executor.confirmationTokenFor(pending.call.callId),
                        source = "automation_notification"
                    )
                }
                if (outcome.isSuccess) {
                    withContext(Dispatchers.Main) { entry.textToSpeech().speak(outcome.summary) }
                } else {
                    notifier.reportFailure(pending.ruleName, outcome.summary)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                Log.w(TAG, "confirmed protocol action timed out")
                withContext(kotlinx.coroutines.NonCancellable) {
                    notifier.reportFailure(pending.ruleName, appContext.getString(R.string.omnix_protocol_notif_failed_unknown))
                }
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "confirmed protocol action failed: ${e.javaClass.simpleName}")
                notifier.reportFailure(pending.ruleName, appContext.getString(R.string.omnix_protocol_notif_failed_unknown))
            }
        }
    }

    companion object {
        const val ACTION_CONFIRM = "com.omnix.assistant.PROTOCOL_CONFIRM"
        const val ACTION_CANCEL = "com.omnix.assistant.PROTOCOL_CANCEL"
        const val EXTRA_CALL_ID = "call_id"
        private const val TAG = "AutomationConfirm"
    }
}
