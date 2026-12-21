package dev.airframe

import dev.airframe.wire.Wire.*
import java.io.StringWriter
import java.time.LocalDate
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.*
import org.junit.Assert.*

class HistoryEntryTest {
    private val index=CoreTest.shared
    private val t=Instant.parse("2026-09-01T10:00:00Z").toEpochMilli()
    private val old=LocalDate.parse("1963-11-02")
    private val a=index["JFK"]!!
    private val b=index["LHR"]!!
    private val owner="80800000-0000-4000-8000-000000000001"
    private val key="80800000-0000-4000-8000-000000000090"
    private val empty=manualFlight("",a,b,old.departureMarker(a)!!,null).copy(id=key,user="")
    private val ticket=Ticket("3A",booking="DEMO",note="First trip")
    private val request=FlightEdit(owner,empty,ChangeKind.MANUAL,ticket=ticket)
    private fun page(row:Boolean=false,details:Boolean=false,flight:Flight=empty):SyncResponseProto {
        val builder=SyncResponseProto.newBuilder()
            .addData(SyncResponseData.newBuilder().setRemoteUser(RemoteUser.newBuilder().setId(owner)))
        for (port in listOf(flight.from,flight.to))builder.addData(SyncResponseData.newBuilder().setRemoteAirport(
            RemoteAirport.newBuilder().setId("port-"+port.code).setIata(port.code)))
        if(row){
            val data=RemoteUserManualFlight.newBuilder().setUserId(owner).setId(key)
                .setArchived(true).setIsMine(true)
                .setDeparture(RemoteUserManualFlightDeparture.newBuilder()
                    .setAirportId("port-"+flight.from.code)
                    .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(stamp(flight.originalStart))))
                .setArrival(RemoteUserManualFlightArrival.newBuilder().setScheduledAirportId("port-"+flight.to.code))
            builder.addData(SyncResponseData.newBuilder().setRemoteUserManualFlight(data))
        }
        if(details){
            builder.addData(SyncResponseData.newBuilder().setRemoteTicket(RemoteTicket.newBuilder()
                .setUserId(owner).setFlightId(key).setPnr(ticket.booking).setSeatNumber(ticket.seat)))
            builder.addData(SyncResponseData.newBuilder().setRemoteUserFlightNote(RemoteUserFlightNote.newBuilder()
                .setFlightId(key).setNote(ticket.note)))
        }
        return builder.build()
    }
    private fun snapshot(data:SyncResponseProto=page())=FlightMapping.snapshot(data.dataList,owner,index,t)
    @Test fun untimedEntriesHaveDistanceButNoInventedHoursOrConnections(){
        val known=manualFlight("BA13",b,a,empty.start+3*HOUR,empty.start+11*HOUR)
        val rows=listOf(known,empty)
        val book=LogBook(rows,0,t)
        assertEquals(2,book.count)
        assertEquals(1,book.timedCount)
        assertEquals(480L,book.averageTime)
        assertEquals(480L,book.stats.minutes)
        assertEquals(2,book.airports.single{it.label=="LHR"}.flights.size)
        assertEquals(known.miles.toLong()+empty.miles,book.stats.miles)
        assertEquals(listOf(known),smartSearch("shortest flight",rows,t))
        assertTrue(empty.sameManualEntry(empty.copy(number="12",carrier="AA")))
        assertNull(empty.appointment(true))
        assertFalse(empty.shareText(t,false,false,false).contains("12:00"))
        assertTrue(empty.shareText(t,false,false,false).contains("1963"))
    }
    @Test fun datesSurviveOffsetTransitionsEpochAndCsvRoundTrip(){
        for(date in listOf("1963-11-02","1970-01-01","2026-03-08","2026-11-01")){
            val d=LocalDate.parse(date)
            val f=manualFlight("",a,b,d.departureMarker(a)!!,null)
            val writer=StringWriter()
            writeHistory(writer,listOf(f),false)
            assertTrue(writer.toString().contains("\"$date\""))
            val result=FlightCsv.parse(writer.toString().reader(),index,emptyList())
            assertEquals(0,result.invalid)
            val saved=result.flights.single()
            assertTrue(saved.dateOnly)
            assertEquals(d,saved.travelDate)
            assertNull(saved.arr.gateTime.best)
            assertEquals(1,FlightCsv.parse(writer.toString().reader(),index,listOf(saved)).duplicates)
            val stored=snapshot(page(row=true,flight=f))
            assertEquals(0,stored.skipped)
            assertEquals(d,stored.own(key)!!.travelDate)
            assertTrue(stored.own(key)!!.dateOnly)
        }
        val utc=index["KEF"]!!
        val epoch=manualFlight("",utc,a,0,null)
        assertEquals(0L,snapshot(page(true,flight=epoch)).own(key)!!.originalStart)
        assertNull(LocalDate.parse("2011-12-30").departureMarker(index["APW"]!!))
        assertNull(localInstant("2026-03-08T02:30",a))
        assertEquals(-1L,stamp(-1).seconds)
        assertEquals(999000000,stamp(-1).nanos)
    }
    @Test fun sameFlightCanBeFollowedAndLoggedWithoutLosingEitherTicket() {
        val mine=manualFlight("AA100",a,b,empty.start,null,seat="2D",note="Own")
        val follow=manualFlight("AA100",a,b,empty.start,null,mine=false,note="Follow")
        assertNotEquals(mine.key,follow.key)
        val both=Library().add(mine).add(follow)
        assertEquals("2D",both.visible.single{it.mine}.ticket.seat)
        assertEquals("Follow",both.visible.single{!it.mine}.ticket.note)
        assertEquals(listOf(mine),both.drop(follow.key).visible)
        val writer=StringWriter()
        writeHistory(writer,listOf(mine),true)
        assertEquals(1,FlightCsv.parse(writer.toString().reader(),index,listOf(follow)).flights.size)
    }

    @Test fun sameDayImportsRespectMorePreciseTravelRecords() {
        val first=manualFlight("AA100",a,b,empty.start+2*HOUR,empty.start+9*HOUR)
        val later=manualFlight("AA106",a,b,empty.start+4*HOUR,empty.start+11*HOUR)
        val writer=StringWriter()
        writeHistory(writer,listOf(first,later,empty),false)
        val result=FlightCsv.parse(writer.toString().reader(),index,emptyList())
        assertEquals(1,result.duplicates)
        assertEquals(listOf("AA 100","AA 106"),result.flights.map{it.code})
        val dated=manualFlight("AA100",a,b,empty.start,null)
        val remote=first.copy(id=key,user=owner)
        val merged=Library(Snapshot(flights=listOf(remote),accountId=owner),local=listOf(dated,later))
        assertEquals(listOf(remote,later),merged.visible)
        assertEquals(listOf(dated,later),merged.clearAccount().visible)
        assertEquals(listOf(later.code),FlightCsv.parse(writer.toString().reader(),index,listOf(dated)).flights.map{it.code})
    }

    @Test fun partialOrFutureRecordsAreRejectedBeforeSubmitting(){
        val before=Library(snapshot())
        val later=empty.copy(dep=Stop(a,Times(a.date(t).departureMarker(a))))
        assertThrows(AccessProblem::class.java){before.enqueue(request.copy(source=later),t)}
        assertThrows(AccessProblem::class.java){before.enqueue(request.copy(ticket=ticket.copy(note="x".repeat(4001))),t)}
        assertTrue(before.pendingChanges.isEmpty())
        assertThrows(AccessProblem::class.java){
            Library(snapshot(page(true))).enqueue(request.copy(source=empty.copy(id="80800000-0000-4000-8000-000000000099")),t)
        }
        assertThrows(IllegalArgumentException::class.java){manualFlight("",a,b,empty.start+HOUR,null)}
        val entries=before.enqueue(request,t)
        val row=entries.visible.single()
        assertEquals(ticket,row.ticket)
        assertTrue(entries.enqueue(FlightEdit(owner,row,ChangeKind.REMOVE),t).visible.isEmpty())
    }
    @Test fun gateTailTerminalAndAircraftAreSentAndChecked(){
        val f=empty.copy(dep=empty.dep.copy(terminal="8",gate="23"),arr=empty.arr.copy(terminal="3",gate="B2"),
            equipment=Equipment(model="Classic",tail="N123AB",modelId="m"))
        val change=request.copy(source=f,ticket=null)
        val plan=PreparedEdit.plan(change,snapshot(),t)!!.message!!.changesList.single().manualFlightChangeAction
        assertEquals("8",plan.departureTerminal)
        assertEquals("B2",plan.arrivalGate)
        assertEquals("m",plan.equipmentId)
        assertEquals("N123AB",plan.tailNumber)
        assertFalse(change.matches(snapshot(page(true))))
        val cloud=snapshot().copy(flights=listOf(f.copy(user=owner,recordId=key)))
        assertTrue(change.matches(cloud))
    }

    @Test fun blankFlightNumberAndTimeAndDependentTicketAreVerifiedSeparately()= runBlocking {
        val service=MockWebServer()
        service.start()
        try {
            val gateway=FlightService(index,service.url("/"),"ws://127.0.0.1/"){t}
            fun respond(value:SyncResponseProto)=service.enqueue(MockResponse().setBody(Buffer().write(value.toByteArray())))
            var journal=Library(snapshot()).enqueue(request,t)
            assertEquals(listOf(ChangeKind.MANUAL,ChangeKind.TICKET),journal.pendingChanges.map{it.edit.kind})
            suspend fun send(){
                val intent=journal.pendingChanges.sendable()!!.edit
                val status=sendFlightChange(gateway,"local-history-test",intent,true,{t}){s,item->
                    if(item!=null)journal=journal.copy(pendingChanges=listOf(item)+journal.pendingChanges.drop(1))
                    if(s!=null)journal=journal.merge(s)
                    journal=Json.decodeFromString<Library>(Json.encodeToString(journal))
                }
                assertEquals(SaveState.CONFIRMED,status)
            }
            respond(page());service.enqueue(MockResponse());respond(page(true))
            send()
            service.takeRequest()
            val first=SyncRequestProto.parseFrom(service.takeRequest().body.readByteArray()).changesList.single()
            assertTrue(first.hasManualFlightChangeAction())
            with(first.manualFlightChangeAction){
                assertFalse(hasFlightNumber())
                assertFalse(hasArrivalGateOriginal())
                assertFalse(hasArrivalGateActual())
                assertFalse(hasDepartureGateActual())
                assertEquals("port-JFK",departureAirportId)
                assertEquals("port-LHR",arrivalScheduledAirportId)
                assertEquals(empty.originalStart,departureGateOriginal.seconds*1000L)
            }
            assertEquals(ChangeKind.TICKET,journal.pendingChanges.single().edit.kind)
            assertTrue(journal.pendingChanges.single().edit.source.archived)
            assertEquals(ticket,journal.visible.single().ticket)
            respond(page(true));service.enqueue(MockResponse());respond(page(true,true))
            send()
            assertEquals(6,service.requestCount)
            assertEquals(ticket,journal.cloud.own(key)!!.ticket)
            assertTrue(journal.pendingChanges.isEmpty())
        }finally{service.shutdown()}
    }
}
