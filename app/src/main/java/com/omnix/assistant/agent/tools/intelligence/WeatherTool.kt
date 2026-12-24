package com.omnix.assistant.agent.tools.intelligence

import com.omnix.assistant.agent.capability.DangerLevel
import com.omnix.assistant.agent.capability.DeviceCapability
import com.omnix.assistant.agent.capability.ToolCapabilityContract
import com.omnix.assistant.agent.core.CapabilityAwareTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.location.KnownPlace
import com.omnix.assistant.agent.location.KnownPlaces
import com.omnix.assistant.agent.location.LocationProvider
import com.omnix.assistant.agent.location.LocationResult
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.weather.GeoPoint
import com.omnix.assistant.agent.weather.WeatherProvider
import com.omnix.assistant.agent.weather.WeatherResult
import com.omnix.assistant.core.network.connectionReason
import com.omnix.assistant.core.network.NetworkMonitor
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.json.*
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Weather Tool v0.2.
 *
 * Ключевое отличие от прежнего поведения: **никакого захардкоженного города**.
 * Локация — это параметр инструмента:
 *
 *   weather()                 → погода по текущему местоположению
 *   weather(location=Берлин)  → погода по явно названному городу
 *
 * Поток: WeatherTool → LocationProvider → координаты → WeatherProvider → API.
 * Координат нет — берётся место, которое OMNIX уже знает ([KnownPlaces]): из памяти, из
 * разговоров, по часовому поясу. Ничего не известно — честный отказ с указанием причины,
 * а не выдуманная погода.
 */
@Singleton
class WeatherTool @Inject constructor(
    private val locationProvider: LocationProvider,
    private val knownPlaces: KnownPlaces,
    private val weatherProvider: WeatherProvider,
    private val networkMonitor: NetworkMonitor
) : CapabilityAwareTool {

    override val toolId: String = "intelligence.weather"
    override val description: String = "Сообщает погоду по текущему местоположению или по названному городу"
    override val category: ToolCategory = ToolCategory.INTELLIGENCE
    override val riskLevel: ToolRisk = ToolRisk.SAFE
    override val isOffline: Boolean = false
    override val executionTimeoutMs: Long = 20_000L

    override val capabilityContract = ToolCapabilityContract(
        capabilities = setOf(DeviceCapability.READ_LOCATION),
        requiredPermissions = LocationProvider.LOCATION_PERMISSIONS,
        dangerLevel = DangerLevel.LOW
    )

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("location") {
                put("type", "string")
                put(
                    "description",
                    "Город или место. Если не указано — используется текущее местоположение устройства"
                )
            }
            putJsonObject("days_ahead") {
                put("type", "integer")
                put("description", "На какой день прогноз: 0 — сейчас, 1 — завтра, 2 — послезавтра, до $MAX_DAYS_AHEAD")
            }
        }
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        if (!networkMonitor.isCurrentlyOnline()) {
            return ToolExecutionResult.failure(
                summary = "Нет подключения к интернету — прогноз погоды недоступен",
                error = "NETWORK_REQUIRED"
            )
        }

        val requestedLocation = arguments["location"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: arguments["city"]?.jsonPrimitive?.contentOrNull?.trim()

        var note = ""
        val point = if (!requestedLocation.isNullOrEmpty() && !isCurrentLocationKeyword(requestedLocation)) {
            val found = try {
                weatherProvider.geocode(requestedLocation)
            } catch (e: IOException) {
                return noConnection(e.connectionReason())
            }
            found ?: return ToolExecutionResult.failure(
                summary = "Не удалось найти место «$requestedLocation» на карте",
                error = "LOCATION_NOT_FOUND"
            )
        } else {
            when (val current = locationProvider.currentLocation()) {
                is LocationResult.Available -> GeoPoint(
                    latitude = current.latitude,
                    longitude = current.longitude,
                    displayName = current.cityName ?: "текущее местоположение"
                )
                // Город по часовому поясу — догадка: пока доступ к месту можно спросить, лучше спросить.
                is LocationResult.PermissionRequired -> knownPoint(guess = false)?.first
                    ?: return ToolExecutionResult.permissionRequired(
                        summary = "Чтобы сообщить погоду поблизости, нужен доступ к местоположению. " +
                            "Либо назовите город, например «погода в Берлине».",
                        permissions = current.permissions
                    )
                is LocationResult.Unavailable -> {
                    val (known, source) = knownPoint(guess = true) ?: return ToolExecutionResult.failure(
                        summary = "Текущее местоположение неизвестно: ${current.reason}. Назовите город.",
                        error = "LOCATION_UNAVAILABLE"
                    )
                    if (source == KnownPlace.Source.TIME_ZONE) note = " (город — по часовому поясу)"
                    known
                }
            }
        }

        val daysAhead = arguments["days_ahead"]?.jsonPrimitive?.intOrNull ?: 0
        if (daysAhead !in 0..MAX_DAYS_AHEAD) {
            return ToolExecutionResult.failure(
                summary = "Прогноз есть только на ближайшие $MAX_DAYS_AHEAD дней",
                error = "DAY_OUT_OF_RANGE"
            )
        }
        val date = LocalDate.now().plusDays(daysAhead.toLong())

        return when (val result = safeForecast(point, date.takeIf { daysAhead > 0 })) {
            is WeatherResult.Success -> {
                val report = result.report
                val temp = report.temperatureC.roundToInt()
                val low = report.minTemperatureC?.roundToInt()
                val summary = buildString {
                    append(report.locationName).append(note)
                    if (daysAhead > 0) append(", ${dayName(daysAhead, date)}")
                    append(": ${report.conditionText}, ")
                    append(if (low == null || low == temp) "$temp°C" else "от $low до $temp°C")
                    report.apparentTemperatureC?.let { append(", ощущается как ${it.roundToInt()}°C") }
                    report.windSpeedKmh?.let { append(", ветер ${if (daysAhead > 0) "до " else ""}${it.roundToInt()} км/ч") }
                }
                ToolExecutionResult.success(
                    summary = summary,
                    data = buildJsonObject {
                        put("location", report.locationName)
                        put("temperature_c", temp)
                        put("condition", report.conditionText)
                        report.apparentTemperatureC?.let { put("apparent_c", it.roundToInt()) }
                        report.windSpeedKmh?.let { put("wind_kmh", it.roundToInt()) }
                    }
                )
            }

            is WeatherResult.NetworkRequired -> noConnection(result.reason)

            is WeatherResult.ConfigurationRequired -> ToolExecutionResult.failure(
                summary = "Погодный провайдер не настроен: ${result.reason}",
                error = "CONFIGURATION_REQUIRED"
            )

            is WeatherResult.LocationNotFound -> ToolExecutionResult.failure(
                summary = "Не удалось определить место «${result.query}»",
                error = "LOCATION_NOT_FOUND"
            )

            is WeatherResult.Error -> ToolExecutionResult.failure(
                summary = "Не удалось получить погоду: ${result.reason}",
                error = "WEATHER_ERROR"
            )
        }
    }

    /** Первое известное место, которое нашлось на карте. Без сети чужой город не найти — пробуем следующее. */
    private suspend fun knownPoint(guess: Boolean): Pair<GeoPoint, KnownPlace.Source>? = knownPlaces.candidates()
        .filter { guess || it.source != KnownPlace.Source.TIME_ZONE }
        .mapNotNull { place ->
            try {
                weatherProvider.geocode(place.name)?.let { it to place.source }
            } catch (_: IOException) {
                null
            }
        }
        .firstOrNull()

    private fun noConnection(reason: String) = ToolExecutionResult.failure(
        summary = "Погода не загрузилась: $reason",
        error = "NETWORK_REQUIRED"
    )

    private fun dayName(daysAhead: Int, date: LocalDate): String = when (daysAhead) {
        1 -> "завтра"
        2 -> "послезавтра"
        else -> date.format(DAY_NAME)
    }

    private suspend fun safeForecast(point: GeoPoint, day: LocalDate?): WeatherResult = try {
        if (day == null) weatherProvider.forecast(point) else weatherProvider.forecastDay(point, day)
    } catch (e: IOException) {
        WeatherResult.NetworkRequired(e.connectionReason())
    }

    private fun isCurrentLocationKeyword(value: String): Boolean {
        val v = value.lowercase()
        return v in setOf(
            "current_location", "current", "здесь", "тут", "рядом",
            "текущее местоположение", "мое местоположение", "моё местоположение"
        )
    }

    private companion object {
        const val MAX_DAYS_AHEAD = 7
        val DAY_NAME: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale("ru"))
    }
}
