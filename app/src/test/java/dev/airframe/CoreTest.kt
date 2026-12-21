package dev.airframe

import java.io.File
import java.time.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.*
import org.junit.Assert.*

internal fun testIndex() = AirportIndex(File("src/main/assets/airports.tsv").inputStream())

class CoreTest {
    private val index by lazy { shared }
    private val now = Instant.parse("2026-04-06T19:00:00Z").toEpochMilli()
    private val fixture by lazy { Sample.library(index, now) }
    private val flight
        get() = fixture.visible.first()

    companion object {
        val shared by lazy { testIndex() }
    }

    @Test
    fun actualPhasesOverridePlannedTimes() {
        val f = flight.copy(updates = emptyList())
        val out = requireNotNull(f.dep.gateTime.actual)
        val airborne = requireNotNull(f.dep.runway.actual)
        assertEquals(Phase.SCHEDULED, f.phase(out - 1))
        assertEquals(Phase.TAXI_OUT, f.phase(out))
        assertEquals(Phase.EN_ROUTE, f.phase(airborne))
        assertEquals(Phase.EN_ROUTE, f.phase(f.end + MINUTE))
        val touched =
            f.copy(
                arr =
                    f.arr.copy(
                        runway = f.arr.runway.copy(actual = f.end - 10 * MINUTE),
                        gateTime = f.arr.gateTime.copy(actual = f.end),
                    )
            )
        assertEquals(Phase.TAXI_IN, touched.phase(f.end - 1))
        assertEquals(Phase.ARRIVED, touched.phase(f.end))
        assertEquals(Phase.CANCELLED, touched.copy(cancelled = true).phase(f.end))
        assertEquals(Phase.DIVERTED, f.copy(divertedTo = index["BOS"]).phase(now))
        assertTrue(f.progress(now) in 0.2f..0.8f)
        assertEquals(0f, f.progress(out))
    }

    @Test
    fun timeZonesAndDates() {
        val london = fixture.visible[1]
        assertEquals(1, london.signedDays)
        assertEquals("6:10 PM", london.from.clock(london.start))
        assertEquals("18:10", london.from.clock(london.start, true))
        val sfo = index["sfo"]!!
        assertNull(localInstant("2026-03-08T02:15", sfo))
        assertEquals(
            Instant.parse("2026-03-08T10:15:00Z").toEpochMilli(),
            localInstant("2026-03-08T03:15", sfo),
        )
        assertTrue(distanceMiles(sfo.pos, index["JFK"]!!.pos) in 2570..2620)
        assertTrue(distanceMiles(Point(1.0, -179.0), Point(1.0, 179.0)) in 137..140)
    }

    @Test
    fun airports() {
        assertTrue(index.size > 7500)
        assertEquals("LHR", index.search("LHR").first().code)
        assertTrue(index.search("San Francisco").any { it.code == "SFO" })
        assertTrue(index.search("").isEmpty())
        assertEquals("ZRH",index.search("Zürich").first().code)
        assertTrue(index.search("São Paulo").any{it.code=="GRU"})
        assertEquals("SFO",index.search("KSFO").first().code)
        assertEquals(4,index.search("a",4).distinct().size)
        assertTrue(index.search("LHR",0).isEmpty())
        assertEquals("🇯🇵", countryFlag("JP"))
    }

    @Test
    fun catalogSearch() {
        assertEquals(Lookup.Number("AA", "100"), Lookup.parse(" AA 100 "))
        assertEquals(Lookup.Number("B6", "47"), Lookup.parse("b6-47"))
        assertEquals(Lookup.Route("SFO", "JFK"), Lookup.parse("SFO JFK"))
        assertNull(Lookup.parse("notes"))
        assertTrue(flight.matches("AA16"))
        assertTrue(flight.matches("New York"))
        assertTrue(flight.matches("N102NN"))
        assertTrue(flight.matches("IB4103"))
    }

    @Test
    fun passportKeepsUsersSeparate() {
        val count = summarize(fixture.visible, now)
        assertEquals(12, count.flights)
        assertTrue(count.miles > 25000)
        val x = fixture.visible.first { it.isPast(now) }
        val more =
            fixture.visible +
                listOf(x.copy(cancelled = true), x.copy(mine = false), x.copy(archived = true))
        assertEquals(count, summarize(more, now))
        assertEquals(
            11,
            summarize(fixture.edit(x) { it.copy(archived = true) }.visible, now).flights,
        )
        assertEquals(count, summarize(fixture.visible, now))
    }

    @Test
    fun libraryPersistenceAndLocalEdits() {
        val edit = fixture.edit(flight) { it.copy(note = "Window", seat = "1A") }
        val reloaded = Json.decodeFromString<Library>(Json.encodeToString(edit))
        assertEquals("Window", reloaded.visible.first().ticket.note)
        assertEquals("1A", reloaded.visible.first().ticket.seat)
        assertNotEquals("1A", reloaded.cloud.flights.first().ticket.seat)
        assertEquals("8A", flight.ticket.seat)
        assertTrue(runCatching { reloaded.merge(Snapshot(accountId = "other")) }.isFailure)
        assertTrue(reloaded.clearAccount().visible.isEmpty())
    }

    @Test
    fun csvImportQuotesBomOvernightAndDuplicates() {
        val h =
            "\uFEFFFrom,To,Gate Departure (Scheduled),Gate Arrival (Scheduled),Gate Arrival (Actual),Airline,Flight,Aircraft Type Name,Notes,Seat,PNR\r\n"
        val good =
            "JFK,LHR,2026-04-04T18:30,2026-04-05T06:30,2026-04-05T06:35,AA,100,777,\"Gate, changed\n\"\"again\"\"\",2A,SECRET\r\n"
        val bad = "JFK,ZZ1,2026-04-04T18:30,2026-04-05T06:30,,AA,100,,,,\r\n"
        val r = FlightCsv.parse((h + good + good + bad).reader(), index, emptyList())
        assertEquals(1, r.invalid)
        assertEquals(1, r.duplicates)
        val f = r.flights.single()
        assertEquals("AA 100", f.code)
        assertEquals("Gate, changed\n\"again\"", f.ticket.note)
        assertEquals("2A", f.ticket.seat)
        assertEquals(1, f.signedDays)
        assertEquals(425, f.blockMinutes)
        assertEquals(5, f.arr.gateTime.delta)
        assertFalse(f.toString().contains("SECRET"))
        assertEquals(1, FlightCsv.parse((h + good).reader(), index, r.flights).duplicates)
    }

    @Test
    fun invalidFilesAndDatesDontReplaceLibrary() {
        assertTrue(
            runCatching { FlightCsv.parse("hello,world".reader(), index, emptyList()) }.isFailure
        )
        assertTrue(runCatching { FlightCsv.parse("\"bad".reader(), index, emptyList()) }.isFailure)
        assertTrue(
            runCatching { manualFlight("AA123", flight.from, flight.to, now, now - 1) }.isFailure
        )
        val f = manualFlight("AA123", flight.from, flight.to, now, now + HOUR)
        assertEquals(Phase.UNCONFIRMED, f.phase(now + 2 * HOUR))
        assertEquals(f.id, manualFlight("AA 123", flight.from, flight.to, now, now + HOUR).id)
    }
}
