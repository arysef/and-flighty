package dev.airframe

import org.junit.Assert.*
import org.junit.Test

class FiledRouteTest {
    private val now=1_800_000_000_000L
    private val bos=Airport("BOS","Boston","Logan","US",Point(42.365,-71.01),"America/New_York")
    private val dal=Airport("DAL","Dallas","Love Field","US",Point(32.847,-96.852),"America/Chicago")
    private val f=Flight("leg","WN","1542","Southwest",
        Stop(bos,Times(scheduled=now+16*HOUR)),Stop(dal,Times(scheduled=now+20*HOUR)),mine=false)
    private val carriers=listOf(Carrier("sw","WN","Southwest","SWA"))
    private val leg=requireNotNull(f.planLeg(carriers,now))
    private val turns=listOf(Point(42.1,-71.6),Point(41.85,-74.1),Point(39.6,-79.5),
        Point(38.8,-86.4),Point(34.4,-93.0),Point(33.0,-95.5),Point(33.2,-96.5))

    @Test fun followedFlightUsesOperatingCarrierAndOriginalSchedule() {
        assertEquals(RouteQuery("SWA1542","BOS","DAL",now+16*HOUR),leg.query)
        val partner=f.copy(carrier="AB",number="223",operatingCode="WN 01542",
            dep=f.dep.copy(gateTime=f.dep.gateTime.copy(estimate=now+17*HOUR)))
        assertEquals(leg,partner.planLeg(carriers,now))
        assertNull(f.planLeg(carriers+Carrier("other","WN","Also WN","ZZZ"),now))
        assertNull(f.planLeg(emptyList(),now))
        assertNull(f.copy(operatingCode="unverified").planLeg(carriers,now))
    }

    @Test fun gateChangesKeepTheRouteButRefilingAndDepartureInvalidateIt() {
        assertEquals(leg,f.copy(arr=f.arr.copy(gate="22")).planLeg(carriers,now))
        assertNotEquals(leg,f.copy(updates=listOf(Update(now,"plan","Filed"))).planLeg(carriers,now))
        assertNotEquals(leg,f.copy(dep=f.dep.copy(gateTime=Times(scheduled=now+13*HOUR))).planLeg(carriers,now))
        for(changed in listOf(f.copy(cancelled=true),f.copy(manual=true),f.copy(random=true),f.copy(archived=true),
            f.copy(divertedTo=dal.copy(code="DFW")),f.copy(dep=f.dep.copy(runway=Times(actual=now))),
            f.copy(dep=f.dep.copy(gateTime=Times(actual=now,scheduled=now+HOUR))),
            f.copy(updates=listOf(Update(now,"state","In flight",phase=Phase.EN_ROUTE)))))
            assertNull(changed.planLeg(carriers,now))
        assertNull(f.planLeg(carriers,now-DAY))
        assertNull(f.planLeg(carriers,now+17*HOUR))
    }

    @Test fun airportEndpointsAndAllTurnsSurviveAtAnyScale() {
        val route=requireNotNull(leg.path(turns))
        assertEquals(bos.pos,route.first())
        assertEquals(dal.pos,route.last())
        assertEquals(turns,route.filter{it in turns})
        assertEquals(route,leg.path(listOf(leg.origin)+turns.first()+turns+leg.destination))
        assertTrue(route.size in 85..350)
        assertTrue(route.zipWithNext(::distanceMiles).max()<30)
    }

    @Test fun fragmentsAndImplausibleRoutesNeverDisplaceTheFallback() {
        for(points in listOf(emptyList(),turns.take(1),turns.take(3),turns.reversed(),
            turns+turns.first(),listOf(leg.origin,leg.destination),List(257){turns[0]},
            turns.toMutableList().apply{set(2,Point(Double.NaN,-81.0))},
            turns.toMutableList().apply{set(2,Point(-25.0,124.0))},
            turns.toMutableList().apply{set(3,Point(0.0,0.0))}))
            assertNull(leg.path(points))
    }

    @Test fun pacificPathDoesNotWrapThroughGreenwich() {
        val pacific=leg.copy(origin=Point(38.0,160.0),destination=Point(38.0,-160.0))
        val route=requireNotNull(pacific.path(listOf(Point(38.0,163.0),Point(39.0,177.0),
            Point(39.0,-177.0),Point(38.0,-163.0))))
        assertTrue(route.all{kotlin.math.abs(it.lon)>=159.9})
    }

    @Test fun expiredOrReplacedPlansAreNeverShown() {
        val plan=PlanPreview(leg,requireNotNull(leg.path(turns)),now)
        assertTrue(plan.appliesTo(leg,now+29*MINUTE))
        assertFalse(plan.appliesTo(leg,now+30*MINUTE))
        assertFalse(plan.appliesTo(leg,now-1))
        assertFalse(plan.appliesTo(null,now))
        assertFalse(plan.appliesTo(leg.copy(revision=now),now))
        assertFalse(plan.appliesTo(leg.copy(query=leg.query.copy(ident="SWA12")),now))
    }
}
