package com.greeeatt.weather.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.zip.GZIPInputStream

class OpenMeteoRepository {
    companion object {
        private const val USER_AGENT = "AetherWeatherTV/1.0 (https://github.com/Greeeatt/weather)"
        private const val TIMEOUT_MS = 12_000
        private const val FORECAST_BASE = "https://api.open-meteo.com/v1/forecast"
        private const val AIR_BASE = "https://air-quality-api.open-meteo.com/v1/air-quality"
        private const val GEOCODING_BASE = "https://geocoding-api.open-meteo.com/v1/search"
    }

    fun searchCities(query: String): List<City> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$GEOCODING_BASE?name=$encoded&count=12&language=ru&format=json"
        val json = getJson(url)
        val results = json.optJSONArray("results") ?: JSONArray()
        return (0 until results.length()).mapNotNull { index ->
            val item = results.optJSONObject(index) ?: return@mapNotNull null
            val name = item.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val latitude = item.doubleOrNull("latitude") ?: return@mapNotNull null
            val longitude = item.doubleOrNull("longitude") ?: return@mapNotNull null
            City(
                name = name,
                country = item.optString("country", ""),
                region = item.optString("admin1", ""),
                latitude = latitude,
                longitude = longitude,
                timezone = item.optString("timezone", "UTC").ifBlank { "UTC" },
                countryCode = item.optString("country_code", "")
            )
        }.distinctBy { it.stableKey() }
    }

    fun downloadWeather(city: City): Pair<String, String?> {
        // Four decimal places are more than sufficient for a city forecast grid point.
        val lat = String.format(Locale.US, "%.4f", city.latitude)
        val lon = String.format(Locale.US, "%.4f", city.longitude)
        val current = "temperature_2m,relative_humidity_2m,dew_point_2m,apparent_temperature,is_day,precipitation,rain,showers,snowfall,weather_code,cloud_cover,pressure_msl,surface_pressure,wind_speed_10m,wind_direction_10m,wind_gusts_10m"
        val hourly = "temperature_2m,relative_humidity_2m,dew_point_2m,apparent_temperature,precipitation_probability,precipitation,rain,showers,snowfall,weather_code,cloud_cover,visibility,pressure_msl,wind_speed_10m,wind_direction_10m,wind_gusts_10m,uv_index"
        val daily = "weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset,daylight_duration,sunshine_duration,uv_index_max,precipitation_sum,rain_sum,snowfall_sum,precipitation_probability_max,wind_speed_10m_max,wind_gusts_10m_max,wind_direction_10m_dominant"
        val forecastUrl = "$FORECAST_BASE?latitude=$lat&longitude=$lon&current=$current&hourly=$hourly&daily=$daily&forecast_days=14&timezone=auto&wind_speed_unit=kmh&precipitation_unit=mm"
        val forecast = getJson(forecastUrl).toString()

        val air = runCatching {
            val airUrl = "$AIR_BASE?latitude=$lat&longitude=$lon&current=european_aqi,us_aqi,pm10,pm2_5,ozone,nitrogen_dioxide,sulphur_dioxide,carbon_monoxide&timezone=auto"
            getJson(airUrl).toString()
        }.getOrNull()
        return forecast to air
    }

    fun parseCached(city: City, envelope: String, receivedAtMillis: Long): WeatherData {
        val root = JSONObject(envelope)
        val forecast = root.optJSONObject("forecast") ?: throw IllegalArgumentException("В кэше нет прогноза")
        val air = root.optJSONObject("air")
        return parseForecast(city, forecast, air, receivedAtMillis)
    }

    fun makeCacheEnvelope(forecastJson: String, airJson: String?): String {
        val root = JSONObject()
        root.put("forecast", JSONObject(forecastJson))
        root.put("air", if (airJson == null) JSONObject.NULL else JSONObject(airJson))
        return root.toString()
    }

    private fun getJson(url: String): JSONObject {
        var lastError: Exception? = null
        repeat(2) { attempt ->
            try {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("Accept-Encoding", "gzip")
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.useCaches = true
                try {
                    val status = connection.responseCode
                    if (status !in 200..299) {
                        val errorText = connection.errorStream?.use { readStream(it, connection.contentEncoding) }.orEmpty()
                        val exception = ApiException(status, errorText.take(180))
                        if (status >= 500 && attempt == 0) {
                            lastError = exception
                            Thread.sleep(650)
                            return@repeat
                        }
                        throw exception
                    }
                    val body = connection.inputStream.use { readStream(it, connection.contentEncoding) }
                    return JSONObject(body)
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                lastError = e
                if (e is ApiException && e.statusCode < 500) throw e
                if (attempt == 0) Thread.sleep(650)
            }
        }
        throw lastError ?: IllegalStateException("Не удалось получить ответ погодного сервиса")
    }

    private fun readStream(input: InputStream, encoding: String?): String {
        val stream = if (encoding?.contains("gzip", ignoreCase = true) == true) GZIPInputStream(input) else input
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            buildString { while (true) append(reader.readLine() ?: break) }
        }
    }

    private fun parseForecast(city: City, root: JSONObject, airRoot: JSONObject?, receivedAtMillis: Long): WeatherData {
        val currentJson = root.optJSONObject("current")
        val current = currentJson?.let {
            CurrentWeather(
                time = it.optString("time", ""),
                temperature = it.doubleOrNull("temperature_2m"),
                feelsLike = it.doubleOrNull("apparent_temperature"),
                humidity = it.doubleOrNull("relative_humidity_2m"),
                dewPoint = it.doubleOrNull("dew_point_2m"),
                isDay = it.intOrNull("is_day")?.let { value -> value == 1 },
                precipitation = it.doubleOrNull("precipitation"),
                rain = it.doubleOrNull("rain"),
                showers = it.doubleOrNull("showers"),
                snowfall = it.doubleOrNull("snowfall"),
                weatherCode = it.intOrNull("weather_code"),
                cloudCover = it.doubleOrNull("cloud_cover"),
                pressure = it.doubleOrNull("pressure_msl"),
                surfacePressure = it.doubleOrNull("surface_pressure"),
                windSpeed = it.doubleOrNull("wind_speed_10m"),
                windDirection = it.doubleOrNull("wind_direction_10m"),
                windGusts = it.doubleOrNull("wind_gusts_10m")
            )
        }

        val hourlyObject = root.optJSONObject("hourly") ?: JSONObject()
        val hourlyTimes = hourlyObject.optJSONArray("time") ?: JSONArray()
        val hourly = (0 until hourlyTimes.length()).mapNotNull { index ->
            val time = hourlyTimes.stringAt(index) ?: return@mapNotNull null
            HourlyWeather(
                time = time,
                temperature = hourlyObject.optJSONArray("temperature_2m")?.doubleAt(index),
                feelsLike = hourlyObject.optJSONArray("apparent_temperature")?.doubleAt(index),
                humidity = hourlyObject.optJSONArray("relative_humidity_2m")?.doubleAt(index),
                dewPoint = hourlyObject.optJSONArray("dew_point_2m")?.doubleAt(index),
                precipitationProbability = hourlyObject.optJSONArray("precipitation_probability")?.doubleAt(index),
                precipitation = hourlyObject.optJSONArray("precipitation")?.doubleAt(index),
                rain = hourlyObject.optJSONArray("rain")?.doubleAt(index),
                showers = hourlyObject.optJSONArray("showers")?.doubleAt(index),
                snowfall = hourlyObject.optJSONArray("snowfall")?.doubleAt(index),
                weatherCode = hourlyObject.optJSONArray("weather_code")?.intAt(index),
                cloudCover = hourlyObject.optJSONArray("cloud_cover")?.doubleAt(index),
                visibility = hourlyObject.optJSONArray("visibility")?.doubleAt(index)?.div(1000.0),
                pressure = hourlyObject.optJSONArray("pressure_msl")?.doubleAt(index),
                windSpeed = hourlyObject.optJSONArray("wind_speed_10m")?.doubleAt(index),
                windDirection = hourlyObject.optJSONArray("wind_direction_10m")?.doubleAt(index),
                windGusts = hourlyObject.optJSONArray("wind_gusts_10m")?.doubleAt(index),
                uvIndex = hourlyObject.optJSONArray("uv_index")?.doubleAt(index)
            )
        }

        val dailyObject = root.optJSONObject("daily") ?: JSONObject()
        val dailyTimes = dailyObject.optJSONArray("time") ?: JSONArray()
        val daily = (0 until dailyTimes.length()).mapNotNull { index ->
            val date = dailyTimes.stringAt(index) ?: return@mapNotNull null
            DailyWeather(
                date = date,
                weatherCode = dailyObject.optJSONArray("weather_code")?.intAt(index),
                maximum = dailyObject.optJSONArray("temperature_2m_max")?.doubleAt(index),
                minimum = dailyObject.optJSONArray("temperature_2m_min")?.doubleAt(index),
                sunrise = dailyObject.optJSONArray("sunrise")?.stringAt(index),
                sunset = dailyObject.optJSONArray("sunset")?.stringAt(index),
                daylightSeconds = dailyObject.optJSONArray("daylight_duration")?.doubleAt(index),
                sunshineSeconds = dailyObject.optJSONArray("sunshine_duration")?.doubleAt(index),
                uvMaximum = dailyObject.optJSONArray("uv_index_max")?.doubleAt(index),
                precipitation = dailyObject.optJSONArray("precipitation_sum")?.doubleAt(index),
                rain = dailyObject.optJSONArray("rain_sum")?.doubleAt(index),
                snowfall = dailyObject.optJSONArray("snowfall_sum")?.doubleAt(index),
                precipitationProbability = dailyObject.optJSONArray("precipitation_probability_max")?.doubleAt(index),
                windMaximum = dailyObject.optJSONArray("wind_speed_10m_max")?.doubleAt(index),
                gustMaximum = dailyObject.optJSONArray("wind_gusts_10m_max")?.doubleAt(index),
                windDirection = dailyObject.optJSONArray("wind_direction_10m_dominant")?.doubleAt(index)
            )
        }

        val air = airRoot?.optJSONObject("current")?.let {
            AirQuality(
                europeanAqi = it.doubleOrNull("european_aqi"),
                usAqi = it.doubleOrNull("us_aqi"),
                pm25 = it.doubleOrNull("pm2_5"),
                pm10 = it.doubleOrNull("pm10"),
                ozone = it.doubleOrNull("ozone"),
                nitrogenDioxide = it.doubleOrNull("nitrogen_dioxide"),
                sulphurDioxide = it.doubleOrNull("sulphur_dioxide"),
                carbonMonoxide = it.doubleOrNull("carbon_monoxide")
            )
        }

        return WeatherData(
            city = city,
            timezone = root.optString("timezone", city.timezone).ifBlank { city.timezone },
            receivedAtMillis = receivedAtMillis,
            current = current,
            hourly = hourly,
            daily = daily,
            airQuality = air
        )
    }

    fun parseNetworkResult(city: City, forecastJson: String, airJson: String?, receivedAtMillis: Long): WeatherData {
        val forecast = JSONObject(forecastJson)
        val air = airJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        return parseForecast(city, forecast, air, receivedAtMillis)
    }
}

class ApiException(val statusCode: Int, detail: String) : Exception(
    when (statusCode) {
        429 -> "Превышен лимит запросов погодного сервиса (HTTP 429)"
        401, 403 -> "Доступ к погодному сервису запрещён (HTTP $statusCode)"
        else -> "Ошибка погодного сервиса (HTTP $statusCode)${if (detail.isNotBlank()) ": $detail" else ""}"
    }
)
