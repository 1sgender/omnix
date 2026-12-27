package com.omnix.server.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Протокол api.music.yandex.net. Публичного описания у него нет, поэтому непонятный ответ — это
 * «ничего не нашлось» или «ссылки нет», а не сбой сервера.
 *
 * Здесь только подпись и разбор; сеть — в [YandexMusicCatalog].
 */
internal object YandexMusicProtocol {
    const val BASE_URL = "https://api.music.yandex.net"
    const val USER_AGENT = "Yandex-Music-API"
    const val CLIENT_HEADER = "X-Yandex-Music-Client"
    const val CLIENT_VALUE = "YandexMusicDesktopAppWindows/5.95.0"

    /** Открытая константа настольного приложения Яндекса, одинаковая у всех, — не наш ключ. */
    private const val SIGN_KEY = "kzqU4XhfCaY6B6JTHODeq5"

    /** Обычное качество без шифрования: такую ссылку играет любой плеер. */
    const val QUALITY = "nq"
    const val TRANSPORT = "raw"
    val CODECS: List<String> = listOf("mp3", "aac")

    private const val COVER_SIZE = "600x600"
    private const val THUMB_SIZE = "100x100"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Подпись get-file-info: HMAC-SHA256 от «время + id + качество + кодеки подряд + доставка», base64 без «=». */
    fun sign(timestampSec: Long, trackId: String): String {
        val message = "$timestampSec$trackId$QUALITY${CODECS.joinToString("")}$TRANSPORT"
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(SIGN_KEY.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return Base64.getEncoder().encodeToString(mac.doFinal(message.toByteArray(Charsets.UTF_8))).trimEnd('=')
    }

    /** Ответ /search?type=track; null — это не ответ каталога (заглушка, обрыв). */
    fun parseSearch(body: String, limit: Int): List<CatalogTrack>? {
        val result = parseObject(body)?.obj("result") ?: return null
        return result.obj("tracks")?.arr("results").orEmpty()
            .mapNotNull { (it as? JsonObject)?.toTrack() }
            .distinctBy { it.id }
            .take(limit)
    }

    /** Каталог сам помечает отрывок вместо песни. */
    fun isPreview(body: String): Boolean =
        parseObject(body)?.obj("result")?.obj("downloadInfo")?.flag("preview") == true

    /** Ответ /get-file-info; null — играть нечем: ссылки нет или звук зашифрован. */
    fun parseLink(body: String): TrackLink? {
        val info = parseObject(body)?.obj("result")?.obj("downloadInfo") ?: return null
        val url = info.str("url")?.takeIf { it.startsWith("https://") } ?: return null
        val transport = info.str("transport")
        if (transport != null && transport != TRANSPORT) return null
        if (!info.str("key").isNullOrBlank()) return null
        return TrackLink(url, soundMs(info.number("size"), info.number("bitrate")))
    }

    /** Байты и килобиты в секунду → миллисекунды звука. */
    private fun soundMs(sizeBytes: Long?, bitrateKbps: Long?): Long? =
        if (sizeBytes == null || bitrateKbps == null || sizeBytes <= 0 || bitrateKbps <= 0) null
        else sizeBytes * 8 / bitrateKbps

    fun isTrackId(id: String): Boolean = id.length in 1..MAX_ID_CHARS && id.all { it in '0'..'9' }

    private fun parseObject(body: String): JsonObject? =
        runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()

    private fun JsonObject.toTrack(): CatalogTrack? {
        if (flag("available") == false) return null
        // Загруженные людьми файлы приходят с буквенным id: ссылку на них этим способом не взять.
        val id = str("id")?.takeIf(::isTrackId) ?: return null
        val title = str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val version = str("version")?.trim()?.takeIf { it.isNotEmpty() }
        val cover = str("coverUri")?.takeIf { it.endsWith(COVER_TEMPLATE) }?.removeSuffix(COVER_TEMPLATE)
        return CatalogTrack(
            id = id,
            title = if (version != null) "$title ($version)" else title,
            artists = arr("artists").orEmpty().mapNotNull { (it as? JsonObject)?.str("name") },
            durationMs = number("durationMs")?.takeIf { it > 0 },
            coverUrl = cover?.let { "https://$it$COVER_SIZE" },
            thumbUrl = cover?.let { "https://$it$THUMB_SIZE" }
        )
    }

    private fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject
    private fun JsonObject.arr(name: String): JsonArray? = this[name] as? JsonArray
    private fun JsonObject.str(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.number(name: String): Long? = (this[name] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.flag(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

    /** Вместо размера в адресе обложки стоит заготовка: «…/get-music-content/1/2/%%». */
    private const val COVER_TEMPLATE = "%%"
    private const val MAX_ID_CHARS = 20
}
