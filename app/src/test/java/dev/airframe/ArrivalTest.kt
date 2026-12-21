package dev.airframe

import java.time.Instant
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.Assert.*

class ArrivalTest {
    private val t=Instant.parse("2026-12-19T04:00:00Z").toEpochMilli()
    private val raw=Sample.library(CoreTest.shared,t).visible.first()
    private val gate=raw.end+27*MINUTE+3727
    private val f=raw.copy(id="11111111-0000-4000-8000-111111111111",user="self", recordId="saved",belt="7A",updates=emptyList(),
        arr=raw.arr.copy(gateTime=raw.arr.gateTime.copy(actual=gate),runway=raw.arr.runway.copy(actual=gate-17*MINUTE)))
    private val base=Library(Snapshot(listOf(f),gate,"self"))
    private val ui=DisplayState(true,Settings(sample=false),base,true,true)

    @Test fun gateTimeMovesOnceFromAirportToHistoryEvenWithNoSignal(){
        val last=gate+HOUR-1
        assertEquals(Phase.TAXI_IN,f.phase(gate-1))
        assertFalse(f.atGateRecently(gate-1))
        assertTrue(f.onTripList(gate-1))
        assertTrue(f.isPast(gate))
        assertTrue(f.atGateRecently(gate))
        assertTrue(f.onTripList(last))
        assertFalse(f.inHistory(last))
        assertEquals(0,summarize(listOf(f),last).flights)
        val edition=PassportEdition(listOf(f),last)
        assertTrue(edition.all.rows.isEmpty())
        assertFalse(edition.valid(last+1))
        assertEquals(listOf(f),LogBook(listOf(f),0,last+1).rows)
        assertFalse(f.onTripList(last+1))
        assertEquals(1,summarize(listOf(f),last+1).flights)
        assertTrue(base.pendingChanges.isEmpty())
        val tile=widgetData(ui.copy(online=false),WidgetKind.NEXT,false,last)
        assertEquals(f.key,tile.key)
        assertTrue(tile.primary.contains("Belt 7A"))
        assertEquals("Offline",tile.badge)
        assertEquals(OPEN_HOME,widgetData(ui,WidgetKind.NEXT,false,last+1).key)
        assertTrue(ui.copy(online=false).timingNote(f,last)!!.contains("Last known arrival"))
        assertEquals(f,ui.recoveryCandidate(last))
        assertNull(ui.recoveryCandidate(last+1))
    }

    @Test fun archivedMeansTheTravelerCanPutALandingAwayNow(){
        val sent=base.enqueue(FlightEdit("self",f,ChangeKind.ARCHIVE),gate+MINUTE)
        assertEquals(1,sent.pendingChanges.size)
        val preview=sent.visible.single()
        assertTrue(preview.archived)
        assertFalse(preview.onTripList(gate+MINUTE))
        assertTrue(preview.inHistory(gate+MINUTE))
        val after=sent.merge(base.cloud.copy(flights=listOf(f.copy(archived=true)),refreshedAt=gate+2*MINUTE))
        assertTrue(after.pendingChanges.isEmpty())
        assertEquals(1,LogBook(after.visible,0,gate+2*MINUTE).rows.size)
        assertEquals(1,LogBook(after.visible,0,gate+2*HOUR).rows.size)
    }

    @Test fun sampleArrivalSurvivesRestartWithoutInventingAMembership(){
        val row=f.copy(recordId="",user="sample")
        val local=Library(local=listOf(row)).archiveLocally(row,gate)
        val result=Json.decodeFromString<Library>(Json.encodeToString(local))
        val reopened=result.visible.single()
        assertTrue(reopened.archived)
        assertTrue(reopened.recordId.isEmpty())
        assertTrue(reopened.inHistory(gate))
        assertTrue(result.pendingChanges.isEmpty())
        val restored=result.archiveLocally(reopened,gate+MINUTE).visible.single()
        assertTrue(restored.onTripList(gate+MINUTE))
        assertFalse(restored.inHistory(gate+MINUTE))
    }

    @Test fun aClosedGateIsNotOnTimeOrBoardingAndAFormerStatusDoesNotFollowThePlane(){
        val departure=gate+20*MINUTE
        val baseFlight=f.copy(dep=Stop(f.from,Times(departure),gate="B12",boarding="Gate closed",boardingUpdated=gate),
            arr=Stop(f.to,Times(departure+6*HOUR)))
        val tile=widgetData(ui.copy(library=Library(base.cloud.copy(flights=listOf(baseFlight)))),WidgetKind.NEXT,false,gate)
        assertEquals("Gate closed",tile.badge)
        assertTrue(tile.warning)
        assertEquals("Gate closed",baseFlight.brief(gate).summary)
        assertTrue(baseFlight.dep.boardingReport(gate+1,true).contains(f.from.clock(gate,true)))
        assertEquals("Gate closed",baseFlight.status(gate))
        val last=baseFlight.copy(dep=baseFlight.dep.copy(boarding="Last call"))
        assertEquals("Last call",last.status(gate))
        assertEquals("Last call",last.brief(gate).summary)
        assertEquals(Phase.BOARDING,last.phase(gate))
        val departing=last.copy(dep=last.dep.copy(gateTime=Times(departure,actual=departure)))
        assertEquals("Taxiing out",departing.status(departure))
        assertFalse(departing.brief(departure).summary.contains("Last call"))
    }

    @Test fun noClaimWithoutConfirmedGateAndDontHideTheConnection(){
        val touched=f.copy(arr=f.arr.copy(gateTime=Times(scheduled=gate-3*MINUTE,estimate=gate)))
        assertEquals(Phase.TAXI_IN,touched.phase(gate+MINUTE))
        for(row in listOf(touched,f.copy(cancelled=true),f.copy(archived=true),f.copy(manual=true)))
            assertFalse(row.atGateRecently(gate+MINUTE))
        val diverted=f.copy(divertedTo=CoreTest.shared["BOS"])
        assertTrue(diverted.atGateRecently(gate+MINUTE))
        assertFalse(widgetData(ui.copy(library=Library(base.cloud.copy(flights=listOf(diverted)))),
            WidgetKind.NEXT,false,gate+MINUTE).primary.contains("Belt"))
        val next=f.copy(id="next",dep=Stop(f.to,Times(gate+45*MINUTE)),
            arr=Stop(CoreTest.shared["BOS"]!!,Times(gate+3*HOUR)),belt="")
        assertEquals(next,nextForWidget(listOf(f,next),gate+MINUTE,false))
    }
}
