package com.omnix.assistant.agent.tools

import com.omnix.assistant.agent.location.KnownPlace
import com.omnix.assistant.agent.location.KnownPlaces
import com.omnix.assistant.agent.location.LocationProvider
import com.omnix.assistant.agent.location.LocationResult
import com.omnix.assistant.agent.model.ToolExecutionStatus
import com.omnix.assistant.agent.tools.intelligence.WeatherTool
import com.omnix.assistant.agent.weather.GeoPoint
import com.omnix.assistant.agent.weather.WeatherProvider
import com.omnix.assistant.agent.weather.WeatherReport
import com.omnix.assistant.agent.weather.WeatherResult
import com.omnix.assistant.core.network.NetworkMonitor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import java.time.LocalDate

/**
 * Тесты WeatherTool.
 *
 * Главное требование: НИКАКОГО захардкоженного города. Локация — параметр:
 *   weather()                → текущее местоположение
 *   weather(location=Берлин) → явный город
 * Если местоположения нет и город не назван — честный отказ, а не фейковая погода.
 */
class WeatherToolTest {

    private class FakeNetworkMonitor(private val online: Boolean = true) : NetworkMonitor {
        override val isOnline: Flow<Boolean> = flowOf(online)
        override fun isCurrentlyOnline(): Boolean = online
    }

    private class FakeWeatherProvider(
        private val geocodeResult: GeoPoint? = GeoPoint(52.52, 13.40, "Берлин"),
        private val forecastResult: (GeoPoint) -> WeatherResult = { point ->
            WeatherResult.Success(
                WeatherReport(point.displayName, 21.0, 19.0, 10.0, "ясно")
            )
        }
    ) : WeatherProvider {
        var geocodedQuery: String? = null
            private set
        var forecastPoint: GeoPoint? = null
            private set

        override suspend fun geocode(query: String): GeoPoint? {
            geocodedQuery = query
            return geocodeResult
        }

        override suspend fun forecast(point: GeoPoint): WeatherResult {
            forecastPoint = point
            return forecastResult(point)
        }
    }

    private class FakeLocationProvider(
        private val result: LocationResult
    ) : LocationProvider {
        override suspend fun currentLocation(): LocationResult = result
    }

    private fun tool(
        location: LocationResult = LocationResult.Available(55.75, 37.62, "Москва"),
        provider: WeatherProvider = FakeWeatherProvider(),
        online: Boolean = true,
        known: List<KnownPlace> = emptyList()
    ) = WeatherTool(FakeLocationProvider(location), KnownPlaces { known.asFlow() }, provider, FakeNetworkMonitor(online))

    private fun mapOf(vararg places: String) = object : WeatherProvider {
        val asked = mutableListOf<String>()
        override suspend fun geocode(query: String): GeoPoint? {
            asked += query
            return if (query in places) GeoPoint(37.96, 58.32, query) else null
        }

        override suspend fun forecast(point: GeoPoint) =
            WeatherResult.Success(WeatherReport(point.displayName, 9.0, 7.0, 10.0, "ясно"))
    }

    /** 23.12, 07:00: геолокация выключена, а город уже звучал в разговорах. */
    @Test
    fun `no coordinates - the city from memory is used and later guesses are not even tried`() = runBlocking {
        val map = mapOf("Ашхабад", "Мары")
        val known = listOf(KnownPlace("Ашхабад", KnownPlace.Source.MEMORY), KnownPlace("Мары", KnownPlace.Source.TALK))
        val result = tool(location = LocationResult.Unavailable("нет фиксации"), provider = map, known = known)
            .execute(JsonObject(emptyMap()))

        assertEquals(ToolExecutionStatus.SUCCESS, result.status)
        assertTrue(result.summary.startsWith("Ашхабад: ясно"))
        assertEquals(listOf("Ашхабад"), map.asked)
    }

    @Test
    fun `a city that is not on the map gives way to the next one`() = runBlocking {
        val known = listOf(KnownPlace("Дальний хутор", KnownPlace.Source.MEMORY), KnownPlace("Ashgabat", KnownPlace.Source.TIME_ZONE))
        val result = tool(location = LocationResult.Unavailable("нет фиксации"), provider = mapOf("Ashgabat"), known = known)
            .execute(JsonObject(emptyMap()))

        assertEquals(ToolExecutionStatus.SUCCESS, result.status)
        assertTrue("догадка названа догадкой: ${result.summary}", result.summary.contains("по часовому поясу"))
    }

    @Test
    fun `without permission memory answers but a time zone guess still asks for it`() = runBlocking {
        val denied = LocationResult.PermissionRequired(listOf("android.permission.ACCESS_FINE_LOCATION"))
        val map = mapOf("Ашхабад", "Ashgabat")
        val fromMemory = tool(location = denied, provider = map, known = listOf(KnownPlace("Ашхабад", KnownPlace.Source.MEMORY)))
        val guess = tool(location = denied, provider = map, known = listOf(KnownPlace("Ashgabat", KnownPlace.Source.TIME_ZONE)))

        assertEquals(ToolExecutionStatus.SUCCESS, fromMemory.execute(JsonObject(emptyMap())).status)
        assertEquals(ToolExecutionStatus.PERMISSION_REQUIRED, guess.execute(JsonObject(emptyMap())).status)
    }

    @Test
    fun `named location is geocoded and used`() = runBlocking {
        val provider = FakeWeatherProvider()
        val result = tool(provider = provider).execute(buildJsonObject { put("location", "Берлин") })

        assertEquals(ToolExecutionStatus.SUCCESS, result.status)
        assertEquals("Берлин", provider.geocodedQuery)
        assertTrue(result.summary.contains("Берлин"))
        assertTrue(result.summary.contains("21"))
    }

    /** Прогноз «сейчас» на вопрос про завтра — тоже выдумка. */
    @Test
    fun `tomorrow asks for the forecast of that day`() = runBlocking {
        val provider = object : WeatherProvider {
            var day: LocalDate? = null
            override suspend fun geocode(query: String) = GeoPoint(37.96, 58.32, "Ашхабад")
            override suspend fun forecast(point: GeoPoint): WeatherResult = error("спросили погоду на сейчас")
            override suspend fun forecastDay(point: GeoPoint, date: LocalDate): WeatherResult {
                day = date
                return WeatherResult.Success(WeatherReport(point.displayName, 11.0, null, 14.0, "ясно", minTemperatureC = 2.0))
            }
        }
        val result = tool(provider = provider).execute(
            buildJsonObject {
                put("location", "Ашхабад")
                put("days_ahead", 1)
            }
        )

        assertEquals("Ашхабад, завтра: ясно, от 2 до 11°C, ветер до 14 км/ч", result.summary)
        assertEquals(LocalDate.now().plusDays(1), provider.day)
    }

    @Test
    fun `a day without a forecast is refused, not replaced by today`() = runBlocking {
        val far = tool().execute(buildJsonObject { put("days_ahead", 30) })
        val unsupported = tool().execute(buildJsonObject { put("days_ahead", 3) })

        assertEquals(ToolExecutionStatus.FAILURE, far.status)
        assertEquals(ToolExecutionStatus.FAILURE, unsupported.status)
    }

    @Test
    fun `no location parameter uses current device location`() = runBlocking {
        val provider = FakeWeatherProvider()
        val result = tool(provider = provider).execute(JsonObject(emptyMap()))

        assertEquals(ToolExecutionStatus.SUCCESS, result.status)
        assertNull("Current location must not be geocoded by name", provider.geocodedQuery)
        assertEquals(55.75, provider.forecastPoint?.latitude ?: 0.0, 0.001)
        assertTrue(result.summary.contains("Москва"))
    }

    @Test
    fun `current location keywords use device location`() = runBlocking {
        val provider = FakeWeatherProvider()
        tool(provider = provider).execute(buildJsonObject { put("location", "здесь") })
        assertNull(provider.geocodedQuery)
    }

    @Test
    fun `missing location permission returns PERMISSION_REQUIRED not fake weather`() = runBlocking {
        val result = tool(
            location = LocationResult.PermissionRequired(listOf("android.permission.ACCESS_FINE_LOCATION"))
        ).execute(JsonObject(emptyMap()))

        assertEquals(ToolExecutionStatus.PERMISSION_REQUIRED, result.status)
        assertEquals(listOf("android.permission.ACCESS_FINE_LOCATION"), result.missingPermissions)
    }

    @Test
    fun `unavailable location asks for a city instead of inventing one`() = runBlocking {
        val result = tool(location = LocationResult.Unavailable("GPS выключен"))
            .execute(JsonObject(emptyMap()))

        assertNotEquals(ToolExecutionStatus.SUCCESS, result.status)
        assertEquals("LOCATION_UNAVAILABLE", result.error)
        assertTrue(result.summary.contains("город", ignoreCase = true))
    }

    @Test
    fun `offline returns NETWORK_REQUIRED`() = runBlocking {
        val result = tool(online = false).execute(JsonObject(emptyMap()))

        assertNotEquals(ToolExecutionStatus.SUCCESS, result.status)
        assertEquals("NETWORK_REQUIRED", result.error)
    }

    @Test
    fun `unknown city is reported as not found`() = runBlocking {
        val provider = FakeWeatherProvider(geocodeResult = null)
        val result = tool(provider = provider).execute(buildJsonObject { put("location", "Нетакогогорода") })

        assertEquals("LOCATION_NOT_FOUND", result.error)
    }

    @Test
    fun `a slow connection is not called an unknown city`() = runBlocking {
        val slow = object : WeatherProvider {
            override suspend fun geocode(query: String): GeoPoint? = throw SocketTimeoutException("timeout")
            override suspend fun forecast(point: GeoPoint): WeatherResult = error("не должен вызываться")
        }

        val result = tool(provider = slow).execute(buildJsonObject { put("location", "Берлин") })

        assertEquals("NETWORK_REQUIRED", result.error)
        assertEquals("Погода не загрузилась: связь слишком медленная, попробуйте ещё раз", result.summary)
    }

    @Test
    fun `provider network failure is surfaced honestly`() = runBlocking {
        val provider = FakeWeatherProvider(
            forecastResult = { WeatherResult.NetworkRequired("таймаут") }
        )
        val result = tool(provider = provider).execute(JsonObject(emptyMap()))

        assertNotEquals(ToolExecutionStatus.SUCCESS, result.status)
        assertEquals("NETWORK_REQUIRED", result.error)
    }

    @Test
    fun `no hardcoded city appears in tool metadata`() {
        val t = tool()
        assertFalse(t.description.contains("Ашхабад"))
        assertFalse(t.description.contains("Ashgabat"))
        assertTrue(t.parametersSchema.toString().contains("location"))
    }
}
