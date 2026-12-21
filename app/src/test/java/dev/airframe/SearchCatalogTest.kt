package dev.airframe

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SearchCatalogTest {
    private val index=CoreTest.shared
    private val data=Snapshot(
        carriers=listOf(Carrier("aa","AA","American Airlines","AAL"),Carrier("ba","BA","British Airways","BAW"),
            Carrier("b6","B6","JetBlue","JBU")),
        metros=mapOf("NYC" to MetroArea("NYC","New York City","US",listOf("JFK","LGA","EWR"),3,70),
            "LON" to MetroArea("LON","London","GB",listOf("LHR","LGW"),2,99),
            "LAX" to MetroArea("LAX","Los Angeles","US",listOf("LAX","BUR"),2,75)),
    )
    private val catalog=SearchCatalog(data,index)
    private val s=Instant.parse("2026-12-20T01:02:00Z").toEpochMilli()
    private val f=Flight("operate","BA","178","British Airways",Stop(index["JFK"]!!,Times(s)),Stop(index["LHR"]!!,Times(s+7*HOUR)),codeshares=listOf("AA 6939"))
    private val partner=f.copy(id="market",carrier="AA",number="6939",operatingCode="BA 178",codeshares=listOf("BA 178"))
    @Test fun airlineRouteAndCityQueriesAreUnambiguous() {
        for(q in listOf("American Airlines 6939","AAL6939","AA6939","aa-6939","American Airlines Flight 6939","AA #6939"))
            assertEquals(q,Lookup.Number("AA","6939"),catalog.detect(q))
        assertEquals(Lookup.Number("B6","1358A"),catalog.detect("b6 1358a"))
        assertEquals(Lookup.Route("NYC","LON",true,true),catalog.detect("nyc → lon"))
        assertEquals(Lookup.Route("NYC","LHR",true,false),catalog.detect("NYC to LHR"))
        assertEquals(Lookup.Route("LAX","JFK"),catalog.detect("lax/jfk"))
        assertEquals(Lookup.Route("SEA","SFO"),catalog.detect("seasfo"))
        assertNull(catalog.detect("2025"))
        assertNull(catalog.detect("Oct 2025"))
        assertNull(catalog.detect("in 2025"))
        assertEquals(Lookup.Number("TO","38"),catalog.detect("TO 38"))
        assertEquals(Lookup.Number("IN","2025"),catalog.detect("IN2025"))
        assertEquals(Lookup.Number("9W","1"),catalog.detect("9w1"))
        assertEquals(Lookup.Number("B6","777"),catalog.detect("B6-777"))
        assertNull(catalog.detect("Denver"))
        assertNull(catalog.detect("London"))
        assertNull(catalog.detect("ABCDZZ"))
        assertEquals("AA",catalog.airlines("AAL").single().code)
        assertEquals("BA · BAW",catalog.airlineCodes("BA"))
        assertEquals("LON",catalog.cities("london").single().code)
        assertEquals("America/New_York",catalog.zone("NYC",true)?.id)
        assertEquals("6939",numberOnly("AA 6939","AA"))
        assertEquals("0215",numberOnly("0215","AA"))
    }
    @Test fun sharedFlightsIncludeOperatingCodesAndMetroAirports() {
        val share=SharedInput.parse("Flight BAW0178")
        val query=catalog.detect(share.codes.single())!!
        assertTrue(catalog.matches(query,partner.copy(codeshares=emptyList())))
        assertTrue(catalog.matches(query,partner.copy(operatingCode="BAW 0178",codeshares=emptyList())))
        assertTrue(catalog.matches(Lookup.Number("AA","06939"),f))
        assertFalse(catalog.matches(Lookup.Number("BA","178A"),partner))
        val city=SharedInput.parse("NYC to LON")
        assertTrue(catalog.matches(catalog.detect(city.codes.single())!!,partner))
        assertFalse(catalog.matches(Lookup.Route("JFK","LGW"),partner))
        val diverted=partner.copy(divertedTo=index["AMS"])
        assertTrue(catalog.matches(Lookup.Route("NYC","AMS",true),diverted))
        assertTrue(catalog.matches(Lookup.Route("NYC","LHR",true),diverted))
    }
    @Test fun selectOnlyReturnedRecordsAndNeverSubstituteAnOperatingFlightId() {
        val route=Lookup.Route("NYC","LON",true,true)
        val codes=Lookup.Number("AA","6939")
        val rows=listOf(partner,f,partner)
        assertEquals(listOf("operate"),rows.forSchedule(route,false,"").map{it.id})
        assertEquals(listOf("market","operate"),rows.forSchedule(route,true,"").map{it.id})
        assertEquals("market",rows.forSchedule(route,false,"AA").single().id)
        assertEquals("market",listOf(partner).forSchedule(route,false,"").single().id)
        assertEquals("market",listOf(partner).forSchedule(codes,false,"").single().id)
        val local=LocalDate.parse("2026-12-19")
        assertEquals(f,catalog.saved(route,local,listOf(f)).single())
        assertEquals(f,catalog.saved(codes,local,listOf(f)).single())
        assertTrue(catalog.saved(route,local.plusDays(1),listOf(f)).isEmpty())
        assertTrue(catalog.saved(route.copy(fromCity=false),local,listOf(f)).isEmpty())
        assertEquals("4h" to "19 MIN",departureCountdown(f,s-4*HOUR-19*MINUTE))
    }
}
