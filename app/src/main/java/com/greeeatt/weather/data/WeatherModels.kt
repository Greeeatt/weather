package com.greeeatt.weather.data

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor

data class City(
    val name: String,
    val country: String,
    val region: String,
    val latitude: Double,
    val longitude: Double,
    val timezone: String,
    val countryCode: String = ""
) {
    val subtitle: String
        get() = listOf(region, country).filter { it.isNotBlank() }.distinct().joinToString(", ")

    fun stableKey(): String = "${String.format(java.util.Locale.US, "%.3f", latitude)}_${String.format(java.util.Locale.US, "%.3f", longitude)}"
}

data class CurrentWeather(
    val time: String,
    val temperature: Double?,
    val feelsLike: Double?,
    val humidity: Double?,
    val dewPoint: Double?,
    val isDay: Boolean?,
    val precipitation: Double?,
    val rain: Double?,
    val showers: Double?,
    val snowfall: Double?,
    val weatherCode: Int?,
    val cloudCover: Double?,
    val pressure: Double?,
    val surfacePressure: Double?,
    val windSpeed: Double?,
    val windDirection: Double?,
    val windGusts: Double?
)

data class HourlyWeather(
    val time: String,
    val temperature: Double?,
    val feelsLike: Double?,
    val humidity: Double?,
    val dewPoint: Double?,
    val precipitationProbability: Double?,
    val precipitation: Double?,
    val rain: Double?,
    val showers: Double?,
    val snowfall: Double?,
    val weatherCode: Int?,
    val cloudCover: Double?,
    val visibility: Double?,
    val pressure: Double?,
    val windSpeed: Double?,
    val windDirection: Double?,
    val windGusts: Double?,
    val uvIndex: Double?
)

data class DailyWeather(
    val date: String,
    val weatherCode: Int?,
    val maximum: Double?,
    val minimum: Double?,
    val sunrise: String?,
    val sunset: String?,
    val daylightSeconds: Double?,
    val sunshineSeconds: Double?,
    val uvMaximum: Double?,
    val precipitation: Double?,
    val rain: Double?,
    val snowfall: Double?,
    val precipitationProbability: Double?,
    val windMaximum: Double?,
    val gustMaximum: Double?,
    val windDirection: Double?
)

data class AirQuality(
    val europeanAqi: Double?,
    val usAqi: Double?,
    val pm25: Double?,
    val pm10: Double?,
    val ozone: Double?,
    val nitrogenDioxide: Double?,
    val sulphurDioxide: Double?,
    val carbonMonoxide: Double?
)

data class WeatherData(
    val city: City,
    val timezone: String,
    val receivedAtMillis: Long,
    val current: CurrentWeather?,
    val hourly: List<HourlyWeather>,
    val daily: List<DailyWeather>,
    val airQuality: AirQuality?
)

object WeatherUnits {
    fun metersPerSecond(kilometersPerHour: Double): Double = kilometersPerHour / 3.6

    fun millimetersOfMercury(hectopascals: Double): Double = hectopascals * 0.750061683
}

object WeatherText {
    fun description(code: Int?): String = when (code) {
        0 -> "Ясно"
        1 -> "Преимущественно ясно"
        2 -> "Переменная облачность"
        3 -> "Пасмурно"
        45, 48 -> "Туман"
        51 -> "Слабая морось"
        53 -> "Морось"
        55 -> "Сильная морось"
        56, 57 -> "Ледяная морось"
        61 -> "Небольшой дождь"
        63 -> "Дождь"
        65 -> "Сильный дождь"
        66, 67 -> "Ледяной дождь"
        71 -> "Небольшой снег"
        73 -> "Снег"
        75 -> "Сильный снег"
        77 -> "Снежная крупа"
        80 -> "Кратковременный дождь"
        81 -> "Ливень"
        82 -> "Сильный ливень"
        85 -> "Снегопад"
        86 -> "Сильный снегопад"
        95 -> "Гроза"
        96, 99 -> "Гроза с градом"
        else -> "Нет описания"
    }

    fun icon(code: Int?, isDay: Boolean = true): String = when (code) {
        0 -> if (isDay) "☀" else "☾"
        1 -> if (isDay) "🌤" else "☁"
        2 -> "⛅"
        3 -> "☁"
        45, 48 -> "〰"
        51, 53, 55, 56, 57 -> "☂"
        61, 63, 65, 66, 67, 80, 81, 82 -> "🌧"
        71, 73, 75, 77, 85, 86 -> "❄"
        95, 96, 99 -> "ϟ"
        else -> "◌"
    }

    fun windDirection(degrees: Double?): String {
        if (degrees == null || !degrees.isFinite()) return "—"
        val directions = arrayOf("С", "СВ", "В", "ЮВ", "Ю", "ЮЗ", "З", "СЗ")
        val index = (floor(((degrees % 360.0 + 360.0) % 360.0) / 45.0 + 0.5).toInt()) % 8
        return directions[index]
    }

    fun windDirectionLong(degrees: Double?): String {
        if (degrees == null || !degrees.isFinite()) return "Нет данных"
        val directions = arrayOf(
            "северный", "северо-восточный", "восточный", "юго-восточный",
            "южный", "юго-западный", "западный", "северо-западный"
        )
        val index = (floor(((degrees % 360.0 + 360.0) % 360.0) / 45.0 + 0.5).toInt()) % 8
        return directions[index]
    }

    fun airQualityLabel(aqi: Double?): String {
        if (aqi == null || !aqi.isFinite()) return "Нет данных"
        return when {
            aqi <= 20 -> "Очень хорошее"
            aqi <= 40 -> "Хорошее"
            aqi <= 60 -> "Удовлетворительное"
            aqi <= 80 -> "Плохое"
            aqi <= 100 -> "Очень плохое"
            else -> "Крайне плохое"
        }
    }
}

internal fun JSONObject.doubleOrNull(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    val value = optDouble(key, Double.NaN)
    return value.takeIf { it.isFinite() }
}

internal fun JSONObject.intOrNull(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return optInt(key, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
}

internal fun JSONArray.doubleAt(index: Int): Double? {
    if (index !in 0 until length() || isNull(index)) return null
    val value = optDouble(index, Double.NaN)
    return value.takeIf { it.isFinite() }
}

internal fun JSONArray.intAt(index: Int): Int? {
    if (index !in 0 until length() || isNull(index)) return null
    return optInt(index, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
}

internal fun JSONArray.stringAt(index: Int): String? {
    if (index !in 0 until length() || isNull(index)) return null
    return optString(index).takeIf { it.isNotBlank() && it != "null" }
}
