package dev.airframe

import org.junit.Assert.*
import org.junit.Test

class SearchShortcutsTest {
    private val time=1797690000000L
    private fun segment(id:String,src:String,dst:String,start:Long):Flight {
        fun port(code:String,moment:Long)=Stop(requireNotNull(CoreTest.shared[code]),Times(moment))
        return Flight(id,"ZZ",id,"Sample",port(src,start),port(dst,start+5*HOUR),user="tester")
    }
    private val onward=segment("11","JFK","LHR",time+HOUR)
    private val air=segment("10","SFO","JFK",time-4*HOUR).let{
        it.copy(dep=it.dep.copy(runway=Times(actual=time-HOUR)))}

    @Test fun activeFlightIsNotANewDeparture(){
        val rows=listOf(air,onward,onward.copy(id="99",mine=false),
            onward.copy(id="before",archived=true),onward.copy(id="demo",random=true))
        val query=rows.shortcutsAt(time)
        assertEquals(onward,query.alternate)
        assertEquals(onward,query.returning)
        val inAir=listOf(air).shortcutsAt(time)
        assertNull(inAir.alternate)
        assertEquals(air,inAir.returning)
        val taxi=air.copy(dep=air.dep.copy(runway=Times(),gateTime=Times(actual=time)))
        assertNull(listOf(taxi).shortcutsAt(time).alternate)
    }
    @Test fun cancellationAndDelayCanRequireAnotherFlight(){
        val cancel=onward.copy(cancelled=true)
        val choices=listOf(cancel).shortcutsAt(time)
        assertEquals(cancel,choices.alternate)
        assertNull(choices.returning)
        val delay=onward.copy(dep=onward.dep.copy(gateTime=Times(time-4*HOUR,time+HOUR)))
        assertEquals(delay,listOf(delay).shortcutsAt(time).alternate)
    }
    @Test fun allMarketingNamesForOneServiceAreExcluded(){
        val partner=onward.copy(carrier="YY",id="partner",number="18",operatingCode="ZZ11")
        val partner2=partner.copy(id="partner2",number="29")
        val other=segment("13","JFK","LHR",time+HOUR)
        val later=segment("12","JFK","LHR",time+2*HOUR)
        val all=listOf(onward,partner,partner2,other,later)
        assertEquals(listOf(other,later),all.otherDepartures(onward))
        assertEquals(listOf(other,later),all.otherDepartures(partner))
        assertSame(all,all.otherDepartures(null))
    }
}
