package com.car.dash

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class WeatherEffectKind(val id: Int, val label: String) {
    AUTO_LIVE(0, "Live"),
    NONE(1, "Clear"),
    FOG(2, "Fog"),
    CLOUDY(3, "Clouds"),
    RAIN(4, "Rain"),
    STORM(5, "Storm"),
    CLEAR_NIGHT(6, "Night");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: AUTO_LIVE
    }
}

data class DailyForecastItem(
    val dayLabel: String,
    val condition: String,
    val wmoCode: Int,
    val minC: Int,
    val maxC: Int,
    val rainProbPct: Int
)

data class WeatherSnapshot(
    val lat: Double,
    val lon: Double,
    val tempC: Int,
    val feelsLikeC: Int,
    val humidityPct: Int,
    val windKmh: Int,
    val wmoCode: Int,
    val isDay: Boolean,
    val conditionLabel: String,
    val effectKind: WeatherEffectKind,
    val forecast7Days: List<DailyForecastItem>,
    val fetchedAtMs: Long
)

object WeatherManager {
    @Volatile
    var latest: WeatherSnapshot? = null
        private set

    private const val REFRESH_MS = 15 * 60 * 1000L
    private const val REFRESH_KM = 5.0

    fun wmoToLabelAndEffect(code: Int, isDay: Boolean): Pair<String, WeatherEffectKind> = when (code) {
        0 -> (if (isDay) "Clear Sky" else "Clear Night") to (if (isDay) WeatherEffectKind.NONE else WeatherEffectKind.CLEAR_NIGHT)
        1 -> (if (isDay) "Mainly Clear" else "Mostly Clear") to (if (isDay) WeatherEffectKind.NONE else WeatherEffectKind.CLEAR_NIGHT)
        2 -> "Partly Cloudy" to WeatherEffectKind.CLOUDY
        3 -> "Overcast" to WeatherEffectKind.CLOUDY
        45 -> "Fog" to WeatherEffectKind.FOG
        48 -> "Dense Fog" to WeatherEffectKind.FOG
        51, 53, 55, 56, 57 -> "Drizzle" to WeatherEffectKind.RAIN
        61, 63, 66 -> "Rain" to WeatherEffectKind.RAIN
        65, 67, 80, 81, 82 -> "Heavy Rain" to WeatherEffectKind.RAIN
        71, 73, 75, 77, 85, 86 -> "Snow" to WeatherEffectKind.FOG
        95, 96, 99 -> "Thunderstorm" to WeatherEffectKind.STORM
        else -> "Clear" to WeatherEffectKind.NONE
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    suspend fun fetchIfNeeded(lat: Double, lon: Double, force: Boolean = false): WeatherSnapshot? =
        withContext(Dispatchers.IO) {
            val cur = latest
            val now = System.currentTimeMillis()
            if (!force && cur != null) {
                val ageOk = (now - cur.fetchedAtMs) < REFRESH_MS
                val distOk = haversineKm(cur.lat, cur.lon, lat, lon) < REFRESH_KM
                if (ageOk && distOk) return@withContext cur
            }
            try {
                val url = String.format(
                    Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                        "&current=temperature_2m,relative_humidity_2m,apparent_temperature,is_day,weather_code,wind_speed_10m" +
                        "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                        "&timezone=auto&forecast_days=7",
                    lat, lon
                )
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", TurboNetwork.CHROME_MOBILE_UA)
                    .build()
                TurboNetwork.backgroundClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext cur
                    val body = resp.body?.string().orEmpty()
                    if (body.isBlank()) return@withContext cur
                    val root = JSONObject(body)
                    val c = root.optJSONObject("current") ?: return@withContext cur
                    val tempC = kotlin.math.round(c.optDouble("temperature_2m", 24.0)).toInt()
                    val feelsC = kotlin.math.round(c.optDouble("apparent_temperature", tempC.toDouble())).toInt()
                    val hum = c.optInt("relative_humidity_2m", 50)
                    val wind = kotlin.math.round(c.optDouble("wind_speed_10m", 0.0)).toInt()
                    val isDay = c.optInt("is_day", 1) == 1
                    val wmo = c.optInt("weather_code", 0)
                    val (label, eff) = wmoToLabelAndEffect(wmo, isDay)

                    val daily = root.optJSONObject("daily")
                    val days = mutableListOf<DailyForecastItem>()
                    if (daily != null) {
                        val times = daily.optJSONArray("time")
                        val codes = daily.optJSONArray("weather_code")
                        val maxs = daily.optJSONArray("temperature_2m_max")
                        val mins = daily.optJSONArray("temperature_2m_min")
                        val probs = daily.optJSONArray("precipitation_probability_max")
                        val inFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                        val outFmt = SimpleDateFormat("EEE", Locale.US)
                        val count = minOf(7, times?.length() ?: 0)
                        for (i in 0 until count) {
                            val rawDate = times?.optString(i).orEmpty()
                            val dayLbl = when (i) {
                                0 -> "Today"
                                1 -> "Tomorrow"
                                else -> try {
                                    val d = inFmt.parse(rawDate)
                                    if (d != null) outFmt.format(d) else rawDate
                                } catch (_: Exception) {
                                    val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, i) }
                                    outFmt.format(cal.time)
                                }
                            }
                            val dc = codes?.optInt(i, 0) ?: 0
                            val (dLabel, _) = wmoToLabelAndEffect(dc, true)
                            val mx = kotlin.math.round(maxs?.optDouble(i, tempC.toDouble()) ?: tempC.toDouble()).toInt()
                            val mn = kotlin.math.round(mins?.optDouble(i, tempC.toDouble()) ?: tempC.toDouble()).toInt()
                            val pr = probs?.optInt(i, 0) ?: 0
                            days.add(DailyForecastItem(dayLbl, dLabel, dc, mn, mx, pr))
                        }
                    }

                    val snap = WeatherSnapshot(
                        lat = lat,
                        lon = lon,
                        tempC = tempC,
                        feelsLikeC = feelsC,
                        humidityPct = hum,
                        windKmh = wind,
                        wmoCode = wmo,
                        isDay = isDay,
                        conditionLabel = label,
                        effectKind = eff,
                        forecast7Days = days,
                        fetchedAtMs = now
                    )
                    latest = snap
                    snap
                }
            } catch (_: Exception) {
                cur
            }
        }
}
