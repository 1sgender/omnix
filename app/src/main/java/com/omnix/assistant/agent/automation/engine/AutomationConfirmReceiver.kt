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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@EntryPoint
@InstallIn(SingletonComponent::class)
interface AutomationConfirmEntryPoint {
    fun toolExecutor(): ToolExecutor
    fun automationNotifier(): AutomationNotifier
    fun textToSpeech(): TextToSpeechManager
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
        val result = goAsync()
        scope.launch {
            try {
                withTimeout(TIMEOUT_MS) {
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
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                Log.w(TAG, "confirmed protocol action timed out")
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "confirmed protocol action failed: ${e.javaClass.simpleName}")
            } finally {
                result.finish()
            }
        }
    }

    companion object {
        const val ACTION_CONFIRM = "com.omnix.assistant.PROTOCOL_CONFIRM"
        const val ACTION_CANCEL = "com.omnix.assistant.PROTOCOL_CANCEL"
        const val EXTRA_CALL_ID = "call_id"
        private const val TAG = "AutomationConfirm"
        private const val TIMEOUT_MS = 9_000L
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
