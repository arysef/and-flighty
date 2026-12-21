package dev.airframe

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class BoardDisplayTest {
    private val jfk=CoreTest.shared["JFK"]!!
    private val lax=CoreTest.shared["LAX"]!!
    private val date=LocalDate.of(2026,11,1)
    private val start=requireNotNull(date.departureMarker(jfk))

    @Test fun dateOnlyRecordNeverCreatesMidnightOrWestCoastPreviousDayEvents(){
        val undatedTimes=manualFlight("AA100",jfk,lax,start,null)
        val timed=manualFlight("AA200",jfk,lax,start,start+6*HOUR)
        val saved=listOf(undatedTimes,timed)
        assertEquals(listOf(timed),boardRows(jfk,true,date,emptyList(),saved))
        assertTrue(boardRows(lax,false,date.minusDays(1),emptyList(),saved).isEmpty())
        assertEquals(listOf(timed),boardRows(lax,false,date,emptyList(),saved))
    }

    @Test fun aMissingArrivalDoesNotBorrowTheDepartureClock(){
        val row=Flight("one","AA","100","American",Stop(jfk,Times(start)),Stop(lax,Times()))
        val rows=listOf(row)
        assertEquals(rows,boardRows(jfk,true,date,rows,emptyList()))
        assertTrue(boardRows(lax,false,lax.date(start),rows,emptyList()).isEmpty())
        val withRunway=row.copy(arr=Stop(lax,Times(),runway=Times(start+6*HOUR)))
        assertEquals(listOf(withRunway),boardRows(lax,false,date,listOf(withRunway),emptyList()))
    }

    @Test fun boardCountsMatchTheNumberOfListedFlights(){
        assertEquals("0 flights",0.flightCountText())
        assertEquals("1 flight",1.flightCountText())
        assertEquals("1,012 flights",1012.flightCountText())
    }
}
