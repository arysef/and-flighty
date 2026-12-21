package dev.airframe

import org.junit.Assert.*
import org.junit.Test

class InboundStatusTest {
    private val t=1_797_675_000_000L
    private val bos=CoreTest.shared["BOS"]!!
    private val jfk=CoreTest.shared["JFK"]!!
    private val lax=CoreTest.shared["LAX"]!!
    private val plane=Equipment(tail="N-123XY")
    private val leg=Inbound("prior","AA 42",
        Stop(bos,Times(t-HOUR,actual=t-HOUR),Times(actual=t-42*MINUTE)),
        Stop(jfk,Times(t+5*MINUTE,t-3*MINUTE),terminal="8",gate="3"),plane)
    private val trip=Flight("onward","AA","3","American",Stop(jfk,Times(t+2*HOUR)),
        Stop(lax,Times(t+8*HOUR)),equipment=plane.copy(tail="n123xy"),inbound=listOf(leg),user="sample")
    private val lib=Library(local=listOf(trip))

    private fun scheduledLeg(id:String,from:Airport,to:Airport,minutes:Long)=Inbound(id,"AA $id",
        Stop(from,Times(t+minutes*MINUTE)),Stop(to,Times(t+(minutes+25)*MINUTE)),plane)

    @Test fun stopsCountRemainingLandingsEvenWhenTheChainRevisitsAnAirport(){
        val last=scheduledLeg("1",bos,jfk,75)
        val middle=scheduledLeg("2",jfk,bos,35)
        val first=scheduledLeg("3",lax,jfk,-5)
        val f=trip.copy(inbound=listOf(last,middle,first),updates=List(10){Update(t,"plan","Changed")})
        assertEquals(3,f.inboundStopsAway(t))
        val landed=first.copy(arrival=first.arrival.copy(runway=Times(actual=t+10*MINUTE)))
        val revised=f.copy(inbound=listOf(last,middle,landed))
        assertEquals(3,revised.inboundStopsAway(t+9*MINUTE))
        assertEquals(2,revised.inboundStopsAway(t+10*MINUTE))
        val parked=middle.copy(arrival=middle.arrival.copy(gateTime=Times(actual=t+60*MINUTE)))
        assertEquals(1,f.copy(inbound=listOf(last,parked,first)).inboundStopsAway(t+61*MINUTE))
        assertEquals("1 stop away",1.stopsAwayLabel())
        assertEquals("3 stops away",3.stopsAwayLabel())
    }

    @Test fun actualMovementOutranksOldLegsAndElapsedSchedulesNeverProveALanding(){
        val stale=scheduledLeg("old",lax,bos,-90)
        val future=scheduledLeg("last",bos,jfk,20)
        assertNull(trip.copy(inbound=listOf(future,stale)).inboundStopsAway(t))
        assertNull(trip.inboundStopsAway(t))
        assertEquals(1,trip.copy(inbound=listOf(leg,stale)).inboundStopsAway(t-5*MINUTE))
        val taxi=future.copy(departure=future.departure.copy(gateTime=Times(t,actual=t)))
        assertEquals(1,trip.copy(inbound=listOf(taxi,stale)).inboundStopsAway(t))
        val landed=future.copy(arrival=future.arrival.copy(runway=Times(actual=t)))
        assertNull(trip.copy(inbound=listOf(landed)).inboundStopsAway(t))
        val parked=future.copy(arrival=future.arrival.copy(gateTime=Times(actual=t)))
        assertNull(trip.copy(inbound=listOf(parked)).inboundStopsAway(t))
    }

    @Test fun disconnectedOrDisruptedAssignmentsNeverProducePreciseCounts(){
        val last=scheduledLeg("last",bos,jfk,75)
        val earlier=scheduledLeg("first",lax,bos,10)
        fun withEarlier(leg:Inbound)=trip.copy(inbound=listOf(last,leg))
        assertEquals(2,withEarlier(earlier).inboundStopsAway(t))
        for(broken in listOf(earlier.copy(cancelled=true),earlier.copy(divertedTo=jfk),
            earlier.copy(equipment=Equipment(tail="N777AA")),earlier.copy(id=last.id),
            earlier.copy(arrival=Stop(bos,Times())),scheduledLeg("other",lax,jfk,15),
            scheduledLeg("late",lax,bos,92))){
            assertNull(withEarlier(broken).inboundStopsAway(t))
        }
        val missingTail=withEarlier(earlier).copy(equipment=Equipment())
        assertEquals(2,missingTail.inboundStopsAway(t))
        assertNull(missingTail.copy(inbound=listOf(last,earlier.copy(equipment=Equipment(tail="N5")))).inboundStopsAway(t))
        assertNull(trip.copy(inbound=listOf(last.copy(id=trip.id))).inboundStopsAway(t))
        assertNull(trip.copy(inbound=emptyList()).inboundStopsAway(t))
    }

    @Test fun onlyAConfirmedLandingAtTheRightAirportCanAnchorTheRemainingStops(){
        val last=scheduledLeg("last",bos,jfk,60)
        val arrival=Stop(bos,Times(t-15*MINUTE,actual=t-10*MINUTE))
        val prior=scheduledLeg("first",lax,bos,-40).copy(arrival=arrival)
        fun count(previous:Inbound)=trip.copy(inbound=listOf(last,previous)).inboundStopsAway(t)
        assertEquals(1,count(prior))
        assertNull(count(prior.copy(divertedTo=lax)))
        assertNull(count(prior.copy(arrival=arrival.copy(airport=jfk))))
        assertNull(count(prior.copy(equipment=Equipment(tail="N890XY"))))
        assertNull(count(prior.copy(cancelled=true)))
    }

    @Test fun aTakeoffWithNoRemainingArrivalClockCannotStayLiveIndefinitely(){
        val missing=leg.copy(arrival=Stop(jfk,Times()))
        assertFalse(missing.event(t).flying)
        assertNull(trip.copy(inbound=listOf(missing)).inboundStopsAway(t))
        assertFalse(missing.summaryAtOrigin(t,true).title.contains("Flying"))
        val revised=missing.copy(arrival=Stop(jfk,Times(),Times(estimate=t+6*MINUTE)))
        assertTrue(revised.event(t).flying)
        assertEquals(1,trip.copy(inbound=listOf(revised)).inboundStopsAway(t))
    }

    @Test fun stopsAreForTheUpcomingAircraftOnly(){
        val f=trip.copy(inbound=listOf(scheduledLeg("last",bos,jfk,65)))
        assertEquals(1,f.copy(mine=false).inboundStopsAway(t))
        assertNull(f.copy(manual=true).inboundStopsAway(t))
        assertNull(f.copy(cancelled=true).inboundStopsAway(t))
        assertNull(f.copy(divertedTo=bos).inboundStopsAway(t))
        assertNull(f.copy(dep=f.dep.copy(gateTime=Times(actual=t))).inboundStopsAway(t))
        assertNull(f.copy(updates=listOf(Update(t,"status","Flying",phase=Phase.EN_ROUTE))).inboundStopsAway(t))
    }

    @Test fun staleEstimatesHaveNoDeltaAndDoNotProveFlightOrArrival(){
        val row=leg.row(t,true)
        assertEquals("Arrival unconfirmed",row.clock)
        assertEquals("",row.status)
        assertTrue(row.warning)
        assertFalse(leg.event(t).flying)
        assertTrue(leg.event(t-5*MINUTE).flying)
        assertEquals("8m early",leg.row(t-5*MINUTE,false).status)
        val warning=leg.summaryAtOrigin(t,true)
        assertEquals("Inbound status pending",warning.title)
        assertTrue(warning.attention)
        assertTrue(warning.detail.endsWith("Arrival unconfirmed"))
        assertFalse(trip.brief(t).speech(trip,null,trip.dayOf(t,true,true)).contains("Flying in"))
    }
    @Test fun lateLandingAndConfirmedGateAreDifferentEvents(){
        val late=leg.copy(arrival=leg.arrival.copy(gateTime=Times(t+5*MINUTE,t+4*MINUTE),
            runway=Times(t-2*MINUTE)))
        assertEquals("Landing unconfirmed",late.row(t,true).clock)
        assertEquals("",late.row(t,true).status)
        assertFalse(late.event(t).flying)
        val landed=leg.copy(arrival=leg.arrival.copy(runway=Times(actual=t-2*MINUTE)))
        assertTrue(landed.row(t,true).clock.contains("Gate arrival pending"))
        assertTrue(landed.summaryAtOrigin(t,true).detail.endsWith("Gate arrival pending"))
        val parked=landed.copy(arrival=landed.arrival.copy(gateTime=landed.arrival.gateTime.copy(actual=t+MINUTE)))
        assertEquals(landed.row(t,false),parked.row(t,false))
        assertEquals(landed.summaryAtOrigin(t,true),parked.summaryAtOrigin(t,true))
        assertEquals("4m early",parked.row(t+MINUTE,true).status)
        assertFalse(parked.row(t+MINUTE,true).warning)
        assertTrue(parked.summaryAtOrigin(t+MINUTE,true).title.startsWith("Aircraft at"))
    }
    @Test fun forecastsSchedulesAndDisruptionsStayDistinct(){
        val f=leg.copy(arrival=leg.arrival.copy(gateTime=Times(t+HOUR,prediction=t+2*HOUR)))
        assertTrue(f.row(t,false).clock.startsWith("Pred."))
        assertEquals("",f.row(t,true).status)
        assertTrue(f.copy(arrival=f.arrival.copy(gateTime=Times(t+HOUR))).row(t,true).clock.startsWith("Sched."))
        assertEquals("Arrival time pending",f.copy(arrival=f.arrival.copy(gateTime=Times())).row(t,true).clock)
        assertEquals(InboundRow("","Cancelled",true),leg.copy(cancelled=true).row(t,true))
        assertEquals(InboundRow("To LAX","Diverted",true),leg.copy(divertedTo=lax).row(t,true))
    }
    @Test fun inboundFreshnessFollowsOnlyTheSupplyingTrip() {
        val parent=trip.copy(recordId="record",user="passenger",checkedAt=t-MINUTE)
        val current=Library(cloud=Snapshot(listOf(parent),t-8*MINUTE,"passenger"))
        val detail=current.priorLeg(parent,leg)!!
        val expanded=Page.MapView(listOf(detail.original),inboundOf=parent.key)
        val field=leg.arrival.airfield(false,detail.original.key,parent.key)
        assertEquals(t-MINUTE,detail.original.checkedAt)
        assertEquals(t-MINUTE,detail.resolveIn(current.visible,t-8*MINUTE)!!.checkedAt)
        assertEquals(t,detail.resolveIn(current.visible,t)!!.checkedAt)
        assertEquals(t,field.resolveIn(current.visible,t)!!.checkedAt)
        assertEquals(t,expanded.resolveIn(current.visible,t).single().checkedAt)
        assertEquals(0L,detail.resolveIn(listOf(parent.copy(checkedAt=0,recordId="")),t)!!.checkedAt)
        val preview=Library().priorLeg(parent.copy(user="",recordId=""),leg)!!
        assertEquals(t-MINUTE,preview.resolveIn(emptyList(),t)!!.checkedAt)
        assertNull(detail.resolveIn(emptyList(),t))
    }

    @Test fun gateAndRouteFollowTheOriginalTripAndStopOnAnAircraftSwap(){
        val route=lib.priorLeg(trip,leg)!!
        assertEquals(trip.key,route.inboundOf)
        val expanded=Page.MapView(listOf(route.original),inboundOf=route.inboundOf)
        val field=leg.arrival.airfield(false,route.original.key,route.inboundOf)
        val revised=leg.copy(arrival=leg.arrival.copy(gate="7A"))
        val fresh=lib.add(trip.copy(inbound=listOf(revised)))
        assertEquals("7A",route.resolveIn(fresh.visible)!!.arr.gate)
        assertEquals("7A",expanded.resolveIn(fresh.visible).single().arr.gate)
        assertEquals("Gate changed from 3 to 7A",field.assignment(field.resolveIn(fresh.visible),t)!!.note)
        val swapped=trip.copy(equipment=plane.copy(tail="N351XX"))
        assertNull(swapped.incomingAtOrigin())
        assertNull(lib.add(swapped).priorLeg(swapped,leg))
        val others=listOf(Library(),lib.add(swapped),lib.add(trip.copy(inbound=listOf(leg,leg))),
            lib.add(trip.copy(inbound=listOf(leg.copy(id="other")))),lib.drop(trip.key).add(trip.copy(user="someone")))
        for(other in others){
            assertNull(route.resolveIn(other.visible))
            assertTrue(expanded.resolveIn(other.visible).isEmpty())
            assertNull(field.assignment(field.resolveIn(other.visible),t))
        }
    }
    @Test fun anotherTravelersSameFlightNeverProvidesTheInboundTicket(){
        val guest=leg.asFlight().copy(user="someone",sharedTraveler=true,mine=false,ticket=Ticket(note="guest"))
        val shared=lib.add(guest)
        val projection=shared.priorLeg(trip,leg)!!
        assertEquals(trip.key,projection.inboundOf)
        assertEquals("",projection.resolveIn(shared.visible)!!.ticket.note)
        val own=leg.asFlight().copy(user="sample",ticket=Ticket(note="mine"))
        val personal=shared.add(own)
        val target=personal.priorLeg(trip,leg)!!
        assertNull(target.inboundOf)
        assertEquals(own,target.resolveIn(personal.visible))
    }
}
