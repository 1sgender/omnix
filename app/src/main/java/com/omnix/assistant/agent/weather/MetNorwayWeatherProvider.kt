package com.omnix.assistant.agent.weather

import com.omnix.assistant.core.network.connectionReason
import com.omnix.assistant.BuildConfig
import com.omnix.assistant.core.network.readUtf8Bounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Погода от MET Norway (api.met.no, Locationforecast 2.0).
 *
 * Бесплатно и разрешено для коммерческого использования (CC BY 4.0, указать источник:
 * «Данные: MET Norway»). Условия сервиса: понятный User-Agent с контактом, координаты
 * не точнее 4 знаков и не спрашивать одну точку чаще, чем нужно, — поэтому прогноз
 * хранится [CACHE_MS] на точку, округлённую до 2 знаков (~1 км).
 *
 * Open-Meteo для продаж требует платный тариф, поэтому прогноз берётся здесь, а города
 * Туркменистана — из [TurkmenCities], без внешнего поиска. Только редкий город за
 * границей ищется геокодером Open-Meteo ([fallbackGeocoder]).
 */
@Singleton
class MetNorwayWeatherProvider @Inject constructor(
    okHttpClient: OkHttpClient,
    private val json: Json,
    private val fallbackGeocoder: OpenMeteoWeatherProvider
) : WeatherProvider {

    private val http = okHttpClient.newBuilder()
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private data class Cached(val body: String, val at: Long)
    private val cache = ConcurrentHashMap<String, Cached>()

    override suspend fun geocode(query: String): GeoPoint? =
        TurkmenCities.find(query) ?: fallbackGeocoder.geocode(query)

    override suspend fun forecast(point: GeoPoint): WeatherResult =
        load(point) { body -> parse(json, body, point.displayName) }

    override suspend fun forecastDay(point: GeoPoint, date: LocalDate): WeatherResult =
        load(point) { body -> parseDay(json, body, point.displayName, date, ZoneId.systemDefault()) }

    private suspend fun load(point: GeoPoint, read: (String) -> WeatherResult): WeatherResult = withContext(Dispatchers.IO) {
        val key = String.format(Locale.US, "%.2f,%.2f", point.latitude, point.longitude)
        val now = System.currentTimeMillis()
        cache[key]?.takeIf { now - it.at < CACHE_MS }?.let { return@withContext read(it.body) }

        val url = String.format(
            Locale.US,
            "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=%.4f&lon=%.4f",
            point.latitude, point.longitude
        )
        val body = try {
            val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) null
                else response.body?.readUtf8Bounded(MAX_RESPONSE_BYTES)?.takeIf { it.isNotBlank() }
            } ?: return@withContext WeatherResult.NetworkRequired("Сервис погоды не ответил")
        } catch (e: IOException) {
            return@withContext WeatherResult.NetworkRequired(e.connectionReason())
        }

        read(body).also { if (it is WeatherResult.Success) cache[key] = Cached(body, now) }
    }

    companion object {
        /** Через бесплатный VPN прогноз на 8 дней не успевал прийти за 5 секунд (Alcatel 3L, 23.12). */
        private const val TIMEOUT_SECONDS = 12L
        private const val MAX_RESPONSE_BYTES = 1024L * 1024
        const val CACHE_MS = 30 * 60 * 1000L
        private val USER_AGENT = "OMNIX/${BuildConfig.VERSION_NAME} github.com/1sgender/omnix"

        /** Разбор ответа Locationforecast 2.0 compact: ближайший час. */
        fun parse(json: Json, body: String, locationName: String): WeatherResult {
            val first = runCatching {
                json.parseToJsonElement(body).jsonObject["properties"]?.jsonObject
                    ?.get("timeseries")?.jsonArray?.firstOrNull()?.jsonObject?.get("data")?.jsonObject
            }.getOrNull() ?: return WeatherResult.Error("Некорректный ответ сервиса погоды")

            val details = first["instant"]?.jsonObject?.get("details")?.jsonObject
            val temperature = details?.number("air_temperature")
                ?: return WeatherResult.Error("В ответе нет температуры")
            val windMs = details.number("wind_speed")

            return WeatherResult.Success(
                WeatherReport(
                    locationName = locationName,
                    temperatureC = temperature,
                    apparentTemperatureC = null,
                    windSpeedKmh = windMs?.let { it * 3.6 },
                    conditionText = describeSymbol(symbolOf(first))
                )
            )
        }

        private const val NOON = 13
        private val DAYTIME = 6..23
        private val PRECIPITATION = Regex("rain|snow|sleet|thunder")

        /** Прогноз на день [date] по местному времени: от и до, погода в полдень и осадки в другие часы. */
        fun parseDay(json: Json, body: String, locationName: String, date: LocalDate, zone: ZoneId): WeatherResult {
            val hours = runCatching {
                json.parseToJsonElement(body).jsonObject["properties"]?.jsonObject?.get("timeseries")?.jsonArray
                    ?.map { it.jsonObject }
                    ?.map { Instant.parse(it.getValue("time").jsonPrimitive.content).atZone(zone) to it.getValue("data").jsonObject }
            }.getOrNull() ?: return WeatherResult.Error("Некорректный ответ сервиса погоды")

            val day = hours.filter { (time, _) -> time.toLocalDate() == date }
            val details = day.mapNotNull { (_, data) -> data["instant"]?.jsonObject?.get("details")?.jsonObject }
            val temperatures = details.mapNotNull { it.number("air_temperature") }
            if (temperatures.isEmpty()) return WeatherResult.Error("прогноза на этот день ещё нет")

            val symbols = day.filter { (time, _) -> time.hour in DAYTIME }
                .mapNotNull { (time, data) -> symbolOf(data)?.let { time.hour to it } }
            val noon = symbols.minByOrNull { (hour, _) -> abs(hour - NOON) }?.second
            val wet = symbols.map { it.second }.firstOrNull { PRECIPITATION.containsMatchIn(it) }
                ?.takeIf { noon != null && !PRECIPITATION.containsMatchIn(noon) }

            return WeatherResult.Success(
                WeatherReport(
                    locationName = locationName,
                    temperatureC = temperatures.max(),
                    apparentTemperatureC = null,
                    windSpeedKmh = details.mapNotNull { it.number("wind_speed") }.maxOrNull()?.let { it * 3.6 },
                    conditionText = describeSymbol(noon) + wet?.let { ", временами ${describeSymbol(it)}" }.orEmpty(),
                    minTemperatureC = temperatures.min()
                )
            )
        }

        private fun symbolOf(data: JsonObject): String? = (data["next_1_hours"] ?: data["next_6_hours"])?.jsonObject
            ?.get("summary")?.jsonObject?.get("symbol_code")?.jsonPrimitive?.content

        private fun JsonObject.number(key: String): Double? = get(key)?.jsonPrimitive?.doubleOrNull

        /** Коды MET Norway: «partlycloudy_day», «lightrainshowers_night», «rainandthunder»… */
        fun describeSymbol(code: String?): String {
            val c = code?.substringBefore('_') ?: return "погодные условия неизвестны"
            return when {
                c == "clearsky" -> "ясно"
                c == "fair" -> "преимущественно ясно"
                c == "partlycloudy" -> "переменная облачность"
                c == "cloudy" -> "пасмурно"
                c == "fog" -> "туман"
                "thunder" in c -> "гроза"
                "sleet" in c -> "мокрый снег"
                "snow" in c -> if ("heavy" in c) "сильный снег" else "снег"
                "rainshowers" in c -> if ("heavy" in c) "сильный ливень" else "ливень"
                "rain" in c -> when {
                    "heavy" in c -> "сильный дождь"
                    "light" in c -> "небольшой дождь"
                    else -> "дождь"
                }
                else -> "погодные условия неизвестны"
            }
        }
    }
}

/** Города Туркменистана: координаты без внешнего геокодера. Названия ru / tk / en. */
object TurkmenCities {
    private data class City(val names: List<String>, val display: String, val lat: Double, val lon: Double)

    private val cities = listOf(
        City(listOf("ашхабад", "ашгабат", "aşgabat", "asgabat", "ashgabat"), "Ашхабад", 37.9601, 58.3261),
        City(listOf("аркадаг", "arkadag"), "Аркадаг", 38.1310, 58.1840),
        City(listOf("мары", "mary"), "Мары", 37.5938, 61.8303),
        City(listOf("туркменабад", "туркменабат", "türkmenabat", "turkmenabat", "чарджоу"), "Туркменабат", 39.0733, 63.5786),
        City(listOf("дашогуз", "дашховуз", "daşoguz", "dasoguz"), "Дашогуз", 41.8363, 59.9666),
        City(listOf("балканабад", "балканабат", "balkanabat"), "Балканабат", 39.5108, 54.3671),
        City(listOf("туркменбаши", "туркменбашы", "türkmenbaşy", "turkmenbasy"), "Туркменбаши", 40.0222, 52.9552),
        City(listOf("аваза", "awaza", "avaza"), "Аваза", 40.0240, 52.8650),
        City(listOf("теджен", "tejen"), "Теджен", 37.3786, 60.5062),
        City(listOf("байрамали", "baýramaly", "bayramaly"), "Байрамали", 37.6185, 62.1671),
        City(listOf("сердар", "serdar"), "Сердар", 38.9764, 56.2757),
        City(listOf("ёлётен", "йолотен", "ýolöten", "yoloten"), "Ёлётен", 37.2989, 62.3597),
        City(listOf("атамурат", "керки", "atamyrat", "kerki"), "Керки", 37.8336, 65.2108)
    )

    fun find(query: String): GeoPoint? {
        val q = query.trim().lowercase().replace('ё', 'е')
        if (q.isEmpty()) return null
        val city = cities.firstOrNull { c -> c.names.any { n -> q == n.replace('ё', 'е') || q.startsWith(n.replace('ё', 'е')) } }
            ?: return null
        return GeoPoint(city.lat, city.lon, city.display)
    }
}
