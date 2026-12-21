package dev.airframe

import java.util.UUID
import org.junit.Test
import org.junit.Assert.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

class SavedTracksTest {
    private val ix=CoreTest.shared
    private val t=1_797_665_116_000L
    private val carriers=listOf(Carrier("line","ZX","Sample Air","SMP"))
    private val owner=UUID.randomUUID().toString()
    private val f=Flight("xy","ZX","301","Sample Air",
        Stop(ix["SFO"]!!,Times(t-5*HOUR),Times(actual=t-290*MINUTE)),
        Stop(ix["JFK"]!!,Times(t+10*MINUTE)),
        user=owner,equipment=Equipment(tail="N101"))
    private val landed=f.copy(arr=f.arr.copy(runway=Times(actual=t-5*MINUTE)))
    private val active=CommercialTrack.forFlight(f,carriers,t-HOUR)!!
    private val leg=CommercialTrack.landed(landed,carriers,t)!!
    private val samples=listOf(-295,-201,-200,-45,-44,-2).map{
        PlaneFix(Point(40.0,-90.0+it*.15),t+it*MINUTE,448.0,32800,81.0)
    }
    private val data=FlightTrails(owner,listOf(RetainedTrail(active.identity,samples)))
    private fun profile(row:Flight=landed,id:String=owner)=
        Library(Snapshot(listOf(row),t,id,carriers=carriers))

    @Test fun onLandingOnlyContinuousIntervalsSurviveAndNoOldCallCanPoll(){
        val change=SavedTracks().reconcile(profile(),data,t+7*DAY)
        val file=change.updated.fileFor(owner,leg)!!
        assertFalse(file.contains("N101"))
        val saved=change.writes.getValue(file)!!
        val history=Observations(saved.samples)
        assertEquals(2*MINUTE,history.observedMillis)
        assertEquals(samples.slice(1..4),history.samples)
        assertNull(CommercialTrack.forFlight(landed,carriers,t))
        assertNull(CommercialTrack.landed(landed,carriers,t-HOUR))
        assertNull(CommercialTrack.landed(f,carriers,t+DAY))
        val display=PositionDisplay(leg,true,history,null,landed=true)
        val arc=display.observedArc(landed,84)!!
        assertEquals(arc.points.lastIndex.toFloat(),arc.index,0f)
        assertEquals(samples[1].point,arc.points[arc.first])
        assertEquals(samples[4].point,arc.points[arc.last])
        assertTrue(arc.breaks.isNotEmpty())
        assertNull(arc.ahead)
        val stored=Json.decodeFromString<SavedTracks>(Json.encodeToString(change.updated))
        assertEquals(stored,change.updated)
        val again=stored.reconcile(profile(),data,t+20*DAY)
        assertTrue(again.writes.isEmpty())
        assertEquals(stored,again.updated)
    }

    @Test fun changesToIdentityOrOwnershipPurgeHistoryAndCannotRetargetIt(){
        val saved=SavedTracks().reconcile(profile(),data,t).updated
        val slot=saved.fileFor(owner,leg)!!
        val variations=listOf(profile(id="new"),Library(),profile(landed.copy(id="other")),
            profile(landed.copy(user="other")),profile(landed.copy(callsign="SMP14")),
            profile(landed.copy(sharedTraveler=true)),profile(landed.copy(mine=false)),
            profile(landed.copy(cancelled=true)),profile(landed.copy(archived=true)),
            profile(landed.copy(equipment=Equipment(tail="N999"))),
            profile(landed.copy(arr=landed.arr.copy(airport=ix["EWR"]!!))),
            profile(landed.copy(dep=landed.dep.copy(runway=Times(actual=t-291*MINUTE)))))
        for(library in variations){
            val changed=saved.reconcile(library,data,t)
            assertTrue(changed.updated.index.isEmpty())
            assertEquals(mapOf(slot to null),changed.writes)
        }
        assertNull(saved.fileFor(owner,leg.copy(due=t-HOUR)))
        assertNull(saved.fileFor("other",leg))
        assertNull(saved.fileFor(owner,leg.copy(tail="N999")))
        assertTrue(SavedTracks().reconcile(profile(),data.copy(owner="other"),t).updated.index.isEmpty())
    }

    @Test fun aOnePointTrailOrAnUnconfirmedArrivalCannotCreateHistory(){
        val track=data.rows.single()
        for(items in listOf(listOf(samples[1]),listOf(samples[1],samples[3]),samples.reversed())){
            val source=data.copy(rows=listOf(track.copy(samples=items)))
            assertTrue(SavedTracks().reconcile(profile(),source,t).writes.isEmpty())
        }
        assertTrue(SavedTracks().reconcile(profile(f),data,t+DAY).writes.isEmpty())
        assertFalse(Settings(sample=false,publicPositions=true).recordTracks)
        assertFalse(Settings(publicPositions=true,keepFlightTracks=true).recordTracks)
    }
}
