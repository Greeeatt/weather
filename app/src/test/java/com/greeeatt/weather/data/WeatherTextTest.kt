package com.greeeatt.weather.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherTextTest {
    @Test fun mapsWmoWeatherCodesToRussianDescriptions() {
        assertEquals("Ясно", WeatherText.description(0))
        assertEquals("Пасмурно", WeatherText.description(3))
        assertEquals("Туман", WeatherText.description(45))
        assertEquals("Сильный дождь", WeatherText.description(65))
        assertEquals("Сильный снег", WeatherText.description(75))
        assertEquals("Гроза", WeatherText.description(95))
        assertEquals("Нет описания", WeatherText.description(null))
    }

    @Test fun convertsWindSpeedFromKilometersPerHourToMetersPerSecond() {
        assertEquals(10.0, WeatherUnits.metersPerSecond(36.0), 0.0001)
    }

    @Test fun convertsPressureFromHectopascalsToMillimetersOfMercury() {
        assertEquals(760.0, WeatherUnits.millimetersOfMercury(1013.25), 0.01)
    }

    @Test fun mapsWindDirectionToEightSectors() {
        assertEquals("С", WeatherText.windDirection(0.0))
        assertEquals("В", WeatherText.windDirection(90.0))
        assertEquals("Ю", WeatherText.windDirection(180.0))
        assertEquals("З", WeatherText.windDirection(270.0))
        assertEquals("С", WeatherText.windDirection(359.0))
        assertEquals("—", WeatherText.windDirection(null))
    }

    @Test fun classifiesEuropeanAirQualityIndex() {
        assertEquals("Очень хорошее", WeatherText.airQualityLabel(10.0))
        assertEquals("Хорошее", WeatherText.airQualityLabel(30.0))
        assertEquals("Удовлетворительное", WeatherText.airQualityLabel(55.0))
        assertEquals("Плохое", WeatherText.airQualityLabel(70.0))
        assertEquals("Крайне плохое", WeatherText.airQualityLabel(120.0))
    }

    @Test fun valuesOutsideExpectedRangeDoNotCrashWindDirection() {
        assertTrue(WeatherText.windDirection(-720.0).isNotBlank())
        assertTrue(WeatherText.windDirection(1080.0).isNotBlank())
    }
}
