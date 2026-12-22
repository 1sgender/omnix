package com.omnix.assistant.voice.offline

import android.content.Context
import android.util.Log
import com.omnix.assistant.agent.localai.downloader.ModelDownloadPolicy
import com.omnix.assistant.agent.localai.downloader.ModelDownloadStatus
import com.omnix.assistant.agent.localai.downloader.ModelDownloader
import com.omnix.assistant.agent.localai.downloader.ModelFileIntegrity
import com.omnix.assistant.agent.localai.downloader.ModelIntegrity
import com.omnix.assistant.agent.localai.downloader.externalFallbackFile
import com.omnix.assistant.agent.localai.downloader.filesDirRelativePath
import com.omnix.assistant.core.dispatcher.CoroutineDispatchers
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Состояние одной офлайн-модели речи. */
sealed interface OfflineModelState {
    /** Пакет ещё не опубликован — скачивать нечего. */
    data object ComingSoon : OfflineModelState

    data object NotInstalled : OfflineModelState

    data class Downloading(val progressPercent: Int) : OfflineModelState

    /** Скачано, идёт проверка хеша и распаковка. */
    data object Installing : OfflineModelState

    data object Installed : OfflineModelState

    data class Failed(val reason: String) : OfflineModelState
}

/**
 * Скачивание, проверка и хранение офлайн-моделей речи. Файл качает системный
 * DownloadManager (переживает смерть процесса), целостность проверяется размером
 * и SHA-256, затем zip распаковывается в приватную папку приложения.
 */
@Singleton
class OfflineSpeechModelStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloader: ModelDownloader,
    private val dispatchers: CoroutineDispatchers
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val jobs = HashMap<String, Job>()

    private val _states = MutableStateFlow(initialStates())
    val states: StateFlow<Map<String, OfflineModelState>> = _states.asStateFlow()

    private val root: File get() = File(context.filesDir, ROOT_DIR)

    init {
        // Встроенные модели ставятся сами при первом запуске; дубли прошлых загрузок удаляются.
        scope.launch {
            removeStaleDownloads()
            OfflineSpeechModels.ALL.filter { !isInstalled(it) && hasBundled(it) }.forEach { download(it) }
        }
    }

    /** Пакет встроен в APK. */
    fun hasBundled(model: OfflineSpeechModel): Boolean =
        runCatching { context.assets.open(model.bundledAsset).close() }.isSuccess

    /**
     * DownloadManager не перезаписывает файл, а кладёт рядом «имя-1.zip», «имя-2.zip»… Приложение их
     * не находило и качало заново: на телефоне владельца так скопилось 2,4 ГБ (17.12). Удаляем такие
     * остатки во внешней папке загрузок — сами пакеты удаляются после распаковки.
     */
    private fun removeStaleDownloads() {
        val ext = context.getExternalFilesDir(null)?.let { File(it, ROOT_DIR) } ?: return
        val active = jobs.keys.toSet()
        ext.listFiles()?.filter { f -> STALE_DOWNLOAD.matches(f.name) && active.none { f.name.startsWith(it) } }
            ?.forEach { f -> if (f.delete()) Log.i(TAG, "removed stale download ${f.name}") }
    }

    /** Папка с распакованной моделью. */
    fun dirOf(model: OfflineSpeechModel): File = File(root, model.dirName)

    /** Модель установлена: маркер на месте и все нужные файлы существуют. */
    fun isInstalled(model: OfflineSpeechModel): Boolean {
        val dir = dirOf(model)
        return File(dir, INSTALLED_MARKER).isFile && model.requiredFiles.all { File(dir, it).isFile }
    }

    private fun initialStates(): Map<String, OfflineModelState> =
        OfflineSpeechModels.ALL.associate { it.id to stateOnDisk(it) }

    private fun stateOnDisk(model: OfflineSpeechModel): OfflineModelState = when {
        isInstalled(model) -> OfflineModelState.Installed
        !model.isPublished -> OfflineModelState.ComingSoon
        else -> OfflineModelState.NotInstalled
    }

    private fun setState(model: OfflineSpeechModel, state: OfflineModelState) {
        _states.update { it + (model.id to state) }
    }

    /** Пересчитать состояния с диска (при открытии экрана). */
    fun refresh() {
        OfflineSpeechModels.ALL.forEach { model ->
            val current = _states.value[model.id]
            if (current is OfflineModelState.Downloading || current is OfflineModelState.Installing) return@forEach
            setState(model, stateOnDisk(model))
        }
    }

    /**
     * Запускает скачивание; повторный вызов во время загрузки ничего не делает.
     * [overMetered] = false — только по Wi-Fi (мобильная сеть не тратится).
     */
    fun download(model: OfflineSpeechModel, overMetered: Boolean = true) {
        if (!model.isPublished) return
        synchronized(jobs) {
            if (jobs[model.id]?.isActive == true) return
            setState(model, OfflineModelState.Downloading(0))
            jobs[model.id] = scope.launch {
                if (hasBundled(model)) installBundled(model) else runDownload(model, overMetered)
            }
        }
    }

    /** Встроенный в APK пакет: копия во временный zip, та же проверка SHA-256 и распаковка. */
    private suspend fun installBundled(model: OfflineSpeechModel) {
        val zip = zipOf(model)
        try {
            setState(model, OfflineModelState.Installing)
            withContext(dispatchers.io) {
                zip.parentFile?.mkdirs()
                context.assets.open(model.bundledAsset).use { input -> zip.outputStream().use { input.copyTo(it) } }
            }
            installZip(model, zip)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "bundled ${model.id} failed", e)
            ModelFileIntegrity.deleteWithMarker(zip)
            fail(model, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Проверка размера и SHA-256, распаковка; zip удаляется в любом случае. */
    private suspend fun installZip(model: OfflineSpeechModel, zip: File) {
        val verdict = ModelFileIntegrity.verify(zip, model.sizeBytes, model.sha256, dispatchers.io)
        if (verdict != ModelIntegrity.VALID) {
            ModelFileIntegrity.deleteWithMarker(zip)
            return fail(model, "Файл повреждён при загрузке ($verdict)")
        }
        val ok = withContext(dispatchers.io) { unpack(model, zip) }
        ModelFileIntegrity.deleteWithMarker(zip)
        if (ok) {
            Log.i(TAG, "installed ${model.id}")
            setState(model, OfflineModelState.Installed)
        } else {
            fail(model, "Не удалось распаковать модель")
        }
    }

    /** Модель скачивается или распаковывается прямо сейчас. */
    fun isBusy(model: OfflineSpeechModel): Boolean =
        _states.value[model.id].let { it is OfflineModelState.Downloading || it is OfflineModelState.Installing }

    /** Удаляет папки прежних версий моделей ([OfflineSpeechModels.LEGACY_DIRS]). */
    fun removeLegacy() {
        scope.launch {
            OfflineSpeechModels.LEGACY_DIRS.forEach { name ->
                File(root, name).takeIf { it.exists() }?.deleteRecursively()
                File(root, "$name.zip").takeIf { it.exists() }?.let { ModelFileIntegrity.deleteWithMarker(it) }
            }
        }
    }

    /** Удаляет модель с телефона. */
    fun remove(model: OfflineSpeechModel) {
        synchronized(jobs) {
            jobs.remove(model.id)?.cancel()
        }
        scope.launch {
            dirOf(model).deleteRecursively()
            zipOf(model).let { ModelFileIntegrity.deleteWithMarker(it) }
            setState(model, stateOnDisk(model))
        }
    }

    private fun zipOf(model: OfflineSpeechModel): File = File(root, "${model.dirName}.zip")

    private suspend fun runDownload(model: OfflineSpeechModel, overMetered: Boolean) {
        val zip = zipOf(model)
        try {
            var lastError = "Загрузка не удалась"
            // Зеркало на GitHub, затем сервер: первый источник, с которого файл скачался целиком.
            for (url in model.urls) {
                val error = fetch(model, url, zip, overMetered) ?: return installZip(model, zip)
                Log.w(TAG, "download ${model.id} from ${hostOf(url)} failed: $error")
                lastError = error
            }
            fail(model, lastError)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "download ${model.id} failed", e)
            fail(model, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Скачивает [url] в [zip]; null — файл на месте, иначе причина неудачи. */
    private suspend fun fetch(model: OfflineSpeechModel, url: String, zip: File, overMetered: Boolean): String? {
        setState(model, OfflineModelState.Downloading(0))
        externalFallbackFile(context, ROOT_DIR + File.separator + zip.name)?.delete()
        val id = runCatching {
            downloader.enqueue(url = url, destFile = zip, title = "OMNIX · ${model.id}", allowedOverMetered = overMetered)
        }.getOrElse { return it.message ?: it.javaClass.simpleName }
        while (true) {
            delay(ModelDownloadPolicy.POLL_INTERVAL_MS)
            val observed = downloader.observe(id) ?: return "Загрузка потеряна системой"
            when (observed.status) {
                ModelDownloadStatus.SUCCESS -> break
                ModelDownloadStatus.FAILED -> {
                    downloader.cancel(id)
                    return ModelDownloadPolicy.reasonText(observed.reason)
                }
                else -> setState(
                    model,
                    OfflineModelState.Downloading(
                        ModelDownloadPolicy.progressPercent(observed.downloadedBytes, observed.totalBytes)
                    )
                )
            }
        }
        setState(model, OfflineModelState.Installing)
        moveFromExternalFallbackIfNeeded(zip)
        return if (zip.isFile) null else "Скачанный файл не найден"
    }

    private fun hostOf(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: "?"

    private fun fail(model: OfflineSpeechModel, reason: String) {
        setState(model, OfflineModelState.Failed(reason))
    }

    /** Распаковка во временную папку, затем подмена: недокачанная модель не считается установленной. */
    private fun unpack(model: OfflineSpeechModel, zip: File): Boolean {
        val target = dirOf(model)
        val staging = File(root, "${model.dirName}.tmp")
        staging.deleteRecursively()
        staging.mkdirs()
        val stagingPath = staging.canonicalPath + File.separator
        try {
            ZipInputStream(zip.inputStream().buffered()).use { zin ->
                while (true) {
                    val entry = zin.nextEntry ?: break
                    val out = File(staging, entry.name)
                    // Защита от zip-slip: распаковываем только внутрь staging.
                    if (!(out.canonicalPath + if (entry.isDirectory) File.separator else "").startsWith(stagingPath)) {
                        throw SecurityException("bad zip entry: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zin.copyTo(it) }
                    }
                }
            }
            if (!model.requiredFiles.all { File(staging, it).isFile }) return false
            File(staging, INSTALLED_MARKER).writeText(model.sha256)
            target.deleteRecursively()
            return staging.renameTo(target)
        } catch (e: Exception) {
            Log.e(TAG, "unpack ${model.id} failed", e)
            return false
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun moveFromExternalFallbackIfNeeded(file: File) {
        if (file.exists()) return
        val relPath = filesDirRelativePath(file, context.filesDir) ?: return
        val ext = externalFallbackFile(context, relPath) ?: return
        if (!ext.exists()) return
        file.parentFile?.mkdirs()
        runCatching {
            if (!ext.renameTo(file)) {
                ext.copyTo(file, overwrite = true)
                ext.delete()
            }
        }.onFailure { Log.e(TAG, "external fallback move failed", it) }
    }

    private companion object {
        const val TAG = "OfflineSpeechStore"
        const val ROOT_DIR = "offline-speech"
        const val INSTALLED_MARKER = "installed.ok"
        /** Дубль от DownloadManager: «tk-voice-1.zip», «ru-asr-gigaam-6.zip». */
        val STALE_DOWNLOAD = Regex(".+-\\d+\\.zip")
    }
}
