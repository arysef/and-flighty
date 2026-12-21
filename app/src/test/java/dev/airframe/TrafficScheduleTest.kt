package dev.airframe

import java.time.Instant
import org.junit.Test
import org.junit.Assert.*

class TrafficScheduleTest {
    private val t=Instant.parse("2026-12-19T16:00:00Z").toEpochMilli()
    private val jfk=CoreTest.shared["JFK"]!!
    private val lax=CoreTest.shared["LAX"]!!
    private val lines=listOf(Carrier("1","AA","American Airlines","AAL"))
    private val plane=TrafficPoint("AAL3","A321",PlaneFix(jfk.pos!!,t,5.0,null,32.0),true,"N123X")
    private val trip=Flight("a","AA","3","American",Stop(jfk,Times(t-3*MINUTE)),Stop(lax,Times(t+387*MINUTE)),
        callsign="AAL3",equipment=Equipment("A321","N-123X"))
    private val dep=BoardSnapshot("JFK",true,t,listOf(trip))
    private val arr=BoardSnapshot("JFK",false,t,emptyList())
    private fun route(f:Flight,obs:TrafficPoint=plane)=TrafficSchedule.fromBoards(jfk,
        dep.copy(flights=listOf(f)),arr,lines,t)!!.resolve(obs,t)
    @Test fun usesOnlyBothCorrectRecentBoardsAndFreshAircraft() {
        assertEquals(TrafficJourney("JFK","LAX","AA"),route(trip))
        assertNull(route(trip,plane.copy(fix=plane.fix.copy(time=t-2*MINUTE))))
        assertNull(route(trip,plane.copy(call="AAL31")))
        assertNull(TrafficSchedule.fromBoards(jfk,dep,arr.copy(code="LAX"),lines,t))
        assertNull(TrafficSchedule.fromBoards(jfk,arr,dep,lines,t))
        assertNull(TrafficSchedule.fromBoards(jfk,dep.copy(fetched=t-13*MINUTE),arr,lines,t))
        val book=TrafficSchedule.fromBoards(jfk,dep,arr,lines,t)!!
        assertNull(book.resolve(plane.copy(fix=plane.fix.copy(time=t+13*MINUTE)),t+13*MINUTE))
    }

    @Test fun codeshareIsTheOperatingRouteAndInconsistentIdentifiersDoNotLabel() {
        assertEquals("AA",route(trip.copy(carrier="ZZ",number="99",operatingCode="AA 3"))!!.carrier)
        assertNull(route(trip.copy(equipment=Equipment("A321","N111X"))))
        assertNotNull(route(trip.copy(callsign="",number="0003")))
        assertNull(route(trip.copy(callsign=""),plane.copy(tail="")))
        assertNull(route(trip.copy(callsign="",equipment=Equipment())))
        assertNull(route(trip.copy(callsign="ZZZ3"),plane.copy(call="ZZZ3")))
        assertNull(route(trip.copy(callsign="AAL20")))
        assertNull(route(trip.copy(cancelled=true)))
        assertNull(route(trip.copy(divertedTo=CoreTest.shared["PHX"])))
        assertNull(route(trip.copy(manual=true)))
        assertNull(route(trip.copy(dep=Stop(jfk,Times(t+3*HOUR)))))
    }

    @Test fun turnaroundsAndDuplicateBoardEntriesAreConservative() {
        val inbound=trip.copy(id="earlier",dep=Stop(lax,Times(t-380*MINUTE)),
            arr=Stop(jfk,Times(t+2*MINUTE)))
        val landing=arr.copy(flights=listOf(inbound))
        val empty=dep.copy(flights=emptyList())
        assertEquals("LAX–JFK",TrafficSchedule.fromBoards(jfk,empty,landing,lines,t)!!.resolve(plane,t)!!.label)
        assertNull(TrafficSchedule.fromBoards(jfk,dep,landing,lines,t)!!.resolve(plane,t))
        val copy=trip.copy(carrier="BA",number="22",operatingCode="AA3")
        val duplicate=dep.copy(flights=listOf(trip,copy))
        assertNotNull(TrafficSchedule.fromBoards(jfk,duplicate,arr,lines,t)!!.resolve(plane,t))
        val distinct=dep.copy(flights=listOf(trip,trip.copy(arr=Stop(CoreTest.shared["SFO"]!!,Times(t+370*MINUTE)))))
        assertNull(TrafficSchedule.fromBoards(jfk,distinct,arr,lines,t)!!.resolve(plane,t))
        val landedElsewhere=trip.copy(dep=trip.dep.copy(runway=Times(t-25*MINUTE,actual=t-26*MINUTE)))
        assertNull(route(landedElsewhere))
    }
}
