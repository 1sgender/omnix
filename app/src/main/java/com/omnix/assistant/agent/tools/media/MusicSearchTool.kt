package com.omnix.assistant.agent.tools.media

import android.content.Context
import com.omnix.assistant.R
import com.omnix.assistant.agent.capability.DangerLevel
import com.omnix.assistant.agent.capability.DeviceCapability
import com.omnix.assistant.agent.capability.OmniCapability
import com.omnix.assistant.agent.capability.ToolCapabilityContract
import com.omnix.assistant.agent.core.CapabilityAwareTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.media.ArtistMatch
import com.omnix.assistant.agent.media.MusicSearchPlan
import com.omnix.assistant.agent.media.MusicStyle
import com.omnix.assistant.agent.media.hinlen.HinlenClient
import com.omnix.assistant.agent.media.hinlen.HinlenPlayer
import com.omnix.assistant.agent.media.hinlen.HlPlayResult
import com.omnix.assistant.agent.media.hinlen.HlResult
import com.omnix.assistant.agent.media.hinlen.HlTrack
import com.omnix.assistant.agent.media.hinlen.MusicFailure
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
 * Музыка — каталог Hiňlen (решение владельца 2026-11-30, Яндекс Музыка убрана), играет внутри OMNIX
 * ([HinlenPlayer]); ответ «Играю …» даётся только после того, как плеер реально запустил звук.
 */
@Singleton
class MusicSearchTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: HinlenClient,
    private val player: HinlenPlayer
) : CapabilityAwareTool {

    override val toolId: String = "media.play_search"
    override val description: String =
        "Находит песню, исполнителя или музыку в стиле («восточная», «спокойная», «для спорта») и играет внутри OMNIX; «топ» — популярные треки. " +
            "Источник музыки пользователю не называть. " +
            "Для просьб «найди песню X», «включи песню X», «поставь X»; не для паузы, громкости и переключения треков"
    override val category: ToolCategory = ToolCategory.DEVICE
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = false

    /** Название песни уходит в Hiňlen: секреты блокирует фильтр приватности. */
    override val mayDiscloseUserContentExternally: Boolean = true
    override val requiresForeground: Boolean = true

    /**
     * Запрос в Hiňlen и подготовка HLS-потока (до трёх треков подряд) по мобильной сети не укладываются
     * в общие 4 с: раньше вызов обрывался «Превышен таймаут…», хотя песня вот-вот бы заиграла.
     */
    override val executionTimeoutMs: Long = 50_000L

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
        val found = when {
            style != null -> searchStyle(style)
            MusicSearchPlan.isTopRequest(query) -> client.top()
            else -> searchSongOrArtist(query)
        }
        val failure = when (found) {
            is HlResult.Ok -> when (val played = player.play(found.value)) {
                is HlPlayResult.Started -> {
                    val track = played.track
                    val summary = if (track.artists.isEmpty()) {
                        context.getString(R.string.music_now_playing_no_artist, track.title)
                    } else {
                        context.getString(R.string.music_now_playing, track.title, track.artistLine)
                    }
                    return ToolExecutionResult.success(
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
                is HlPlayResult.Failed -> played.failure
            }
            HlResult.NoResults -> MusicFailure.NO_RESULTS
            HlResult.Unavailable -> MusicFailure.UNAVAILABLE
        }
        return when (failure) {
            MusicFailure.NO_RESULTS -> ToolExecutionResult.failure(
                context.getString(R.string.music_not_found, style?.spokenRu ?: query), "MUSIC_NOT_FOUND"
            )
            MusicFailure.UNAVAILABLE -> ToolExecutionResult.failure(
                musicUnavailable(context), "MUSIC_UNAVAILABLE"
            )
        }
    }

    /**
     * Песня или исполнитель: оба поиска сразу. Назвали исполнителя из каталога («мэдкид» → madk1d,
     * «джелил» → Jelil) — играем его треки; иначе — поиск по названию песни, как раньше.
     */
    private suspend fun searchSongOrArtist(query: String): HlResult<List<HlTrack>> = coroutineScope {
        val songs = async { client.search(query) }
        val latin = ArtistMatch.latin(query)
        val artists = listOf(query, latin).distinct()
            .map { q -> async { client.searchArtists(q) } }
            .awaitAll().flatten().distinctBy { it.id }
        val artist = ArtistMatch.best(query, artists)
        val songResult = songs.await()
        val exactSong = (songResult as? HlResult.Ok)?.value?.take(3)
            ?.any { ArtistMatch.canonical(it.title) == ArtistMatch.canonical(query) } == true
        val exactArtist = artist != null && ArtistMatch.canonical(artist.name) == ArtistMatch.canonical(query)
        if (artist != null && (exactArtist || !exactSong)) {
            val byArtist = client.artistTracks(artist.id)
            if (byArtist is HlResult.Ok) return@coroutineScope byArtist
        }
        songResult
    }

    /**
     * Стиль раскрывается в несколько запросов Hiňlen одновременно; треки смешиваются,
     * чтобы «восточная музыка» не была десятью версиями одной песни.
     */
    private suspend fun searchStyle(style: MusicStyle): HlResult<List<HlTrack>> = coroutineScope {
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
