package com.omnix.assistant.agent.localai.downloader

import android.app.DownloadManager
import android.content.Context
import android.util.Log
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.omnix.assistant.core.network.PersonFirst
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Загрузка файла модели в фоне. Система останавливает работу примерно через 10 минут и будит её снова,
 * процесс могут убить, связь — пропасть: каждый раз продолжаем с того же байта ([ResumableDownload]).
 */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    private val download = ResumableDownload(http, personWaits = { PersonFirst.shared.isWaiting })

    override fun doWork(): Result {
        val urls = inputData.getStringArray(KEY_URLS)?.toList().orEmpty()
        val relPath = inputData.getString(KEY_PATH)
        if (urls.isEmpty() || relPath == null) return Result.failure()
        val dest = File(applicationContext.filesDir, relPath)
        running.incrementAndGet()
        try {
            // Остановленная работа могла ещё не отпустить файл: двое писать в него не должны.
            val end = synchronized(locks.getOrPut(relPath) { Any() }) { download.run(urls, dest) }
            Log.i(TAG, "${dest.name}: $end, ${ResumableDownload.partOf(dest).length()} bytes kept")
            return when (end) {
                ResumableDownload.End.DONE -> Result.success()
                ResumableDownload.End.INTERRUPTED -> Result.retry()
                ResumableDownload.End.REFUSED -> failed(DownloadManager.ERROR_UNHANDLED_HTTP_CODE)
                ResumableDownload.End.NO_SPACE -> failed(DownloadManager.ERROR_INSUFFICIENT_SPACE)
            }
        } finally {
            running.decrementAndGet()
        }
    }

    override fun onStopped() = download.stop()

    private fun failed(reason: Int) = Result.failure(workDataOf(KEY_REASON to reason))

    companion object {
        private const val TAG = "ModelDownload"
        const val KEY_URLS = "urls"
        const val KEY_PATH = "path"
        const val KEY_REASON = "reason"
        private const val TIMEOUT_SECONDS = 30L

        private val locks = ConcurrentHashMap<String, Any>()
        private val running = AtomicInteger(0)

        /** Прямо сейчас качается файл модели. */
        val isRunning: Boolean get() = running.get() > 0

        /** Отдельный клиент: файлы лежат на чужих зеркалах, и ключи OMNIX туда уходить не должны. */
        private val http by lazy {
            OkHttpClient.Builder()
                .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .followSslRedirects(false)
                .build()
        }
    }
}
