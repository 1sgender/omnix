package com.omnix.assistant.agent.tools.media

import android.content.Context
import com.omnix.assistant.R
import com.omnix.assistant.agent.capability.DangerLevel
import com.omnix.assistant.agent.capability.DeviceCapability
import com.omnix.assistant.agent.capability.OmniCapability
import com.omnix.assistant.agent.capability.ToolCapabilityContract
import com.omnix.assistant.agent.core.CapabilityAwareTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.media.MusicSearchPlan
import com.omnix.assistant.agent.media.MusicStyle
import com.omnix.assistant.agent.media.SongFinder
import com.omnix.assistant.agent.media.SongResult
import com.omnix.assistant.agent.media.hinlen.HinlenClient
import com.omnix.assistant.agent.media.player.MusicPlayer
import com.omnix.assistant.agent.media.player.MusicPlayResult
import com.omnix.assistant.agent.media.hinlen.HlResult
import com.omnix.assistant.agent.media.player.MusicTrack
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.core.network.isVpnOn
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Поиск песни по названию или исполнителю: «найди песню X», «включи Jelil», «поставь X», «включи топ».
 *
 * Песню и исполнителя ищет [SongFinder]: сначала Яндекс, потом Hiňlen. Топ и стили — подборки Hiňlen.
 * Играет внутри OMNIX ([MusicPlayer]); ответ «Играю …» даётся только после того, как звук реально пошёл.
 */
@Singleton
class MusicSearchTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: HinlenClient,
    private val songs: SongFinder,
    private val player: MusicPlayer
) : CapabilityAwareTool {

    override val toolId: String = "media.play_search"
    override val description: String =
        "Находит песню, исполнителя или музыку в стиле («восточная», «спокойная», «для спорта») и играет внутри OMNIX; «топ» — популярные треки. " +
            "Источник музыки пользователю не называть. " +
            "Для просьб «найди песню X», «включи песню X», «поставь X»; не для паузы, громкости и переключения треков"
    override val category: ToolCategory = ToolCategory.DEVICE
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = false

    /** Название песни уходит на сервер, в Яндекс и Hiňlen: секреты блокирует фильтр приватности. */
    override val mayDiscloseUserContentExternally: Boolean = true
    override val requiresForeground: Boolean = true

    /**
     * Поиск и подготовка звука по мобильной сети не укладываются в общие 4 с: раньше вызов обрывался
     * «Превышен таймаут…», хотя песня вот-вот бы заиграла. С двумя каталогами подряд — до минуты.
     */
    override val executionTimeoutMs: Long = 65_000L

    override val capabilityContract = ToolCapabilityContract(
        capabilities = setOf(DeviceCapability.CONTROL_MEDIA),
        dangerLevel = DangerLevel.LOW
    )
    override val capability: OmniCapability = OmniCapability.Media

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("query") {
                put("type", "string")
                put(
                    "description",
                    "Название песни и/или исполнитель, как сказал пользователь: «Barsam bolýamy», «Jelil», «топ»; " +
                        "или стиль/настроение: «восточная музыка», «спокойная», «для спорта», «джаз»"
                )
            }
            putJsonObject("style") {
                put("type", "string")
                put("description", "Необязательно: стиль из списка " + MusicStyle.values().joinToString { it.name })
            }
        }
        put("required", buildJsonArray { add("query") })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val query = MusicSearchPlan.sanitize(arguments["query"]?.jsonPrimitive?.contentOrNull)
            ?: return ToolExecutionResult.failure("Не указано, какую песню искать", "MISSING_QUERY")

        val style = MusicSearchPlan.styleOf(query, arguments["style"]?.jsonPrimitive?.contentOrNull)
        val result = when {
            style != null -> playList(searchStyle(style))
            MusicSearchPlan.isTopRequest(query) -> playList(client.top())
            else -> songs.play(query)
        }
        return when (result) {
            is SongResult.Started -> {
                val track = result.track
                val summary = if (track.artists.isEmpty()) {
                    context.getString(R.string.music_now_playing_no_artist, track.title)
                } else {
                    context.getString(R.string.music_now_playing, track.title, track.artistLine)
                }
                ToolExecutionResult.success(
                    summary = summary,
                    data = buildJsonObject {
                        put("query", query)
                        style?.let { put("style", it.name) }
                        put("track", track.title)
                        put("artist", track.artistLine)
                        put("target", "OMNIX_PLAYER")
                    }
                )
            }
            SongResult.NotFound -> ToolExecutionResult.failure(
                context.getString(R.string.music_not_found, style?.spokenRu ?: query), "MUSIC_NOT_FOUND"
            )
            SongResult.Unavailable -> ToolExecutionResult.failure(
                musicUnavailable(context), "MUSIC_UNAVAILABLE"
            )
        }
    }

    private suspend fun playList(found: HlResult<List<MusicTrack>>): SongResult = when (found) {
        is HlResult.Ok -> when (val played = player.play(found.value)) {
            is MusicPlayResult.Started -> SongResult.Started(played.track)
            is MusicPlayResult.Failed -> SongResult.Unavailable
        }
        HlResult.NoResults -> SongResult.NotFound
        HlResult.Unavailable -> SongResult.Unavailable
    }

    /**
     * Стиль раскрывается в несколько запросов Hiňlen одновременно; треки смешиваются,
     * чтобы «восточная музыка» не была десятью версиями одной песни.
     */
    private suspend fun searchStyle(style: MusicStyle): HlResult<List<MusicTrack>> = coroutineScope {
        val results = style.queries.map { q -> async { client.search(q) } }.awaitAll()
        val tracks = MusicSearchPlan.mixStyleResults(results.map { if (it is HlResult.Ok) it.value else emptyList() })
        when {
            tracks.isNotEmpty() -> HlResult.Ok(tracks)
            results.all { it is HlResult.Unavailable } -> HlResult.Unavailable
            else -> HlResult.NoResults
        }
    }
}

/** Почему музыка не открылась: с включённым VPN дело почти всегда в нём. */
internal fun musicUnavailable(context: Context): String =
    context.getString(if (context.isVpnOn()) R.string.music_unavailable_vpn else R.string.music_unavailable)
