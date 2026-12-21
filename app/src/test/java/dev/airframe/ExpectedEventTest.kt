package dev.airframe

import java.time.Instant
import org.junit.Test
import org.junit.Assert.*

class ExpectedEventTest {
    private val t=Instant.parse("2026-12-19T17:00:00Z").toEpochMilli()
    private val landed=t+6*HOUR
    private val inside=landed+15*MINUTE
    private val raw=Sample.library(CoreTest.shared,t).visible.first{it.id=="coast"}
    private val row=raw.copy(user="self",recordId="membership",updates=emptyList(),
        dep=Stop(raw.from,Times(t),Times(t+15*MINUTE),gate="12"),
        arr=Stop(raw.to,Times(inside,estimate=inside-4*MINUTE),Times(landed),gate="6"))
    private val airborne=row.copy(dep=row.dep.copy(gateTime=Times(t,actual=t),
        runway=Times(t+15*MINUTE,actual=t+15*MINUTE)))

    @Test fun aPastEstimateIsNeverShownAsAnUpcomingArrival() {
        val now=inside+MINUTE
        assertEquals(Phase.EN_ROUTE,airborne.phase(now))
        assertEquals("Awaiting arrival update",airborne.status(now))
        assertEquals("Awaiting arrival update",airborne.countdown(now))
        assertFalse(airborne.inAirSummary(now).contains("early"))
        assertFalse(airborne.inAirSummary(now).contains("Arrives"))
        assertEquals("Awaiting arrival update",airborne.brief(now).summary)
        assertTrue(airborne.trackingSummary(now,false).startsWith("Awaiting arrival update"))
        assertFalse(airborne.atGateRecently(now))
        assertFalse(airborne.showAircraft(now,null))
        assertNull(airborne.mapLeg(now).fraction)
        val track=ObservedArc(emptyList(),0f,null,0,0,emptySet(),estimated=false)
        assertTrue(airborne.showAircraft(now,track))
        assertFalse(airborne.showAircraft(now,track.copy(estimated=true)))
        assertTrue(airborne.onTripList(now))
        val updated=airborne.copy(arr=airborne.arr.copy(gateTime=Times(inside,estimate=inside+40*MINUTE),
            runway=Times(landed,estimate=landed+35*MINUTE)))
        assertTrue(updated.status(now).startsWith("Lands in"))
        assertTrue(updated.showAircraft(now,null))
        assertNotNull(updated.mapLeg(now).fraction)
        assertTrue(updated.inAirSummary(now).contains("late"))
    }

    @Test fun runwayAndGateReportsHaveSeparateClocks() {
        assertEquals("Awaiting landing",airborne.status(landed+2*MINUTE))
        val taxi=airborne.copy(arr=airborne.arr.copy(runway=Times(landed,actual=landed)))
        assertEquals("Taxiing in",taxi.status(landed+2*MINUTE))
        assertEquals("Awaiting gate arrival",taxi.countdown(inside+3*MINUTE))
        assertEquals("6",taxi.brief(inside+3*MINUTE).value)
        val parked=taxi.copy(arr=taxi.arr.copy(gateTime=Times(inside,actual=inside+MINUTE)))
        assertTrue(parked.atGateRecently(inside+MINUTE))
        assertEquals("Arrived",parked.status(inside+2*MINUTE))
        assertEquals("Cancelled",taxi.copy(cancelled=true).status(inside+2*MINUTE))
        assertEquals("Diverted to BOS",airborne.copy(divertedTo=CoreTest.shared["BOS"]).status(inside+2*MINUTE))
    }

    @Test fun aMissingDepartureReportNeverClaimsOnTime() {
        assertEquals("Awaiting departure",row.status(t+3*MINUTE))
        val delayed=row.copy(dep=row.dep.copy(gateTime=Times(t,estimate=t+20*MINUTE)))
        assertEquals("Delayed 20m",delayed.status(t+3*MINUTE))
        for(status in listOf("Last call","Gate closed")) {
            val final=row.copy(dep=row.dep.copy(boarding=status,boardingUpdated=t))
            assertEquals(status,final.status(t+3*MINUTE))
        }
        val taxi=row.copy(dep=row.dep.copy(gateTime=Times(t,actual=t)))
        assertEquals("Awaiting takeoff",taxi.status(t+24*MINUTE))
    }

    @Test fun briefingNeverAnnouncesAnElapsedEstimateOrFutureActualAsConfirmed() {
        val stale=airborne.brief(inside+MINUTE)
        assertEquals("Last estimate",stale.timeKind)
        assertTrue(stale.speech(airborne).contains("Last estimate"))
        assertEquals("Estimated",airborne.brief(landed+2*MINUTE).timeKind)
        val prediction=row.copy(dep=row.dep.copy(gateTime=Times(t,prediction=t+MINUTE)))
        assertEquals("Last prediction",prediction.brief(t+3*MINUTE).timeKind)
        val gate=inside+8*MINUTE
        val early=airborne.copy(arr=airborne.arr.copy(
            gateTime=Times(inside,estimate=inside+3*MINUTE,actual=gate),
            runway=Times(landed,actual=landed+2*MINUTE)))
        val before=early.brief(inside+5*MINUTE)
        assertEquals("Awaiting gate arrival",before.summary)
        assertEquals("Last estimate",before.timeKind)
        assertEquals(inside+3*MINUTE,before.time)
        assertFalse(before.speech(early).contains("Actual arrival"))
        val atGate=early.brief(gate)
        assertEquals("Actual",atGate.timeKind)
        assertEquals(gate,atGate.time)
        assertEquals("Arrived",atGate.summary)
        assertEquals(gate,early.arr.gateTime.actual)
    }

    @Test fun futureActualClocksStayOutOfCountdownStatusAndProgressNotifications(){
        val departure=t+35*MINUTE
        val early=row.copy(dep=row.dep.copy(gateTime=Times(t,estimate=departure,actual=t+52*MINUTE)))
        assertEquals("Gate Departure in 35m",early.countdown(t))
        assertTrue(early.trackingSummary(t,true).contains(early.from.clock(departure,true)))
        val eta=t+40*MINUTE
        val gate=t+61*MINUTE
        val revised=airborne.copy(arr=airborne.arr.copy(gateTime=Times(inside,estimate=gate,actual=gate+10*MINUTE),
            runway=Times(landed,estimate=eta,actual=eta+15*MINUTE)))
        assertEquals("Lands in 20m",revised.status(t+20*MINUTE))
        assertTrue(revised.trackingSummary(t+20*MINUTE,true).contains(revised.to.clock(gate,true)))
        assertEquals("Lands now",revised.status(eta-1))
        assertEquals("Awaiting landing",revised.status(eta+MINUTE))
    }

    @Test fun aRunwayTimeDoesNotStandInForAGateDeparture(){
        val onlyRunway=row.copy(dep=Stop(row.from,Times(),Times(t+15*MINUTE)))
        assertEquals("Takeoff in 15m",onlyRunway.countdown(t))
        val at=t+17*MINUTE
        assertTrue(onlyRunway.trackingSummary(at,true).contains("Scheduled takeoff"))
    }

    @Test fun aSavedFlightWithoutAnyFinalReportCanStillBeRefreshed() {
        val cut=row.end+ARRIVAL_WINDOW
        val earlier=cut-1L
        val library=Library(Snapshot(listOf(row),earlier,"self"))
        val ui=DisplayState(true,Settings(sample=false),library,true,true)
        assertEquals(Phase.UNCONFIRMED,row.phase(earlier))
        assertTrue(row.onTripList(earlier))
        assertFalse(row.atGateRecently(earlier))
        assertFalse(row.inHistory(earlier))
        assertEquals(row,ui.recoveryCandidate(earlier))
        assertEquals("Check status",widgetData(ui,WidgetKind.NEXT,false,earlier).badge)
        val book=PassportEdition(listOf(row),earlier)
        assertFalse(book.valid(cut))
        assertFalse(row.onTripList(cut))
        assertTrue(row.inHistory(cut))
        assertTrue(library.pendingChanges.isEmpty())
        assertFalse(row.copy(manual=true).onTripList(earlier))
        assertFalse(row.copy(archived=true).onTripList(earlier))
        assertFalse(row.copy(cancelled=true).onTripList(earlier))
        assertFalse(row.copy(recordId="").onTripList(earlier))
    }
}
