package com.omnix.assistant.agent.memory.copy

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Копия памяти с другого телефона человека или от прежней установки OMNIX. */
class PhoneMemory(val name: String, val read: suspend () -> ByteArray)

/**
 * Скрытая папка OMNIX в Google-аккаунте человека: один ключ на аккаунт и по копии от каждого
 * телефона. Файлы раздельные, чтобы два телефона с одним аккаунтом не затирали память друг друга.
 */
interface AccountFolder : CopyPlace {
    /** null — с этим аккаунтом OMNIX ещё не входил. @throws IOException Google недоступен */
    suspend fun key(): String?

    /** @throws IOException Google недоступен */
    suspend fun putKey(key: String)

    /** Все копии, кроме копии этого телефона. @throws IOException Google недоступен */
    suspend fun others(): List<PhoneMemory>

    /** false — копии этого телефона в папке нет: её стёрли с другого телефона или в настройках Google. */
    suspend fun kept(): Boolean
}

/** Папка приложения на Google Диске (`appDataFolder`): в самом Диске её не видно, другим приложениям она закрыта. */
class GoogleFolder(
    private val account: String,
    private val phoneId: String,
    private val access: GoogleAccess,
    private val http: OkHttpClient = client,
    private val google: HttpUrl = "https://www.googleapis.com/".toHttpUrl()
) : AccountFolder {

    private val own = "$COPY$phoneId"

    override suspend fun key(): String? = talking { token ->
        // Если два телефона вошли одновременно, ключом остаётся первый.
        list(token).firstOrNull { it.name == KEY }?.let { read(token, it.id).decodeToString().trim() }?.ifEmpty { null }
    }

    override suspend fun putKey(key: String) = talking { token -> upload(token, KEY, null, key.toRequestBody(BINARY)) }

    override suspend fun others(): List<PhoneMemory> = talking { token ->
        list(token).filter { it.name.startsWith(COPY) && it.name != own }
            .map { file -> PhoneMemory(file.name) { talking { read(it, file.id) } } }
    }

    // Не узнали — считаем, что на месте: без связи всё равно не сохранить.
    override suspend fun kept(): Boolean = try {
        talking { token -> list(token).any { it.name == own } }
    } catch (e: IOException) {
        Log.w("OmnixCopy", "google check: ${e.message}")
        true
    }

    override suspend fun put(file: File): Boolean = worked("save") {
        talking { token -> upload(token, own, list(token).firstOrNull { it.name == own }?.id, file.asRequestBody(BINARY)) }
    }

    override suspend fun erase(): Boolean = worked("erase") {
        talking { token -> list(token).filter { it.name.startsWith(COPY) }.forEach { delete(token, it.id) } }
    }

    private suspend fun <T> talking(action: (token: String) -> T): T = withContext(Dispatchers.IO) {
        val answer = access.ask(account)
        val token = (answer as? GoogleAccess.Answer.Token)?.value ?: throw IOException("no access: ${answer.javaClass.simpleName}")
        action(token)
    }

    private suspend fun worked(step: String, action: suspend () -> Unit): Boolean = try {
        action()
        true
    } catch (e: IOException) {
        Log.w("OmnixCopy", "google $step: ${e.message}")
        false
    }

    private fun list(token: String): List<DriveFile> {
        val all = ArrayList<DriveFile>()
        var page: String? = null
        do {
            val url = google.newBuilder().addPathSegments(FILES)
                .addQueryParameter("spaces", SPACE)
                .addQueryParameter("orderBy", "createdTime")
                .addQueryParameter("fields", "nextPageToken,files(id,name)")
                .addQueryParameter("pageSize", "100")
                .apply { page?.let { addQueryParameter("pageToken", it) } }
                .build()
            val found = send(request(token, url).build()) { answer ->
                try {
                    json.decodeFromString<DriveFiles>(answer.body?.string().orEmpty())
                } catch (e: SerializationException) {
                    throw IOException("not a list", e)
                }
            }
            all += found.files
            page = found.nextPageToken
        } while (page != null)
        return all
    }

    private fun read(token: String, id: String): ByteArray {
        val url = google.newBuilder().addPathSegments(FILES).addPathSegment(id).addQueryParameter("alt", "media").build()
        return send(request(token, url).build()) { it.body?.bytes() ?: throw IOException("empty") }
    }

    /** Передача в два шага: Google сначала выдаёт адрес, потом принимает файл любого размера. */
    private fun upload(token: String, name: String, id: String?, body: RequestBody) {
        val url = google.newBuilder().addPathSegments("upload/$FILES")
            .apply { id?.let(::addPathSegment) }
            .addQueryParameter("uploadType", "resumable")
            .build()
        val about = json.encodeToString(if (id == null) NewFile(name, listOf(SPACE)) else NewFile(name)).toRequestBody(JSON)
        val open = request(token, url).run { if (id == null) post(about) else patch(about) }.build()
        val place = send(open) { it.header("Location") } ?: throw IOException("no upload address")
        send(request(token, place.toHttpUrl()).put(body).build()) {}
    }

    private fun delete(token: String, id: String) {
        val url = google.newBuilder().addPathSegments(FILES).addPathSegment(id).build()
        send(request(token, url).delete().build()) {}
    }

    private fun request(token: String, url: HttpUrl): Request.Builder {
        // Ключ доступа уходит только туда, куда OMNIX обратился сам.
        if (url.host != google.host) throw IOException("foreign address")
        return Request.Builder().url(url).header("Authorization", "Bearer $token")
    }

    private fun <T> send(request: Request, answer: (Response) -> T): T = http.newCall(request).execute().use {
        if (!it.isSuccessful) throw IOException("${request.method} ${it.code}")
        answer(it)
    }

    @Serializable
    private data class DriveFile(val id: String, val name: String)

    @Serializable
    private data class DriveFiles(val files: List<DriveFile> = emptyList(), val nextPageToken: String? = null)

    @Serializable
    private data class NewFile(val name: String, val parents: List<String>? = null)

    private companion object {
        const val SPACE = "appDataFolder"
        const val FILES = "drive/v3/files"
        const val KEY = "memory-key"
        const val COPY = "memory-of-"
        const val CONNECT_SECONDS = 15L
        const val TRANSFER_SECONDS = 60L
        val JSON = "application/json; charset=utf-8".toMediaType()
        val BINARY = "application/octet-stream".toMediaType()
        val json = Json { ignoreUnknownKeys = true }
        val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(CONNECT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(TRANSFER_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(TRANSFER_SECONDS, TimeUnit.SECONDS)
                .followRedirects(false)
                .build()
        }
    }
}
