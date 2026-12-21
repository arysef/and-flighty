package dev.airframe

import dev.airframe.wire.Wire.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

class TransferTest {
    private val t=1_790_000_000_000L
    private val owner="person"
    private val directory=CoreTest.shared
    private fun leg(id:String,route:String,whenAt:Long)=Flight(id,"AA",id,"Test",
        Stop(directory[route.take(3)]!!,Times(whenAt)),Stop(directory[route.takeLast(3)]!!,Times(whenAt+2*HOUR)),
        user=owner,recordId="ref$id")
    private val a=leg("1","LHRJFK",t)
    private val b=leg("2","JFKAUS",a.end+70*MINUTE)
    @Test fun afterArchivingOnlyOfferAnUnambiguousLiveTransfer(){
        val parked=a.copy(arr=a.arr.copy(gateTime=Times(a.end,actual=a.end)))
        val putAway=parked.copy(archived=true)
        val transfer=Transfer(putAway,b,null,StopKind.CHANGE)
        val at=a.end+18*MINUTE+20
        val links=listOf(transfer)
        assertEquals("52m to gate departure",transfer.countdown(at))
        assertEquals(transfer,links.leadingTo(null,b,at))
        assertNull(links.leadingTo(null,b,b.start))
        val departed=b.copy(dep=b.dep.copy(gateTime=Times(b.start,actual=at)))
        assertNull(listOf(transfer.copy(departure=departed)).leadingTo(null,departed,at))
        val taxiing=b.copy(updates=listOf(Update(at,"status","Taxiing out",phase=Phase.TAXI_OUT)))
        assertNull(listOf(transfer.copy(departure=taxiing)).leadingTo(null,taxiing,at))
        assertNull(listOf(transfer.copy(arrival=parked)).leadingTo(null,b,at))
        val ambiguous=links+transfer.copy(arrival=putAway.copy(id="another"))
        assertNull(ambiguous.leadingTo(null,b,at))
    }

    private val mct=RemoteConnectionMctDetails.newBuilder().setMctMinutes(67)
        .setMctRangeMin(61).setMctRangeMax(76).setMctRelaxedMin(125)
    private val old=RemoteConnection.newBuilder().setId("ab").setUserId(owner).setMctDetails(mct)
        .setFlightIdA("1").setFlightIdB("2").setWaitingAirport(RemoteAirport.newBuilder().setIata("JFK"))
        .addSteps(RemoteConnectionConnectionSteps.newBuilder().setType(2).setTitle("Passport").setDescription("Customs"))
        .setUpdated(stamp(t))
    private fun steps(user:String=owner,byKey:Boolean=true)=RemoteConnectionSteps.newBuilder()
        .setId("report").setUserId(user).setState(1).setUpdated(stamp(t+MINUTE)).apply{
            if(byKey)connectionId="ab" else {flightIdA="1";flightIdB="2"}
        }.addSteps(RemoteConnectionStepsConnectionStep.newBuilder().setTitle("Walk").setType(1)
            .setDescription("Follow signs to Terminal 3").setEstimatedMinTimeDuration(8)
            .setEstimatedMaxTimeDuration(13))
    private fun row(r:RemoteConnection.Builder)=SyncResponseData.newBuilder().setRemoteConnection(r).build()
    private fun row(r:RemoteConnectionSteps.Builder)=SyncResponseData.newBuilder().setRemoteConnectionSteps(r).build()
    private fun guide(vararg rows:SyncResponseData) =transferGuides(rows.toList(),owner,emptySet()).single()
    private fun flights(vararg rows:Flight,guide:Connection?=null)=Library(Snapshot(rows.toList(),t,owner,
        connections=listOfNotNull(guide)))
    @Test fun distinctVersionsAndStepEnumsAreMappedInAccountOrder(){
        val legacy=guide(row(old))
        assertEquals(StepPurpose.PASSPORT,legacy.stages.single().purpose)
        val next=guide(row(steps()),row(old),row(steps("unknown")))
        assertEquals(67,next.minimum)
        assertEquals(76,next.rangeMax)
        val step=next.stages.single()
        assertEquals(StepPurpose.WALK,step.purpose)
        assertEquals(8,step.low)
        assertEquals(13,step.high)
        assertFalse(step.minutes)
        assertEquals("Follow signs to Terminal 3",step.description)
        assertEquals(next,guide(row(old),row(steps(byKey=false))))
        val loading=guide(row(old),row(steps()),row(steps().setUpdated(stamp(t+2*MINUTE)).setState(0)))
        assertTrue(loading.preparing)
        assertTrue(loading.stages.isEmpty())
        assertFalse(guide(row(old),row(steps().setDeleted(stamp(t+3*MINUTE)))).preparing)
        assertTrue(guide(row(old),row(steps().setDeleted(stamp(t+3*MINUTE)))).stages.isEmpty())
        assertTrue(transferGuides(listOf(row(old),row(steps()),row(old.clone().setDeleted(stamp(t+4*MINUTE)))),
            owner,emptySet()).isEmpty())
        assertEquals(StepPurpose.PASSPORT,guide(row(old),row(steps().setFlightIdA("X"))).stages.single().purpose)
    }
    @Test fun stepRowsCanArriveWithoutTheConnectionAndNeverCrossTravelers(){
        val other=row(steps("friend",false))
        assertTrue(transferGuides(listOf(other),owner,setOf("different")).isEmpty())
        assertEquals(1,transferGuides(listOf(other),owner,setOf("friend")).size)
        val solo=guide(row(steps(byKey=false)))
        assertNull(solo.minimum)
        assertEquals(listOf("Walk"),solo.steps)
        assertTrue(flights(a,b.copy(user="friend"),guide=solo).transfers.isEmpty())
        assertTrue(flights(a,b.copy(mine=false),guide=solo).transfers.isEmpty())
        assertTrue(flights(a.copy(mine=false),b.copy(mine=false)).transfers.isEmpty())
        assertTrue(flights(a.copy(user="y",mine=false,sharedTraveler=true),b.copy(user="x",mine=false,
            sharedTraveler=true)).transfers.isEmpty())
        val linked=flights(a,b,guide=solo.copy(first=a.recordId,second=b.recordId))
        assertNotNull(linked.transfers.single().guide)
        val restored=Json.decodeFromString<Library>(Json.encodeToString(linked))
        assertEquals(linked.transfers,restored.transfers)
    }
    @Test fun scheduledDurationStaysPutButGateChangesRecalculateTheMargin(){
        val saved=guide(row(old))
        val live=flights(a,b,guide=saved).transfers.single()
        assertEquals(70*MINUTE,live.scheduled)
        assertEquals(TransferStatus.TIGHT,live.status)
        assertEquals(3*MINUTE,live.difference)
        assertNull(live.timeRemaining(a.end+5*MINUTE))
        fun delayed(minutes:Int)=live.copy(arrival=a.copy(arr=a.arr.copy(gateTime=Times(a.end,actual=a.end+minutes*MINUTE))))
        val arriving=delayed(25)
        assertEquals(70*MINUTE,arriving.scheduled)
        assertEquals(45*MINUTE,arriving.span)
        assertEquals(-22*MINUTE,arriving.difference)
        assertEquals(TransferStatus.RISK,arriving.status)
        assertEquals(39*MINUTE,arriving.timeRemaining(a.end+31*MINUTE))
        assertEquals(TransferStatus.OVERLAP,delayed(71).status)
        assertEquals(TransferStatus.NORMAL,delayed(-12).status)
        assertEquals(TransferStatus.RELAXED,delayed(-55).status)
        assertEquals(TransferStatus.UNKNOWN,live.copy(guide=null).status)
        assertEquals(TransferStatus.CANCELED,live.copy(departure=b.copy(cancelled=true)).status)
        assertEquals(TransferStatus.DIVERTED,live.copy(arrival=a.copy(divertedTo=directory["BOS"])).status)
    }
    @Test fun shortReturnsAndOpenJawsDoNotSwallowAirportVisits(){
        fun visits(vararg list:Flight)=airportVisits(list.toList()).first{it.label=="JFK"}.flights.size
        assertEquals(1,visits(a,b))
        assertEquals(2,visits(a,leg("r","JFKLHR",b.start)))
        val via=leg("r","AUSLHR",t+21*HOUR)
        assertEquals(2,visits(a,b,via))
        assertEquals(1,visits(a,b,leg("r","AUSLHR",t+23*HOUR)))
        assertEquals(2,visits(a,b,leg("r","AUSLHR",t+22*HOUR)))
        assertTrue(flights(a,b,via).transfers.none{it.arrival.id==a.id})
        assertEquals(2,visits(a,leg("2","JFKAUS",a.end+8*HOUR)))
        assertEquals(StopKind.LAYOVER,flights(a,leg("b","JFKAUS",a.end+8*HOUR)).transfers.single().kind)
        assertTrue(flights(a,leg("b","JFKAUS",a.end+25*HOUR)).transfers.isEmpty())
        val airportChange=leg("f","EWRAUS",b.start)
        val city=MetroArea("NYC","New York","US",listOf("JFK","EWR","LGA"),3,90)
        val lib=Library(Snapshot(listOf(a,airportChange),t,owner,metros=mapOf("NYC" to city)))
        assertEquals(StopKind.AIRPORTS,lib.transfers.single().kind)
        assertEquals(setOf("EWR","JFK","LHR","AUS"),airportVisits(lib.visible).map{it.label}.toSet())
    }
}
