package com.omnix.assistant.agent.station

import androidx.annotation.VisibleForTesting
import com.omnix.assistant.core.constants.AppConstants
import com.omnix.assistant.core.network.readUtf8Bounded
import com.omnix.assistant.core.network.road.toOmnixServer
import com.omnix.assistant.core.security.AccessTokenPolicy
import com.omnix.assistant.core.security.SecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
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

/** Колонка, подключённая к OMNIX. [connectedAt] — ISO-время сервера. */
@Serializable
data class ConnectedStation(
    @SerialName("id") val id: String,
    @SerialName("name") val name: String,
    @SerialName("connected_at") val connectedAt: String = ""
)

/** Одноразовый код: колонка сама обменяет его на свой ключ. */
@Serializable
data class StationInvite(@SerialName("id") val id: String, @SerialName("code") val code: String) {
    /** Без кода: для логов. */
    override fun toString(): String = "StationInvite($id)"
}

enum class StationProblem { NO_CONNECTION, NOT_ACTIVATED, NO_PLAN, TOO_MANY, SERVER }

sealed interface StationAnswer<out T> {
    data class Ok<T>(val value: T) : StationAnswer<T>
    data class Refused(val problem: StationProblem) : StationAnswer<Nothing>
}

/** Колонки человека на сервере OMNIX. */
interface StationApi {
    suspend fun invite(name: String): StationAnswer<StationInvite>
    suspend fun list(): StationAnswer<List<ConnectedStation>>

    /** Ключ колонки перестаёт действовать; ответ — что осталось. */
    suspend fun remove(id: String): StationAnswer<List<ConnectedStation>>
}

@Serializable
private data class NameBody(@SerialName("name") val name: String)

@Serializable
private data class IdBody(@SerialName("id") val id: String)

@Serializable
private data class ListBody(@SerialName("stations") val stations: List<ConnectedStation>)

@Singleton
class HttpStationApi @Inject constructor(private val securityManager: SecurityManager) : StationApi {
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

    override suspend fun invite(name: String): StationAnswer<StationInvite> =
        post("/v1/station/code", json.encodeToString(NameBody.serializer(), NameBody(name)), StationInvite.serializer()) { it }

    override suspend fun list(): StationAnswer<List<ConnectedStation>> =
        post("/v1/station/list", "{}", ListBody.serializer()) { it.stations }

    override suspend fun remove(id: String): StationAnswer<List<ConnectedStation>> =
        post("/v1/station/remove", json.encodeToString(IdBody.serializer(), IdBody(id)), ListBody.serializer()) { it.stations }

    private suspend fun <B, T> post(path: String, body: String, serializer: KSerializer<B>, take: (B) -> T): StationAnswer<T> =
        withContext(Dispatchers.IO) {
            val token = securityManager.getAccessToken().trim()
            if (!AccessTokenPolicy.isValid(token)) return@withContext StationAnswer.Refused(StationProblem.NOT_ACTIVATED)
            val request = Request.Builder()
                .url("$baseUrl$path")
                .header("Authorization", "Bearer $token")
                .post(body.toRequestBody(MEDIA_TYPE))
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use StationAnswer.Refused(problem(response.code))
                    val raw = response.body?.readUtf8Bounded(MAX_RESPONSE_BYTES).orEmpty()
                    StationAnswer.Ok(take(json.decodeFromString(serializer, raw)))
                }
            } catch (_: IOException) {
                StationAnswer.Refused(StationProblem.NO_CONNECTION)
            } catch (_: IllegalArgumentException) {
                StationAnswer.Refused(StationProblem.SERVER)
            }
        }

    private fun problem(status: Int): StationProblem = when (status) {
        401, 403 -> StationProblem.NOT_ACTIVATED
        402 -> StationProblem.NO_PLAN
        409 -> StationProblem.TOO_MANY
        else -> StationProblem.SERVER
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 64L * 1024
        val MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
