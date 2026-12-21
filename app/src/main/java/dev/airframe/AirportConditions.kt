package dev.airframe

import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.xml.parsers.SAXParserFactory
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

@Serializable
data class WeatherObservation(
    val station: String,
    val observed: Long,
    val celsius: Double?,
    val windKt: Int?,
    val windFrom: String,
    val visibility: String,
    val condition: String,
    val raw: String,
    val forecast: String,
    val checked: Long,
) {
    fun temperature(metric: Boolean) =
        celsius
            ?.let { if (metric) "${it.roundToInt()}°C" else "${(it*1.8+32).roundToInt()}°F" }
            .orEmpty()

    fun wind(): String =
        when (windKt) {
            null -> ""
            0 -> "Calm"
            else ->
                "$windKt kt" +
                    when {
                        (windFrom.toIntOrNull() ?: -1) in 1..360 -> " from $windFrom°"
                        windFrom == "VRB" -> " variable"
                        else -> ""
                    }
        }
}

@Serializable data class TrafficNotice(val title: String, val reason: String, val details: String)

@Serializable
data class TrafficReport(val published: Long, val checked: Long, val notices: List<TrafficNotice>)

@Serializable
data class Conditions(val weather: WeatherObservation? = null, val traffic: TrafficReport? = null) {
    val latestCheck
        get() = maxOf(weather?.checked ?: 0, traffic?.checked ?: 0)
}

object ConditionsParser {
    fun weather(data: String, station: String, checked: Long): WeatherObservation? {
        if (data.isBlank()) return null
        return Json.parseToJsonElement(data)
            .jsonArray
            .mapNotNull { item ->
                val row = item.jsonObject
                fun value(name: String) =
                    row[name]?.jsonPrimitive?.contentOrNull?.trim()?.take(4000).orEmpty()
                if (value("icaoId") != station) return@mapNotNull null
                val reported = value("obsTime").toLongOrNull() ?: return@mapNotNull null
                if (reported !in 1..(checked / 1000 + 1800)) return@mapNotNull null
                val sky =
                    when (value("cover")) {
                        "SKC",
                        "CAVOK",
                        "CLR",
                        "NSC" -> "Clear"
                        "FEW" -> "Few clouds"
                        "SCT" -> "Scattered clouds"
                        "BKN" -> "Broken clouds"
                        "OVC" -> "Overcast"
                        "VV" -> "Obscured"
                        else -> ""
                    }
                val phenomena =
                    value("wxString")
                        .split(' ')
                        .mapNotNull {
                            when {
                                "TS" in it -> "Thunderstorms"
                                "FZRA" in it -> "Freezing rain"
                                "SN" in it -> "Snow"
                                "RA" in it -> "Rain"
                                "DZ" in it -> "Drizzle"
                                "FG" in it -> "Fog"
                                "BR" in it -> "Mist"
                                "HZ" in it -> "Haze"
                                else -> null
                            }
                        }
                        .distinct()
                        .joinToString(", ")
                WeatherObservation(
                    station,
                    reported * 1000,
                    value("temp").toDoubleOrNull()?.takeIf { it in -100.0..70.0 },
                    value("wspd").toIntOrNull()?.takeIf { it in 0..300 },
                    value("wdir"),
                    value("visib"),
                    phenomena.ifBlank { sky },
                    value("rawOb"),
                    value("rawTaf"),
                    checked,
                )
            }
            .maxByOrNull { it.observed }
    }

    data class NationalTraffic(
        val published: Long,
        val byAirport: Map<String, List<TrafficNotice>>,
    )

    fun nationalTraffic(document: String): NationalTraffic {
        // The feed only requires element text. Reject any document type or entity definitions.
        require(
            !document.contains("<!DOCTYPE", true) &&
                !document.contains("<!ENTITY", true) &&
                '\u0000' !in document
        )
        val airports = mutableMapOf<String, MutableList<TrafficNotice>>()
        var stamp = 0L
        var root = false
        val handler =
            object : DefaultHandler() {
                var text = StringBuilder()
                var fields = mutableMapOf<String, String>()
                var current = ""
                var depth = 0
                val recognized = setOf("Program", "Ground_Delay", "Delay", "Airport")

                override fun startElement(
                    uri: String?,
                    local: String?,
                    name: String,
                    attrs: Attributes,
                ) {
                    if (++depth == 1) root = name == "AIRPORT_STATUS_INFORMATION"
                    require(depth <= 16)
                    if (name in recognized) {
                        current = name
                        fields.clear()
                    }
                    if (name == "Arrival_Departure")
                        fields["Type"] = attrs.getValue("Type").orEmpty()
                    text.setLength(0)
                }

                override fun characters(chars: CharArray, start: Int, length: Int) {
                    text.append(chars, start, length)
                }

                override fun endElement(uri: String?, local: String?, name: String) {
                    depth--
                    val content = text.toString().trim().take(1600)
                    if (name == "Update_Time") {
                        val format =
                            DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss yyyy z", Locale.US)
                        stamp =
                            ZonedDateTime.parse(content.replace(Regex(" +"), " "), format)
                                .toInstant()
                                .toEpochMilli()
                    }
                    if (current.isNotEmpty() && content.isNotBlank()) fields[name] = content
                    if (name == current) {
                        val airport = fields["ARPT"].orEmpty()
                        val title =
                            when (name) {
                                "Program" -> "Ground stop"
                                "Ground_Delay" -> "Ground delay program"
                                "Delay" ->
                                    fields["Type"].orEmpty().ifBlank { "Airport" } + " delays"
                                else -> "Airport restriction"
                            }
                        val components =
                            listOf(
                                "Min" to "Min",
                                "Avg" to "Avg",
                                "Max" to "Max",
                                "Trend" to "",
                                "End_Time" to "Until",
                                "Start" to "From",
                                "Reopen" to "Until",
                            )
                        val details =
                            components
                                .mapNotNull { (field, label) ->
                                    fields[field]?.let { "$label $it".trim() }
                                }
                                .joinToString(" · ")
                        if (airport.matches(Regex("[A-Z0-9]{3,4}")))
                            airports
                                .getOrPut(airport) { mutableListOf() }
                                .add(TrafficNotice(title, fields["Reason"].orEmpty(), details))
                        current = ""
                    }
                    text.setLength(0)
                }
            }
        SAXParserFactory.newInstance()
            .apply {
                isValidating = false
                isNamespaceAware = false
            }
            .newSAXParser()
            .parse(document.byteInputStream(), handler)
        require(root && stamp > 0)
        return NationalTraffic(stamp, airports)
    }
}

internal fun Airport.canCheckWeather() = icao.matches(Regex("[A-Z]{4}"))

internal fun Airport.faaArea() = country in setOf("US", "PR", "GU", "VI", "MP", "AS")

// No account session, location service or itinerary. Only the station identifier is sent to NOAA.
// FAA supplies a national feed, filtered here. An explicit user action starts either request.
internal class ConditionsService(
    private val get: (String) -> String = ::publicData,
    private val time: () -> Long = System::currentTimeMillis,
) {
    private var national: Pair<Long, ConditionsParser.NationalTraffic>? = null
    private var lastWeather = 0L
    private var lastFaa = 0L
    private var nextWeather = 0L
    private var nextFaa = 0L

    data class Result(val data: Conditions, val issues: List<String>)

    @Synchronized
    fun load(airport: Airport, saved: Conditions): Result {
        val now = time()
        var weather = saved.weather
        var traffic = saved.traffic
        val issues = mutableListOf<String>()
        if (airport.canCheckWeather() && (weather == null || now - weather.checked >= 5 * MINUTE)) {
            if (now < nextWeather || now - lastWeather < 1000)
                issues.add("Wait before refreshing NOAA again.")
            else
                try {
                    lastWeather = now
                    val text =
                        get(
                            "https://aviationweather.gov/api/site/metar?ids=${airport.icao}&format=json&taf=true"
                        )
                    val candidate = ConditionsParser.weather(text, airport.icao, now)
                    when {
                        candidate == null ->
                            issues.add("No recent NOAA observation for ${airport.icao}.")
                        candidate.observed < (weather?.observed ?: 0) ->
                            issues.add("NOAA returned an older observation.")
                        else -> weather = candidate
                    }
                } catch (e: Exception) {
                    if (e is RequestLimited) nextWeather = now + 15 * MINUTE
                    issues.add(
                        if (e is RequestLimited) "NOAA requested a pause."
                        else "NOAA weather unavailable."
                    )
                }
        }
        if (airport.faaArea() && (traffic == null || now - traffic.checked >= 3 * MINUTE)) {
            try {
                val info =
                    national?.takeIf { now - it.first < 3 * MINUTE }
                        ?: run {
                            if (now < nextFaa || now - lastFaa < 10_000) throw RequestLimited()
                            lastFaa = now
                            val result =
                                get("https://nasstatus.faa.gov/api/airport-status-information")
                            (now to ConditionsParser.nationalTraffic(result)).also { national = it }
                        }
                val body = info.second
                if (
                    body.published < (traffic?.published ?: 0) || body.published > now + 30 * MINUTE
                )
                    issues.add("FAA update time is inconsistent.")
                else
                    traffic =
                        TrafficReport(
                            body.published,
                            info.first,
                            body.byAirport[airport.code].orEmpty(),
                        )
            } catch (e: Exception) {
                if (e is RequestLimited) nextFaa = now + 3 * MINUTE
                issues.add(
                    if (e is RequestLimited) "Wait before refreshing FAA again."
                    else "FAA updates unavailable."
                )
            }
        }
        return Result(Conditions(weather, traffic), issues)
    }
}

private class RequestLimited : IOException()

private val conditionsHttp by lazy {
    OkHttpClient.Builder()
        .connectTimeout(9, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(16, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(true)
        .build()
}

private fun publicData(url: String): String {
    val req =
        Request.Builder()
            .url(url)
            .header("User-Agent", "Airframe/${BuildConfig.VERSION_NAME} (personal Android app)")
            .build()
    return conditionsHttp.newCall(req).execute().use { reply ->
        if (reply.code == 429) throw RequestLimited()
        if (reply.code == 204) return@use ""
        if (reply.code != 200) throw IOException()
        val source = reply.body?.source() ?: throw IOException()
        if (source.request(1_048_577L)) throw IOException()
        source.readUtf8()
    }
}
