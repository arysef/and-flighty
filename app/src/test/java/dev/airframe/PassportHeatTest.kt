package dev.airframe

import org.junit.Test
import org.junit.Assert.*

class PassportHeatTest {
    private val a=CoreTest.shared["SEA"]!!
    private val b=CoreTest.shared["JFK"]!!
    private val c=CoreTest.shared["AMS"]!!
    private fun leg(i:Int,from:Airport=a,to:Airport=b,at:Long=DAY*(9000+i))=Flight(
        "sample-$i","ZX",i.toString(),"Sample",Stop(from,Times(at)),Stop(to,Times(at+4*HOUR)))

    @Test fun heatIsPerAirportAndPerBidirectionalRoute() {
        for(n in listOf(1,2,9,10,11,230)){
            val heat=PassportHeat(List(n){if(it%2==0)leg(it) else leg(it,b,a)}+leg(n,b,c)+
                leg(n+1,a,c).copy(cancelled=true)+leg(n+2,c,a).copy(random=true))
            val expected=when(n){1->TravelTier.Once;2,9->TravelTier.Several;else->TravelTier.Frequent}
            assertEquals(2,heat.routes.size)
            assertEquals(n,heat.routes.maxOf{it.count})
            assertEquals(expected,heat.routes.last().tier)
            assertEquals(expected,heat.airports.single{it.airport==a}.tier)
            assertEquals(n+1,heat.airports.single{it.airport==b}.count)
            assertEquals(1,heat.airports.single{it.airport==c}.count)
        }
    }

    @Test fun connectionAndDiversionFollowTheReport() {
        val first=leg(0,a,b)
        val second=leg(1,b,a,first.end+HOUR).copy(divertedTo=c)
        val heat=PassportHeat(listOf(first,second))
        assertEquals(3,heat.airports.size)
        assertTrue(heat.airports.all{it.tier==TravelTier.Once})
        assertTrue(heat.routes.all{it.tier==TravelTier.Once})
        val invalid=PassportHeat(listOf(leg(0,a,b.copy(pos=null))))
        assertEquals(0,invalid.routes.size)
        assertEquals(a,invalid.airports.single().airport)
    }

    @Test fun denseHistoryIsNotTruncated() {
        val count=1360
        val heat=PassportHeat(List(count){i->leg(i,a,c.copy(code="X"+i.toString(36),
            pos=Point((i%139-69).toDouble(),(i%359-179).toDouble())))})
        assertEquals(count,heat.routes.size)
        assertEquals(count+1,heat.airports.size)
        assertEquals(count,heat.airports.last().count)
        assertEquals(TravelTier.Frequent,heat.airports.last().tier)
    }
}
