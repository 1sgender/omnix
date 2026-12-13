package com.omnix.assistant.agent.tools.media

import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent
import com.omnix.assistant.R
import com.omnix.assistant.agent.capability.DangerLevel
import com.omnix.assistant.agent.capability.DeviceCapability
import com.omnix.assistant.agent.capability.OmniCapability
import com.omnix.assistant.agent.capability.ToolCapabilityContract
import com.omnix.assistant.agent.core.CapabilityAwareTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.media.MediaIntent
import com.omnix.assistant.agent.media.MediaIntentParser
import com.omnix.assistant.agent.media.hinlen.HinlenClient
import com.omnix.assistant.agent.media.hinlen.HinlenPlayer
import com.omnix.assistant.agent.media.hinlen.HlPlayResult
import com.omnix.assistant.agent.media.hinlen.HlResult
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.verification.ExecutionVerification
import com.omnix.assistant.agent.tools.verification.VolumeAction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Управление медиа. Честность результатов:
 *  - громкость: verify через read-back getStreamVolume (см. SetVolumeTool);
 *  - media-клавиши: [AudioManager.dispatchMediaKeyEvent] не даёт обратной связи,
 *    реально ли играет плеер (для этого нужен MediaSessionManager с доступом к
 *    уведомлениям). Поэтому формулировки фиксируют СДЕЛАННОЕ ДЕЙСТВИЕ
 *    («команда отправлена плееру»), а не неподтверждаемый результат
 *    («поставлена на паузу») — без Fake Success;
 *  - когда играет встроенный плеер Hiňlen ([HinlenPlayer]), команды
 *    идут прямо в него, и результат известен точно;
 *  - «включи музыку», когда плеер OMNIX не играет, запускает топ Hiňlen
 *    (музыка — только Hiňlen), а не системную клавишу чужому плееру.
 */
@Singleton
class MediaControlTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: HinlenClient,
    private val musicPlayer: HinlenPlayer
) : CapabilityAwareTool {

    override val toolId: String = "media.control"
    override val description: String = "Управляет воспроизведением музыки и видео (плей, пауза, следующий трек, предыдущий трек)"
    override val category: ToolCategory = ToolCategory.DEVICE
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true
    override val supportsParallel: Boolean = true

    /** «Дальше» / «назад» во встроенном плеере заново готовят HLS-поток по сети: 4 с не хватает. */
    override val executionTimeoutMs: Long = 50_000L

    override val capabilityContract = ToolCapabilityContract(
        capabilities = setOf(DeviceCapability.CONTROL_MEDIA),
        dangerLevel = DangerLevel.LOW
    )
    override val capability: OmniCapability = OmniCapability.Media

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("description", "play_pause, pause, play, next, previous, stop")
            }
        }
        put("required", buildJsonArray { add("action") })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val action = arguments["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "play_pause"
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return ToolExecutionResult.failure("Аудио-служба недоступна", "NO_AUDIO_SERVICE")

        // Нормализация: фраза/аргумент -> MediaIntent -> KeyEvent.
        // Неизвестное действие НЕ подменяется на произвольное (раньше падало в PLAY_PAUSE).
        val intent = MediaIntentParser.normalizeAction(action)
            ?: return ToolExecutionResult.failure(
                summary = "Неизвестная медиа-команда: $action",
                error = "UNKNOWN_MEDIA_ACTION"
            )

        // Громкость медиа — отдельная ветка: регулируется через системный
        // AudioManager, а не media-клавишами.
        if (intent == MediaIntent.VOLUME_UP || intent == MediaIntent.VOLUME_DOWN) {
            return try {
                val volumeAction = if (intent == MediaIntent.VOLUME_UP) VolumeAction.UP else VolumeAction.DOWN
                val direction = if (intent == MediaIntent.VOLUME_UP) {
                    AudioManager.ADJUST_RAISE
                } else {
                    AudioManager.ADJUST_LOWER
                }
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val prevVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)

                // ------------------------------------------------------ VERIFY
                val actual = ExecutionVerification.pollFor(
                    read = { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) },
                    satisfied = { it != prevVol }
                )
                val outcome = ExecutionVerification.verifyVolumeChange(
                    action = volumeAction,
                    previousIndex = prevVol,
                    actualIndex = actual,
                    maxIndex = maxVol
                )
                val data = buildJsonObject {
                    put("intent", intent.name)
                    put("volume", actual)
                    put("max", maxVol)
                }
                if (outcome.verified) {
                    ToolExecutionResult.success(outcome.summary, data = data)
                } else {
                    ToolExecutionResult.failure(outcome.summary, outcome.reason ?: "MEDIA_VOLUME_VERIFY_FAILED", data = data)
                }
            } catch (e: Exception) {
                ToolExecutionResult.failure("Ошибка регулировки громкости: ${e.localizedMessage}", "MEDIA_ERROR")
            }
        }

        if (musicPlayer.isActive) {
            internalPlayerResult(intent)?.let { return it }
        } else if (musicPlayer.canRestore && intent in RESTORABLE) {
            // Музыку остановили (кнопка «закрыть», «стоп»), а потом сказали «дальше» / «назад» /
            // «продолжи»: раньше уходила системная клавиша в пустоту (владелец 13.12, «ничего не произошло»).
            val offset = when (intent) {
                MediaIntent.NEXT_TRACK -> 1
                MediaIntent.PREVIOUS_TRACK -> -1
                else -> 0
            }
            return trackChange(musicPlayer.restore(offset))
        } else if (intent == MediaIntent.PLAY_MEDIA) {
            return playHinlenTop()
        }

        val keyCode = when (intent) {
            MediaIntent.PAUSE_MEDIA -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaIntent.PLAY_MEDIA, MediaIntent.RESUME_MEDIA -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaIntent.NEXT_TRACK -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaIntent.PREVIOUS_TRACK -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MediaIntent.STOP_MEDIA -> KeyEvent.KEYCODE_MEDIA_STOP
            MediaIntent.TOGGLE_PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaIntent.VOLUME_UP, MediaIntent.VOLUME_DOWN -> return ToolExecutionResult.failure(
                summary = "Некорректный вызов громкости через media.control",
                error = "INVALID_VOLUME_CALL"
            )
        }

        return try {
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))

            // dispatchMediaKeyEvent не сообщает, применил ли плеер команду:
            // формулировка фиксирует действие, а не неподтверждаемый результат.
            val actionLabel = when (intent) {
                MediaIntent.PAUSE_MEDIA -> "Ставлю на паузу"
                MediaIntent.PLAY_MEDIA -> "Включаю"
                MediaIntent.RESUME_MEDIA -> "Продолжаю"
                MediaIntent.NEXT_TRACK -> "Следующий трек"
                MediaIntent.PREVIOUS_TRACK -> "Предыдущий трек"
                MediaIntent.STOP_MEDIA -> "Останавливаю"
                MediaIntent.TOGGLE_PLAY_PAUSE -> "Переключаю паузу"
                MediaIntent.VOLUME_UP, MediaIntent.VOLUME_DOWN -> "Громкость изменена"
            }

            ToolExecutionResult.success(
                summary = actionLabel,
                data = buildJsonObject { put("intent", intent.name) }
            )
        } catch (e: Exception) {
            ToolExecutionResult.failure("Ошибка управления медиа: ${e.localizedMessage}", "MEDIA_ERROR")
        }
    }

    /** «Включи музыку» без названия: популярные треки Hiňlen во встроенном плеере. */
    private suspend fun playHinlenTop(): ToolExecutionResult {
        val played = when (val top = client.top()) {
            is HlResult.Ok -> musicPlayer.play(top.value)
            HlResult.NoResults, HlResult.Unavailable -> null
        }
        if (played !is HlPlayResult.Started) {
            return ToolExecutionResult.failure(context.getString(R.string.music_unavailable), "MUSIC_UNAVAILABLE")
        }
        val track = played.track
        val summary = if (track.artists.isEmpty()) {
            context.getString(R.string.music_now_playing_no_artist, track.title)
        } else {
            context.getString(R.string.music_now_playing, track.title, track.artistLine)
        }
        return ToolExecutionResult.success(
            summary = summary,
            data = buildJsonObject {
                put("intent", MediaIntent.PLAY_MEDIA.name)
                put("track", track.title)
                put("target", "OMNIX_PLAYER")
            }
        )
    }

    /** Команда встроенному плееру; null — команда ему не относится, пусть решает система. */
    private suspend fun internalPlayerResult(intent: MediaIntent): ToolExecutionResult? {
        val ok: Boolean
        val label: String
        when (intent) {
            MediaIntent.PAUSE_MEDIA -> { ok = musicPlayer.pause(); label = "Пауза" }
            MediaIntent.PLAY_MEDIA, MediaIntent.RESUME_MEDIA -> { ok = musicPlayer.resume(); label = "Продолжаю" }
            MediaIntent.TOGGLE_PLAY_PAUSE -> {
                val wasPlaying = musicPlayer.state.value.playing
                ok = musicPlayer.togglePlayPause()
                label = if (wasPlaying) "Пауза" else "Продолжаю"
            }
            MediaIntent.NEXT_TRACK -> return trackChange(musicPlayer.next())
            MediaIntent.PREVIOUS_TRACK -> return trackChange(musicPlayer.previous())
            MediaIntent.STOP_MEDIA -> { musicPlayer.stop(); ok = true; label = "Остановил музыку" }
            MediaIntent.VOLUME_UP, MediaIntent.VOLUME_DOWN -> return null
        }
        val data = buildJsonObject { put("intent", intent.name); put("target", "OMNIX_PLAYER") }
        return if (ok) {
            ToolExecutionResult.success(label, data = data)
        } else {
            ToolExecutionResult.failure("Плеер OMNIX не смог выполнить команду", "MEDIA_PLAYER_ERROR", data = data)
        }
    }

    private companion object {
        val RESTORABLE = setOf(
            MediaIntent.NEXT_TRACK, MediaIntent.PREVIOUS_TRACK, MediaIntent.RESUME_MEDIA, MediaIntent.TOGGLE_PLAY_PAUSE
        )
    }

    private fun trackChange(result: HlPlayResult?): ToolExecutionResult = when (result) {
        is HlPlayResult.Started -> ToolExecutionResult.success(
            "Играю «${result.track.title}» — ${result.track.artistLine}",
            data = buildJsonObject { put("target", "OMNIX_PLAYER") }
        )
        is HlPlayResult.Failed -> ToolExecutionResult.failure("Не получилось включить другой трек", "MEDIA_PLAYER_ERROR")
        null -> ToolExecutionResult.success("Очередь закончилась, музыка остановлена")
    }
}
