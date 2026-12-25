package com.omnix.assistant.agent.memory.copy

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit

/** Раз в сутки, ночью, обновляет копию памяти. */
class MemoryCopyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Copies {
        fun memoryCopies(): MemoryCopies
    }

    override suspend fun doWork(): Result {
        val copies = EntryPointAccessors.fromApplication(applicationContext, Copies::class.java).memoryCopies()
        val outcome = if (inputData.getBoolean(FIRST, false)) copies.makeFirst() else copies.make()
        return if (outcome == MemoryCopies.Outcome.FAILED && runAttemptCount < ATTEMPTS) Result.retry() else Result.success()
    }

    companion object {
        private const val NIGHTLY = "memory-copy-nightly"
        private const val FIRST = "memory-copy-first"
        private const val NOW = "memory-copy-now"
        private const val ATTEMPTS = 3
        private const val FIRST_DELAY_MINUTES = 10L
        private val NIGHT: LocalTime = LocalTime.of(3, 0)

        /** Ставится при запуске приложения и после перезагрузки или обновления; уже поставленное не трогает. */
        fun schedule(context: Context) {
            val works = WorkManager.getInstance(context)
            val calm = Constraints.Builder().setRequiresBatteryNotLow(true).build()
            works.enqueueUniquePeriodicWork(
                NIGHTLY,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<MemoryCopyWorker>(1, TimeUnit.DAYS)
                    .setInitialDelay(untilNight(LocalDateTime.now()).toMinutes(), TimeUnit.MINUTES)
                    .setConstraints(calm)
                    .build()
            )
            // Первая копия — не дожидаясь ночи: телефон ночью может быть выключен.
            works.enqueueUniqueWork(
                FIRST,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<MemoryCopyWorker>()
                    .setInitialDelay(FIRST_DELAY_MINUTES, TimeUnit.MINUTES)
                    .setInputData(workDataOf(FIRST to true))
                    .setConstraints(calm)
                    .build()
            )
        }

        /** Сразу после входа: память попадает в аккаунт, даже если приложение закрыли. */
        fun saveSoon(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NOW,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<MemoryCopyWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
            )
        }

        fun untilNight(now: LocalDateTime): Duration {
            val today = now.with(NIGHT)
            return Duration.between(now, if (now.isBefore(today)) today else today.plusDays(1))
        }
    }
}
