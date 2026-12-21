package dev.airframe

import java.io.StringWriter
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class AirportMomentTest {
    private val index=CoreTest.shared
    private val jfk=index["JFK"]!!
    private val lax=index["LAX"]!!
    private fun at(s:String)=Instant.parse(s).toEpochMilli()

    @Test fun repeatedTimeRequiresAChoiceBelongingToThatReading(){
        val options=jfk.clockChoices("2026-11-01","01:30")
        assertEquals(listOf(at("2026-11-01T05:30:00Z"),at("2026-11-01T06:30:00Z")),options.map{it.at})
        assertTrue(options.first().label.endsWith("UTC−4"))
        assertTrue(options.last().label.endsWith("UTC−5"))
        assertNull(options.moment(null))
        assertEquals(options.last(),options.moment(options.last().at))
        assertNull(lax.clockChoices("2026-11-01","01:30").moment(options.last().at))
        assertNull(localInstant("2026-11-01 01:30",jfk))
    }

    @Test fun clocksReflectTheTripDateAndRealTransitionLength(){
        assertTrue(lax.clockChoices("2026-01-01","19:55").moment(null)!!.label.endsWith("UTC−8"))
        assertTrue(lax.clockChoices("2026-06-01","19:55").moment(null)!!.label.endsWith("UTC−7"))
        assertTrue(jfk.clockChoices("2026-03-08","02:25").isEmpty())
        assertTrue(index["APW"]!!.clockChoices("2011-12-30","14:25").isEmpty())
        assertTrue(index["KTM"]!!.clockChoices("2026-06-01","19:55").single().label.endsWith("UTC+5:45"))
        val pair=jfk.copy(zoneName="Australia/Lord_Howe").clockChoices("2026-04-05","01:40")
        assertEquals(2,pair.size)
        assertEquals(30*MINUTE,pair.last().at-pair.first().at)
        assertTrue(jfk.copy(zoneName="No/SuchZone").clockChoices("2026-01-01","00:05").isEmpty())
    }

    @Test fun csvPreservesEitherHourAndRejectsAnUnqualifiedReadingEvenInOptionalColumns(){
        val dest=at("2026-11-01T11:00:00Z")
        for(option in jfk.clockChoices("2026-11-01","01:30")){
            val flight=manualFlight("AA3",jfk,lax,option.at,dest)
            val writer=StringWriter()
            writeHistory(writer,listOf(flight),false)
            val saved=FlightCsv.parse(writer.toString().reader(),index,emptyList())
            assertEquals(0,saved.invalid)
            assertEquals(option.at,saved.flights.single().start)
            assertEquals(dest,saved.flights.single().end)
        }
        val data="""From,To,Gate Departure (Scheduled),Gate Departure (Actual),Gate Arrival (Scheduled)
            JFK,LAX,2026-11-01 01:30,,2026-11-01 06:00
            JFK,LAX,2026-11-01 00:45,2026-11-01 01:45,2026-11-01 06:00
            JFK,LAX,2026-11-01 01:30-05:00,,2026-11-01 06:00
        """.trimIndent()
        val result=FlightCsv.parse(data.reader(),index,emptyList())
        assertEquals(2,result.invalid)
        assertEquals(2,result.repeatedHours)
        assertEquals(at("2026-11-01T06:30:00Z"),result.flights.single().start)
    }
}
