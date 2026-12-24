package com.omnix.assistant.agent.localai.downloader

/** Загрузка, которую система ещё не закончила. [localPath] неизвестен, пока она не началась. */
internal data class QueuedDownload(val id: Long, val url: String, val localPath: String?)

/**
 * До 23.12 файлы моделей качал системный DownloadManager. После обновления его загрузки идут сами по
 * себе и отнимают связь у новой, поэтому загрузки того же файла и его копий («ru-voice-1.zip») снимаем.
 *
 * [relPath] — путь файла внутри каталога приложения, «offline-speech/ru-voice.zip».
 */
internal fun oldSystemDownloads(queued: List<QueuedDownload>, relPath: String): List<Long> {
    val target = "/" + relPath.replace('\\', '/')
    val name = target.substringAfterLast('/')
    val stem = Regex.escape(target.substringBeforeLast('.'))
    val extension = Regex.escape("." + target.substringAfterLast('.', ""))
    val sameFile = Regex(".*$stem(?:-\\d+)?$extension")
    return queued.filter { item ->
        item.localPath?.let(sameFile::matches) ?: item.url.endsWith("/$name")
    }.map { it.id }
}
