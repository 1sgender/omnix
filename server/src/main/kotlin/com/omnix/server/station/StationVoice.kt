package com.omnix.server.station

import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

sealed interface VoiceOutcome {
    /** Звук PCM16 моно [StationVoice.RATE] Гц. */
    class Sound(val pcm: ByteArray) : VoiceOutcome

    /** Читать нечего: в тексте одни знаки. */
    data object Silent : VoiceOutcome
    data object Busy : VoiceOutcome
    data object Unavailable : VoiceOutcome
}

/** Голос OMNIX для колонки. */
fun interface StationVoice {
    suspend fun speak(text: String): VoiceOutcome

    companion object {
        const val RATE = 16_000
        const val MAX_TEXT = 1_000
    }
}

/** Голос из соседнего контейнера (deploy/voice). Текст уходит только по внутренней сети сервера. */
class SidecarStationVoice(baseUrl: String, client: OkHttpClient = OkHttpClient()) : StationVoice {
    private val url = checkNotNull(internalUrl(baseUrl)) { "VOICE_URL must point to an internal host" } + "/speak"
    private val http = client.newBuilder()
        .connectTimeout(1, TimeUnit.SECONDS)
        .readTimeout(CALL_SECONDS, TimeUnit.SECONDS)
        .callTimeout(CALL_SECONDS, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    override suspend fun speak(text: String): VoiceOutcome {
        val body = buildJsonObject { put("text", JsonPrimitive(text)) }.toString().toRequestBody(JSON)
        val call = http.newCall(Request.Builder().url(url).post(body).build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(VoiceOutcome.Unavailable)
                }

                override fun onResponse(call: Call, response: Response) {
                    val outcome = response.use { runCatching { read(it) }.getOrDefault(VoiceOutcome.Unavailable) }
                    if (continuation.isActive) continuation.resume(outcome)
                }
            })
        }
    }

    private fun read(response: Response): VoiceOutcome = when (response.code) {
        200 -> {
            val bytes = response.body?.byteStream()?.readNBytes(MAX_PCM_BYTES + 1) ?: ByteArray(0)
            if (bytes.isEmpty() || bytes.size > MAX_PCM_BYTES || bytes.size % 2 != 0) VoiceOutcome.Unavailable
            else VoiceOutcome.Sound(bytes)
        }
        422 -> VoiceOutcome.Silent
        503 -> VoiceOutcome.Busy
        else -> VoiceOutcome.Unavailable
    }

    companion object {
        /** Колонка ждёт голос до 25 секунд; ответ должен успеть раньше. */
        private const val CALL_SECONDS = 22L

        /** Колонка принимает до 4 МБ в base64: полторы минуты звука. */
        private const val MAX_PCM_BYTES = 2_900_000
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /** Имя без точек есть только во внутренней сети Docker. Другой адрес не годится: текст идёт без шифрования. */
        fun internalUrl(raw: String): String? {
            val uri = runCatching { URI(raw.trim().trimEnd('/')) }.getOrNull() ?: return null
            val host = uri.host ?: return null
            val internal = '.' !in host && ':' !in host || host == "127.0.0.1"
            val plain = uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawUserInfo == null
            return uri.toString().takeIf { uri.scheme == "http" && internal && plain }
        }
    }
}
