package dev.airframe

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class HistorySearchTest {
    private val index=CoreTest.shared
    private val now=Instant.parse("2026-07-22T16:00:00Z").toEpochMilli()
    private fun trip(id:String,route:String,whenAt:String,hours:Int):Flight {
        val t=Instant.parse(whenAt).toEpochMilli()
        return manualFlight("AA"+id,index[route.take(3)]!!,index[route.takeLast(3)]!!,
            t,t+hours*HOUR,airline="American Airlines")
    }
    private val outbound=trip("71","EWROSL","2025-06-15T20:00:00Z",8)
        .copy(ticket=Ticket("2C","Business",seatPosition=0,reason=0),
            equipment=Equipment("Boeing 787-9","N109XX",icao="B789"))
    private val next=trip("72","OSLBER","2025-06-16T05:40:00Z",2)
    private val direct=trip("73","JFKOSL","2026-01-10T20:30:00Z",8)
    private val longest=trip("74","EWRSIN","2026-03-10T20:30:00Z",18)
    private val summer=trip("75","EWRSEA","2026-06-12T20:00:00Z",6).let{f->
        f.copy(arr=f.arr.copy(gateTime=Times(f.end,actual=f.end+76*MINUTE)),
            ticket=Ticket("4F","Economy",seatPosition=2,reason=1))
    }
    private val work=trip("76","EWRMIA","2025-03-10T20:00:00Z",3)
        .copy(ticket=Ticket("2B","Premium economy",seatPosition=1,reason=1))
    private val canceled=trip("77","EWRMIA","2026-04-10T20:00:00Z",3).copy(cancelled=true)
    private val later=trip("78","EWROSL","2026-10-10T20:00:00Z",9)
    private val flights=listOf(work,next,later,summer,direct,outbound,canceled,longest)
    private fun find(text:String)=smartSearch(text,flights,now)
    @Test fun preparedKeysPreserveAliasesAndNeverLeakToAnotherTrip() {
        val first=outbound.copy(airline="Azul São Paulo",callsign="TEST 331",operatingCode="AS 0003A",
            codeshares=listOf("QR 0081","1G 12","S4 0014"))
        val group=listOf(first,direct)
        val before=kotlinx.serialization.json.Json.encodeToString(Flight.serializer(),first)
        kotlinx.coroutines.runBlocking {prepareFlightTerms(group)}
        for(q in listOf("aA71","AA 0071","QR81","QR 81","AS3a","s4 14","1G12","EWR OSL",
            "test331","AzulSÃO","São Paulo","Azul Sao Paulo","N109xx","June 2025")) {
            assertEquals(q,listOf(first),smartSearch(q,group,now))
        }
        assertFalse(first.matches("71AS")) // adjacent fields must never run together
        assertEquals(before,kotlinx.serialization.json.Json.encodeToString(Flight.serializer(),first))
        val edited=first.copy(callsign="NEXT 9",codeshares=emptyList(),divertedTo=index["MUC"])
        assertNotSame(first.terms,edited.terms)
        assertFalse(edited.matches("TEST331"))
        assertTrue(edited.matches("Next9"))
        assertFalse(first.matches("MUC"))
        assertTrue(edited.matches("MUC"))
        assertTrue(smartSearch("qr81",listOf(edited),now).isEmpty())
    }

    @Test fun rankedQueriesUseTimeAndDistanceAndRetainOrdering() {
        assertEquals(listOf(longest,direct,summer),find("longest flight this year"))
        assertEquals(listOf(next,work,outbound),find("shortest flights last year"))
        assertEquals(listOf(summer),find("most delayed"))
        assertEquals(longest,find("farthest flight").first())
        assertEquals(listOf(canceled),find("canceled flights in 2026"))
        assertEquals(listOf(direct),find("my flights to Oslo this year"))
    }
    @Test fun connectionSearchReturnsBothLegsAndExcludesAStandaloneVisit(){
        assertEquals(listOf(next,outbound),find("via OSL"))
        assertEquals(listOf(next,outbound),find("from EWR to BER via Oslo"))
        assertEquals(listOf(direct),find("nonstop to OSL"))
        assertTrue(find("via JFK").isEmpty())
        assertEquals(listOf(outbound),find("via OSL in business"))
    }
    @Test fun cabinAndPurposeAreIndependent() {
        assertEquals(listOf(outbound),find("from EWR last year in business"))
        assertEquals(listOf(work),find("premium economy from EWR"))
        assertEquals(listOf(summer,work),find("business trips from EWR"))
        assertEquals(listOf(outbound),find("business class aisle seat"))
        assertEquals(listOf(summer),find("window seat in economy"))
        assertEquals(listOf(outbound),find("seat 2C"))
        assertEquals(listOf(outbound),find("tail N109XX"))
        assertEquals(listOf(outbound),find("aircraft B789"))
    }
    @Test fun yearsAndMonthsUseTheDepartureAirportDate() {
        assertEquals(listOf(outbound),find("June 2025 from EWR"))
        assertEquals(setOf(work,outbound,next),find("2025").toSet())
        assertEquals(find("2025"),find("in 2025"))
        assertEquals(setOf(outbound,next),find("Jun 2025").toSet())
        assertEquals(listOf(summer),find("last month"))
        assertEquals(listOf(summer),find("domestic flights after 2025"))
        assertEquals(listOf(work),find("domestic before 2026"))
        assertTrue(find("2025-02-29").isEmpty())
        assertEquals(listOf(outbound),find("2025-06-15"))
        assertEquals(listOf(outbound),find("from EWR to Oslo in June 2025"))
    }
    @Test fun calendarRangesUseStrictBoundariesAndDoNotEatTheRestOfADate() {
        assertEquals(listOf(outbound),find("in 2025-06-15"))
        assertEquals(listOf(outbound),find("on 2025-06-15 from EWR"))
        assertEquals(listOf(outbound),find("on June 15th, 2025"))
        assertEquals(listOf(next),find("after 15 Jun 2025 before 2026"))
        assertEquals(listOf(next,outbound),find("since 2025-06-15 through 2025-06-16"))
        assertEquals(listOf(work),find("until 2025-06-15"))
        assertTrue(find("on 2026-02-30").isEmpty())
        assertTrue(find("since 2026-07-02 before 2025-01-01").isEmpty())
        assertTrue(find("on February 30, 2026").isEmpty())
    }
    @Test fun doNotDropArchivedOrExposeSomeoneElsesTicket() {
        val stored=outbound.copy(archived=true,recordId="r1",id="archived")
        val guest=outbound.copy(user="shared",mine=false,sharedTraveler=true)
        val example=outbound.copy(user="random",random=true)
        val rows=listOf(stored,guest,later,example)
        assertEquals(listOf(stored),smartSearch("from EWR last year in business",rows,now))
        assertEquals(listOf(stored),smartSearch("my past flights",rows,now))
        assertTrue(smartSearch("seat 2C",listOf(guest),now).isEmpty())
    }
    @Test fun plainNumbersMetrosAndUpcomingSearchStillWork() {
        val future=later.copy(number="2026")
        assertEquals(listOf(future),smartSearch("AA 2026",listOf(future,direct),now))
        assertEquals(listOf(later),find("AA78"))
        assertEquals(listOf(later),find("AA 0078"))
        val partner=later.copy(carrier="BA",number="112",operatingCode="AA 078",codeshares=emptyList())
        assertEquals(listOf(partner),smartSearch("AA78",listOf(partner),now))
        assertTrue(find("EWR").contains(later))
        val nyc=MetroArea("NYC","New York","US",listOf("EWR","JFK","LGA"),3,0)
        assertEquals(setOf(direct,outbound),historyMatches("from NYC to Oslo",flights,now,mapOf("NYC" to nyc)).rows.toSet())
        assertEquals(listOf(summer),find("from EWR to Seattle in June"))
    }
}
