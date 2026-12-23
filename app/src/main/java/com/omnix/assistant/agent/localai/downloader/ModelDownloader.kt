package com.omnix.assistant.agent.localai.downloader

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Статус загрузки файла модели — снимок одного опроса DownloadManager.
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
 * @param reason системный код причины (DownloadManager.COLUMN_REASON).
 * Человеческий текст — только через [ModelDownloadPolicy.reasonText].
 */
data class ModelDownloadObservation(
    val status: ModelDownloadStatus,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val reason: Int = 0
)

/**
 * Загрузка файла модели через системный DownloadManager.
 *
 * Вынесена за интерфейс, чтобы менеджер модели не зависел от Android-фреймворка
 * напрямую и решения тестировались на JVM с фейком. Реализация переживает
 * смерть процесса: загрузка принадлежит системе, а не приложению.
 */
interface ModelDownloader {

    /**
     * Ставит файл в очередь. [destFile] обязан лежать в приватном каталоге
     * приложения (filesDir) — тогда не нужны storage-разрешения.
     *
     * @return системный downloadId для [observe] и [cancel].
     */
    fun enqueue(
        url: String,
        destFile: File,
        title: String,
        allowedOverMetered: Boolean
    ): Long

    /** Снимок состояния или null, если загрузка с таким id неизвестна системе. */
    fun observe(downloadId: Long): ModelDownloadObservation?

    /** Отменяет загрузку и удаляет недокачанный файл. */
    fun cancel(downloadId: Long)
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

    /** Как часто опрашиваем DownloadManager, пока идёт загрузка. */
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

/** Прямо сейчас качается хотя бы один файл OMNIX: загрузки других приложений здесь не видны. */
internal fun isDownloadRunning(context: Context): Boolean = runCatching {
    context.getSystemService(DownloadManager::class.java)
        ?.query(DownloadManager.Query().setFilterByStatus(DownloadManager.STATUS_RUNNING))
        ?.use { it.count > 0 }
}.getOrNull() ?: false

/**
 * Реализация поверх системного DownloadManager.
 *
 * Почему DownloadManager, а не свой OkHttp-цикл: система сама переживает
 * смерть процесса и перезагрузку, сама ждёт Wi-Fi при allowedOverMetered=false,
 * сама докачивает и показывает прогресс в шторке. Нам остаётся только
 * опрашивать статус и сверить размер файла в конце.
 */
@Singleton
class DownloadManagerModelDownloader @Inject constructor(
    @ApplicationContext private val context: Context
) : ModelDownloader {

    private companion object {
        const val TAG = "ModelDownloader"
    }

    override fun enqueue(
        url: String,
        destFile: File,
        title: String,
        allowedOverMetered: Boolean
    ): Long {
        val manager = context.getSystemService(DownloadManager::class.java)
            ?: throw IllegalStateException(
                "Системный DownloadManager недоступен (приложение Загрузки отключено/удалено?)"
            )
        val relPath = filesDirRelativePath(destFile, context.filesDir)
        if (relPath != null) {
            val reuse = reuseDownload(unfinished(manager), url, relPath, allowedOverMetered)
            if (reuse.cancel.isNotEmpty()) manager.remove(*reuse.cancel.toLongArray())
            if (reuse.keep != null) {
                Log.i(TAG, "download of ${destFile.name} picked up, ${reuse.cancel.size} copies cancelled")
                return reuse.keep
            }
        }
        // DownloadManager упадёт с FILE_ALREADY_EXISTS или положит рядом «имя-1», если файл уже
        // есть, — недокачанный остаток удаляем заранее вместе с маркером верификации
        // (целостность всё равно проверяется размером и SHA-256 после финиша).
        ModelFileIntegrity.deleteWithMarker(destFile)
        relPath?.let { externalFallbackFile(context, it) }?.let(ModelFileIntegrity::deleteWithMarker)
        destFile.parentFile?.mkdirs()

        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(title)
            .setDescription("Локальная модель OMNIX")
            .setAllowedOverMetered(allowedOverMetered)
            .setAllowedOverRoaming(false)
            .setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            .setDestinationUri(Uri.fromFile(destFile))
        // Основной путь — file:// в filesDir: платформой НЕ гарантирован и на
        // части прошивок отвергается (IllegalArgumentException/SecurityException
        // — отсюда «не удалось начать загрузку»). Fallback — внешний app-каталог
        // (официально поддерживается DownloadManager с API 9, разрешений не
        // нужно): файл ляжет во внешнее зеркало [externalFallbackFile], откуда
        // MediaPipeModelManager перенесёт его на внутренний путь после финиша.
        return try {
            manager.enqueue(request)
        } catch (e: Exception) {
            val extDir = context.getExternalFilesDir(null)
            if (relPath == null || extDir == null) throw e
            Log.e(
                TAG,
                "file:// destination rejected (${e.message}); fallback to external files dir",
                e
            )
            manager.enqueue(
                request.setDestinationInExternalFilesDir(context, null, relPath)
            )
        }
    }

    /** Загрузки OMNIX, которые система ещё не закончила: чужих она приложению не показывает. */
    private fun unfinished(manager: DownloadManager): List<QueuedDownload> {
        val query = DownloadManager.Query().setFilterByStatus(
            DownloadManager.STATUS_PENDING or DownloadManager.STATUS_RUNNING or DownloadManager.STATUS_PAUSED
        )
        val cursor = runCatching { manager.query(query) }.getOrNull() ?: return emptyList()
        return cursor.use {
            val id = it.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val uri = it.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
            val local = it.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
            val reason = it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
            buildList {
                while (it.moveToNext()) {
                    add(
                        QueuedDownload(
                            id = it.getLong(id),
                            url = it.getString(uri).orEmpty(),
                            localPath = it.getString(local)?.let { path -> Uri.parse(path).path },
                            waitingForWifi = it.getInt(reason) == DownloadManager.PAUSED_QUEUED_FOR_WIFI
                        )
                    )
                }
            }
        }
    }

    override fun observe(downloadId: Long): ModelDownloadObservation? {
        val manager = context.getSystemService(DownloadManager::class.java)
        val cursor = manager.query(DownloadManager.Query().setFilterById(downloadId))
            ?: return null
        cursor.use {
            if (!it.moveToFirst()) return null
            val statusIdx = it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val bytesIdx = it.getColumnIndexOrThrow(
                DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR
            )
            val totalIdx = it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val reasonIdx = it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
            val status = when (it.getInt(statusIdx)) {
                DownloadManager.STATUS_SUCCESSFUL -> ModelDownloadStatus.SUCCESS
                DownloadManager.STATUS_FAILED -> ModelDownloadStatus.FAILED
                DownloadManager.STATUS_PAUSED -> ModelDownloadStatus.PAUSED
                else -> ModelDownloadStatus.RUNNING
            }
            return ModelDownloadObservation(
                status = status,
                downloadedBytes = it.getLong(bytesIdx),
                totalBytes = it.getLong(totalIdx),
                reason = it.getInt(reasonIdx)
            )
        }
    }

    override fun cancel(downloadId: Long) {
        context.getSystemService(DownloadManager::class.java).remove(downloadId)
    }
}
