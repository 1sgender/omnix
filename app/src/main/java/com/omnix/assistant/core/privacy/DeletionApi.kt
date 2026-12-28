package com.omnix.assistant.core.privacy

import androidx.annotation.VisibleForTesting
import com.omnix.assistant.core.constants.AppConstants
import com.omnix.assistant.core.network.readUtf8Bounded
import com.omnix.assistant.core.network.road.toOmnixServer
import com.omnix.assistant.core.security.AccessTokenPolicy
import com.omnix.assistant.core.security.SecurityManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Что человек просит удалить на своём телефоне. Имена — часть протокола с сервером. */
enum class DeletionKind { MEMORY, CHAT_HISTORY }

/** Запрос на сервере: номер, вид и решение. Содержимого в нём нет. */
@Serializable
data class DeletionTicket(
    @SerialName("id") val id: String,
    @SerialName("kind") val kind: String,
    @SerialName("status") val status: String
) {
    companion object {
        const val PENDING = "PENDING"
        const val APPROVED = "APPROVED"
        const val REJECTED = "REJECTED"
        const val DONE = "DONE"
    }
}

/** null — сервер не ответил или отказал: ничего не удаляем и спросим позже. */
interface DeletionApi {
    suspend fun create(kind: DeletionKind): DeletionTicket?
    suspend fun sync(ids: Set<String>, done: Set<String>, canceled: Set<String>): List<DeletionTicket>?
}

@Serializable
private data class CreateBody(@SerialName("kind") val kind: String)

@Serializable
private data class SyncBody(
    @SerialName("ids") val ids: List<String>,
    @SerialName("done") val done: List<String>,
    @SerialName("canceled") val canceled: List<String>
)

@Serializable
private data class TicketsBody(@SerialName("requests") val requests: List<DeletionTicket>)

@Singleton
class HttpDeletionApi @Inject constructor(
    private val securityManager: SecurityManager
) : DeletionApi {
    private var baseUrl: String = AppConstants.OMNIX_LICENSE_BASE_URL

    @VisibleForTesting
    constructor(securityManager: SecurityManager, baseUrl: String) : this(securityManager) {
        this.baseUrl = baseUrl
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val client = OkHttpClient.Builder()
        .toOmnixServer()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override suspend fun create(kind: DeletionKind): DeletionTicket? =
        post("/v1/privacy/deletion", json.encodeToString(CreateBody.serializer(), CreateBody(kind.name)))
            ?.singleOrNull { it.kind == kind.name }

    override suspend fun sync(ids: Set<String>, done: Set<String>, canceled: Set<String>): List<DeletionTicket>? =
        post(
            "/v1/privacy/deletion/sync",
            json.encodeToString(SyncBody.serializer(), SyncBody(ids.toList(), done.toList(), canceled.toList()))
        )

    private suspend fun post(path: String, body: String): List<DeletionTicket>? = withContext(Dispatchers.IO) {
        val token = securityManager.getAccessToken().trim()
        if (!AccessTokenPolicy.isValid(token)) return@withContext null
        val request = Request.Builder()
            .url("$baseUrl$path")
            .header("Authorization", "Bearer $token")
            .post(body.toRequestBody(MEDIA_TYPE))
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val raw = response.body?.readUtf8Bounded(MAX_RESPONSE_BYTES).orEmpty()
                json.decodeFromString(TicketsBody.serializer(), raw).requests
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            // Непонятный ответ — не разрешение.
            null
        }
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 64L * 1024
        val MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
