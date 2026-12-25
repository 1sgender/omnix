package com.omnix.server.stt

import com.omnix.server.provider.HttpTransport
import com.omnix.server.provider.ProviderFailureKind
import com.omnix.server.provider.TransportException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Распознавание речи для переводчика «по наушнику на каждого» (отзыв
 * владельца на v344): телефон присылает одну фразу, сервер возвращает текст
 * и язык. Распознаватель Android не умеет определять язык сам и не знает
 * туркменского, поэтому фраза идёт в Whisper.
 */
sealed interface SttOutcome {
    data class Success(val text: String, val language: String?) : SttOutcome
    data class Failure(val kind: ProviderFailureKind) : SttOutcome
}

interface SpeechToText {
    suspend fun transcribe(audio: ByteArray, languageHint: String?): SttOutcome

    /**
     * То же с подсказкой словаря [prompt]. По умолчанию подсказка игнорируется, так что
     * провайдеры, которым она не нужна, ничего не меняют.
     */
    suspend fun transcribe(audio: ByteArray, languageHint: String?, prompt: String?): SttOutcome =
        transcribe(audio, languageHint)
}

/** Подсказка Whisper от клиента: короткая строка без управляющих символов. */
object SttPrompt {
    const val MAX_CHARS = 400

    fun sanitize(raw: String?): String? {
        val cleaned = raw?.filter { !it.isISOControl() || it == ' ' }?.trim().orEmpty()
        return cleaned.take(MAX_CHARS).takeIf { it.isNotEmpty() }
    }
}

@Serializable
private data class WhisperResponse(
    @SerialName("text") val text: String = "",
    @SerialName("language") val language: String? = null
)

/** Whisper в Groq (OpenAI-совместимый /audio/transcriptions). */
class GroqWhisperSpeechToText(
    private val transport: HttpTransport,
    private val apiKey: String,
    private val model: String = DEFAULT_MODEL,
    private val url: String = DEFAULT_URL,
    private val connectTimeoutMs: Long = 3_000,
    private val requestTimeoutMs: Long = 15_000,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : SpeechToText {

    override suspend fun transcribe(audio: ByteArray, languageHint: String?): SttOutcome =
        transcribe(audio, languageHint, null)

    override suspend fun transcribe(audio: ByteArray, languageHint: String?, prompt: String?): SttOutcome {
        val fields = buildList {
            add("model" to model)
            add("response_format" to "verbose_json")
            add("temperature" to "0")
            WhisperLanguages.isoCode(languageHint)?.let { add("language" to it) }
            SttPrompt.sanitize(prompt)?.let { add("prompt" to it) }
        }
        val boundary = "omnix-" + UUID.randomUUID().toString().replace("-", "")
        val format = SpeechAudio.of(audio) ?: return SttOutcome.Failure(ProviderFailureKind.BAD_REQUEST)
        val body = multipartBody(boundary, fields, fileField = "file", fileName = format.fileName, fileType = format.mimeType, file = audio)
        val response = try {
            transport.postBytes(
                url = url,
                headers = mapOf("Authorization" to "Bearer $apiKey"),
                body = body,
                contentType = "multipart/form-data; boundary=$boundary",
                connectTimeoutMs = connectTimeoutMs,
                requestTimeoutMs = requestTimeoutMs
            )
        } catch (e: TransportException) {
            return SttOutcome.Failure(e.kind)
        }
        return when {
            response.status == 429 -> SttOutcome.Failure(ProviderFailureKind.RATE_LIMITED)
            response.status >= 500 -> SttOutcome.Failure(ProviderFailureKind.SERVER_ERROR)
            response.status !in 200..299 -> SttOutcome.Failure(ProviderFailureKind.UNKNOWN)
            else -> runCatching { json.decodeFromString(WhisperResponse.serializer(), response.body) }
                .map { SttOutcome.Success(it.text.trim(), WhisperLanguages.isoCode(it.language)) }
                .getOrElse { SttOutcome.Failure(ProviderFailureKind.UNKNOWN) }
        }
    }

    companion object {
        const val DEFAULT_MODEL = "whisper-large-v3"
        const val DEFAULT_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
    }
}

/** multipart/form-data: текстовые поля и один файл. */
internal fun multipartBody(
    boundary: String,
    fields: List<Pair<String, String>>,
    fileField: String,
    fileName: String,
    fileType: String,
    file: ByteArray
): ByteArray {
    val out = ByteArrayOutputStream(file.size + 1024)
    fun write(text: String) = out.write(text.toByteArray(StandardCharsets.UTF_8))
    for ((name, value) in fields) {
        write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
    }
    write("--$boundary\r\nContent-Disposition: form-data; name=\"$fileField\"; filename=\"$fileName\"\r\nContent-Type: $fileType\r\n\r\n")
    out.write(file)
    write("\r\n--$boundary--\r\n")
    return out.toByteArray()
}

/**
 * Звук фразы от телефона: WAV PCM (16 кГц, 16 бит, моно — 32 КБ в секунду) или Opus в Ogg
 * (≈3 КБ в секунду: через VPN фраза в WAV шла до 27 секунд, замер 17.12).
 */
enum class SpeechAudio(val fileName: String, val mimeType: String) {
    WAV("speech.wav", "audio/wav") {
        override fun seconds(bytes: ByteArray): Double = (bytes.size - WAV_HEADER_BYTES) / WAV_BYTES_PER_SECOND
    },
    OGG("speech.ogg", "audio/ogg") {
        /** Длина записи — отметка времени последней страницы Ogg; у Opus она всегда в отсчётах 48 кГц. */
        override fun seconds(bytes: ByteArray): Double? {
            val page = (bytes.size - OGG_PAGE_HEADER_BYTES downTo 0).firstOrNull { isAt(bytes, it, "OggS") } ?: return null
            val position = java.nio.ByteBuffer.wrap(bytes, page + OGG_POSITION_OFFSET, Long.SIZE_BYTES)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).long
            return position / OPUS_SAMPLES_PER_SECOND
        }
    };

    /** Сколько секунд звука в файле; null — файл повреждён. */
    abstract fun seconds(bytes: ByteArray): Double?

    companion object {
        const val MAX_SECONDS = 30.0
        private const val WAV_HEADER_BYTES = 44
        private const val WAV_BYTES_PER_SECOND = 32_000.0
        private const val OGG_PAGE_HEADER_BYTES = 27
        private const val OGG_POSITION_OFFSET = 6
        private const val OPUS_SAMPLES_PER_SECOND = 48_000.0

        /** Формат по первым байтам; null — это не звук или запись длиннее [MAX_SECONDS]. */
        fun of(bytes: ByteArray): SpeechAudio? {
            val format = when {
                bytes.size < WAV_HEADER_BYTES -> null
                isAt(bytes, 0, "RIFF") && isAt(bytes, 8, "WAVE") -> WAV
                isAt(bytes, 0, "OggS") -> OGG
                else -> null
            }
            return format?.takeIf { (it.seconds(bytes) ?: return null) in 0.0..MAX_SECONDS }
        }

        private fun isAt(bytes: ByteArray, offset: Int, mark: String): Boolean =
            mark.indices.all { bytes[offset + it] == mark[it].code.toByte() }
    }
}

/**
 * Whisper отвечает названием языка («russian»), а принимает код («ru»).
 * Нужны языки OMNIX и соседи, с которыми их путают.
 */
object WhisperLanguages {
    private val byName = mapOf(
        "russian" to "ru", "english" to "en", "turkmen" to "tk", "turkish" to "tr",
        "uzbek" to "uz", "kazakh" to "kk", "azerbaijani" to "az", "ukrainian" to "uk",
        "german" to "de", "french" to "fr", "spanish" to "es", "arabic" to "ar",
        "persian" to "fa", "chinese" to "zh", "kyrgyz" to "ky", "tatar" to "tt"
    )
    private val codes = byName.values.toSet()

    fun isoCode(value: String?): String? {
        val v = value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            v in codes -> v
            else -> byName[v]
        }
    }
}
