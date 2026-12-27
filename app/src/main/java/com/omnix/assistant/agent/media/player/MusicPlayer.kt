package com.omnix.assistant.agent.media.player

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import androidx.core.content.ContextCompat
import com.omnix.assistant.agent.media.hinlen.HinlenProtocol
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

data class MusicPlayerState(
    val active: Boolean = false,
    val loading: Boolean = false,
    val playing: Boolean = false,
    val track: MusicTrack? = null,
    /** Обложка текущего трека, когда скачалась ([MusicCover]); до того и без неё — null. */
    val cover: Bitmap? = null,
    /** Очередь и номер текущего трека в ней: полноэкранный плеер показывает «дальше в очереди». */
    val queue: List<MusicTrack> = emptyList(),
    val index: Int = 0,
    /** Длина текущего трека, мс; 0 — пока неизвестна. */
    val durationMs: Long = 0L
)

/**
 * Плеер внутри OMNIX: очередь песен, MediaPlayer, системная MediaSession
 * (поэтому медиа-клавиши, наушники, экран блокировки и голосовые «пауза / дальше» доходят сюда сами)
 * и foreground-сервис с уведомлением ([MusicPlaybackService]).
 * Все операции выполняются на главном потоке.
 */
@Singleton
class MusicPlayer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val links: TrackLinks
) {
    init {
        // Ключ Яндекса раньше лежал на телефоне, теперь он только на сервере: старый удаляем.
        runCatching { context.deleteSharedPreferences(LEGACY_YANDEX_TOKEN_FILE) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _state = MutableStateFlow(MusicPlayerState())
    val state: StateFlow<MusicPlayerState> = _state.asStateFlow()
    val isActive: Boolean get() = _state.value.active

    private var queue: List<MusicTrack> = emptyList()
    private var index = 0

    /** Очередь до последней остановки: «дальше», «назад», «продолжи» после «стоп» играют её, а не тишину. */
    private var lastQueue: List<MusicTrack> = emptyList()
    private var lastIndex = 0
    private var mp: MediaPlayer? = null
    private var session: MediaSession? = null
    private var focus: AudioFocusRequest? = null
    private var resumeOnGain = false
    private var generation = 0
    private var coverJob: Job? = null

    val sessionToken: MediaSession.Token? get() = session?.sessionToken

    /** Музыку остановили, но очередь помнится — её можно продолжить голосом или кнопкой. */
    val canRestore: Boolean get() = !isActive && lastQueue.isNotEmpty()

    /** Позиция текущего трека, мс (для полосы перемотки). */
    fun positionMs(): Long = runCatching { mp?.currentPosition?.toLong() }.getOrNull() ?: 0L

    /** Продолжить запомненную очередь: [offset] 0 — тот же трек, 1 — следующий, -1 — предыдущий. */
    suspend fun restore(offset: Int): MusicPlayResult? = withContext(Dispatchers.Main.immediate) {
        if (lastQueue.isEmpty()) return@withContext null
        val target = lastIndex + offset
        if (target >= lastQueue.size) return@withContext null
        queue = lastQueue
        ensureSession().isActive = true
        _state.value = MusicPlayerState(active = true, loading = true, track = queue[target.coerceAtLeast(0)], queue = queue)
        startService()
        startAt(target.coerceAtLeast(0))
    }

    /** Трек из очереди по номеру (нажатие в списке «дальше в очереди»). */
    suspend fun playAt(position: Int): MusicPlayResult? = withContext(Dispatchers.Main.immediate) {
        if (!isActive || position !in queue.indices) return@withContext null
        startAt(position)
    }

    suspend fun seekTo(positionMs: Long) = withContext(Dispatchers.Main.immediate) {
        val p = mp ?: return@withContext
        runCatching { p.seekTo(positionMs.coerceAtLeast(0L).toInt()) }
        publish(playing = _state.value.playing)
    }

    /** [attempts] — сколько песен подряд пробовать: 1, если человек ждёт именно первую. */
    suspend fun play(
        tracks: List<MusicTrack>,
        attempts: Int = MAX_ATTEMPTS
    ): MusicPlayResult = withContext(Dispatchers.Main.immediate) {
        queue = tracks
        index = 0
        ensureSession().isActive = true
        _state.value = MusicPlayerState(active = true, loading = true, track = tracks.firstOrNull(), queue = tracks)
        startService()
        startAt(0, attempts)
    }

    suspend fun resume(): Boolean = withContext(Dispatchers.Main.immediate) {
        val p = mp ?: return@withContext false
        if (!isActive) return@withContext false
        if (!requestFocus()) return@withContext false
        runCatching { p.start() }.isSuccess.also { ok -> if (ok) publish(playing = true) }
    }

    suspend fun pause(): Boolean = withContext(Dispatchers.Main.immediate) {
        val p = mp ?: return@withContext false
        resumeOnGain = false
        runCatching { p.pause() }.isSuccess.also { ok -> if (ok) publish(playing = false) }
    }

    suspend fun togglePlayPause(): Boolean =
        if (_state.value.playing) pause() else resume()

    suspend fun next(): MusicPlayResult? = withContext(Dispatchers.Main.immediate) {
        if (!isActive) return@withContext null
        if (index + 1 >= queue.size) {
            stop()
            return@withContext null
        }
        startAt(index + 1)
    }

    suspend fun previous(): MusicPlayResult? = withContext(Dispatchers.Main.immediate) {
        if (!isActive) return@withContext null
        val track = _state.value.track
        // Как в любом плеере: трек играет дольше 3 с — «назад» начинает его сначала;
        // в начале трека — предыдущий. На первом треке очереди — тоже сначала.
        if (track != null && (positionMs() > RESTART_THRESHOLD_MS || index == 0) && mp != null) {
            runCatching { mp?.seekTo(0) }
            publish(playing = _state.value.playing)
            return@withContext MusicPlayResult.Started(track)
        }
        startAt((index - 1).coerceAtLeast(0))
    }

    suspend fun stop() = withContext(Dispatchers.Main.immediate) {
        generation++
        if (queue.isNotEmpty()) {
            lastQueue = queue
            lastIndex = index
        }
        releasePlayer()
        abandonFocus()
        session?.run { isActive = false; release() }
        session = null
        queue = emptyList()
        _state.value = MusicPlayerState()
    }

    // ------------------------------------------------------------------ внутреннее

    /** Пробует трек [from], затем следующие: поток может не отдаться (сеть, удалённый трек). */
    private suspend fun startAt(from: Int, maxAttempts: Int = MAX_ATTEMPTS): MusicPlayResult {
        val myGeneration = ++generation
        return try {
            tryTracksFrom(from, myGeneration, maxAttempts)
        } catch (e: CancellationException) {
            // Вызов отменили посреди подготовки потока (таймаут инструмента, новый голосовой ход):
            // без этого плеер навсегда оставался «Загрузка…», а уведомление — висеть.
            if (myGeneration == generation) withContext(NonCancellable) { stop() }
            throw e
        }
    }

    private suspend fun tryTracksFrom(from: Int, myGeneration: Int, maxAttempts: Int): MusicPlayResult {
        var failure = MusicFailure.NO_LINK
        var i = from
        var attempts = 0
        while (i < queue.size && attempts < maxAttempts) {
            val track = queue[i]
            index = i
            _state.value = _state.value.copy(
                active = true, loading = true, track = track, cover = null,
                queue = queue, index = i, durationMs = track.durationMs ?: 0L
            )
            // Прошлая песня не должна звучать под названием новой, пока та берёт ссылку.
            if (track.streamUrl == null) releasePlayer()
            val url = track.streamUrl ?: links.link(track)
            if (url != null && myGeneration == generation && prepareAndStart(track, url, myGeneration)) {
                val duration = runCatching { mp?.duration?.toLong() }.getOrNull()?.takeIf { it > 0 }
                if (duration != null) _state.value = _state.value.copy(durationMs = duration)
                publishMetadata(track)
                publish(playing = true, loading = false)
                return MusicPlayResult.Started(track)
            }
            if (myGeneration != generation) return MusicPlayResult.Failed(MusicFailure.INTERRUPTED)
            failure = if (url == null) MusicFailure.NO_LINK else MusicFailure.BAD_SOUND
            i++
            attempts++
        }
        stop()
        return MusicPlayResult.Failed(failure)
    }

    private suspend fun prepareAndStart(track: MusicTrack, url: String, myGeneration: Int): Boolean {
        releasePlayer()
        if (!requestFocus()) return false
        val player = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
        }
        val ready = withTimeoutOrNull(PREPARE_TIMEOUT_MS) {
            suspendCancellableCoroutine<Boolean> { cont ->
                player.setOnPreparedListener { if (cont.isActive) cont.resume(true) }
                player.setOnErrorListener { _, _, _ -> if (cont.isActive) cont.resume(false); true }
                try {
                    player.setDataSource(context, Uri.parse(url), HinlenProtocol.headersFor(url))
                    player.prepareAsync()
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(false)
                }
                cont.invokeOnCancellation { runCatching { player.release() } }
            }
        } ?: false
        val cutShort = ready && track.isCutShort(runCatching { player.duration.toLong() }.getOrNull())
        if (!ready || cutShort || myGeneration != generation) {
            runCatching { player.release() }
            return false
        }
        player.setOnErrorListener { _, _, _ -> scope.launch { next() }; true }
        player.setOnCompletionListener { scope.launch { next() } }
        mp = player
        return runCatching { player.start() }.isSuccess
    }

    private fun releasePlayer() {
        mp?.let { p ->
            p.setOnCompletionListener(null)
            p.setOnErrorListener(null)
            runCatching { p.stop() }
            runCatching { p.release() }
        }
        mp = null
    }

    private fun ensureSession(): MediaSession {
        session?.let { return it }
        return MediaSession(context, "OmnixMusic").also { s ->
            s.setCallback(object : MediaSession.Callback() {
                override fun onPlay() { scope.launch { resume() } }
                override fun onPause() { scope.launch { pause() } }
                override fun onSkipToNext() { scope.launch { next() } }
                override fun onSkipToPrevious() { scope.launch { previous() } }
                override fun onStop() { scope.launch { stop() } }
                override fun onSeekTo(pos: Long) { scope.launch { seekTo(pos) } }
                override fun onCustomAction(action: String, extras: android.os.Bundle?) {
                    if (action == CUSTOM_ACTION_CLOSE) scope.launch { stop() }
                }
            })
            // Нажатие на карточку плеера в шторке и на экране блокировки открывает полноэкранный плеер.
            MusicScreenRequest.pendingIntent(context)?.let { s.setSessionActivity(it) }
            session = s
        }
    }

    private fun publishMetadata(track: MusicTrack) {
        session?.setMetadata(metadata(track, null))
        loadCover(track)
    }

    private fun metadata(track: MusicTrack, cover: Bitmap?): MediaMetadata =
        MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, track.artistLine)
            .apply {
                val duration = _state.value.durationMs.takeIf { it > 0 } ?: track.durationMs
                duration?.let { putLong(MediaMetadata.METADATA_KEY_DURATION, it) }
            }
            .apply { track.coverUrl?.let { putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, it) } }
            // Картинку по http система сама не качает — отдаём готовую: обложка в шторке и на экране блокировки.
            .apply { cover?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }
            .build()

    private fun loadCover(track: MusicTrack) {
        coverJob?.cancel()
        val url = track.coverUrl ?: return
        coverJob = scope.launch {
            val bitmap = withContext(Dispatchers.IO) { MusicCover.load(url) } ?: return@launch
            if (_state.value.track?.id != track.id) return@launch
            _state.value = _state.value.copy(cover = bitmap)
            session?.setMetadata(metadata(track, bitmap))
        }
    }

    private fun publish(playing: Boolean, loading: Boolean = false) {
        _state.value = _state.value.copy(playing = playing, loading = loading)
        val code = when {
            loading -> PlaybackState.STATE_BUFFERING
            playing -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        val position = runCatching { mp?.currentPosition?.toLong() }.getOrNull() ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN
        session?.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_SEEK_TO
                )
                // «Закрыть» рядом с кнопками плеера в шторке: остановить музыку и убрать карточку.
                .addCustomAction(
                    PlaybackState.CustomAction.Builder(
                        CUSTOM_ACTION_CLOSE, context.getString(com.omnix.assistant.R.string.music_action_stop),
                        com.omnix.assistant.R.drawable.ic_notif_close
                    ).build()
                )
                .setState(code, position, if (playing) 1f else 0f)
                .build()
        )
    }

    private fun requestFocus(): Boolean {
        val request = focus ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener { change ->
                scope.launch {
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS -> pause()
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                            if (_state.value.playing) { pause(); resumeOnGain = true }
                        }
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> mp?.setVolume(DUCK_VOLUME, DUCK_VOLUME)
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            mp?.setVolume(1f, 1f)
                            if (resumeOnGain) { resumeOnGain = false; resume() }
                        }
                    }
                }
            }
            .build()
            .also { focus = it }
        return audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        focus?.let { audio.abandonAudioFocusRequest(it) }
        focus = null
    }

    /** Из фона запуск foreground-сервиса может быть запрещён системой: тогда музыка играет без уведомления. */
    private fun startService() {
        try {
            ContextCompat.startForegroundService(context, Intent(context, MusicPlaybackService::class.java))
        } catch (_: IllegalStateException) {
            // нет права стартовать foreground-сервис из фона
        } catch (_: SecurityException) {
        }
    }

    private companion object {
        // На медленной сети кусок песни грузится 1,5–6 с: за 10 с плеер не успевал подготовиться,
        // и «включи музыку» отвечало «недоступна» (владелец 13.12). Две попытки по 15 с — в бюджете инструмента 50 с.
        const val MAX_ATTEMPTS = 2
        const val RESTART_THRESHOLD_MS = 3_000L
        const val CUSTOM_ACTION_CLOSE = "com.omnix.assistant.music.CLOSE"
        const val PREPARE_TIMEOUT_MS = 15_000L
        const val DUCK_VOLUME = 0.2f
        const val LEGACY_YANDEX_TOKEN_FILE = "omnix_ymusic_token"
    }
}
