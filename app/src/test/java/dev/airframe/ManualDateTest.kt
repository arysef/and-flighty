package dev.airframe

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class ManualDateTest {
    @Test fun defaultDateIsYesterdayAtTheDepartureAirport(){
        val opened=Instant.parse("2026-12-20T07:34:00Z").toEpochMilli()
        val sfo=CoreTest.shared["SFO"]!!
        val jfk=CoreTest.shared["JFK"]!!
        assertEquals(LocalDate.of(2026,12,18),manualDepartureDay("",sfo,opened))
        assertEquals(LocalDate.of(2026,12,19),manualDepartureDay("",jfk,opened))
        assertEquals(LocalDate.of(2026,12,19),manualDepartureDay("2026-12-19",sfo,opened))
    }
}
