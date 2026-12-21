package dev.airframe

import org.junit.Test
import org.junit.Assert.*

class DiversionTest {
    private val now=1_797_675_000_000L
    private val directory=CoreTest.shared
    private val den=directory["DEN"]!!
    private val flight=Flight("a","BA","90","Example",
        Stop(directory["LHR"]!!,Times(now-2*HOUR,actual=now-2*HOUR),gate="WRONGDEP",terminal="T9"),
        Stop(directory["JFK"]!!,Times(now+HOUR,now+2*HOUR,prediction=now+3*HOUR),
            Times(now+55*MINUTE),gate="OLDGATE",terminal="WRONGTERM",weather="Snow",
            warnings=listOf("WRONGWX"),predictedGate="OLDPRED"),
        user="test",belt="WRONGBELT",ticket=Ticket(booking="PRIVATE"))
    private val pending=flight.copy(updates=listOf(Update(now,"divert","Diverted",phase=Phase.DIVERTED)))
    private val diverted=pending.copy(divertedTo=den)
    private val settings=Settings(sample=false,alerts=true,widgetTicket=true)
    private fun tile(f:Flight)=widgetData(DisplayState(true,settings,Library(Snapshot(listOf(f),now,"test")),true,true),
        WidgetKind.PASS,true,now)

    @Test fun unknownDiversionDoesNotUseTheScheduledAirport() {
        val view=pending.guidance(now)
        assertNull(view.arrival)
        assertNull(view.end)
        assertEquals("—",view.code)
        assertEquals("Pending",pending.brief(now).value)
        assertEquals("—",tile(pending).to)
        assertNull(tile(pending).route)
        assertTrue(pending.trackingSummary(now,true).contains("airport pending"))
        assertFalse(pending.shareText(now,true,false,false).contains("→ JFK"))
        assertFalse(pending.brief(now).speech(pending).contains("Diverted to JFK"))
        assertFalse(pending.isPast(now+2*HOUR+MINUTE))
        assertTrue(pending.isPast(now+9*HOUR))
        assertEquals(Phase.TAXI_OUT,pending.phase(now-MINUTE))
    }

    @Test fun noScheduledAirportGuidanceIsCarriedToAnAlternate() {
        val ui=diverted.guidance(now)
        assertEquals("DEN",ui.code)
        assertEquals(Stop(den,Times()),ui.arrival)
        assertEquals("",ui.belt)
        assertEquals("",ui.departure.gate)
        assertNull(ui.end)
        assertNull(diverted.dayOf(now,true,true))
        val summary=diverted.brief(now)
        assertFalse(summary.assigned)
        assertEquals("DEN",summary.value)
        val calendar=diverted.appointment(false,now)!!
        assertEquals(flight.originalEnd,calendar.end)
        assertTrue(calendar.body.contains("unconfirmed"))
        val tile=tile(diverted)
        assertTrue(tile.alert)
        assertEquals("DEN",tile.to)
        assertEquals("—",tile.arrival)
        val transfer=Transfer(diverted,flight,null,StopKind.CHANGE)
        assertFalse(transfer.valid)
        assertEquals(TransferStatus.DIVERTED,transfer.status)
        for(output in listOf(summary.speech(diverted),calendar.body,tile.description,diverted.trackingSummary(now,true),
            diverted.shareText(now,true,false,false))) {
            assertTrue(output,output.contains("DEN"))
            for(word in listOf("WRONG","OLD","PRIVATE",den.clock(flight.end,true)))assertFalse(output,output.contains(word))
        }
        assertTrue(diverted.timetable().filter{it.group=="Arrive"}.all{it.values.isEmpty()})
        assertEquals("OLDGATE",diverted.arr.gate)
        assertEquals("JFK",diverted.to.code)
    }

    @Test fun actualsRestoreClocksInTheCorrectTimeZoneAndMoveTheFlightToHistory() {
        val actual=now-2*MINUTE
        val row=diverted.copy(arr=diverted.arr.copy(gateTime=flight.arr.gateTime.copy(actual=actual)))
        assertTrue(row.isPast(now))
        val confirmed=row.timetable().single{it.label=="Gate arrival"}
        assertEquals(mapOf(TimingColumn.ACTUAL to actual),confirmed.values)
        assertEquals(den.clock(actual,true),confirmed.text(TimingColumn.ACTUAL,true))
        assertTrue(row.shareText(now,true,false,false).contains(den.clock(actual,true)))
        val appointment=row.appointment(false,now)!!
        assertFalse(appointment.body.contains("unconfirmed"))
        assertEquals(actual,appointment.end)
        val early=diverted.copy(arr=flight.arr.copy(gateTime=flight.arr.gateTime.copy(actual=now+MINUTE)))
        assertNull(early.guidance(now).end)
        assertFalse(early.isPast(now))
    }

    @Test fun notificationChangesPrioritizeTheDiversionAndExplicitCancellations() {
        val extra=pending.copy(arr=flight.arr.copy(gate="NEWGATE",gateTime=Times(now+6*HOUR)),belt="CHANGED")
        fun changes(a:Flight,b:Flight)=alertsBetween(listOf(a),listOf(b),settings,now)
        assertEquals("diversion",changes(flight,extra).single().category)
        assertTrue(changes(extra,diverted).single().title.contains("DEN"))
        assertTrue(changes(diverted,diverted.copy(belt="OTHER")).isEmpty())
        assertFalse(Transfer(pending,flight,null,StopKind.CHANGE).valid)
        val canceled=pending.copy(updates=listOf(Update(now,"cancel","Cancelled",phase=Phase.CANCELLED)))
        assertNull(canceled.appointment(true,now))
        assertEquals("Cancelled",canceled.trackingSummary(now,true))
        assertTrue(tile(canceled).alert)
        assertFalse(tile(canceled).description.contains("PRIVATE"))
        assertEquals(TransferStatus.CANCELED,Transfer(flight,canceled,null,StopKind.CHANGE).status)
    }
}
