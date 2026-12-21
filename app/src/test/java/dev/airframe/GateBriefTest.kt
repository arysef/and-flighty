package dev.airframe

import org.junit.Test
import org.junit.Assert.*

class GateBriefTest {
    private val now=1_797_675_000_000L
    private val source=CoreTest.shared["SFO"]!!
    private val destination=CoreTest.shared["JFK"]!!
    private val departure=Stop(source,Times(now+15*MINUTE),terminal="2",gate="C17",predictedGate="Q2")
    private val arrival=Stop(destination,Times(now+5*HOUR),terminal="8",gate="39")
    private val f=Flight("flight","AA","740","American",departure,arrival,
        belt="2",ticket=Ticket(note="personal"),user="private")

    @Test fun statusFollowsFlightWithoutSayingPrivateFields() {
        val brief=f.brief(now)
        assertEquals("C17",brief.value)
        assertTrue(brief.assigned)
        assertEquals("Terminal 2",brief.terminal)
        assertEquals("",brief.belt)
        val text=brief.speech(f,"Offline")
        assertTrue(text.startsWith("Offline"))
        assertTrue(text.contains("Departure gate C17"))
        assertFalse(text.contains("private") || text.contains("personal"))
        val airborne=f.copy(dep=departure.copy(runway=Times(actual=now-10*MINUTE)))
        val summary=airborne.brief(now)
        assertEquals("39",summary.value)
        assertFalse(summary.departure)
        assertEquals("2",summary.belt)
        assertTrue(summary.speech(airborne).contains("Arrival gate 39"))
    }

    @Test fun spokenBriefUsesSingularDurationsAndPreservesTheNumbers(){
        val single=f.copy(dep=departure.copy(gateTime=Times(now,estimate=now+61*MINUTE)))
        assertTrue(single.brief(now).speech(single).contains("Delayed 1 hour 1 minute."))
        val plural=f.copy(dep=departure.copy(gateTime=Times(now,estimate=now+122*MINUTE)))
        assertTrue(plural.brief(now).speech(plural).contains("Delayed 2 hours 2 minutes."))
    }

    @Test fun noticesStayLocalAndStaleNumbersAreNotSpokenAsCurrent(){
        val first=FlightNotice("Cargo access","Long report",airport="SFO",ends=now+HOUR)
        val later=FlightNotice("Taxiway work","Unverified body",airport="JFK",starts=now+2*HOUR,ends=now+3*HOUR)
        val row=f.copy(operations=listOf(first,later),dep=f.dep.copy(
            airportDelay=69,delayReason="Earlier report",delayUpdated=now-45*MINUTE),
            arr=f.arr.copy(delayReason="Crosswind",delayExpires=now+MINUTE))
        val day=row.dayOf(now,false,true)!!
        assertEquals(listOf(first,later),day.notices)
        assertTrue(day.airports.first().delay!!.startsWith("Last report"))
        assertEquals("Crosswind",day.airports.last().delay)
        val spoken=row.brief(now).speech(row,null,day)
        assertTrue(spoken.contains("notices for SFO and JFK"))
        assertTrue(spoken.contains("Crosswind"))
        assertFalse(spoken.contains("1h 9m") || spoken.contains("Earlier report"))
        assertFalse(spoken.contains("Unverified body") || spoken.contains("Long report"))
        val flying=row.copy(dep=row.dep.copy(runway=Times(actual=now-1)))
        val updated=flying.dayOf(now+MINUTE,false,true)!!
        assertEquals(listOf(later),updated.notices)
        assertTrue(updated.airports.isEmpty())
        assertTrue(flying.brief(now).speech(flying,null,updated).contains("scheduled notices for JFK"))
        assertNull(flying.dayOf(now+3*HOUR,false,true))
    }

    @Test fun guessesAreNotGates() {
        val forecast=f.copy(dep=departure.copy(gate="")).brief(now)
        assertFalse(forecast.assigned)
        assertTrue(forecast.possible)
        assertTrue(forecast.speech(f).contains("not confirmed"))
        val none=f.copy(dep=departure.copy(gate="",predictedGate="")).brief(now)
        assertFalse(none.assigned)
        assertEquals("",none.value)
        assertTrue(none.speech(f).contains("No gate assigned"))
        for(row in listOf(f.copy(cancelled=true),f.copy(divertedTo=CoreTest.shared["ORD"]),
            f.copy(dep=departure.copy(gateTime=Times(now-9*HOUR)),arr=arrival.copy(gateTime=Times(now-2*HOUR))))) {
            val b=row.brief(now)
            assertFalse(b.assigned)
            assertTrue(b.terminal.isEmpty())
            assertTrue(b.belt.isEmpty())
            assertFalse(b.speech(row).contains("C17") || b.speech(row).contains("39"))
        }
    }

    @Test fun cancellationStaysUntilThereIsAReplacement() {
        val cancelled=f.copy(cancelled=true)
        val later=f.copy(id="alternate",number="442",dep=f.dep.copy(gateTime=Times(now+2*HOUR)))
        val future=f.copy(id="later",number="90",dep=f.dep.copy(gateTime=Times(now+3*DAY)),
            arr=f.arr.copy(gateTime=Times(now+4*DAY)))
        assertEquals(cancelled,nextPersonalTrip(listOf(cancelled,future),now))
        assertEquals(later,nextPersonalTrip(listOf(cancelled,future,later),now))
        assertEquals(cancelled,nextForWidget(listOf(cancelled,later.copy(mine=false)),now,true))
        assertEquals(future,nextPersonalTrip(listOf(cancelled,future),now+2*DAY))
    }

    private fun previous()=Inbound("inbound","AA 67",Stop(destination,Times(now-6*HOUR),
        runway=Times(actual=now-5*HOUR)),Stop(source,Times(now-5*MINUTE,now+10*MINUTE)))
    @Test fun arrivingAircraftAndWeatherAreTimeSensitive() {
        val row=f.copy(inbound=listOf(previous()),dep=f.dep.copy(temperatureC=20,weather="Clear",
            weatherUpdated=now-4*HOUR,airportDelay=44,delayExpires=now-1,warnings=listOf("High winds","High winds")),
            arr=f.arr.copy(temperatureC=1,airportDelay=45,delayExpires=now+MINUTE),leaveAt=now-2*HOUR)
        val day=row.dayOf(now,false,false)!!
        assertEquals("Flying in from JFK",day.summary!!.title)
        assertTrue(day.summary.attention)
        assertTrue(day.summary.detail.contains("Estimated") && day.summary.detail.contains("15m late"))
        assertTrue(day.airports.first().saved)
        assertEquals("68°F and clear",day.airports.first().forecast)
        assertEquals(listOf("High winds"),day.airports.first().warnings)
        assertNull(day.airports.first().delay)
        assertEquals("Delays average 45m",day.airports.last().delay)
        assertTrue(day.leave!!.startsWith("Planned"))
        val text=row.brief(now).speech(row,"Offline",day)
        assertTrue(text.contains("Flying in from JFK") && text.contains("JFK weather") && text.contains("45m"))
        assertFalse(text.contains("44m") || text.contains("clear") || text.contains("High winds"))
        assertFalse(text.contains("personal") || text.contains("private"))
        assertNull(row.copy(mine=false).dayOf(now,true,true)!!.leave)
        assertNull(row.copy(cancelled=true).dayOf(now,true,true))
        assertNull(row.dayOf(now-2*DAY,true,true))
        val departure=row.copy(dep=row.dep.copy(runway=Times(actual=now-1)))
        val inAir=departure.dayOf(now,true,true)!!
        assertEquals("1°C",inAir.airports.single().forecast)
        assertNull(inAir.leave)
        assertNull(inAir.incoming)
    }

    @Test fun aPreviousFlightIsNotAlwaysIncoming() {
        val leg=previous()
        val wrong=leg.copy(arrival=leg.arrival.copy(airport=destination))
        val diverted=leg.copy(divertedTo=CoreTest.shared["LAX"])
        assertNull(f.copy(inbound=listOf(wrong,leg)).incomingAtOrigin())
        assertNull(f.copy(inbound=listOf(diverted,leg)).incomingAtOrigin())
        assertEquals("LAX",diverted.asFlight().destination.code)
        assertTrue(leg.summaryAtOrigin(now+11*MINUTE,true).detail.contains("Arrival unconfirmed"))
        assertTrue(leg.copy(cancelled=true).summaryAtOrigin(now,true).attention)
        val landed=leg.copy(arrival=leg.arrival.copy(runway=Times(actual=now-MINUTE)))
        assertEquals("Aircraft landed at SFO",landed.summaryAtOrigin(now,true).title)
        val reached=leg.copy(arrival=leg.arrival.copy(gateTime=Times(now-2*MINUTE,actual=now)))
        assertEquals("Aircraft at SFO",reached.summaryAtOrigin(now,true).title)
        assertTrue(reached.summaryAtOrigin(now,true).detail.contains("Arrived"))
    }

    @Test fun onlyOwnActiveRecordsCanBeQuickActions() {
        val candidates=listOf(f.copy(mine=false),f.copy(random=true),f.copy(archived=true),
            f.copy(manual=true,arr=arrival.copy(gateTime=Times())))
        assertNull(nextPersonalTrip(candidates,now))
        assertEquals(f,nextPersonalTrip(candidates+f,now))
    }
}
