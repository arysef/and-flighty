package dev.airframe

import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ItineraryCalendarTest {
    private val airports=CoreTest.shared
    private val detector=CalendarDetector(airports,listOf(
        Carrier("aa","AA","American Airlines","AAL"),
        Carrier("as","AS","Alaska Airlines"),Carrier("dl","DL","Delta Air Lines")))
    private val calendar=CalendarRef(3,"trips@example.invalid","test")
    private fun time(utc:String)=Instant.parse(utc).toEpochMilli()
    private val first="AA 2142 · SEA → MIA 21:19-05:33"
    private val second="DL 25 MIA-JFK 07:42-10:22"
    private val event=DeviceEvent(6,calendar,"Connecting flights","","$first\n$second",
        time("2026-12-19T04:50:00Z"),time("2026-12-19T15:40:00Z"),"Pacific/Honolulu")

    @Test fun twoFlightDatesUseTwoOriginsAndOneProviderId(){
        val result=detector.bookings(event)
        assertEquals(2,result.size)
        assertTrue(result.all{it.automatic && it.source.grouped && !it.source.crew})
        assertEquals(listOf("AA 2142","DL 25"),result.map{it.source.flightCode})
        assertEquals(listOf(LocalDate.parse("2026-12-18"),LocalDate.parse("2026-12-19")),result.map{it.day})
        assertEquals(listOf(time("2026-12-19T05:19:00Z"),time("2026-12-19T12:42:00Z")),result.map{it.source.time})
        assertEquals(listOf(time("2026-12-19T10:33:00Z"),time("2026-12-19T15:22:00Z")),result.map{it.end})
        val (a,b)=result.map{it.source}
        assertTrue(a.sameEvent(b))
        assertNotEquals(a.slot,b.slot)
        assertEquals(a.slot,a.copy(time=a.time+MINUTE).slot)
        assertNotEquals(a.slot,a.copy(grouped=false).slot)
        assertNull(detector.detect(event))
    }

    @Test fun airportsDetermineLocalDatesAcrossTheDateline(){
        val trip=event.copy(start=time("2026-12-18T19:00:00Z"),end=time("2026-12-19T11:45:00Z"),
            title="Flight itinerary",zone="America/Chicago",
            notes="AA 11 LAX-HND 11:30 AM - 4:05 PM\nDL 20 HND → CTS 6:20 PM - 7:55 pm")
        val result=detector.bookings(trip)
        assertEquals(2,result.size)
        assertTrue(result.all{it.automatic})
        assertEquals(time("2026-12-18T19:30:00Z"),result[0].source.time)
        assertEquals(time("2026-12-19T07:05:00Z"),result[0].end)
        assertEquals(time("2026-12-19T09:20:00Z"),result[1].source.time)
        assertEquals(time("2026-12-19T10:55:00Z"),result[1].end)
        assertEquals(result[0].day.plusDays(1),result[1].day)
    }

    @Test fun titleRowsAndNotesKeepOnlyExplicitCrewLabels(){
        val legs="AS\u202f328 SEA 9:19 pm → MIA 5:33 AM | DL\u201125 MIA-JFK 7:42 AM"
        val ready=detector.bookings(event.copy(title=legs,notes=""))
        assertEquals(2,ready.size)
        assertTrue(ready.all{it.automatic && !it.source.crew})
        assertEquals(ready.last().source.time,ready.first().nextDeparture)
        assertEquals(event.end,ready.last().end)
        for(roster in listOf(event.copy(title="Crew duty: $legs",notes=""),
            event.copy(notes=event.notes+"\nRole: Pilot"))){
            val group=detector.bookings(roster)
            assertEquals(2,group.size)
            assertTrue(group.all{it.automatic && it.source.crew})
        }
        val next=detector.bookings(event.copy(notes="$first; $second"))
        assertEquals(detector.bookings(event),next)
    }

    @Test fun aTitleAndOneLineDescriptionCanDescribeDifferentLegs(){
        val expected=detector.bookings(event)
        assertEquals(expected,detector.bookings(event.copy(title=first,notes=second)))
        assertEquals(expected,detector.bookings(event.copy(title="Flight: $first",notes=second)))
        val review=detector.bookings(event.copy(title=first,notes="DL 25 MIA-JFK"))
        assertEquals(2,review.size)
        assertTrue(review.none{it.automatic})
        val duplicate=detector.bookings(event.copy(title=first,notes=first))
        assertEquals(1,duplicate.size)
        assertFalse(duplicate.single().source.grouped)
    }

    @Test fun missingHoursDisconnectedSegmentsOrConflictingTimesStayForReview(){
        val changed=listOf(
            "$first\nDL 25 MIA-JFK", "AA 2142 SEA-MIA\nDL 25 MIA-JFK",
            "$first\nDL 25 LAX-JFK 06:38", "$first\nDL 25 MIA-JFK 04:15",
            "$first\nDL 25 MIA-JFK 13:00", "$first\nDL 25 MIA-JFK 07:42 UTC",
            "$first\nDL 25 MIA-JFK 29:01", "$first\nDL 25 MIA-JFK 11:43-09:30",
            "$first\nDL 25 MIA-JFK 2026-12-18 07:42", "$first\nDL 25 MIA-JFK 2026-02-31 07:42",
            "$first\n$second\nStandby only", "$first\n$second\nAA 16",
            "$first\n$second\nDL 12 JFK-SEA", "$first\nZZ 67 MIA-JFK 08:00")
        for(notes in changed){
            val found=detector.bookings(event.copy(notes=notes))
            assertTrue(notes,found.isNotEmpty())
            assertFalse(notes,found.any{it.automatic})
        }
        assertTrue(detector.bookings(event.copy(title="Flight options")).none{it.automatic})
    }

    @Test fun clippedItinerariesCannotSilentlySaveTheFirstTwoLines(){
        val full=event.notes.padEnd(EVENT_NOTES_LIMIT,' ')
        assertEquals(2,detector.bookings(event.copy(notes=full)).count{it.automatic})
        for(over in listOf(event.copy(title=event.title.padEnd(EVENT_TITLE_LIMIT+1,' ')),
            event.copy(notes=full+"X"),event.copy(notes=full+"\nCancelled"))){
            val matches=detector.bookings(over)
            assertEquals(2,matches.size)
            assertTrue(matches.none{it.automatic})
        }
    }

    @Test fun repeatedAndSkippedWallClockTimesNeverResolveAutomatically(){
        for((day,dep) in listOf("2026-11-01" to "01:30","2026-03-08" to "02:30")){
            val candidate=event.copy(start=time(day+"T08:00:00Z"),end=time(day+"T18:00:00Z"),
                notes="AA 16 SEA-SFO $dep\nAS 19 SFO-LAX 06:30")
            val legs=detector.bookings(candidate)
            assertEquals(2,legs.size)
            assertTrue(legs.none{it.automatic})
        }
    }

    @Test fun timedRowsInALongRecordNeedUnambiguousDays(){
        val trip=event.copy(end=time("2026-12-20T10:00:00Z"),notes="AA 2142 SEA-MIA 21:19\nDL 25 MIA-JFK 07:42")
        assertEquals(2,detector.bookings(trip).count{!it.automatic})
        val dated=trip.copy(notes="2026-12-18 AA 2142 SEA-MIA 21:19\n2026-12-19 DL 25 MIA-JFK 07:42")
        assertEquals(2,detector.bookings(dated).count{it.automatic})
    }

    @Test fun anEditedNoteDoesNotChangeAValidDepartureOrShareCalendarContents(){
        val (a,b)=detector.bookings(event.copy(notes=event.notes+"\nPersonal note about the airport."))
        val link=Json.encodeToString(a.source)
        assertFalse(link.contains("Personal note"))
        assertFalse(link.contains("Connecting flights"))
        assertFalse(link.contains("slot"))
        assertEquals(a.source,Json.decodeFromString<CalendarSource>(link))
        val old=Json.encodeToString(a.source.copy(grouped=false))
        assertFalse(old.contains("grouped"))
        assertFalse(Json.decodeFromString<CalendarSource>(old).grouped)
        val moved=detector.bookings(event.copy(notes=event.notes.replace("07:42","08:12")))
        assertEquals(a.source,moved[0].source)
        assertNotEquals(b.source,moved[1].source)
        assertEquals(b.source.slot,moved[1].source.slot)
    }

    @Test fun anItineraryMatchCannotOverlapTheNextDepartureOrUseTheWrongLeg(){
        val (a,b)=detector.bookings(event)
        fun flight(row:FlightCandidate)=Flight("sample",row.query.carrier,row.query.digits,"Airline",
            Stop(airports[row.source.from]!!,Times(row.source.time)),Stop(airports[row.source.to]!!,Times(row.end)))
        val one=flight(a)
        val two=flight(b)
        assertTrue(a.matches(one))
        assertTrue(b.matches(two))
        assertFalse(a.matches(two))
        assertFalse(a.matches(one.copy(arr=one.arr.copy(gateTime=Times(b.source.time+MINUTE)))))
        assertFalse(b.matches(two.copy(dep=two.dep.copy(gateTime=Times(a.end-MINUTE)))))
        assertFalse(b.matches(two.copy(arr=two.arr.copy(airport=airports["SFO"]!!))))
        assertFalse(a.matches(one.copy(cancelled=true)))
    }

    @Test fun exclusionsAndOrdinarySingleFlightsStillApply(){
        for(ignored in listOf(event.copy(canceled=true),event.copy(declined=true),event.copy(allDay=true),
            event.copy(repeating=true),event.copy(marker="airframe://export/1"),event.copy(title="Meeting"),
            event.copy(title="Flight pickup"),event.copy(notes=event.notes+"\nUpdated by Airframe"))){
            assertTrue(ignored.title,detector.bookings(ignored).isEmpty())
        }
        val single=detector.bookings(event.copy(title=first,notes="$first\nGate 12"))
        assertEquals(1,single.size)
        assertFalse(single.single().source.grouped)
        assertEquals("AA 2142",single.single().source.flightCode)
        assertTrue(detector.bookings(event.copy(title="Flight AA 2142 SEA → MIA → JFK",notes="")).isEmpty())
    }
}
