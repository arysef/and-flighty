package dev.airframe

import org.junit.Test
import org.junit.Assert.*

class FlightReferenceTest {
    private val at=1797690000000L
    private val base=Sample.library(CoreTest.shared,at).visible.first()
    private val mine=base.copy(user="account",recordId="own")
    private val friend=mine.copy(user="friend",mine=false,sharedTraveler=true,recordId="theirs")

    @Test fun previewsMayStandAloneButTheSameFlightNumberCannotRestoreRemovedTravel(){
        val preview=mine.copy(user="",recordId="")
        val rows=listOf(mine)
        assertNull(friend.resolveIn(rows))
        assertSame(preview,preview.resolveIn(rows))
        val map=Page.MapView(listOf(friend,mine,preview))
        assertEquals(listOf(mine,preview),map.resolveIn(rows))
        assertTrue(map.copy(flights=listOf(friend),passport=true).resolveIn(rows).isEmpty())
        assertEquals(listOf(preview),map.resolveIn(emptyList()))
        val shared=friend.dep.airfield(true,friend.key)
        assertNull(shared.assignment(mine,at))
        assertNull(shared.assignment(null,at))
        val result=mine.dep.airfield(true,preview.key)
        assertEquals(result,result.assignment(null,at)?.target)
    }

    @Test fun gateNeverMigratesToADifferentAirport(){
        val original=mine.arr.airfield(false,mine.key).copy(locate=true)
        val alternate=CoreTest.shared["BOS"]!!
        val diverted=mine.copy(divertedTo=alternate)
        val update=original.assignment(diverted,at)!!
        assertTrue(update.interrupted)
        assertEquals("BOS",update.target.port.code)
        assertEquals("",update.target.gate)
        assertEquals("",update.target.terminal)
        val redirect=diverted.copy(divertedTo=null,
            updates=listOf(Update(at,"status","Diverted",phase=Phase.DIVERTED)))
        val pending=original.assignment(redirect,at)!!
        assertEquals("Diversion airport pending",pending.note)
        assertTrue(pending.target.gate.isBlank())
        assertTrue(pending.target.terminal.isBlank())
        val new=mine.copy(arr=mine.arr.copy(gate="14B",terminal="4"))
        assertEquals("14B",original.assignment(new,at)?.target?.gate)
        val canceled=original.assignment(new.copy(cancelled=true),at)!!
        assertTrue(canceled.interrupted)
        assertTrue(canceled.target.gate.isEmpty())
        assertTrue(canceled.target.terminal.isEmpty())
    }

    @Test fun updateCanReturnToTheOriginalGateWithoutLosingTheNotice(){
        val origin=mine.dep.airfield(true,mine.key)
        val first=origin.assignment(mine,at)
        val changed=mine.copy(dep=mine.dep.copy(gate="B17"))
        val next=origin.assignment(changed,at,first)!!
        assertEquals("B17",next.target.gate)
        val back=origin.assignment(mine,at,next)!!
        assertEquals("Gate changed from B17 to "+origin.gate,back.note)
        assertSame(back,origin.assignment(mine,at+MINUTE,back))
        assertNull(origin.assignment(friend,at,back))
        assertNull(origin.assignment(null,at,back))
    }

    @Test fun mapRespondsToPositionChangesButNotToBaggageOrTicketChanges(){
        val settled=mine.copy(arr=mine.arr.copy(gateTime=Times(actual=at-1000)))
        val next=settled.copy(belt="A24",dep=settled.dep.copy(gate="B"))
        assertEquals(settled.mapLeg(at),next.mapLeg(at+4500))
        assertNotEquals(settled.mapLeg(at),settled.copy(user="friend").mapLeg(at))
        assertNotEquals(settled.mapLeg(at),settled.copy(divertedTo=CoreTest.shared["BOS"]).mapLeg(at))
        val air=mine.copy(dep=mine.dep.copy(runway=Times(actual=at-HOUR)),
            arr=mine.arr.copy(runway=Times(estimate=at+HOUR),gateTime=Times(estimate=at+HOUR)))
        assertNotEquals(air.mapLeg(at),air.mapLeg(at+MINUTE))
        assertNotEquals(settled.mapLeg(at),air.mapLeg(at))
        val taxi=air.copy(arr=air.arr.copy(runway=Times(actual=at-100)))
        assertEquals(Phase.TAXI_IN,taxi.phase(at))
        assertEquals(settled.mapLeg(at),taxi.mapLeg(at))
    }

    @Test fun aPredictionIsNotAnAssignment(){
        val origin=mine.dep.airfield(true,mine.key)
        val blank=mine.copy(dep=mine.dep.copy(gate="",predictedGate="A4",gateRange="A1–A4"))
        val removed=origin.assignment(blank,at)!!
        assertEquals("",removed.target.gate)
        assertEquals("Gate assignment removed",removed.note)
        val confirmed=blank.copy(dep=blank.dep.copy(gate="A5"))
        assertEquals("Gate A5 assigned",removed.target.assignment(confirmed,at)?.note)
    }
}
