package dev.airframe

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class TravelDatesTest {
    private val today = LocalDate.of(2026,12,18)
    @Test fun originDaysAndNaturalLanguage() {
        assertEquals(today,departureDay(" FRiday  ",today))
        assertEquals(today.plusDays(1),departureDay("Sat",today))
        assertEquals(today.plusDays(1),departureDay("tmrw",today))
        assertEquals(today.minusDays(1),departureDay("yesterday",today))
        assertEquals(today,departureDay("Dec 18, 2026",today))
        assertEquals(today,departureDay("18 December 26",today))
        assertEquals(today.minusDays(8),departureDay("12-10",today))
        assertEquals(LocalDate.of(2027,1,1),departureDay("01/01",today))
        assertEquals(LocalDate.of(2028,2,29),departureDay("Feb 29",today))
        assertEquals(LocalDate.of(2024,2,29),departureDay("2024-02-29",today))
    }
    @Test fun impossibleAndUnsupportedDaysAreNeverNormalized() {
        for(bad in listOf("","Feb 29 2026","4/31","99/12","5/12/5","2/30/26","0000-02-20",
            "+999999999-12-31","2/1/1805","0001-12-31","2025-11-31","12/0","Dec 5 190")) {
            assertNull(bad,departureDay(bad,today))
        }
    }
}
