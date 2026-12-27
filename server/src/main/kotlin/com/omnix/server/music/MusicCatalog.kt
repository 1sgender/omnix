package com.omnix.server.music

/** Песня каталога. Ссылки на звук здесь нет: она живёт минуты и берётся отдельно ([MusicCatalog.link]). */
data class CatalogTrack(
    val id: String,
    val title: String,
    val artists: List<String>,
    val durationMs: Long?,
    val coverUrl: String?,
    val thumbUrl: String?
)

/** Временная ссылка на файл; [soundMs] — длина звука по размеру файла, по ней виден отрывок вместо песни. */
data class TrackLink(val url: String, val soundMs: Long?)

/** Почему каталог не ответил. Текста ответа и ключа здесь нет: причину можно писать в журнал. */
enum class MusicFailureKind {
    /** Каталог закрыт для страны, где стоит сервер (451). */
    REGION_BLOCKED,

    /** Ключ сервиса больше не подходит. */
    KEY_REJECTED,

    /** Этой песни нет или она закрыта. */
    TRACK_UNAVAILABLE,

    /** Отдаётся только отрывок: у ключа нет подписки. */
    PREVIEW_ONLY,

    /** Нет связи, таймаут, непонятный ответ. */
    UNAVAILABLE
}

sealed interface MusicOutcome<out T> {
    data class Ok<T>(val value: T) : MusicOutcome<T>
    data class Failed(val kind: MusicFailureKind) : MusicOutcome<Nothing>
}

/** Каталог песен, с которым говорит сервер. Телефон получает готовый список и ссылку, но не ключ. */
interface MusicCatalog {
    /** Пустой список — ничего не нашлось. */
    suspend fun search(query: String): MusicOutcome<List<CatalogTrack>>

    suspend fun link(trackId: String): MusicOutcome<TrackLink>
}

/** Ключ каталога. Печатается звёздочками: настройки сервера целиком могут попасть в журнал. */
class MusicKey private constructor(private val value: String) {

    /** Значение заголовка Authorization — единственное место, где ключ виден. */
    fun authorizationHeader(): String = "OAuth $value"

    override fun toString(): String = "MusicKey(***)"

    companion object {
        /** null — ключа нет или в нём чужие символы: с ними запрос не собрать, а ошибка показала бы ключ. */
        fun parse(raw: String?): MusicKey? =
            raw?.trim()?.takeIf { key -> key.isNotEmpty() && key.all { it.code in FIRST_VISIBLE..LAST_VISIBLE } }
                ?.let(::MusicKey)

        private const val FIRST_VISIBLE = 0x21
        private const val LAST_VISIBLE = 0x7e
    }
}
