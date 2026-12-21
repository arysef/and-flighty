package dev.airframe

import java.time.*
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class FlightFactsTest {
    val now=Instant.parse("2026-05-02T12:00:00Z").toEpochMilli()
    val sample=Sample.library(CoreTest.shared,now).visible.first()
    @Test fun predictionsExplainTheLiveClockWithoutChangingDelayHistory(){
        val midnight=Instant.parse("2026-05-03T00:00:00Z").toEpochMilli()
        val planned=midnight+30*MINUTE
        val times=Times(planned,prediction=planned-53*MINUTE)
        val f=sample.copy(arr=sample.arr.copy(gateTime=times,runway=Times()),
            dep=sample.dep.copy(gateTime=Times(actual=now-HOUR),runway=Times(actual=now-55*MINUTE)),updates=emptyList())
        assertEquals(-53,times.liveDelta)
        assertTrue(times.predictedOnly)
        assertNull(f.arrivalDelta)
        assertEquals("Gate arrival predicted 53m early",f.gateOutlook(now))
        val revised=times.copy(estimate=planned+12*MINUTE,actual=planned-6*MINUTE)
        assertEquals(12,revised.asOf(midnight).liveDelta)
        assertFalse(revised.asOf(midnight).predictedOnly)
        assertEquals(-6,revised.asOf(planned).liveDelta)
        assertNull(Times(scheduled=planned).liveDelta)
        assertNull(Times(prediction=planned).liveDelta)
        val future=f.copy(dep=f.dep.copy(gateTime=Times(now+HOUR,prediction=now+HOUR+14*MINUTE),
            runway=Times(),boarding=""))
        assertEquals("Predicted 14m late",future.status(now))
        assertNull(future.departureDelta)
    }

    @Test fun taxiCountdownRequiresAnUnambiguousNextEvent() {
        val taxi=sample.copy(dep=sample.dep.copy(gateTime=Times(actual=now-3*MINUTE),
            runway=Times(estimate=now+14*MINUTE)),arr=sample.arr.copy(
            gateTime=Times(estimate=now+4*HOUR),runway=Times(estimate=now+3*HOUR)),updates=emptyList())
        assertEquals(Phase.TAXI_OUT,taxi.phase(now))
        assertEquals("Takeoff in 14m",taxi.countdown(now))
        assertEquals("Takeoff now",taxi.countdown(now+13*MINUTE+1))
        assertEquals("Awaiting takeoff",taxi.countdown(now+15*MINUTE))
        val unknown=taxi.copy(dep=taxi.dep.copy(runway=Times(actual=now+2*MINUTE)))
        assertNull(unknown.nextAirEvent(Phase.TAXI_OUT,now))
        assertEquals("Taxiing out",unknown.countdown(now))
        assertEquals("Landing in 2h 58m",unknown.countdown(now+2*MINUTE))
        assertFalse(taxi.justTookOff(now+14*MINUTE))
        assertFalse(unknown.justTookOff(now+2*MINUTE-1))
        assertTrue(unknown.justTookOff(now+2*MINUTE))
        assertTrue(unknown.justTookOff(now+7*MINUTE-1))
        assertFalse(unknown.justTookOff(now+7*MINUTE))
        assertFalse(unknown.copy(cancelled=true).justTookOff(now+3*MINUTE))
        assertNull(unknown.departureHeadline(now+MINUTE))
        assertEquals("Took Off Just Now",unknown.departureHeadline(now+6*MINUTE))
        assertEquals("Took Off 5m ago",unknown.departureHeadline(now+7*MINUTE))
        assertEquals("Took Off 9m ago",unknown.departureHeadline(now+12*MINUTE-1))
        assertNull(unknown.departureHeadline(now+12*MINUTE))
        assertNull(unknown.copy(cancelled=true).departureHeadline(now+8*MINUTE))
        val gate=Times(now+4*HOUR,prediction=now+4*HOUR-46*MINUTE)
        val predicted=unknown.copy(arr=unknown.arr.copy(gateTime=gate,airportDelay=null))
        assertEquals("Gate arrival predicted 46m early",predicted.inAirSummary(now+14*MINUTE))
        val official=predicted.copy(arr=predicted.arr.copy(gateTime=gate.copy(estimate=now+4*HOUR+3*MINUTE)))
        assertEquals("Arrives at gate 3m late",official.inAirSummary(now+14*MINUTE))
        val landed=unknown.copy(arr=unknown.arr.copy(runway=Times(actual=now+3*HOUR)))
        assertEquals("Gate Arrival in 10m",landed.countdown(now+230*MINUTE))
    }

    @Test fun anAirportWideDelayIsNotAddedToAnIndividualEstimate(){
        val flight=sample.copy(recordId="trip",user="sample",updates=emptyList(),cancelled=false,manual=false,
            dep=sample.dep.copy(gateTime=Times(actual=now-HOUR),runway=Times(actual=now-43*MINUTE)),
            arr=sample.arr.copy(gateTime=Times(now+2*HOUR,estimate=now+89*MINUTE,actual=now+3*HOUR),
                runway=Times(estimate=now+77*MINUTE),airportDelay=77,delayReason="Congestion",
                delayUpdated=now-MINUTE,delayExpires=now+10*MINUTE))
        val state=DisplayState(connected=true,online=true,listening=true,settings=Settings(sample=false),
            library=Library(cloud=Snapshot(listOf(flight),now,"sample")))
        assertEquals(DelaySource.MONITORING,state.delaySource(flight,now))
        assertEquals("Arrives at gate 31m early",flight.gateOutlook(now))
        val status=flight.inAirSummary(now,false,state.delaySource(flight,now))
        assertTrue(status.contains("31m early."))
        assertTrue(status.contains("1h 17m late."))
        assertTrue(status.contains("Watching for changes"))
        assertEquals(DelaySource.REPORT,state.copy(listening=false).delaySource(flight,now))
        assertEquals(DelaySource.REPORT,state.delaySource(flight.copy(recordId="changed"),now))
        assertEquals(DelaySource.SAVED,state.copy(online=false).delaySource(flight,now))
        assertEquals(DelaySource.SAVED,state.delaySource(flight,now+15*MINUTE))
        val saved=flight.inAirSummary(now,false,DelaySource.SAVED)
        assertFalse(saved.contains("Watching"))
        assertFalse(saved.contains("are running"))
        assertEquals(77,flight.arrivalDelayAt(now))
        assertNull(flight.arrivalDelayAt(now+10*MINUTE))
        assertNull(flight.copy(cancelled=true).arrivalDelayAt(now))
        assertNull(flight.copy(divertedTo=CoreTest.shared["DEN"]).arrivalDelayAt(now))
        assertNull(flight.copy(arr=flight.arr.copy(runway=Times(actual=now))).arrivalDelayAt(now))
        assertNull(flight.copy(arr=flight.arr.copy(airportDelay=14)).arrivalDelayAt(now))
        assertNull(flight.copy(arr=flight.arr.copy(delayUpdated=now+10*MINUTE)).arrivalDelayAt(now))
        assertNull(flight.copy(arr=flight.arr.copy(runway=Times(estimate=now-2*MINUTE))).arrivalDelayAt(now))
        assertEquals("Arrives at gate 31m early",flight.inAirSummary(now+10*MINUTE))
    }

    @Test fun halfHourAndQuarterHourTimeZonesAndArrivalDate(){
        val india=CoreTest.shared["DEL"]!!
        val ktm=CoreTest.shared["KTM"]!!
        val leg=sample.copy(dep=sample.dep.copy(airport=india),arr=sample.arr.copy(airport=ktm))
        assertEquals(15,leg.zoneChange())
        assertEquals("+15 min",zoneDuration(15))
        assertEquals("−5h 30m",zoneDuration(-330))
        assertEquals(" +2",dayShift(LocalDate.of(2026,12,31),LocalDate.of(2027,1,2)))
    }
    @Test fun onlyFlightyLiveLinksAndPublicFlightFactsCanBeShared(){
        val f=sample.copy(sharingUrl="https://live.flighty.app/demo",ticket=Ticket("89B",booking="FAKEPNR",note="private"))
        val text=f.shareText(now,false,false,true)
        assertTrue(text.contains(f.sharingUrl))
        assertFalse(text.contains("89B") || text.contains("FAKEPNR") || text.contains("private"))
        assertFalse(f.shareText(now,true,true,true).contains(f.sharingUrl))
        assertNull(f.copy(sharingUrl="https://live.flighty.app@other.test/x").liveUrl())
        assertNull(f.copy(sharingUrl="http://live.flighty.app/x").liveUrl())
    }
    @Test fun aDepartureDelayedPastMidnightDatesBothClocksInSharedText(){
        val jfk=CoreTest.shared["JFK"]!!
        val lax=CoreTest.shared["LAX"]!!
        val scheduled=jfk.local(LocalDate.of(2026,12,31),LocalTime.of(23,50))
        val delayed=scheduled+35*MINUTE
        val f=Flight("trip","AA","3","American",
            Stop(jfk,Times(scheduled,estimate=delayed)),
            Stop(lax,Times(scheduled+6*HOUR,estimate=delayed+6*HOUR)))
        val message=f.shareText(scheduled-MINUTE,true,false,false)
        assertTrue(message.substringBefore('\n').contains("Dec 31"))
        assertTrue(message.contains("JFK Jan 1, 00:25 EST"))
        assertTrue(message.contains("LAX Jan 1, 03:25 PST"))
        val onTime=f.copy(dep=Stop(jfk,Times(scheduled)))
        val ordinary=onTime.shareText(scheduled-MINUTE,true,false,false)
        assertTrue(ordinary.contains("JFK 23:50 EST → LAX 03:25 PST +1"))
    }

    @Test fun remainingForecastDurationsUseTheObservedStartThroughAClockChange(){
        val jfk=CoreTest.shared["JFK"]!!
        val start=jfk.local(LocalDate.of(2026,3,8),LocalTime.of(1,55))
        val f=Flight("trip","AA","3","American",
            Stop(jfk,Times(start-20*MINUTE,estimate=start-12*MINUTE,actual=start),
                Times(start,estimate=start+10*MINUTE)),
            Stop(CoreTest.shared["LAX"]!!,Times(start+6*HOUR)))
        val taxi=f.timetable(f.guidance(start+MINUTE)).first{it.label=="Taxi"}
        assertEquals(20*MINUTE,taxi.values[TimingColumn.SCHEDULED])
        assertEquals(10*MINUTE,taxi.values[TimingColumn.ESTIMATED])
    }

    @Test fun timetableCanUseAnActualStartForAnEstimatedFinish(){
        val f=sample.copy(dep=sample.dep.copy(gateTime=Times(now,actual=now+MINUTE),
            runway=Times(now+7*MINUTE,estimate=now+12*MINUTE)))
        val taxi=f.timetable().first{it.label=="Taxi"}
        assertEquals(7*MINUTE,taxi.values[TimingColumn.SCHEDULED])
        assertEquals(11*MINUTE,taxi.values[TimingColumn.ESTIMATED])
        assertNull(taxi.values[TimingColumn.ACTUAL])
        assertEquals("7m",taxi.text(TimingColumn.SCHEDULED,false))
    }
    @Test fun visiblePercentagesPreserveTotalsAndUseStableTies(){
        assertEquals(listOf(87,7,0,0,6,0,0),apportionedPercentages(listOf(40,3,0,0,3,0,0)))
        assertEquals(listOf(0,0,0),apportionedPercentages(listOf(0,0,0)))
        assertEquals(listOf(34,33,33),apportionedPercentages(listOf(1,1,1)))
    }
    @Test fun deviceTimeAndAirportTimeAreDifferent(){
        val time=Instant.parse("2026-12-19T04:07:00Z").toEpochMilli()
        assertEquals("10:07 PM",eventTime(time,"h:mm a",ZoneId.of("America/Chicago")))
        assertEquals("11:07 PM",CoreTest.shared["JFK"]!!.clock(time))
        val f=sample.copy(equipment=Equipment(firstFlight="2014-02-12"))
        assertEquals("2014-02-11",f.localFirstFlight(ZoneId.of("America/Chicago")).toString())
        assertEquals("2014-02-12",f.born.toString())
    }
    @Test fun radarPreservesTheEdgesAndCorrectsForMercator(){
        val grid=RadarGrid.from(listOf(Point(55.0,-130.0),Point(20.0,-130.0),
            Point(55.0,-60.0),Point(20.0,-60.0)))!!
        val rows=grid.rows(6553,4279,1000)
        assertTrue(rows.first() in 0..4 && rows.last() in 4274..4278)
        assertTrue(rows[500]>2140)
        assertTrue(rows.asList().zipWithNext().all{it.first<=it.second})
        assertEquals((0..999).toList(),grid.rows(2000,1000,1000).toList())
        assertNull(RadarGrid.from(List(4){Point(0.0,1.0)}))
    }
}
