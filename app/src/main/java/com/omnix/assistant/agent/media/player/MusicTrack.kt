package com.omnix.assistant.agent.media.player

/** Песня в очереди плеера, из какого бы каталога она ни пришла. */
data class MusicTrack(
    val id: String,
    val title: String,
    val artists: List<String>,
    val durationMs: Long?,
    /** Большая обложка — для плеера на весь экран и шторки. */
    val coverUrl: String?,
    /** Маленькая обложка — для строк очереди. */
    val thumbUrl: String? = null,
    /** Постоянный адрес звука; null — адрес живёт минуты и берётся прямо перед песней ([TrackLinks]). */
    val streamUrl: String? = null
) {
    val artistLine: String get() = artists.joinToString(", ")

    /** Вместо песни отдали отрывок: звук намного короче самой песни. */
    fun isCutShort(soundMs: Long?): Boolean =
        durationMs != null && soundMs != null && soundMs > 0 && soundMs < durationMs * WHOLE_SONG_SHARE

    private companion object {
        /** Длина по размеру файла приблизительная: небольшое расхождение — не отрывок. */
        const val WHOLE_SONG_SHARE = 0.7
    }
}

/** Временная ссылка на звук песни: берётся перед самым проигрыванием, иначе протухнет в очереди. */
interface TrackLinks {
    /** null — песня сейчас не отдаётся. */
    suspend fun link(track: MusicTrack): String?
}

/** Почему песня не заиграла. */
enum class MusicFailure {
    /** Ссылку на звук не дали. */
    NO_LINK,

    /** Ссылка есть, но звук не открылся или это отрывок. */
    BAD_SOUND,

    /** Пока песня готовилась, человек остановил музыку или включил другую. */
    INTERRUPTED
}

sealed interface MusicPlayResult {
    data class Started(val track: MusicTrack) : MusicPlayResult
    data class Failed(val failure: MusicFailure) : MusicPlayResult
}
