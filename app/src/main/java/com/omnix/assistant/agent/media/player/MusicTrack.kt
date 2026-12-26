package com.omnix.assistant.agent.media.player

/** Песня в очереди. Ссылки на звук здесь нет: она живёт минуты и берётся прямо перед песней ([StreamLinks]). */
data class MusicTrack(
    val id: String,
    val title: String,
    val artists: List<String>,
    val durationMs: Long?,
    /** Большая обложка — для плеера на весь экран и шторки. */
    val coverUrl: String?,
    /** Маленькая обложка — для строк очереди. */
    val thumbUrl: String? = null
) {
    val artistLine: String get() = artists.joinToString(", ")
}

/** Исполнитель каталога: по id берутся его песни. */
data class MusicArtist(val id: String, val name: String)

/** Почему музыка не включилась: у каждой причины свои слова и своё действие. */
enum class MusicFailure {
    /** Человек ещё не подключил музыку. */
    NO_KEY,

    /** Ключ больше не подходит. */
    KEY_REJECTED,

    /** Сервис не работает в стране, из которой виден телефон. */
    BLOCKED_HERE,
    NO_RESULTS,
    NO_CONNECTION,

    /** Сервис ответил непонятно или отказал. */
    UNAVAILABLE,

    /** Песня нашлась, но звук не открылся. */
    SOUND;

    /** Следующая песня очереди споткнётся о то же самое. */
    val stopsQueue: Boolean get() = this == NO_KEY || this == KEY_REJECTED || this == BLOCKED_HERE
}

/** Итог сетевого шага. */
sealed interface MusicResult<out T> {
    data class Ok<T>(val value: T) : MusicResult<T>
    data class Failed(val reason: MusicFailure) : MusicResult<Nothing>
}
