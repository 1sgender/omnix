package com.omnix.assistant.agent.weather

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetNorwayWeatherProviderTest {

    private val json = Json { ignoreUnknownKeys = true }

    private val body = """
        {"type":"Feature","properties":{"timeseries":[
          {"time":"2026-12-11T09:00:00Z","data":{
            "instant":{"details":{"air_temperature":12.4,"wind_speed":3.5,"relative_humidity":40.1}},
            "next_1_hours":{"summary":{"symbol_code":"partlycloudy_day"}},
            "next_6_hours":{"summary":{"symbol_code":"rain"}}}},
          {"time":"2026-12-11T10:00:00Z","data":{"instant":{"details":{"air_temperature":13.0}}}}
        ]}}
    """.trimIndent()

    @Test
    fun `nearest hour is parsed`() {
        val result = MetNorwayWeatherProvider.parse(json, body, "Ашхабад") as WeatherResult.Success
        assertEquals("Ашхабад", result.report.locationName)
        assertEquals(12.4, result.report.temperatureC, 0.001)
        assertEquals(12.6, result.report.windSpeedKmh!!, 0.001)
        assertEquals("переменная облачность", result.report.conditionText)
        assertNull(result.report.apparentTemperatureC)
    }

    @Test
    fun `broken answers are errors, not invented weather`() {
        assertTrue(MetNorwayWeatherProvider.parse(json, "{}", "X") is WeatherResult.Error)
        assertTrue(MetNorwayWeatherProvider.parse(json, "not json", "X") is WeatherResult.Error)
        val noTemp = """{"properties":{"timeseries":[{"data":{"instant":{"details":{}}}}]}}"""
        assertTrue(MetNorwayWeatherProvider.parse(json, noTemp, "X") is WeatherResult.Error)
    }

    @Test
    fun `symbol codes in russian`() {
        assertEquals("ясно", MetNorwayWeatherProvider.describeSymbol("clearsky_night"))
        assertEquals("небольшой дождь", MetNorwayWeatherProvider.describeSymbol("lightrain"))
        assertEquals("ливень", MetNorwayWeatherProvider.describeSymbol("rainshowers_day"))
        assertEquals("гроза", MetNorwayWeatherProvider.describeSymbol("heavyrainandthunder"))
        assertEquals("мокрый снег", MetNorwayWeatherProvider.describeSymbol("sleet"))
        assertEquals("погодные условия неизвестны", MetNorwayWeatherProvider.describeSymbol(null))
    }

    @Test
    fun `turkmen cities without a geocoder`() {
        assertEquals("Ашхабад", TurkmenCities.find("Ашхабаде")?.displayName)
        assertEquals("Ашхабад", TurkmenCities.find("Aşgabat")?.displayName)
        assertEquals("Мары", TurkmenCities.find("мары")?.displayName)
        assertEquals("Туркменабат", TurkmenCities.find("Türkmenabat")?.displayName)
        assertNull(TurkmenCities.find("Берлин"))
        assertNull(TurkmenCities.find("марс"))
    }
}
