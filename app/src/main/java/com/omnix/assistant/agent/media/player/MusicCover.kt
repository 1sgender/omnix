package com.omnix.assistant.agent.media.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.omnix.assistant.agent.media.hinlen.HinlenProtocol
import java.net.HttpURLConnection
import java.net.URL

/**
 * Обложка трека для мини-плеера, уведомления и экрана блокировки. Системный медиаплеер
 * не качает картинку по http-адресу сам, поэтому качаем её мы и отдаём готовым Bitmap.
 * Сеть — звать не из главного потока. Любая ошибка — null: без обложки музыка играет так же.
 */
internal object MusicCover {

    private const val TIMEOUT_MS = 6_000
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val TARGET_PX = 512

    fun load(url: String): Bitmap? = runCatching {
        if (!url.startsWith("https://")) return null
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            HinlenProtocol.headersFor(url).forEach { (name, value) -> setRequestProperty(name, value) }
        }
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            val bytes = connection.inputStream.use { it.readNBytesCompat(MAX_BYTES) } ?: return null
            decodeScaled(bytes)
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun decodeScaled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= TARGET_PX && bounds.outHeight / (sample * 2) >= TARGET_PX) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** Не больше [limit] байт; длиннее — не обложка, отказываемся. */
    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > limit) return null
        }
        return out.toByteArray()
    }
}
