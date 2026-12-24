package com.omnix.assistant.agent.localai.downloader

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Качает файл так, что обрыв связи не стоит уже скачанного: байты копятся в `<файл>.part`, следующая
 * попытка просит у сервера остаток, и второе зеркало продолжает с того же места.
 *
 * Системный DownloadManager после пяти неудач подряд стирал недокачанное. VPN рвётся раз в час, и
 * голос на 65 МБ после 71 % начался с нуля (Alcatel 3L, 23.12). Целостность целого файла проверяет
 * [ModelFileIntegrity], поэтому части с разных зеркал смешивать безопасно.
 */
internal class ResumableDownload(
    private val http: OkHttpClient,
    private val stepPauseMs: Long = STEP_PAUSE_MS,
    /** Человек ждёт ответа из сети: загрузка освобождает канал и продолжит с того же байта. */
    private val personWaits: () -> Boolean = { false }
) {

    enum class End { DONE, INTERRUPTED, REFUSED, NO_SPACE }

    private enum class Step { DONE, PROGRESS, NOTHING, REFUSED, NO_SPACE }

    private val stopSignal = CountDownLatch(1)
    private val stopped: Boolean get() = stopSignal.count == 0L

    @Volatile
    private var call: Call? = null

    /** Прерывает и чтение из сети, и паузу между попытками. */
    fun stop() {
        stopSignal.countDown()
        call?.cancel()
    }

    /** [INTERRUPTED][End.INTERRUPTED] — связи нет; скачанное осталось, можно позвать ещё раз. */
    fun run(urls: List<String>, dest: File): End {
        dest.parentFile?.mkdirs()
        val refused = mutableSetOf<String>()
        var source = 0
        var idle = 0
        while (!stopped && idle < MAX_IDLE_STEPS) {
            if (personWaits()) {
                stopSignal.await(stepPauseMs, TimeUnit.MILLISECONDS)
                continue
            }
            val url = urls[source % urls.size]
            when (step(url, dest)) {
                Step.DONE -> return End.DONE
                Step.NO_SPACE -> return End.NO_SPACE
                Step.PROGRESS -> idle = 0
                Step.NOTHING -> {
                    idle++
                    source++
                }
                Step.REFUSED -> {
                    refused += url
                    source++
                    if (refused.containsAll(urls)) return End.REFUSED
                }
            }
            stopSignal.await(stepPauseMs * (idle + 1), TimeUnit.MILLISECONDS)
        }
        return End.INTERRUPTED
    }

    private fun step(url: String, dest: File): Step {
        val part = partOf(dest)
        val have = part.length()
        val request = Request.Builder().url(url)
            // Сжатый ответ сделал бы номера байтов бессмысленными.
            .header("Accept-Encoding", "identity")
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()
        val current = http.newCall(request).also { call = it }
        return try {
            if (stopped) Step.NOTHING else current.execute().use { receive(it, dest, have) }
        } catch (e: IOException) {
            when {
                e.isNoSpace() -> Step.NO_SPACE
                part.length() > have -> Step.PROGRESS
                else -> Step.NOTHING
            }
        } finally {
            call = null
        }
    }

    private fun receive(response: Response, dest: File, have: Long): Step {
        val known = totalBytes(dest)
        val range = CONTENT_RANGE.find(response.header("Content-Range").orEmpty())?.groupValues
        val total = when (response.code) {
            HTTP_OK -> response.body?.contentLength() ?: UNKNOWN
            HTTP_PARTIAL, HTTP_RANGE_NOT_SATISFIABLE -> range?.get(2)?.toLongOrNull() ?: UNKNOWN
            in RETRYABLE -> return Step.NOTHING
            else -> return Step.REFUSED
        }
        if (total <= 0) return Step.NOTHING
        val sameFile = known <= 0 || total == known
        when (response.code) {
            HTTP_RANGE_NOT_SATISFIABLE -> return if (have == total) finish(dest) else restart(dest)
            HTTP_PARTIAL -> if (!sameFile || range?.get(1)?.toLongOrNull() != have) return restart(dest)
            else -> {
                // Просили остаток, а пришло целое другого размера: это страница провайдера, скачанное не трогаем.
                if (have > 0 && !sameFile) return Step.NOTHING
                partOf(dest).delete()
            }
        }
        totalFileOf(dest).writeText(total.toString())
        val body = response.body ?: return Step.NOTHING
        FileOutputStream(partOf(dest), true).use { out ->
            val buffer = ByteArray(BUFFER_BYTES)
            val input = body.byteStream()
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (stopped) return Step.PROGRESS
                out.write(buffer, 0, read)
                // Просто не читать мало: сервер продолжал бы слать в открытое соединение.
                if (personWaits()) return Step.PROGRESS
            }
        }
        return when {
            partOf(dest).length() == total -> finish(dest)
            partOf(dest).length() > total -> restart(dest)
            else -> Step.PROGRESS
        }
    }

    private fun finish(dest: File): Step {
        dest.delete()
        if (!partOf(dest).renameTo(dest)) return Step.NOTHING
        totalFileOf(dest).delete()
        return Step.DONE
    }

    private fun restart(dest: File): Step {
        discard(dest)
        return Step.NOTHING
    }

    private fun IOException.isNoSpace(): Boolean = generateSequence<Throwable>(this) { it.cause }
        .any { it.message.orEmpty().let { text -> "ENOSPC" in text || "No space left" in text } }

    companion object {
        private const val UNKNOWN = -1L
        private const val HTTP_OK = 200
        private const val HTTP_PARTIAL = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private val RETRYABLE = setOf(408, 425, 429) + (500..599)
        private const val BUFFER_BYTES = 64 * 1024
        private const val STEP_PAUSE_MS = 2_000L

        /** Столько попыток подряд без единого байта — и ждём, пока систему разбудит WorkManager. */
        private const val MAX_IDLE_STEPS = 6
        private val CONTENT_RANGE = Regex("bytes (?:(\\d+)-\\d+|\\*)/(\\d+)")

        fun partOf(dest: File) = File(dest.parentFile, dest.name + ".part")

        private fun totalFileOf(dest: File) = File(dest.parentFile, dest.name + ".part.size")

        /** Полный размер начатой загрузки или −1, если сервер его ещё не назвал. */
        fun totalBytes(dest: File): Long =
            runCatching { totalFileOf(dest).readText().trim().toLong() }.getOrDefault(UNKNOWN)

        fun discard(dest: File) {
            partOf(dest).delete()
            totalFileOf(dest).delete()
        }
    }
}
