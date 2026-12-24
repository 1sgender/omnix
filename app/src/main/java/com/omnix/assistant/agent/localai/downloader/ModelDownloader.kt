package com.omnix.assistant.agent.localai.downloader

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Статус загрузки файла модели.
 */
enum class ModelDownloadStatus {
    RUNNING,
    PAUSED,
    SUCCESS,
    FAILED
}

/**
 * Наблюдение за загрузкой.
 *
 * @param reason код причины (DownloadManager.ERROR_*).
 * Человеческий текст — только через [ModelDownloadPolicy.reasonText].
 */
data class ModelDownloadObservation(
    val status: ModelDownloadStatus,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val reason: Int = 0
)

/**
 * Загрузка файла модели. Вынесена за интерфейс, чтобы менеджер модели не зависел от
 * Android-фреймворка напрямую. Реализация переживает обрыв связи и смерть процесса.
 */
interface ModelDownloader {

    /**
     * Ставит файл в очередь; уже скачанная часть того же файла не пропадает. [destFile] обязан лежать
     * в приватном каталоге приложения (filesDir). [urls] — зеркала одного и того же файла.
     *
     * [allowedOverMetered] — решение человека о мобильной сети; null — качаем сами: начатую загрузку
     * не трогаем, новую начинаем только по Wi-Fi.
     *
     * @return id для [observe] и [cancel], постоянный для этого файла.
     */
    fun enqueue(urls: List<String>, destFile: File, allowedOverMetered: Boolean?): Long

    /** Файл уже просили скачать, и загрузка не доведена до конца или её результат ещё не забрали. */
    fun isWanted(destFile: File): Boolean

    /** Снимок состояния или null, если загрузка с таким id неизвестна. */
    fun observe(downloadId: Long): ModelDownloadObservation?

    /** Отменяет загрузку и удаляет недокачанный файл. */
    fun cancel(downloadId: Long)

    fun cancel(destFile: File)
}

/**
 * Чистые решения вокруг загрузки — без Android-зависимостей, покрыты JVM-тестами.
 */
object ModelDownloadPolicy {

    /** Одноразовое согласие пользователя на загрузку ~521 МБ. */
    const val CONSENT_UNASKED = "unasked"
    const val CONSENT_ANY_NETWORK = "any"
    const val CONSENT_WIFI_ONLY = "wifi"
    const val CONSENT_LATER = "later"

    /** downloadId отсутствует (ничего не ставилось в очередь). */
    const val NO_DOWNLOAD_ID = -1L

    /** Как часто смотрим, сколько скачано. */
    const val POLL_INTERVAL_MS = 1000L

    /** Можно ли стартовать загрузку при таком согласии. */
    fun mayDownload(consent: String): Boolean =
        consent == CONSENT_ANY_NETWORK || consent == CONSENT_WIFI_ONLY

    /** Разрешён ли мобильный интернет при таком согласии. */
    fun allowedOverMetered(consent: String): Boolean = consent == CONSENT_ANY_NETWORK

    /**
     * Процент прогресса 0..100. При неизвестном размере (total <= 0)
     * честно возвращает 0, а не выдуманное число.
     */
    fun progressPercent(downloadedBytes: Long, totalBytes: Long): Int {
        if (totalBytes <= 0 || downloadedBytes <= 0) return 0
        return ((downloadedBytes * 100) / totalBytes).coerceIn(0L, 100L).toInt()
    }

    /**
     * Человеческий текст причины провала.
     *
     * Коды — DownloadManager.ERROR_* (1..1006). Неизвестный код не
     * притворяется понятным: возвращаем его как есть для диагностики.
     */
    fun reasonText(reason: Int): String = when (reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE ->
            "Недостаточно места на устройстве"
        DownloadManager.ERROR_DEVICE_NOT_FOUND ->
            "Внутреннее хранилище недоступно"
        DownloadManager.ERROR_HTTP_DATA_ERROR, DownloadManager.ERROR_UNHANDLED_HTTP_CODE ->
            "Сервер оборвал загрузку (HTTP $reason)"
        DownloadManager.ERROR_TOO_MANY_REDIRECTS ->
            "Слишком много перенаправлений"
        DownloadManager.ERROR_FILE_ALREADY_EXISTS ->
            "Файл уже существует"
        DownloadManager.ERROR_CANNOT_RESUME ->
            "Не удалось продолжить загрузку"
        DownloadManager.ERROR_FILE_ERROR ->
            "Ошибка записи файла"
        else -> "Загрузка не удалась (код $reason)"
    }
}

/** Пауза в пару опросов — загрузка ещё запускается; дольше — связи нет, и об этом стоит сказать. */
internal class WaitingForNetwork {
    private var paused = 0

    fun after(status: ModelDownloadStatus): Boolean {
        paused = if (status == ModelDownloadStatus.PAUSED) paused + 1 else 0
        return paused > SHORT_PAUSE_POLLS
    }

    private companion object {
        const val SHORT_PAUSE_POLLS = 3
    }
}

/**
 * Относительный путь [destFile] внутри [filesDir] ("llm/model.task") или null,
 * если destFile лежит вне filesDir. Чистая функция — тестируется на JVM.
 *
 * Задаёт подсхему для внешнего зеркала [externalFallbackFile]: fallback
 * загрузки кладёт файл по тому же относительному пути, но от корня внешнего
 * app-каталога.
 */
internal fun filesDirRelativePath(destFile: File, filesDir: File): String? {
    val rel = runCatching { destFile.relativeTo(filesDir) }.getOrNull() ?: return null
    val path = rel.path
    if (path.isEmpty() || path == "." || path.startsWith("..")) return null
    return path
}

/**
 * Внешнее зеркало для [relPath]: тот же относительный путь, но от корня
 * внешнего app-каталога (getExternalFilesDir). Туда DownloadManager кладёт
 * файл при fallback-загрузке. null — внешнее хранилище недоступно.
 */
internal fun externalFallbackFile(context: Context, relPath: String): File? =
    context.getExternalFilesDir(null)?.let { File(it, relPath) }

/**
 * Прямо сейчас система качает обновление OMNIX (загрузки других приложений здесь не видны). Оно, в
 * отличие от файлов моделей, вопросам не уступает.
 */
internal fun isUpdateDownloading(context: Context): Boolean = runCatching {
    context.getSystemService(DownloadManager::class.java)
        ?.query(DownloadManager.Query().setFilterByStatus(DownloadManager.STATUS_RUNNING))
        ?.use { it.count > 0 }
}.getOrNull() ?: false

/**
 * Реализация поверх WorkManager: он ждёт сеть (или Wi-Fi), переживает перезапуск и перезагрузку, а
 * [ModelDownloadWorker] продолжает файл с места обрыва.
 */
@Singleton
class WorkModelDownloader @Inject constructor(
    @ApplicationContext private val context: Context
) : ModelDownloader {

    private val works get() = WorkManager.getInstance(context)

    override fun enqueue(urls: List<String>, destFile: File, allowedOverMetered: Boolean?): Long {
        val relPath = requireNotNull(filesDirRelativePath(destFile, context.filesDir)) { "файл вне каталога приложения" }
        val id = idOf(relPath)
        forgetSystemDownloads(relPath)
        val current = info(id)
        if (current != null && !current.state.isFinished && isLeftAlone(
                running = current.state == WorkInfo.State.RUNNING,
                anyNetwork = TAG_ANY_NETWORK in current.tags,
                asked = allowedOverMetered
            )
        ) {
            return id
        }
        if (current?.state == WorkInfo.State.SUCCEEDED && destFile.isFile) return id

        ModelFileIntegrity.deleteWithMarker(destFile)
        val anyNetwork = allowedOverMetered == true
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(
                workDataOf(ModelDownloadWorker.KEY_URLS to urls.toTypedArray(), ModelDownloadWorker.KEY_PATH to relPath)
            )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (anyNetwork) NetworkType.NOT_ROAMING else NetworkType.UNMETERED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_SECONDS, TimeUnit.SECONDS)
            .addTag(TAG_PATH + relPath)
            .apply { if (anyNetwork) addTag(TAG_ANY_NETWORK) }
            .build()
        // Ждём записи: иначе первый же observe не нашёл бы загрузку и счёл её потерянной.
        works.enqueueUniqueWork(nameOf(id), ExistingWorkPolicy.REPLACE, request).result.get()
        return id
    }

    override fun isWanted(destFile: File): Boolean {
        val relPath = filesDirRelativePath(destFile, context.filesDir) ?: return false
        val state = info(idOf(relPath))?.state
        return ResumableDownload.partOf(destFile).exists() || state?.isFinished == false ||
            (state == WorkInfo.State.SUCCEEDED && destFile.isFile) || systemDownloadsOf(relPath).isNotEmpty()
    }

    override fun observe(downloadId: Long): ModelDownloadObservation? {
        val info = info(downloadId) ?: return null
        val dest = destOf(info) ?: return null
        val status = statusOf(info.state) ?: return null
        val done = if (status == ModelDownloadStatus.SUCCESS) dest else ResumableDownload.partOf(dest)
        return ModelDownloadObservation(
            status = status,
            downloadedBytes = done.length(),
            totalBytes = if (status == ModelDownloadStatus.SUCCESS) dest.length() else ResumableDownload.totalBytes(dest),
            reason = info.outputData.getInt(ModelDownloadWorker.KEY_REASON, 0)
        )
    }

    override fun cancel(downloadId: Long) {
        val dest = info(downloadId)?.let(::destOf)
        works.cancelUniqueWork(nameOf(downloadId)).result.get()
        dest?.let(ResumableDownload::discard)
    }

    override fun cancel(destFile: File) {
        val relPath = filesDirRelativePath(destFile, context.filesDir) ?: return
        forgetSystemDownloads(relPath)
        cancel(idOf(relPath))
        ResumableDownload.discard(destFile)
    }

    private fun info(id: Long): WorkInfo? = works.getWorkInfosForUniqueWork(nameOf(id)).get().firstOrNull()

    private fun destOf(info: WorkInfo): File? =
        info.tags.firstOrNull { it.startsWith(TAG_PATH) }?.let { File(context.filesDir, it.removePrefix(TAG_PATH)) }

    private fun systemManager(): DownloadManager? = context.getSystemService(DownloadManager::class.java)

    /** Упавшие тоже: их «Не удалось загрузить файл» висело бы в шторке, пока файл уже качается заново. */
    private fun forgetSystemDownloads(relPath: String) {
        val old = systemDownloadsOf(relPath, UNFINISHED or DownloadManager.STATUS_FAILED)
        if (old.isNotEmpty()) systemManager()?.remove(*old.toLongArray())
    }

    private fun systemDownloadsOf(relPath: String, statuses: Int = UNFINISHED): List<Long> {
        val query = DownloadManager.Query().setFilterByStatus(statuses)
        val queued = runCatching {
            systemManager()?.query(query)?.use {
                val id = it.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                val uri = it.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
                val local = it.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
                buildList {
                    while (it.moveToNext()) {
                        val path = it.getString(local)?.let { file -> Uri.parse(file).path }
                        add(QueuedDownload(it.getLong(id), it.getString(uri).orEmpty(), path))
                    }
                }
            }
        }.getOrNull().orEmpty()
        return oldSystemDownloads(queued, relPath)
    }

    internal companion object {
        private const val TAG_PATH = "path:"
        private const val TAG_ANY_NETWORK = "any-network"
        private const val UNFINISHED =
            DownloadManager.STATUS_PENDING or DownloadManager.STATUS_RUNNING or DownloadManager.STATUS_PAUSED
        private const val RETRY_SECONDS = 30L

        /** Старше номеров DownloadManager: сохранённый до обновления номер не примем за свой. */
        private const val OWN_ID = 1L shl 40
        private const val HASH_MASK = 0xffffffffL

        fun idOf(relPath: String): Long = OWN_ID or (relPath.replace('\\', '/').hashCode().toLong() and HASH_MASK)

        private fun nameOf(id: Long) = "model-download-$id"

        /**
         * Идущую загрузку не перезапускаем, пока человек не решил иначе о сети. Ждущую по его нажатию
         * начинаем сразу: иначе она стояла бы до следующей попытки по расписанию.
         */
        fun isLeftAlone(running: Boolean, anyNetwork: Boolean, asked: Boolean?): Boolean =
            asked == null || (running && asked == anyNetwork)

        /** null — загрузку отменили. */
        fun statusOf(state: WorkInfo.State): ModelDownloadStatus? = when (state) {
            WorkInfo.State.RUNNING -> ModelDownloadStatus.RUNNING
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> ModelDownloadStatus.PAUSED
            WorkInfo.State.SUCCEEDED -> ModelDownloadStatus.SUCCESS
            WorkInfo.State.FAILED -> ModelDownloadStatus.FAILED
            WorkInfo.State.CANCELLED -> null
        }
    }
}
