package dev.airframe

import java.io.IOException
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ConditionsTest {
    private val now = Instant.parse("2026-12-19T03:00:00Z").toEpochMilli()
    private val index = CoreTest.shared
    private val sfo = index["SFO"]!!
    private val metar =
        """[{"icaoId":"KLAX","obsTime":1797649170,"temp":24},
        {"icaoId":"KSFO","obsTime":1797645360,"temp":13.9,"wdir":210,"wspd":3,"visib":"10+","cover":"BKN",
        "rawOb":"METAR KSFO TEST","rawTaf":"TAF KSFO TEST"},{"icaoId":"KSFO","obsTime":1797644000,"temp":10}]"""
    private val nas =
        """<AIRPORT_STATUS_INFORMATION><Update_Time>Sat Dec 19 02:59:35 2026 GMT</Update_Time>
        <Delay_type><Ground_Stop_List><Program><ARPT>LAX</ARPT><Reason>equipment outage</Reason>
        <End_Time>7:30 pm PST</End_Time></Program></Ground_Stop_List></Delay_type>
        <Delay_type><Ground_Delay_List><Ground_Delay><ARPT>ORD</ARPT><Reason>wind</Reason>
        <Avg>12 minutes</Avg><Max>34 minutes</Max></Ground_Delay></Ground_Delay_List></Delay_type>
        <Delay_type><Arrival_Departure_Delay_List><Delay><ARPT>MIA</ARPT><Reason>weather</Reason>
        <Arrival_Departure Type="Departure"><Min>45 minutes</Min><Max>59 minutes</Max><Trend>Decreasing</Trend>
        </Arrival_Departure></Delay></Arrival_Departure_Delay_List></Delay_type>
        <Delay_type><Airport_Closure_List><Airport><ARPT>LAX</ARPT><Reason>Limited operations</Reason>
        <Reopen>Tomorrow</Reopen></Airport></Airport_Closure_List></Delay_type></AIRPORT_STATUS_INFORMATION>"""

    @Test
    fun weatherUsesCorrectIcaoNewestObservationAndReportedTime() {
        val w = requireNotNull(ConditionsParser.weather(metar, sfo.icao, now))
        assertEquals("KSFO", sfo.icao)
        assertEquals("14°C", w.temperature(true))
        assertEquals("57°F", w.temperature(false))
        assertEquals("3 kt from 210°", w.wind())
        assertEquals("Broken clouds", w.condition)
        assertEquals("10+", w.visibility)
        assertEquals("TAF KSFO TEST", w.forecast)
        assertEquals(1797645360000L, w.observed)
        assertEquals(now, w.checked)
        assertNull(ConditionsParser.weather(metar, "KDFW", now))
        assertNull(ConditionsParser.weather("", "KDFW", now))
        assertNull(ConditionsParser.weather(metar, "KSFO", now - 4 * HOUR))
    }

    @Test
    fun distinguishesTrafficProgramsFromRestrictedClosures() {
        val traffic = ConditionsParser.nationalTraffic(nas)
        assertEquals(now - 25000, traffic.published)
        assertEquals(setOf("LAX", "MIA", "ORD"), traffic.byAirport.keys)
        val lax = traffic.byAirport.getValue("LAX")
        assertEquals(listOf("Ground stop", "Airport restriction"), lax.map { it.title })
        assertTrue(lax.first().details.contains("7:30 pm"))
        assertEquals("Departure delays", traffic.byAirport.getValue("MIA").single().title)
        assertEquals(
            "Avg 12 minutes · Max 34 minutes",
            traffic.byAirport.getValue("ORD").single().details,
        )
        assertThrows(IllegalArgumentException::class.java) {
            ConditionsParser.nationalTraffic("<no-data/>")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConditionsParser.nationalTraffic("<!DOCTYPE feed>" + nas)
        }
    }

    @Test
    fun reuseThrottlingAndOfflinePreserveGoodRecords() {
        var elapsed = 0L
        val queries = mutableListOf<String>()
        val source =
            ConditionsService(
                { url ->
                    queries.add(url)
                    if (elapsed > 2 * MINUTE) throw IOException()
                    if (url.contains("nasstatus")) nas else metar
                },
                { now + elapsed },
            )
        val saved = source.load(sfo, Conditions())
        assertTrue(saved.issues.isEmpty())
        assertTrue(saved.data.traffic!!.notices.isEmpty())
        assertEquals(2, queries.size)
        assertEquals(
            "https://aviationweather.gov/api/site/metar?ids=KSFO&format=json&taf=true",
            queries.first(),
        )
        assertEquals(saved, source.load(sfo, saved.data))
        assertEquals(2, queries.size)
        elapsed = MINUTE
        val lax = source.load(index["LAX"]!!, Conditions())
        assertEquals(2, lax.data.traffic!!.notices.size)
        assertEquals(3, queries.size)
        elapsed = 10 * MINUTE
        val failed = source.load(sfo, saved.data)
        assertEquals(saved.data, failed.data)
        assertEquals(2, failed.issues.size)
    }

    @Test
    fun internationalAndMissingStations() {
        val seen = mutableListOf<String>()
        val source =
            ConditionsService(
                { url ->
                    seen.add(url)
                    ""
                },
                { now },
            )
        val result = source.load(index["LHR"]!!, Conditions())
        assertEquals(1, seen.size)
        assertTrue(seen.first().contains("EGLL"))
        assertNull(result.data.traffic)
        assertNull(result.data.weather)
        assertTrue(result.issues.single().contains("No recent"))
        source.load(index["LHR"]!!.copy(icao = "----"), Conditions())
        assertEquals(1, seen.size)
    }
}
