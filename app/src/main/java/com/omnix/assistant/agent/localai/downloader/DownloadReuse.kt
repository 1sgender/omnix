package com.omnix.assistant.agent.localai.downloader

/** Загрузка, которую система ещё не закончила. [localPath] неизвестен, пока она не началась. */
internal data class QueuedDownload(
    val id: Long,
    val url: String,
    val localPath: String?,
    val waitingForWifi: Boolean
)

/** Что делать с незаконченными загрузками того же файла: [keep] подхватить, [cancel] снять. */
internal data class DownloadReuse(val keep: Long?, val cancel: List<Long>)

/**
 * Загрузка принадлежит системе и переживает перезапуск и обновление OMNIX, а приложение о ней
 * забывает. Без этой проверки оно ставило тот же файл в очередь ещё раз, и система качала рядом
 * «ru-voice-1.zip»: двойной трафик и вдвое дольше (Alcatel 3L, 23.12).
 *
 * [relPath] — путь файла внутри каталога приложения, «offline-speech/ru-voice.zip».
 */
internal fun reuseDownload(
    queued: List<QueuedDownload>,
    url: String,
    relPath: String,
    allowedOverMetered: Boolean
): DownloadReuse {
    val target = "/" + relPath.replace('\\', '/')
    val stem = target.substringBeforeLast('.')
    val extension = target.substringAfterLast('.', "")
    val copy = Regex(".*" + Regex.escape(stem) + "-\\d+" + Regex.escape(".$extension"))
    val same = queued.filter { item ->
        val path = item.localPath
        if (path == null) item.url == url else path.endsWith(target) || copy.matches(path)
    }
    // Копия с номером не годится: приложение ждёт файл под его собственным именем.
    val keep = same.filter { it.localPath?.endsWith(target) ?: true }
        // Человек разрешил мобильную сеть, а эта загрузка ждёт Wi-Fi: такую ставим заново.
        .filterNot { it.waitingForWifi && allowedOverMetered }
        .maxByOrNull { if (it.localPath != null) 1 else 0 }
        ?.id
    return DownloadReuse(keep, same.map { it.id }.filter { it != keep })
}
