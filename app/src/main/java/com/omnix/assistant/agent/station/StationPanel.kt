package com.omnix.assistant.agent.station

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.Socket

/** Ответ колонки. [error] — её собственное объяснение отказа. */
class PanelReply(val status: Int, val body: JsonObject, internal val cookie: String? = null) {
    val ok: Boolean get() = status == 200
    val error: String get() = body.text("error")
}

internal fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
internal fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.content == "true"
internal fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

/**
 * Настройки колонки по домашней сети (`docs/API.md` в YaJarvis). Свой HTTP поверх сокета: колонка
 * отвечает без шифрования, а приложению незашифрованные запросы в интернет запрещены целиком,
 * и ради домашних адресов этот запрет не ослабляем.
 */
class StationPanel(private val network: StationNetwork, val station: FoundStation, private val io: CoroutineDispatcher) {

    private var cookie: String? = null

    suspend fun get(path: String): PanelReply = send("GET", path, null, JSON, QUICK_MS)

    suspend fun post(path: String, body: JsonObject = JsonObject(emptyMap()), timeoutMs: Int = QUICK_MS): PanelReply =
        send("POST", path, body.toString().toByteArray(), JSON, timeoutMs)

    suspend fun put(path: String, body: JsonObject, timeoutMs: Int = QUICK_MS): PanelReply =
        send("PUT", path, body.toString().toByteArray(), JSON, timeoutMs)

    suspend fun file(method: String, path: String, body: ByteArray): PanelReply =
        send(method, path, body, "application/octet-stream", FILE_MS)

    /** Чтение из сокета отменой корутины не прерывается — прерывает закрытие сокета. */
    private suspend fun send(method: String, path: String, body: ByteArray?, type: String, timeoutMs: Int): PanelReply = coroutineScope {
        val socket = withContext(io) { network.connect(station.host, station.port, CONNECT_MS) }
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                socket.close()
            }
        }
        try {
            withContext(io) {
                socket.soTimeout = timeoutMs
                PanelHttp.exchange(socket, "${station.host}:${station.port}", method, path, body, type, cookie)
            }.also { reply -> reply.cookie?.let { cookie = it } }
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            closer.cancel()
        }
    }

    companion object {
        private const val JSON = "application/json"
        private const val CONNECT_MS = 4_000

        /** Проверка связи с сервером на колонке занимает до 21 секунды. */
        const val QUICK_MS = 30_000
        private const val FILE_MS = 60_000

        /** Колонка сама скачивает недостающую часть, а перед ответом вслух думает сервер. */
        const val LONG_MS = 120_000
    }
}

/** Один запрос на одно соединение: HTTP/1.0 — ответ целиком до закрытия, без кусков. */
internal object PanelHttp {
    private const val MAX_BODY = 4 * 1024 * 1024
    private const val MAX_LINE = 16 * 1024
    private val json = Json { ignoreUnknownKeys = true }

    fun exchange(
        socket: Socket,
        host: String,
        method: String,
        path: String,
        body: ByteArray? = null,
        type: String = "application/json",
        cookie: String? = null
    ): PanelReply {
        val head = buildString {
            append(method).append(' ').append(path).append(" HTTP/1.0\r\n")
            append("Host: ").append(host).append("\r\n")
            append("X-Jarvis: 1\r\n")
            cookie?.let { append("Cookie: ").append(it).append("\r\n") }
            body?.let { append("Content-Type: ").append(type).append("\r\nContent-Length: ").append(it.size).append("\r\n") }
            append("Connection: close\r\n\r\n")
        }
        socket.getOutputStream().apply {
            write(head.toByteArray(Charsets.US_ASCII))
            body?.let(::write)
            flush()
        }
        val input = BufferedInputStream(socket.getInputStream())
        val status = line(input).split(' ').takeIf { it[0].startsWith("HTTP/1.") }?.getOrNull(1)?.toIntOrNull()
            ?: throw IOException("not http")
        var length: Int? = null
        var session: String? = null
        while (true) {
            val header = line(input)
            if (header.isEmpty()) break
            val value = header.substringAfter(':', "").trim()
            when (header.substringBefore(':').lowercase()) {
                "content-length" -> length = value.toIntOrNull()
                "set-cookie" -> session = value.substringBefore(';')
            }
        }
        return PanelReply(status, parse(read(input, length)), session)
    }

    private fun line(input: InputStream): String {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            when (val next = input.read()) {
                -1 -> throw EOFException()
                '\n'.code -> return bytes.toString("UTF-8").trimEnd('\r')
                else -> bytes.write(next)
            }
            if (bytes.size() > MAX_LINE) throw IOException("header too long")
        }
    }

    private fun read(input: InputStream, length: Int?): ByteArray {
        if (length != null && length > MAX_BODY) throw IOException("body too large")
        val out = java.io.ByteArrayOutputStream(length ?: 1024)
        val buffer = ByteArray(16 * 1024)
        while (length == null || out.size() < length) {
            val room = if (length == null) buffer.size else minOf(buffer.size, length - out.size())
            val count = input.read(buffer, 0, room)
            if (count < 0) {
                if (length != null) throw EOFException()
                break
            }
            out.write(buffer, 0, count)
            if (out.size() > MAX_BODY) throw IOException("body too large")
        }
        return out.toByteArray()
    }

    /** Отказ бывает и простым текстом: тогда смысл несёт только код. */
    private fun parse(bytes: ByteArray): JsonObject = try {
        json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } ?: JsonObject(emptyMap())
}
