package com.omnix.assistant.data.remote

import android.util.Log
import androidx.annotation.VisibleForTesting
import com.omnix.assistant.agent.decision.AiTier
import com.omnix.assistant.agent.tools.intelligence.ServerSearchOutcome
import com.omnix.assistant.agent.tools.intelligence.ServerSearchResult
import com.omnix.assistant.agent.tools.intelligence.ServerWebSearch
import com.omnix.assistant.core.admin.AdminModelPin
import com.omnix.assistant.core.admin.AdminModelTesting
import com.omnix.assistant.core.constants.AppConstants
import com.omnix.assistant.core.license.AiLeft
import com.omnix.assistant.core.license.AiTierLedger
import com.omnix.assistant.core.license.QuotaExceeded
import com.omnix.assistant.core.license.ServerBusy
import com.omnix.assistant.core.network.CloudProcessingMonitor
import com.omnix.assistant.core.network.ResponseBodyTooLargeException
import com.omnix.assistant.core.network.SpareConnection
import com.omnix.assistant.core.network.readUtf8Bounded
import com.omnix.assistant.core.request.RequestIds
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.core.security.AccessTokenPolicy
import com.omnix.assistant.core.security.SecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Клиент OMNIX API (Этап 3).
 *
 * ```
 * Android CloudAi → OmnixApiClient → OMNIX API → AI Router → Provider Manager
 * ```
 *
 * ПРИНЦИПИАЛЬНО: здесь НЕТ ключей Groq/Gemini/OpenRouter и нет знания о том,
 * какой провайдер выполнит запрос. Клиент отправляет запрос в один эндпоинт
 * и получает нормализованный ответ. Ключи провайдеров живут только на сервере.
 *
 * Наружу отдаётся существующий [Resource], поэтому вызывающий код
 * (AIRepository → ExecutionDecisionEngine) не меняется.
 */

/** Одно сообщение истории диалога (CR-03). Зеркалит server `MessageDto`. */
@Serializable
data class MessageDto(
    @SerialName("role") val role: String,
    @SerialName("content") val content: String
)

/** Картинка к сообщению: сжатый JPEG в base64 без префикса data:. Зеркалит server `ImageDto`. */
@Serializable
data class OmniAiImageDto(
    @SerialName("mimeType") val mimeType: String,
    @SerialName("data") val data: String
)

/** Текст приложенного файла. Зеркалит server `AttachmentDto`. */
@Serializable
data class OmniAiAttachmentDto(
    @SerialName("name") val name: String,
    @SerialName("text") val text: String,
    @SerialName("kind") val kind: String? = null
)

/** PDF целиком для моделей, которые читают документы. Зеркалит server `DocumentDto`. */
@Serializable
data class OmniAiDocumentDto(
    @SerialName("mimeType") val mimeType: String,
    @SerialName("data") val data: String,
    @SerialName("name") val name: String,
    @SerialName("fallbackText") val fallbackText: String = ""
)

@Serializable
data class OmniAiRequestDto(
    @SerialName("text") val text: String,
    @SerialName("source") val source: String,
    @SerialName("privacyLevel") val privacyLevel: String,
    @SerialName("requiresWeb") val requiresWeb: Boolean,
    @SerialName("cloudExplicitlyAllowed") val cloudExplicitlyAllowed: Boolean = false,
    @SerialName("requestId") val requestId: String,
    @SerialName("systemContext") val systemContext: String? = null,
    @SerialName("history") val history: List<MessageDto> = emptyList(),
    /** Тест моделей: провайдер, закреплённый админом; сервер учтёт его только для админа. */
    @SerialName("adminProvider") val adminProvider: String? = null,
    /** "pro" — просим самую умную модель, "flash" — быструю, null — решает сервер (см. [AiTier]). */
    @SerialName("tier") val tier: String? = null,
    /** Картинки к текущему сообщению (фото из чата); пусто — обычный запрос. */
    @SerialName("images") val images: List<OmniAiImageDto> = emptyList(),
    /** Тексты приложенных файлов (docx, xlsx, pptx, текст, расшифровка аудио). */
    @SerialName("attachments") val attachments: List<OmniAiAttachmentDto> = emptyList(),
    /** PDF к сообщению. */
    @SerialName("documents") val documents: List<OmniAiDocumentDto> = emptyList()
)

@Serializable
data class OmniAiResponseDto(
    @SerialName("success") val success: Boolean = false,
    @SerialName("text") val text: String = "",
    @SerialName("executionType") val executionType: String = "CLOUD_AI",
    @SerialName("requestId") val requestId: String = "",
    /** Кто ответил — сервер называет только админу (тест моделей). */
    @SerialName("provider") val provider: String? = null,
    @SerialName("model") val model: String? = null,
    /** Кто ответил: "pro" (Claude) или "flash"; старый сервер поле не шлёт — значит Flash. */
    @SerialName("tier") val tier: String? = null,
    /** Запас ответов после этого; старый сервер поле не шлёт. */
    @SerialName("aiLeft") val aiLeft: AiLeft? = null
)

/** Фраза для распознавания на сервере. Зеркалит server `SttRequest`. */
@Serializable
data class SttRequestDto(
    @SerialName("audio") val audio: String,
    @SerialName("languageHint") val languageHint: String? = null,
    @SerialName("requestId") val requestId: String,
    /** Подсказка словаря для Whisper; старый сервер поле игнорирует. */
    @SerialName("prompt") val prompt: String? = null
)

/** Распознанная фраза: текст и код языка (ru, tk, en…). */
@Serializable
data class SttResultDto(
    @SerialName("text") val text: String = "",
    @SerialName("language") val language: String? = null
)

/** Веб-поиск на сервере. Зеркалит server `SearchRequest`. */
@Serializable
data class SearchRequestDto(
    @SerialName("query") val query: String,
    @SerialName("lang") val lang: String? = null,
    @SerialName("requestId") val requestId: String
)

@Serializable
data class SearchResultItemDto(
    @SerialName("title") val title: String = "",
    @SerialName("url") val url: String = "",
    @SerialName("snippet") val snippet: String = ""
)

@Serializable
data class SearchResponseDto(
    @SerialName("results") val results: List<SearchResultItemDto> = emptyList(),
    @SerialName("answer") val answer: String? = null
)

@Serializable
data class OmnixApiErrorDto(
    @SerialName("code") val code: String = "INTERNAL_ERROR",
    @SerialName("message") val message: String = "",
    @SerialName("requestId") val requestId: String = "",
    /** Секунды до повтора при перегрузке (SERVER_BUSY и др.); null — сервер не подсказал. */
    @SerialName("retry_after") val retryAfter: Int? = null
)

@Serializable
data class OmnixApiErrorResponseDto(
    @SerialName("success") val success: Boolean = false,
    @SerialName("error") val error: OmnixApiErrorDto = OmnixApiErrorDto()
)

/** Ошибка OMNIX API с machine-readable кодом. */
class OmnixApiException(
    val code: String,
    val requestId: String,
    userMessage: String,
    /** QUOTA_EXCEEDED: какая корзина кончилась и когда обновится; иначе null. */
    val quota: QuotaExceeded? = null
) : Exception(userMessage)

@Singleton
class OmnixApiClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val securityManager: SecurityManager,
    private val json: Json,
    private val cloudMonitor: CloudProcessingMonitor,
    private val adminModels: AdminModelTesting = AdminModelTesting.OFF,
    /** Кто ответил (Pro/Flash), засчитанные ответы и отказы по лимиту — для чата и «Сегодня осталось». */
    private val tierLedger: AiTierLedger = AiTierLedger(),
    /** Тексты ошибок на языке приложения (в приложении — из ресурсов, в JVM-тестах — русские). */
    private val errorTexts: ApiErrorTexts = ApiErrorTexts.Russian
) : ServerWebSearch {
    companion object {
        private const val TAG = "OmnixApiClient"

        /**
         * Базовый URL OMNIX API. Тот же хост использует LicenseServerValidator.
         */
        val BASE_URL: String = AppConstants.OMNIX_API_BASE_URL
        const val EXECUTE_PATH = "/v1/ai/execute"
        const val STT_PATH = "/v1/stt/transcribe"
        const val SEARCH_PATH = "/v1/search"
        const val HEALTH_PATH = "/v1/health"

        /** Соединение, которым пользовались только что, ещё живо: открывать новое незачем. */
        private const val STILL_WARM_MS = 45_000L
        private const val WARM_UP_TIMEOUT_SECONDS = 10L

        /** Поисковик, пересказ отрывков и медленный VPN: за 9 с ответ не успевал (23.12). */
        private const val SEARCH_TIMEOUT_SECONDS = 16L
        private const val MAX_RESPONSE_BYTES = 1L * 1024 * 1024

        /**
         * CR-06: клиентский deadline.
         *
         * Единый контракт с сервером: серверный per-request deadline = 28 секунд
         * (SERVER_REQUEST_DEADLINE_MS в Main.kt). Клиентский callTimeout = 30
         * секунд — даёт 2 секунды запаса, чтобы сервер успел вернуть 504
         * PROVIDER_TIMEOUT с телом ошибки, а не выкинуть SocketTimeoutException
         * без внятного ответа.
         */
        const val CALL_TIMEOUT_SECONDS: Long = 30L

        /** Обычно ответ приходит за 1–4 с даже через VPN; дольше — вопрос, скорее всего, застрял по дороге. */
        private const val REPEAT_AFTER_MS = 5_000L

        /** Фото и файлы по медленной сети идут дольше самого ответа: чек на 40 КБ шёл через VPN 14–64 с (24.12). */
        const val UPLOAD_TIMEOUT_SECONDS: Long = 60L

        private const val SOURCE_VOICE = "VOICE"

        /** Проверка команды: у неё свой счётчик на сервере, в «Сегодня осталось» она не видна. */
        const val SOURCE_COMMAND = "COMMAND"

        /** «Забудь …»: какие слова накрывает просьба. Тоже служебный запрос, не ответ человеку. */
        const val SOURCE_MEMORY = "MEMORY"
        private val SERVICE_SOURCES = setOf(SOURCE_COMMAND, SOURCE_MEMORY)
        private const val HEADER_RETRY_AFTER = "Retry-After"
        private const val HEADER_QUOTA_SCOPE = "X-Quota-Scope"
    }

    private val mediaType = "application/json; charset=utf-8".toMediaType()
    private val apiHttpClient = okHttpClient.newBuilder()
        // Authenticated API calls must never rely on HTTP(S) redirects.
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /** Застрявший в VPN вопрос повторяется по новому соединению. */
    private val spareConnection = SpareConnection(apiHttpClient)

    @VisibleForTesting
    internal var repeatAfterMs = REPEAT_AFTER_MS

    /** Когда сервер последний раз ответил; 0 — ещё ни разу. */
    @Volatile
    private var answeredAtNanos = 0L
    private val warmingUp = AtomicBoolean(false)

    /**
     * Человек начал говорить или печатать: соединение с сервером открывается сейчас, а не вместе с
     * вопросом. Новое через VPN занимает 1,6–4,4 с, а сам ответ по открытому — 0,5–2,2 с (замер 26.12).
     * Текста человека в этом запросе нет; не вышло — вопрос откроет соединение сам, как раньше.
     */
    fun warmUp() {
        val idleMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - answeredAtNanos)
        if (answeredAtNanos != 0L && idleMs < STILL_WARM_MS || !warmingUp.compareAndSet(false, true)) return
        val call = spareConnection.live.newCall(Request.Builder().url("$BASE_URL$HEALTH_PATH").get().build())
        call.timeout().timeout(WARM_UP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                warmingUp.set(false)
                Log.d(TAG, "warm-up failed | type=${e.javaClass.simpleName}")
            }

            override fun onResponse(call: Call, response: Response) {
                // Недочитанный ответ закрыл бы соединение, а оно и нужно.
                runCatching { response.use { it.body?.readUtf8Bounded(MAX_RESPONSE_BYTES) } }
                    .onSuccess { answeredAtNanos = System.nanoTime() }
                warmingUp.set(false)
            }
        })
    }

    /** VPN принимает фото сразу, а передаёт минуту: всё это время от сервера тишина, и она не должна обрывать запрос. */
    private val uploadHttpClient = (CALL_TIMEOUT_SECONDS + UPLOAD_TIMEOUT_SECONDS).let { seconds ->
        apiHttpClient.newBuilder()
            .callTimeout(seconds, TimeUnit.SECONDS)
            .readTimeout(seconds, TimeUnit.SECONDS)
            .writeTimeout(seconds, TimeUnit.SECONDS)
            .build()
    }

    /**
     * @param source        VOICE или CHAT.
     * @param privacyLevel  NORMAL / PRIVATE / SENSITIVE — сервер применит политику.
     * @param history       CR-03: последние сообщения диалога (user/assistant).
     *                      Пустой список = поведение до CR-03.
     */
    suspend fun execute(
        text: String,
        source: String,
        privacyLevel: String,
        requiresWeb: Boolean,
        systemContext: String? = null,
        // Защита приватности снята (2026-12-07): сервер всегда получает true, параметр оставлен
        // для совместимости вызовов.
        @Suppress("UnusedParameter") cloudExplicitlyAllowed: Boolean = false,
        history: List<MessageDto> = emptyList(),
        /**
         * OBSERVABILITY: сквозной request id агента (`omx_…`). Генерируется на
         * клиенте ОДИН РАЗ на пользовательский запрос; сервер пишет его в
         * ai_usage_records и возвращает эхом. Legacy-вызовы без id получают
         * свежий omx-id здесь.
         */
        requestId: String = RequestIds.newId(),
        /** Pro — пожелание: сервер может ответить Flash. */
        tier: AiTier = AiTier.FLASH,
        /** Фото к сообщению: сервер отдаст их модели с vision (Gemini/Claude). */
        images: List<OmniAiImageDto> = emptyList(),
        /** Тексты приложенных файлов: у сервера для них отдельный лимит. */
        attachments: List<OmniAiAttachmentDto> = emptyList(),
        /** PDF целиком (Gemini/Claude читают сами, остальным — текст). */
        documents: List<OmniAiDocumentDto> = emptyList()
    ): Resource<String> = withContext(Dispatchers.IO) {
        val token = securityManager.getAccessToken()
        if (!AccessTokenPolicy.isValid(token)) {
            return@withContext Resource.Error(
                IllegalStateException("INVALID_ACCESS_TOKEN"),
                "Токен доступа OMNIX отсутствует или имеет неверный формат."
            )
        }

        // OBSERVABILITY: раньше здесь рождался случайный UUID, не связанный
        // с агентным запросом (разрыв корреляции Voice→Server). Теперь id
        // приходит снаружи; свой генерируем только для legacy-вызовов.
        val effectiveRequestId = requestId.ifBlank { RequestIds.newId() }

        Log.i(TAG, "api request | requestId=$effectiveRequestId | source=$source")

        val payload = json.encodeToString(
            OmniAiRequestDto.serializer(),
            OmniAiRequestDto(
                text = text,
                source = source,
                privacyLevel = privacyLevel,
                requiresWeb = requiresWeb,
                // Защита приватности снята (владелец 2026-12-07): сервер не должен
                // переклассифицировать и блокировать — согласие всегда есть.
                cloudExplicitlyAllowed = true,
                requestId = effectiveRequestId,
                systemContext = systemContext?.takeIf { it.isNotBlank() },
                // CR-03: отсылаем только непустые сообщения. Роли подгоняем под
                // OpenAI-каноничный вид (user/assistant/system).
                history = history.filter { it.content.isNotBlank() },
                adminProvider = (adminModels.pin() as? AdminModelPin.Cloud)?.provider?.takeIf { source !in SERVICE_SOURCES },
                tier = tier.wireValue,
                images = images,
                attachments = attachments,
                documents = documents
            )
        )
        val callContext = CallContext(
            requestId = effectiveRequestId,
            requestedPro = tier == AiTier.PRO,
            voice = source.equals(SOURCE_VOICE, ignoreCase = true),
            service = source in SERVICE_SOURCES
        )

        val hasFiles = images.isNotEmpty() || attachments.isNotEmpty() || documents.isNotEmpty()
        val waitSeconds = CALL_TIMEOUT_SECONDS + if (hasFiles) UPLOAD_TIMEOUT_SECONDS else 0L
        // Поиск в интернете, Pro и файлы и без потерь думают дольше: повтор удвоил бы их расход зря.
        // «Авто» повторять можно: сервер, который сам выбирает умную модель, на повтор второй раз не тратится.
        val mayRepeat = !hasFiles && !requiresWeb && tier != AiTier.PRO && !callContext.service

        val request = Request.Builder()
            .url("$BASE_URL$EXECUTE_PATH")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            // CR-06: сообщаем серверу wall-clock deadline (epoch ms) до
            // которого мы готовы ждать ответ. Сервер использует
            // min(28s server budget, X-Request-Deadline) и делает early-out,
            // если попытка провайдера не укладывается.
            .header(
                "X-Request-Deadline",
                (System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(waitSeconds)).toString()
            )
            .post(payload.toRequestBody(mediaType))
            .build()

        // CR-05: вместо блокирующего execute() используем асинхронный enqueue
        // с suspendCancellableCoroutine, чтобы отмена корутины реально
        // отменяла OkHttp Call (invokeOnCancellation → call.cancel()),
        // а не просто бросала ждать IO-поток в никуда.
        return@withContext try {
            // Бейдж CLOUD на ядре: запрос считается «облачным» от отправки до
            // разбора ответа (parseHttpResponse выполняется в onResponse, то
            // есть ещё внутри корутины). finally освобождает счётчик на любом
            // выходе, включая отмену корутины (invokeOnCancellation →
            // call.cancel() → CancellationException проходит через finally).
            cloudMonitor.requestStarted()
            try {
                if (mayRepeat) {
                    val startedAt = System.nanoTime()
                    spareConnection.ask(repeatAfterMs, ::isFinal) { client ->
                        // Срок у вопроса один: повтор получает то, что от него осталось.
                        val spentMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
                        send(client.newCall(request), callContext, TimeUnit.SECONDS.toMillis(CALL_TIMEOUT_SECONDS) - spentMs)
                    }
                } else {
                    send((if (hasFiles) uploadHttpClient else apiHttpClient).newCall(request), callContext)
                }
            } finally {
                cloudMonitor.requestFinished()
            }
        } catch (e: ResponseBodyTooLargeException) {
            Log.w(TAG, "oversized response | requestId=$effectiveRequestId")
            Resource.Error(e, errorTexts.local(ApiErrorTexts.Local.RESPONSE_TOO_LARGE))
        } catch (e: Exception) {
            Log.e(TAG, "unexpected failure | requestId=$effectiveRequestId | type=${e.javaClass.simpleName}")
            Resource.Error(e, errorTexts.local(ApiErrorTexts.Local.REQUEST_FAILED))
        }
    }

    /** Обрыв связи и перегрузка — не ответ: второе соединение ещё может его принести. */
    private fun isFinal(result: Resource<String>): Boolean {
        val problem = (result as? Resource.Error)?.exception ?: return true
        return problem !is IOException && (problem as? OmnixApiException)?.code !in ServerBusy.CODES
    }

    /** Отправляет готовый запрос; отмена корутины отменяет и его. */
    private suspend fun send(call: Call, context: CallContext, timeoutMs: Long? = null): Resource<String> =
        suspendCancellableCoroutine { cont ->
            timeoutMs?.let { call.timeout().timeout(it, TimeUnit.MILLISECONDS) }
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isActive) return
                    Log.w(TAG, "api failure | requestId=${context.requestId} | type=${e.javaClass.simpleName}")
                    cont.resume(exceptionToResource(e, context.requestId))
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!cont.isActive) {
                        response.close()
                        return
                    }
                    try {
                        response.use { resp ->
                            val body = resp.body?.readUtf8Bounded(MAX_RESPONSE_BYTES).orEmpty()
                            answeredAtNanos = System.nanoTime()
                            Log.i(TAG, "api response | requestId=${context.requestId} | http=${resp.code}")
                            cont.resume(parseHttpResponse(resp, body, context))
                        }
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resumeWithException(t) else throw t
                    }
                }
            })
        }

    /**
     * Распознавание одной фразы на сервере (Whisper): текст и язык. Нужно
     * переводчику «по наушнику на каждого»: Android-распознаватель не
     * определяет язык сам и не знает туркменского.
     *
     * @param wav WAV PCM 16 кГц моно, не длиннее 30 с.
     * @param languageHint код языка, если он известен заранее; null — Whisper определит.
     * @param prompt подсказка словаря (слово вызова, названия функций), без личных данных.
     */
    suspend fun transcribe(
        wav: ByteArray,
        languageHint: String? = null,
        prompt: String? = null
    ): Resource<SttResultDto> = withContext(Dispatchers.IO) {
        val token = securityManager.getAccessToken()
        if (!AccessTokenPolicy.isValid(token)) {
            return@withContext Resource.Error(
                IllegalStateException("INVALID_ACCESS_TOKEN"),
                "Токен доступа OMNIX отсутствует или имеет неверный формат."
            )
        }
        val requestId = RequestIds.newId()
        val payload = json.encodeToString(
            SttRequestDto.serializer(),
            SttRequestDto(
                audio = android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP),
                languageHint = languageHint,
                requestId = requestId,
                prompt = prompt
            )
        )
        val request = Request.Builder()
            .url("$BASE_URL$STT_PATH")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(mediaType))
            .build()

        try {
            cloudMonitor.requestStarted()
            try {
                suspendCancellableCoroutine<Resource<SttResultDto>> { cont ->
                    val call = apiHttpClient.newCall(request)
                    cont.invokeOnCancellation { call.cancel() }
                    call.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            if (!cont.isActive) return
                            cont.resume(Resource.Error(e, errorTexts.network(e)))
                        }

                        override fun onResponse(call: Call, response: Response) {
                            if (!cont.isActive) {
                                response.close()
                                return
                            }
                            try {
                                response.use { resp ->
                                    val body = resp.body?.readUtf8Bounded(MAX_RESPONSE_BYTES).orEmpty()
                                    Log.i(TAG, "stt response | requestId=$requestId | http=${resp.code}")
                                    cont.resume(
                                        if (resp.isSuccessful) {
                                            Resource.Success(json.decodeFromString(SttResultDto.serializer(), body))
                                        } else {
                                            val code = runCatching {
                                                json.decodeFromString(OmnixApiErrorResponseDto.serializer(), body).error.code
                                            }.getOrElse { "HTTP_${resp.code}" }
                                            Resource.Error(OmnixApiException(code, requestId, code), errorTexts.forCode(code))
                                        }
                                    )
                                }
                            } catch (t: Throwable) {
                                if (cont.isActive) cont.resumeWithException(t) else throw t
                            }
                        }
                    })
                }
            } finally {
                cloudMonitor.requestFinished()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "stt failure | requestId=$requestId | type=${e.javaClass.simpleName}")
            Resource.Error(e, errorTexts.local(ApiErrorTexts.Local.STT_FAILED))
        }
    }

    /**
     * Веб-поиск на сервере (/v1/search): телефон в Туркменистане часто не достаёт
     * до DuckDuckGo и Википедии. Любой сбой (нет активации, сеть, SEARCH_UNAVAILABLE,
     * лимит) возвращается как [ServerSearchOutcome.Unavailable]: вызывающий
     * инструмент идёт запасным путём. Текст запроса в лог не пишется.
     */
    override suspend fun search(query: String, lang: String): ServerSearchOutcome = withContext(Dispatchers.IO) {
        val token = securityManager.getAccessToken()
        if (!AccessTokenPolicy.isValid(token)) return@withContext ServerSearchOutcome.Unavailable("NO_TOKEN")
        val requestId = RequestIds.newId()
        val payload = json.encodeToString(
            SearchRequestDto.serializer(),
            SearchRequestDto(query = query, lang = lang.takeIf { it.isNotBlank() }, requestId = requestId)
        )
        val request = Request.Builder()
            .url("$BASE_URL$SEARCH_PATH")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(mediaType))
            .build()
        val client = apiHttpClient.newBuilder().callTimeout(SEARCH_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
        try {
            suspendCancellableCoroutine<ServerSearchOutcome> { cont ->
                val call = client.newCall(request)
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        val reason = if (e is InterruptedIOException) ServerSearchOutcome.SLOW else "NETWORK"
                        if (cont.isActive) cont.resume(ServerSearchOutcome.Unavailable(reason))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val outcome = try {
                            response.use { resp ->
                                val body = resp.body?.readUtf8Bounded(MAX_RESPONSE_BYTES).orEmpty()
                                Log.i(TAG, "search response | requestId=$requestId | http=${resp.code}")
                                if (resp.isSuccessful) parseSearch(body) else ServerSearchOutcome.Unavailable("HTTP_${resp.code}")
                            }
                        } catch (_: Exception) {
                            ServerSearchOutcome.Unavailable("BAD_RESPONSE")
                        }
                        if (cont.isActive) cont.resume(outcome)
                    }
                })
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            ServerSearchOutcome.Unavailable("ERROR")
        }
    }

    /** Ответ сервера как есть; что он значит, решает тот, кто спрашивал. */
    class ServerReply(val code: Int, val body: String)

    /**
     * Короткий запрос к серверу под токеном этого телефона. null — нет активации или связи.
     * Содержимое в журнал не пишется: в нём слова человека.
     */
    suspend fun post(path: String, payload: String, timeoutSeconds: Long): ServerReply? = withContext(Dispatchers.IO) {
        val token = securityManager.getAccessToken()
        if (!AccessTokenPolicy.isValid(token)) return@withContext null
        val request = Request.Builder()
            .url("$BASE_URL$path")
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody(mediaType))
            .build()
        val call = apiHttpClient.newCall(request)
        call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    Log.i(TAG, "$path failed | type=${e.javaClass.simpleName}")
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val reply = try {
                        response.use { ServerReply(it.code, it.body?.readUtf8Bounded(MAX_RESPONSE_BYTES).orEmpty()) }
                    } catch (_: IOException) {
                        null
                    }
                    Log.i(TAG, "$path answered | http=${response.code}")
                    if (cont.isActive) cont.resume(reply)
                }
            })
        }
    }

    private fun parseSearch(body: String): ServerSearchOutcome {
        val parsed = json.decodeFromString(SearchResponseDto.serializer(), body)
        val results = parsed.results.filter { it.url.isNotBlank() }
            .map { ServerSearchResult(it.title, it.url, it.snippet) }
        val answer = parsed.answer?.takeIf { it.isNotBlank() }
        return if (results.isEmpty() && answer == null) {
            ServerSearchOutcome.Unavailable("EMPTY")
        } else {
            ServerSearchOutcome.Found(answer, results)
        }
    }

    /** CR-05: разбор ответа вынесен из enqueue-callback для читаемости. */
    private fun parseHttpResponse(response: Response, body: String, call: CallContext): Resource<String> {
        val requestId = call.requestId
        if (response.isSuccessful) {
            val parsed = json.decodeFromString(OmniAiResponseDto.serializer(), body)
            if (parsed.success && parsed.text.isNotBlank()) {
                Log.d(TAG, "ai request ok | requestId=${parsed.requestId}")
                if (call.service) return Resource.Success(parsed.text)
                adminModels.onCloudAnswer(parsed.provider, parsed.model)
                tierLedger.onAnswered(
                    requestId = requestId,
                    requestedPro = call.requestedPro,
                    servedPro = AiTier.fromWire(parsed.tier) == AiTier.PRO,
                    voice = call.voice,
                    left = parsed.aiLeft
                )
                return Resource.Success(parsed.text)
            }
            return Resource.Error(
                OmnixApiException("EMPTY_RESPONSE", requestId, "Пустой ответ сервера"),
                errorTexts.local(ApiErrorTexts.Local.EMPTY_RESPONSE)
            )
        }
        val error = runCatching {
            json.decodeFromString(OmnixApiErrorResponseDto.serializer(), body).error
        }.getOrElse {
            OmnixApiErrorDto(code = "HTTP_${response.code}", requestId = requestId)
        }
        Log.w(TAG, "ai request failed | code=${error.code} | requestId=${error.requestId}")
        val quota = QuotaExceeded.parse(
            code = error.code,
            scopeHeader = response.header(HEADER_QUOTA_SCOPE),
            retryAfterHeader = response.header(HEADER_RETRY_AFTER),
            requestedPro = call.requestedPro,
            voice = call.voice,
            nowMs = System.currentTimeMillis()
        )
        // Кончились проверки команд — голос и чат по-прежнему открыты.
        if (!call.service) {
            quota?.let { tierLedger.onQuotaExceeded(requestId, it) }
            ServerBusy.parse(error.code, response.header(HEADER_RETRY_AFTER), error.retryAfter)
                ?.let { tierLedger.onServerBusy(requestId, it) }
        }
        return Resource.Error(
            OmnixApiException(error.code, error.requestId, error.message, quota),
            errorTexts.forCode(error.code)
        )
    }

    /** Что нужно разбору ответа о самом запросе: id, просили ли Pro, голос ли это. */
    private data class CallContext(
        val requestId: String,
        val requestedPro: Boolean,
        val voice: Boolean,
        val service: Boolean
    )

    /** CR-05: маппинг сетевых исключений на Resource.Error (вызывается из onFailure). */
    private fun exceptionToResource(e: IOException, requestId: String): Resource<String> {
        // Cancellation от OkHttp после call.cancel() прилетает как IOException
        // с message "Canceled" — это ожидаемое состояние, маппим в ошибку
        // отмены; вызывающий код корректно обрабатывает её как завершение.
        if (e.message?.contains("Canceled", ignoreCase = true) == true) {
            Log.d(TAG, "call cancelled | requestId=$requestId")
            return Resource.Error(e, errorTexts.local(ApiErrorTexts.Local.CANCELLED))
        }
        // Безликое «Ошибка сети» не даёт пользователю понять, что именно
        // сломалось (нет интернета? DNS оператора? SSL?) — называем причину.
        val reason = NetworkErrorMessages.reasonFor(e)
        Log.w(TAG, "network error | requestId=$requestId | type=${e.javaClass.simpleName} | reason=$reason", e)
        return Resource.Error(e, errorTexts.network(e))
    }
}
