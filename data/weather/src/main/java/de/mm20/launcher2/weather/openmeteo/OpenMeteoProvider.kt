package de.mm20.launcher2.weather.openmeteo

import android.content.Context
import de.mm20.launcher2.crashreporter.CrashReporter
import de.mm20.launcher2.preferences.weather.WeatherLocation
import de.mm20.launcher2.weather.Forecast
import de.mm20.launcher2.weather.GeocoderWeatherProvider
import de.mm20.launcher2.weather.R
import kotlin.math.roundToInt

internal class OpenMeteoProvider(
    private val context: Context,
) : GeocoderWeatherProvider(context) {
    private val api = OpenMeteoApi()

    override suspend fun getWeatherData(location: WeatherLocation): List<Forecast>? {
        return when (location) {
            is WeatherLocation.LatLon -> getWeatherData(location.lat, location.lon, location.name)
            else -> null
        }
    }

    override suspend fun getWeatherData(lat: Double, lon: Double): List<Forecast>? =
        getWeatherData(lat, lon, getLocationName(lat, lon))

    private suspend fun getWeatherData(lat: Double, lon: Double, name: String): List<Forecast>? {
        val result = runCatching { api.forecast(lat, lon) }.getOrElse {
            CrashReporter.logException(Exception(it))
            return null
        }
        val updateTime = System.currentTimeMillis()
        val forecasts = mutableListOf<Forecast>()

        fun add(
            time: Long, temp: Double?, code: Int?, humidity: Double?, precip: Double?,
            probability: Double?, wind: Double?, dir: Double?, clouds: Double?, pressure: Double?,
            isDay: Int?,
        ) {
            val (icon, textRes) = condition(code ?: return)
            forecasts += Forecast(
                timestamp = time * 1000,
                temperature = (temp ?: return) + 273.15,
                minTemp = temp + 273.15,
                maxTemp = temp + 273.15,
                pressure = pressure,
                humidity = humidity,
                icon = icon,
                condition = context.getString(textRes),
                clouds = clouds?.roundToInt(),
                windSpeed = wind,
                windDirection = dir,
                precipitation = precip,
                night = isDay == 0,
                location = name,
                provider = "Open-Meteo",
                providerUrl = "https://open-meteo.com/",
                precipProbability = probability?.roundToInt(),
                updateTime = updateTime,
            )
        }

        val cur = result.current
        if (cur != null) {
            add(cur.time, cur.temperature, cur.weatherCode, cur.humidity, cur.precipitation, null,
                cur.windSpeed, cur.windDirection, cur.cloudCover, cur.pressure, cur.isDay)
        }
        val h = result.hourly ?: return forecasts.takeIf { it.isNotEmpty() }
        for (i in h.time.indices) {
            if (cur != null && h.time[i] <= cur.time) continue
            add(h.time[i], h.temperature.getOrNull(i), h.weatherCode.getOrNull(i),
                h.humidity.getOrNull(i), h.precipitation.getOrNull(i),
                h.precipProbability.getOrNull(i), h.windSpeed.getOrNull(i),
                h.windDirection.getOrNull(i), h.cloudCover.getOrNull(i),
                h.pressure.getOrNull(i), h.isDay.getOrNull(i))
        }
        return forecasts.takeIf { it.isNotEmpty() }
    }

    // WMO weather interpretation codes
    private fun condition(code: Int): Pair<Int, Int> = when (code) {
        0 -> Forecast.CLEAR to R.string.weather_condition_clearsky
        1 -> Forecast.CLEAR to R.string.weather_condition_fair
        2 -> Forecast.PARTLY_CLOUDY to R.string.weather_condition_partlycloudy
        3 -> Forecast.OVERCAST to R.string.weather_condition_cloudy
        45, 48 -> Forecast.FOG to R.string.weather_condition_fog
        51, 53, 56, 61, 80 -> Forecast.LIGHT_RAIN to R.string.weather_condition_lightrain
        55, 63, 81 -> Forecast.RAIN to R.string.weather_condition_rain
        65, 82 -> Forecast.HEAVY_RAIN to R.string.weather_condition_heavyrain
        57, 66, 67 -> Forecast.SLEET to R.string.weather_condition_sleet
        71, 77, 85 -> Forecast.SNOW to R.string.weather_condition_lightsnow
        73 -> Forecast.SNOW to R.string.weather_condition_snow
        75, 86 -> Forecast.SNOW to R.string.weather_condition_heavysnow
        95 -> Forecast.THUNDERSTORM to R.string.weather_condition_thunderstorm
        96, 99 -> Forecast.HAIL to R.string.weather_condition_hail
        else -> Forecast.UNKNOWN to R.string.weather_condition_cloudy
    }

    companion object {
        internal const val Id = "openmeteo"
    }
}
