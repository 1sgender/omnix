package com.omnix.assistant.agent.location

import com.omnix.assistant.agent.memory.manager.Memory2Access
import com.omnix.assistant.agent.memory.v2.City
import com.omnix.assistant.agent.memory.v2.MemoryText
import com.omnix.assistant.agent.memory.v2.Predicates
import com.omnix.assistant.agent.memory.v2.recall.SaidMemory
import com.omnix.assistant.agent.weather.TurkmenCities
import com.omnix.assistant.agent.weather.WeatherQuestion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Место, известное без координат, и откуда оно известно. */
data class KnownPlace(val name: String, val source: Source) {
    enum class Source { MEMORY, TALK, TIME_ZONE }
}

/**
 * Где человек, если телефон не отдаёт координаты: геолокация выключена или приложение в фоне
 * (в 7 утра Android координат не даёт никогда). Раньше из-за этого весь утренний протокол
 * отвечал «Назовите город», хотя город уже звучал в разговорах (владелец 24.12).
 */
fun interface KnownPlaces {
    /** От самого надёжного к догадке; следующее вычисляется, только если предыдущее не подошло. */
    fun candidates(): Flow<KnownPlace>
}

@Singleton
class OmnixKnownPlaces @Inject constructor(
    private val memory: Memory2Access,
    private val said: SaidMemory
) : KnownPlaces {

    override fun candidates(): Flow<KnownPlace> = flow {
        // «Живу в Туркменистане» — это ещё не город: погоду центра страны не выдаём за погоду человека.
        orNull { memory.memory()?.known(Predicates.LIVES_IN) }.orEmpty()
            .filterNot { CountryNames.matches(it) }
            .forEach { emit(KnownPlace(it, KnownPlace.Source.MEMORY)) }
        orNull { PlaceFromTalk.guess(said.turns().filter { it.byUser }.map { it.text }) }
            ?.let { emit(KnownPlace(it, KnownPlace.Source.TALK)) }
        TimeZoneCity.of(ZoneId.systemDefault())?.let { emit(KnownPlace(it, KnownPlace.Source.TIME_ZONE)) }
    }

    /** Недоступная память не должна отнимать погоду: остаётся следующий источник. */
    private suspend fun <T> orNull(read: suspend () -> T?): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/**
 * Город из прошлых разговоров: «у нас в Мары», «погода в Ашхабаде». Только знакомые города —
 * чужое слово после «в» городом не считается.
 */
object PlaceFromTalk {
    private const val HERE_POINTS = 3
    private const val WEATHER_POINTS = 1

    /** Один вопрос о погоде — ещё не место жительства: так спрашивают и перед поездкой. */
    private const val ENOUGH_POINTS = 2

    /** Длиннее — вставленный текст, а не слова о себе. */
    private const val MAX_CHARS = 300

    private val HERE = Regex(
        "(?<!\\p{L})(?:живу|живем|проживаю|нахожусь|у нас|я сейчас|мы сейчас)\\s+(?:сейчас\\s+|здесь\\s+|тут\\s+)?(?:в|во)\\s+(\\p{L}[\\p{L}-]+)"
    )
    private val WEATHER = Regex("погод|weather|howa")

    /** @param lines реплики человека по порядку, новые в конце. */
    fun guess(lines: List<String>): String? {
        val points = LinkedHashMap<String, Int>()
        for (line in lines) {
            if (line.length > MAX_CHARS) continue
            val text = line.lowercase().replace('ё', 'е')
            val here = HERE.find(text)?.let { city(it.groupValues[1]) }
            val asked = if (here == null && WEATHER.containsMatchIn(text)) WeatherQuestion.parse(text).place?.let(::city) else null
            val name = here ?: asked ?: continue
            // Заново вставленный ключ становится последним: при равных очках побеждает недавнее.
            points[name] = (points.remove(name) ?: 0) + if (here != null) HERE_POINTS else WEATHER_POINTS
        }
        return points.entries.reversed().maxByOrNull { it.value }?.takeIf { it.value >= ENOUGH_POINTS }?.key
    }

    private fun city(word: String): String? = TurkmenCities.find(word)?.displayName ?: City.find(word)?.ru
}

/** Название страны вместо города: «Туркменистан», «Türkmenistan», «в Турции». */
object CountryNames {
    private const val MIN_STEM = 4
    private val LANGUAGES = listOf("ru", "en", "tk", "tr").map { Locale(it) }

    private val names: Set<String> by lazy {
        Locale.getISOCountries().flatMapTo(HashSet()) { code ->
            LANGUAGES.map { plain(Locale("", code).getDisplayCountry(it)) }
        }
    }

    fun matches(text: String): Boolean {
        val place = plain(text)
        if (place in names) return true
        // «Туркменистане», «Турции»: падеж меняет только конец слова.
        return ' ' !in place && names.any { name ->
            name.length > MIN_STEM && place.startsWith(name.dropLast(1)) && place.length <= name.length + 2
        }
    }

    private fun plain(text: String) = MemoryText.fold(MemoryText.normalize(text))
}

/** Город, по которому назван часовой пояс телефона: Asia/Ashgabat — Ашхабад. */
object TimeZoneCity {
    private val NOT_A_CITY = Regex("(?:Etc|SystemV|US|Canada|Brazil|Mexico|Chile)/.*")

    fun of(zone: ZoneId): String? {
        val id = zone.id
        if ('/' !in id || NOT_A_CITY.matches(id)) return null
        return id.substringAfterLast('/').replace('_', ' ')
    }
}
