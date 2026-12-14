package com.omnix.assistant.agent.automation.engine

import android.content.Context
import android.os.PowerManager
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Выполняет действия протоколов вне BroadcastReceiver.
 *
 * Ресиверу система даёт ~10 с после goAsync(), а действия протоколов дольше: погода — до 10 с,
 * «включи песню» — до 50 с, брифинг — дольше. Раньше всё шло под withTimeout(8 с) ресивера:
 * медленное действие обрывалось на середине, а у протоколов по времени вместе с ним терялся
 * и следующий будильник — расписание молча останавливалось (аудит 13.12).
 *
 * Ресивер делает быстрое (будильник на следующий раз, ожидание класса Bluetooth) и отдаёт
 * действие сюда. Частичный wakelock держит процессор, пока действие не закончится, но не
 * дольше [MAX_RUN_MS].
 */
@Singleton
class AutomationRunner @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            Log.e(TAG, "automation run failed", t)
        }
    )

    fun launch(label: String, block: suspend () -> Unit) {
        val lock = context.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG)
            ?.apply {
                setReferenceCounted(false)
                acquire(MAX_RUN_MS)
            }
        scope.launch {
            try {
                withTimeout(MAX_RUN_MS) { block() }
            } catch (timeout: TimeoutCancellationException) {
                Log.w(TAG, "automation run timed out: $label (${timeout.message})")
            } finally {
                if (lock?.isHeld == true) lock.release()
            }
        }
    }

    private companion object {
        const val TAG = "AutomationRunner"
        const val WAKELOCK_TAG = "omnix:automation"
        const val MAX_RUN_MS = 90_000L
    }
}
