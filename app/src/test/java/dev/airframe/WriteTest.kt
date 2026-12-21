package dev.airframe

import com.google.protobuf.Timestamp
import dev.airframe.AccessProblem.Reason
import dev.airframe.wire.Wire.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.*
import org.junit.Assert.*

class WriteTest {
    private val now = 1800000000123L
    private val id = "10100000-0000-4000-8000-000000000010"
    private val owner = "50000000-0000-4000-8000-000000000005"
    private val index = CoreTest.shared
    private val session = "synthetic-edit"
    private val server = MockWebServer()
    private lateinit var gateway: FlightService
    private var cache = Library()
    private val sampleTicket = Ticket("9A","Economy","Remember", "EXAMPLE", 2, 0)
    private fun time(ms: Long) = Timestamp.newBuilder().setSeconds(ms / 1000).build()
    private fun flight() = RemoteFlight.newBuilder().setId(id).setFlightNumber("72")
        .setAirline(RemoteAirline.newBuilder().setIata("AA").setId("carrier"))
        .setDeparture(RemoteFlightDeparture.newBuilder().setAirport(RemoteAirport.newBuilder().setIata("JFK"))
            .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(time(now))))
        .setArrival(RemoteFlightArrival.newBuilder().setScheduledAirport(RemoteAirport.newBuilder().setIata("LHR"))
            .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(time(now+7*HOUR))))
    private fun page(
        present: Boolean = true, mine: Boolean = true, archived: Boolean = false,
        ticket: Ticket = sampleTicket, random: Boolean = false, deleted: Boolean = false,
    ): SyncResponseProto {
        val data = SyncResponseProto.newBuilder()
            .addData(SyncResponseData.newBuilder().setRemoteUser(RemoteUser.newBuilder().setId(owner)))
        if(present) {
            data.addData(SyncResponseData.newBuilder().setRemoteUserFlight(RemoteUserFlight.newBuilder()
                .setUserId(owner).setFlight(flight()).setId(id).setArchived(archived).setIsMine(mine)
                .setRandom(random).apply { if(deleted) setDeleted(time(now)) }))
            data.addData(SyncResponseData.newBuilder().setRemoteTicket(RemoteTicket.newBuilder()
                .setUserId(owner).setFlightId(id).setPnr(ticket.booking).setSeatNumber(ticket.seat)
                .setSeatPosition(ticket.seatPosition!!).setFlightReason(ticket.reason!!)
                .setCabinClass(cabins.indexOf(ticket.cabin))))
            data.addData(SyncResponseData.newBuilder().setRemoteUserFlightNote(RemoteUserFlightNote.newBuilder()
                .setFlightId(id).setNote(ticket.note)))
        }
        return data.build()
    }
    private fun snapshot(data: SyncResponseProto = page()) =
        FlightMapping.snapshot(data.dataList, owner, index, now)
    private val record get() = snapshot().own(id)!!
    private val add get() = FlightEdit(owner,record.copy(user="",recordId="",ticket=Ticket()),ChangeKind.ADD)
    private val archive get() = FlightEdit(owner,record,ChangeKind.ARCHIVE)
    @Test fun reviewsExcludeTicketsAndOnlySendSelectedFacts() {
        val s=snapshot()
        val form=RequestForm(RequestKind.ISSUE,flight=record,
            issues=setOf(FlightProblem.DELAY,FlightProblem.GATE),message="Test details")
        val feedback=FlightFeedback(owner,form)
        val wire=feedback.wire(s,index,now)
        val send=wire.changesList.single().flightFeedbackReportAction
        assertEquals(record.id,send.flightId)
        assertTrue(send.notShowingDelay && send.wrongGate)
        assertFalse(send.otherIssue || send.wrongTerminal)
        assertEquals("Test details",send.additionalComments)
        for(secret in listOf("Remember","EXAMPLE","9A")){
            assertFalse(form.summary().contains(secret))
            assertFalse(wire.toByteArray().decodeToString().contains(secret))
        }
        for(invalid in listOf(s.copy(skipped=1),s.copy(accountId="changed"),s.copy(flights=emptyList()),
            s.copy(flights=listOf(record.copy(recordId="changed")))))
            assertTrue(runCatching{feedback.wire(invalid,index,now)}.isFailure)
        assertNotNull(form.copy(issues=setOf(FlightProblem.CANCEL_MISSING,FlightProblem.CANCEL_WRONG)).invalid(index))
        assertNotNull(form.copy(issues=emptySet()).invalid(index))
    }

    @Test fun airportAirlineAndAircraftUseDifferentRequests() {
        val s=snapshot()
        val draft=RequestForm(RequestKind.AIRPORT,name="Test field",iata="TST",icao="KTST",privateFlight=true)
        fun send(form:RequestForm)=FlightFeedback(owner,form).wire(s,index,now).changesList.single()
        val airport=send(draft).airportSearchFeedbackAction
        assertEquals("TST",airport.iata)
        assertEquals("KTST",airport.icao)
        assertTrue(airport.isNew && airport.isPrivateAviation)
        assertFalse(airport.hasEmail())
        assertNotNull(draft.copy(email="test").invalid(index))
        val line=send(draft.copy(kind=RequestKind.AIRLINE,iata="ZX",icao="ZXX",email="a@example.invalid"))
        assertEquals("a@example.invalid",line.airlineSearchFeedbackAction.email)
        val aircraft=send(draft.copy(kind=RequestKind.AIRCRAFT,iata="738",icao="B738"))
        assertTrue(aircraft.hasAircraftTypeSearchFeedbackAction())
        assertEquals("B738",aircraft.aircraftTypeSearchFeedbackAction.icao)
    }

    @Test fun newFlightUsesEachAirportsLocalTimeAndRejectsAmbiguousClocks() {
        val form=RequestForm(RequestKind.SCHEDULE,name="AA 72",from="KJFK",to="LHR",
            departure="2026-12-18 18:00",arrival="2026-12-19 06:00")
        assertNull(form.invalid(index))
        val row=FlightFeedback(owner,form).wire(snapshot(),index,now).changesList.single().flightSearchFeedbackChangeAction
        assertEquals("JFK",row.departureAirport)
        assertEquals(7*3600L,row.arrivalTime.seconds-row.departureTime.seconds)
        assertNotNull(form.copy(arrival="2026-12-18 18:00").invalid(index))
        assertNotNull(form.copy(departure="2026-11-01 01:30",arrival="2026-11-01 14:00").invalid(index))
        assertNotNull(form.copy(departure="2026-03-08 02:30",arrival="2026-03-08 16:00").invalid(index))
    }

    @Test fun lateOperationalRefreshCannotConfirmOrDiscardAUserEdit() {
        val server=record
        val newer=server.copy(dep=server.dep.copy(gate="G11"),updatedAt=now)
        val lib=Library(cloud=snapshot())
        val changed=sampleTicket.copy(seat="12C",note="changed")
        val pending=lib.enqueue(FlightEdit(owner,server,ChangeKind.TICKET,changed),now)
        val updated=pending.mergeDetail(server,newer)
        assertEquals("G11",updated.visible.single().dep.gate)
        assertEquals(changed,updated.visible.single().ticket)
        assertEquals(sampleTicket,updated.cloud.own(id)!!.ticket)
        assertEquals(1,updated.pendingChanges.size)
        assertSame(updated,updated.mergeDetail(server,server))
        assertSame(updated,updated.mergeDetail(newer,newer.copy(ticket=changed)))
        assertSame(updated,updated.mergeDetail(newer,newer.copy(updatedAt=now-1)))
        val removed=lib.enqueue(FlightEdit(owner,server,ChangeKind.REMOVE),now)
        assertTrue(removed.mergeDetail(server,newer).visible.isEmpty())
        val otherDevice=lib.merge(snapshot(page(ticket=changed)))
        assertSame(otherDevice,otherDevice.mergeDetail(server,newer))
    }

    private fun respond(data: SyncResponseProto) = server.enqueue(MockResponse().setBody(Buffer().write(data.toByteArray())))
    private fun save(edit: FlightEdit, online: Boolean = true) = runBlocking {
        sendFlightChange(gateway,session,edit,online,{now}) { snapshot,p ->
            if(snapshot != null) cache = cache.merge(snapshot)
            if(p != null) cache = cache.copy(pendingChanges = listOf(p))
            cache = Json.decodeFromString<Library>(Json.encodeToString(cache))
        }
    }
    @Before fun start() {
        server.start()
        gateway = FlightService(index,server.url("/"),server.url("/ws").toString().replace("http:","ws:")) { now }
        cache = Library(snapshot())
    }
    @After fun end() = server.shutdown()
    private val planId="20100000-0000-4000-8000-000000000099"
    private fun withPlan(options:PlanOptions?=null,customer:String=owner):SyncResponseProto {
        val base=page().toBuilder().addData(SyncResponseData.newBuilder().setRemoteAirport(
            RemoteAirport.newBuilder().setIata("JFK").setId("port1")))
        if(options!=null)base.addData(SyncResponseData.newBuilder().setRemoteWhenToLeavePlan(
            RemoteWhenToLeavePlan.newBuilder().setUserId(customer).setPlanId(planId).setLifecycle(1)
                .setFlight(RemoteWhenToLeavePlanFlightRef.newBuilder().setKind(1).setFlightId(id))
                .setInputs(options.wire(record,"port1")).setDerived(RemoteWhenToLeavePlanDerivedState.newBuilder()
                    .setDisplayedLeaveAt(time(now-3*HOUR)))))
        return base.build()
    }
    @Test fun planUsesAbsoluteElapsedTimeThroughMidnightAndDstAndAnEarlierEstimateWins() {
        val airport=record.from
        val t=airport.local(java.time.LocalDate.of(2026,3,8),java.time.LocalTime.of(3,10))
        val f=record.copy(dep=record.dep.copy(gateTime=Times(t,t+HOUR)))
        val plan=PlanOptions()
        val departure=plan.leave(f)!!
        assertEquals(t-3*HOUR,departure)
        assertEquals("2026-03-07 23:10",airport.format(departure,"yyyy-MM-dd HH:mm"))
        assertEquals("2026-03-08 00:10",airport.format(plan.target(f),"yyyy-MM-dd HH:mm"))
        assertEquals(departure-20*MINUTE,plan.leave(f.copy(dep=f.dep.copy(gateTime=Times(t,t-20*MINUTE)))))
        assertNull(coordinatePlace("14, 500"))
        assertNull(coordinatePlace("NaN, 13.0"))
        assertNull(coordinatePlace("34.5, -117.2, 0"))
        assertTrue(coordinatePlace("40.75, -73.98")!!.valid)
    }
    @Test fun timeToLeaveIsOneVerifiedWriteAndSurvivesOfflineUse() {
        val options=PlanOptions(activities=listOf(AirportActivity(3,3600),AirportActivity(6,3600)))
        val update=FlightEdit(owner,record,ChangeKind.LEAVE,plan=PlanMutation(planId,options))
        val local=Library(snapshot(withPlan())).enqueue(update,now)
        assertEquals(record.originalStart-3*HOUR,local.visible.single().leaveAt)
        assertNull(local.cloud.own(id)!!.leavePlan)
        assertNull(snapshot(withPlan(options,customer="another")).own(id)!!.leaveAt)
        respond(withPlan())
        server.enqueue(MockResponse())
        respond(withPlan(options))
        assertEquals(SaveState.CONFIRMED,save(update))
        val row=cache.cloud.own(id)!!
        assertEquals(options.activities,row.leavePlan!!.inputs.activities)
        assertEquals(row.originalStart-3*HOUR,row.leaveAt)
        assertEquals(0,server.takeRequest().bodySize)
        val write=SyncRequestProto.parseFrom(server.takeRequest().body.readByteArray()).changesList.single()
        val action=write.whenToLeavePlanChangeAction
        assertEquals(1,action.operation)
        assertEquals(id,action.flight.flightId)
        assertEquals(planId,action.planId)
        assertEquals(2,action.inputs.allowance.itemsCount)
        assertEquals(2,action.inputs.travelMode)
        assertFalse(action.inputs.hasOrigin())
        assertEquals(0,server.takeRequest().bodySize)
        val delete=update.copy(source=row,plan=PlanMutation(planId,null))
        val stale=snapshot(withPlan(options.copy(travelSeconds=3800)))
        assertEquals(Reason.CONFLICT,assertThrows(AccessProblem::class.java){delete.needsWrite(stale)}.reason)
        respond(withPlan(options))
        server.enqueue(MockResponse())
        respond(withPlan())
        assertEquals(SaveState.CONFIRMED,save(delete))
        assertNull(cache.visible.single().leavePlan)
        server.takeRequest()
        val remove=SyncRequestProto.parseFrom(server.takeRequest().body.readByteArray())
            .changesList.single().whenToLeavePlanChangeAction
        assertEquals(3,remove.operation)
        assertFalse(remove.hasInputs())
        assertEquals(planId,remove.planId)
    }

    @Test fun driveTimeQueriesUseTheFlightContextAndNeverSaveAPlan() {
        val options=PlanOptions(mode=3,origin=PlanPlace(40.75,-73.98,"Central station"),
            destination=PlanPlace(40.65,-73.78,"JFK"),bufferSeconds=300L)
        val data=snapshot(withPlan())
        val response=RemoteWhenToLeavePlanEstimate.newBuilder().setDurationSeconds(1800L)
            .setStaticDurationSeconds(1500L).setDistanceMeters(20000L).setTrafficLevel(2)
            .setOrigin(options.origin!!.wire()).build()
        server.enqueue(MockResponse().setBody(Buffer().write(response.toByteArray())))
        val estimate=gateway.estimate(session,data,record,options)
        val time=options.leave(record,estimate)
        assertEquals(record.originalStart-2*HOUR-35*MINUTE,time)
        val req=server.takeRequest()
        assertEquals("/v1/when-to-leave/online/$id/estimate",req.path)
        val payload=RemoteWhenToLeavePlanInputs.parseFrom(req.body.readByteArray())
        assertEquals(3,payload.travelMode)
        assertEquals("port1",payload.context.departureAirportId)
        assertEquals("America/New_York",payload.context.airportTimeZone)
        assertEquals(record.originalStart,payload.context.originalDeparture.ms)
        assertFalse(payload.hasNativePreview())
        assertFalse(payload.hasManualDurationSeconds())
        assertEquals(null,options.copy(origin=options.destination).leave(record,estimate))
        assertEquals(1,server.requestCount)
        assertNull(cache.visible.single().leaveAt)
        assertThrows(AccessProblem::class.java){gateway.estimate(session,data,record.copy(user="another"),options)}
        assertEquals(1,server.requestCount)
    }

    @Test fun addsExactlyOnceAndReadsTheSavedOwnerBack() {
        respond(page(present=false))
        server.enqueue(MockResponse().setBody(""))
        respond(page())
        assertEquals(SaveState.CONFIRMED,save(add))
        assertEquals(3, server.requestCount)
        assertEquals(0,server.takeRequest().bodySize)
        val mutation = server.takeRequest()
        assertEquals("POST",mutation.method)
        assertEquals("/v1/flight/$id/subscribe?is_passenger=true",mutation.path)
        assertEquals(0,mutation.bodySize)
        assertEquals(0,server.takeRequest().bodySize)
        assertTrue(cache.cloud.own(id)!!.mine)
        assertTrue(cache.pendingChanges.isEmpty())
    }
    @Test fun alreadyTrackedIsANoOpAndConflictingRoleIsNotOverwritten() {
        respond(page())
        assertEquals(SaveState.CONFIRMED, save(add))
        respond(page(mine=false))
        assertEquals(Reason.CONFLICT, assertThrows(AccessProblem::class.java){save(add)}.reason)
        assertEquals(2,server.requestCount)
        assertFalse(cache.cloud.own(id)!!.mine)
    }
    @Test fun seatOnlyPreservesAllOtherFieldsIncludingZeroEnums() {
        val updated = sampleTicket.copy(seat="10B")
        respond(page());server.enqueue(MockResponse());respond(page(ticket=updated))
        assertEquals(SaveState.CONFIRMED,save(FlightEdit(owner,record,ChangeKind.TICKET,updated)))
        server.takeRequest()
        val r = server.takeRequest()
        assertEquals(now.toString(),r.getHeader("X-Flighty-Sent-At"))
        val c = SyncRequestProto.parseFrom(r.body.readByteArray()).changesList.single()
        assertEquals(123000000,c.timestamp.nanos)
        assertEquals(24,c.changeCase.number)
        val info = c.ticketInfoAction
        assertTrue(info.hasCabinClass() && info.hasFlightReason())
        assertEquals(0,info.cabinClass)
        assertEquals(0,info.flightReason)
        assertEquals(2,info.seatPosition)
        assertEquals("10B", info.seatNumber)
        assertEquals("EXAMPLE",info.pnr)
        assertEquals(updated,cache.cloud.own(id)!!.ticket)
    }
    @Test fun notesDoNotReplaceTicketAndCombinedEditsAreVerified() {
        val note = sampleTicket.copy(note="")
        val one = PreparedEdit.plan(FlightEdit(owner,record,ChangeKind.TICKET,note),snapshot(),now)!!
        assertEquals(31,one.message!!.changesList.single().changeCase.number)
        assertTrue(one.message.getChanges(0).userFlightNoteUploadChangeAction.hasNote())
        val both = note.copy(seat="4A")
        respond(page());server.enqueue(MockResponse());respond(page(ticket=note))
        assertEquals(SaveState.CHECK, save(FlightEdit(owner,record,ChangeKind.TICKET,both)))
        assertEquals(note,cache.cloud.own(id)!!.ticket)
        assertTrue(cache.pendingChanges.single().attempted)
        server.takeRequest()
        assertEquals(listOf(24,31), SyncRequestProto.parseFrom(server.takeRequest().body.readByteArray()).changesList.map { it.changeCase.number })
    }
    @Test fun newerTicketOnPhoneBlocksStaleUpdate() {
        respond(page(ticket=sampleTicket.copy(booking="CHANGED")))
        val stale = FlightEdit(owner,record,ChangeKind.TICKET,sampleTicket.copy(seat="14F"))
        assertEquals(Reason.CONFLICT,assertThrows(AccessProblem::class.java){ save(stale) }.reason)
        assertEquals("CHANGED",cache.cloud.own(id)!!.ticket.booking)
        assertEquals(1,server.requestCount)
    }

    @Test fun interruptedAfterSendUsesReadbackWithoutResending() {
        respond(page())
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        respond(page(archived=true))
        assertEquals(SaveState.CONFIRMED,save(archive))
        assertEquals(3,server.requestCount)
        assertEquals(0,server.takeRequest().bodySize)
        val c = SyncRequestProto.parseFrom(server.takeRequest().body.readByteArray()).changesList.single()
        assertEquals(owner,c.flightArchiveAction.ownerUserId)
        assertEquals(id,c.flightArchiveAction.flightId)
        assertEquals(0,server.takeRequest().bodySize)
        assertTrue(cache.pendingChanges.isEmpty())
    }
    @Test fun interruptedSubscriptionIsNotRetriedEvenWhenResponseRequestsIt() {
        respond(page(present=false))
        server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After","0"))
        respond(page(present=false))
        assertEquals(SaveState.CHECK,save(add.copy(kind=ChangeKind.FOLLOW)))
        assertEquals(3, server.requestCount)
        server.takeRequest()
        assertTrue(server.takeRequest().path!!.endsWith("is_passenger=false"))
        assertEquals("/v1/sync/full",server.takeRequest().path)
        assertTrue(cache.pendingChanges.single().attempted)
        val afterRestart = Json.decodeFromString<Library>(Json.encodeToString(cache))
        assertEquals(1,afterRestart.merge(snapshot(page())).pendingChanges.size)
        assertTrue(afterRestart.merge(snapshot(page(mine=false))).pendingChanges.isEmpty())
    }
    @Test fun offlineIsDurableAndDoesNotContactTheNetwork() {
        assertEquals(SaveState.DRAFT,save(archive,false))
        assertFalse(cache.pendingChanges.single().attempted)
        assertEquals(archive, cache.pendingChanges.single().edit)
        assertEquals(0,server.requestCount)
        assertFalse(cache.cloud.own(id)!!.archived)
    }
    @Test fun missingReadbackNeverRemovesARecordOptimistically() {
        respond(page()); server.enqueue(MockResponse()); server.enqueue(MockResponse().setResponseCode(502))
        assertEquals(SaveState.CHECK, save(FlightEdit(owner,record,ChangeKind.REMOVE)))
        assertNotNull(cache.cloud.own(id))
        assertTrue(cache.pendingChanges.single().attempted)
        assertEquals(3,server.requestCount)
        assertTrue(cache.merge(snapshot(page(deleted=true))).pendingChanges.isEmpty())
    }
    @Test fun actionsHaveDistinctTagsAndCannotAffectSharedFlights() {
        for ((kind,tag) in listOf(ChangeKind.REMOVE to 11, ChangeKind.ARCHIVE to 12,ChangeKind.RESTORE to 13,
            ChangeKind.MINE to 14, ChangeKind.FOLLOWING to 15)) {
            val s = snapshot(page(mine=kind!=ChangeKind.MINE,archived=kind==ChangeKind.RESTORE))
            val edit = FlightEdit(owner, s.own(id)!!,kind)
            val c = PreparedEdit.plan(edit,s,now)!!.message!!.changesList.single()
            assertEquals(tag,c.changeCase.number)
            if (tag==11) assertFalse(c.flightDeleteAction.hasOwnerUserId())
            assertEquals(Reason.NOT_OWNED, assertThrows(AccessProblem::class.java) {
                PreparedEdit.plan(edit.copy(source=record.copy(user="friend")),s,now)
            }.reason)
            assertEquals(Reason.PARTIAL,assertThrows(AccessProblem::class.java) {
                PreparedEdit.plan(edit,s.copy(skipped=1),now)
            }.reason)
        }
    }
    @Test fun manualFlightsUseTheirOwnSaveAndDeleteMessages() {
        val f = add.source.copy(manual=true)
        val s = snapshot(page(present=false)).copy(airportIds=mapOf("JFK" to "a", "LHR" to "b"),
            carriers=listOf(Carrier("aa","AA","Airline")))
        val manual = FlightEdit(owner,f,ChangeKind.MANUAL)
        val c = PreparedEdit.plan(manual,s,now)!!.message!!.changesList.single()
        assertEquals(33,c.changeCase.number)
        assertEquals("aa",c.manualFlightChangeAction.airlineId)
        assertEquals("b",c.manualFlightChangeAction.arrivalScheduledAirportId)
        assertEquals(f.originalStart,c.manualFlightChangeAction.departureGateOriginal.ms)
        val stored = f.copy(user=owner,recordId=id)
        val current = s.copy(flights=listOf(stored))
        assertTrue(manual.matches(current))
        val remove = PreparedEdit.plan(FlightEdit(owner,stored,ChangeKind.REMOVE),current,now)!!
        assertEquals(34,remove.message!!.changesList.single().changeCase.number)
    }
    @Test fun incompletePreflightNeverSendsAnEdit() {
        server.enqueue(MockResponse().setBody("invalid"))
        assertThrows(AccessProblem::class.java) { save(archive) }
        assertEquals(1,server.requestCount)
        assertTrue(cache.pendingChanges.isEmpty())
    }
    @Test fun undoesUnsentAddAndAnyDependentEditsLocally() {
        val before = Library(snapshot(page(present=false)))
        val added = before.enqueue(add,now)
        val draft = added.visible.single()
        val withSeat = added.enqueue(FlightEdit(owner,draft,ChangeKind.TICKET,sampleTicket),now+3)
        val removed = withSeat.enqueue(FlightEdit(owner,withSeat.visible.single(),ChangeKind.REMOVE),now+5)
        assertEquals(before,removed)
        assertTrue(removed.visible.isEmpty())
        assertEquals(0,server.requestCount)
    }
    @Test fun reviewMayFollowOnlyTheSameVerifiedAdditionAndNeverTheReplacement() {
        val before=Library(snapshot(page(present=false)))
        val start=PendingChange(add,true,now)
        val sent=before.copy(pendingChanges=listOf(start))
        val review=RemovalReview.from(sent.visible.single(),sent)
        val session=AdditionReceipts()
        val saved=record.copy(recordId="assigned",ticket=Ticket(),archived=false)
        val verified=sent.merge(snapshot().copy(flights=listOf(saved)))
        fun refused(block:()->Unit) {
            assertEquals(Reason.CONFLICT,assertThrows(AccessProblem::class.java){block()}.reason)
        }
        refused {session.removal(review,verified)}
        assertTrue(session.removal(review,sent).needsWrite(sent.cloud.copy(flights=sent.visible)))
        session.committed(sent,verified)
        val change=session.removal(review,verified)
        assertEquals("assigned",change.source.recordId)
        assertTrue(verified.enqueue(change,now+1200).visible.isEmpty())
        // A stale review must not erase edits made while the menu was open.
        refused {change.needsWrite(verified.cloud.copy(flights=listOf(saved.copy(ticket=sampleTicket))))}
        refused {change.needsWrite(verified.cloud.copy(flights=listOf(saved.copy(recordId="new"))))}
        refused {session.removal(review.copy(adding="unrelated"),verified)}
        session.committed(verified,before)
        refused {session.removal(review,verified)}
        val unsent=sent.copy(pendingChanges=listOf(start.copy(attempted=false)))
        session.committed(unsent,verified)
        refused {session.removal(review,verified)}
        session.committed(sent,verified)
        session.clear()
        refused {session.removal(review,verified)}
    }

    @Test fun removeDuringInflightAddWaitsForRecordEvenAcrossRestart() {
        val before = Library(snapshot(page(present=false)))
        val sent = before.copy(pendingChanges = listOf(PendingChange(add,true,now)))
        val cancel = FlightEdit(owner,sent.visible.single(),ChangeKind.REMOVE)
        val queued = sent.enqueue(cancel,now+2*DAY)
        assertTrue(queued.visible.isEmpty())
        assertEquals(2,queued.merge(before.cloud).pendingChanges.size)
        val durable = Json.decodeFromString<Library>(Json.encodeToString(queued))
        val saved = record.copy(recordId="server-id",archived=true,ticket=Ticket())
        val echoed = snapshot().copy(flights=listOf(saved))
        val arrived = durable.merge(echoed)
        val remaining = arrived.pendingChanges.single()
        assertEquals(ChangeKind.REMOVE,remaining.edit.kind)
        assertTrue(remaining.edit.needsWrite(echoed))
        assertEquals("server-id",remaining.edit.source.recordId)
        assertTrue(arrived.visible.isEmpty())
        assertTrue(arrived.merge(before.cloud).pendingChanges.isEmpty())
        for (change in listOf(saved.copy(ticket=sampleTicket),saved.copy(mine=false),
            saved.copy(recordId="different-id"),saved.copy(archived=false))) {
            assertEquals(Reason.CONFLICT,assertThrows(AccessProblem::class.java) {
                remaining.edit.needsWrite(echoed.copy(flights=listOf(change)))
            }.reason)
        }
        // Server receipt cannot overwrite the user's view of the seat for deletion.
        val newer = echoed.copy(flights=listOf(saved.copy(ticket=sampleTicket)))
        val queuedRemove = durable.merge(newer).pendingChanges.single().edit
        assertEquals(Reason.CONFLICT,assertThrows(AccessProblem::class.java) {
            queuedRemove.needsWrite(newer)
        }.reason)
    }
    @Test fun queuedTicketChangesCollapseOnlyBeforeSending() {
        val first = sampleTicket.copy(seat="12B")
        val second = first.copy(note="Window if available")
        val a = cache.enqueue(FlightEdit(owner,record,ChangeKind.TICKET,first),now)
        val b = a.enqueue(FlightEdit(owner,a.visible.single(),ChangeKind.TICKET,second),now+1)
        assertEquals(second,b.visible.single().ticket)
        assertEquals(sampleTicket,b.pendingChanges.single().edit.source.ticket)
        assertTrue(b.pendingChanges.single().edit.needsWrite(snapshot()))
        val committed = a.copy(pendingChanges=listOf(a.pendingChanges.single().copy(attempted=true)))
        val c = committed.enqueue(FlightEdit(owner,a.visible.single(),ChangeKind.TICKET,second),now+2)
        assertEquals(2,c.pendingChanges.size)
        assertEquals(first,c.merge(snapshot(page(ticket=first))).pendingChanges.single().edit.source.ticket)
        assertTrue(c.merge(snapshot(page(ticket=first))).merge(snapshot(page(ticket=second))).pendingChanges.isEmpty())
    }
    @Test fun blockedChangesDoNotHideNewerServerDataOrBlockOtherTrips() {
        val failed = PendingChange(archive,true,now,"Needs review")
        val next = PendingChange(archive.copy(kind=ChangeKind.REMOVE),false,now+1)
        val other = PendingChange(archive.copy(source=record.copy(id=owner)),false,now+2)
        val pending = listOf(failed,next,other)
        assertEquals(other,pending.sendable())
        val held = cache.copy(pendingChanges=pending)
        assertEquals(record,held.visible.single())
        assertEquals(Reason.PENDING,assertThrows(AccessProblem::class.java) { held.enqueue(archive,now) }.reason)
    }
    @Test fun logbookIncludesArchivedAccountRecordsExcludesRandomAndRoundsDistanceOnce() {
        val f = snapshot(page(archived=true)).own(id)!!
        val random = snapshot(page(archived=true, random=true)).own(id)!!
        assertTrue(f.inLog)
        assertFalse(random.inLog)
        val r = (1..3).map { f.copy(id="flight$it",distanceKm=1001) } + random
        val result = summarize(r,now+3*DAY)
        assertEquals(3,result.flights)
        assertEquals(3003L,result.kilometers)
        assertEquals(1866L,result.miles)
    }
}
