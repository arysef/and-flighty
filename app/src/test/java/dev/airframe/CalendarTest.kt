package dev.airframe

import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.*
import org.junit.Assert.*

class CalendarTest {
    private val index=CoreTest.shared
    private val owner=UUID.randomUUID().toString()
    private val base=CalendarRef(14,"calendar@example.invalid","local")
    private val t=Instant.parse("2026-12-19T05:19:00Z").toEpochMilli()
    private val event=DeviceEvent(7,base,"AA 2142 · SEA → MIA","Seattle","Private PNR123",t,t+5*HOUR,"America/Chicago")
    private val detector=CalendarDetector(index,listOf(Carrier("aa","AA","American Airlines","AAL"),Carrier("dl","DL","Delta Air Lines"),
        Carrier("as","AS","Alaska Airlines"),Carrier("b6","B6","JetBlue"),Carrier("u2","U2","easyJet")))
    private val flight=Flight(UUID.randomUUID().toString(),"AA","2142","American",
        Stop(index["SEA"]!!,Times(t),terminal="Main",gate="D9"),Stop(index["MIA"]!!,Times(t+5*HOUR),gate="D34"),
        equipment=Equipment("A321"),codeshares=listOf("AS 1212"))
    private val source get()=requireNotNull(detector.detect(event)).source
    @Test fun reviewsUseTheBookingDayAndHideDuplicateCalendarIdentities() {
        // 05:19 UTC is the day before in Honolulu.
        val trip=event.copy(title="Flight AA 2142",location="",zone="Pacific/Honolulu")
        val item=requireNotNull(detector.detect(trip)).review(BookingIssue.MULTIPLE)
        assertEquals("2026-12-18",item.day.toString())
        assertEquals("",item.from)
        val second=trip.copy(id=50,calendar=base.copy(id=300,account="other@example.invalid"))
        assertEquals(item,requireNotNull(detector.detect(second)).review(BookingIssue.MULTIPLE))
        assertFalse(item.toString().contains("example.invalid"))
        assertFalse(item.toString().contains("PNR"))
    }

    @Test fun aServicePauseSurvivesRestartsWithoutRecordingTheNetwork() {
        val previous=Json.decodeFromString<CalendarJournal>("{}")
        assertNull(previous.pause)
        val limited=AccessProblem(AccessProblem.Reason.LIMITED,retryAfterMs=32*MINUTE)
        val hold=checkNotNull(limited.calendarPause(t,null))
        val content=Json.encodeToString(previous.copy(pause=hold))
        val restored=checkNotNull(Json.decodeFromString<CalendarJournal>(content).pause)
        assertEquals(hold,restored)
        assertFalse(restored.targeted)
        assertTrue(restored.waitAt(t+31*MINUTE,true))
        assertFalse(restored.waitAt(t+32*MINUTE))
        assertFalse(restored.waitAt(t-1))
        val advice=AccessProblem(AccessProblem.Reason.SERVICE,503,10*MINUTE)
        val backoff=checkNotNull(advice.calendarPause(t,null))
        assertTrue(backoff.targeted)
        assertTrue(backoff.waitAt(t+9*MINUTE,true))
        assertFalse(backoff.waitAt(t+10*MINUTE))
    }

    @Test fun shortOutagesHaveAtMostTwoExtraWakesAndPermanentErrorsHaveNone() {
        val temporary=AccessProblem(AccessProblem.Reason.SERVICE,503)
        val first=checkNotNull(temporary.calendarPause(t,null))
        assertTrue(first.targeted)
        assertTrue(first.waitAt(t+MINUTE))
        assertFalse(first.waitAt(t+MINUTE,true))
        assertEquals(t+2*MINUTE,first.resumeAt)
        val second=checkNotNull(temporary.calendarPause(first.resumeAt,first))
        assertTrue(second.targeted)
        assertEquals(t+8*MINUTE,second.resumeAt)
        val third=checkNotNull(temporary.calendarPause(second.resumeAt,second))
        assertFalse(third.targeted)
        assertEquals(t+23*MINUTE,third.resumeAt)
        assertEquals(1,temporary.calendarPause(t+2*HOUR,third)?.failures)
        for(reason in listOf(AccessProblem.Reason.TLS,AccessProblem.Reason.CHANGED,
            AccessProblem.Reason.SESSION,AccessProblem.Reason.INVALID))
            assertNull(AccessProblem(reason).calendarPause(t,null))
        assertNull(AccessProblem(AccessProblem.Reason.SERVICE,404).calendarPause(t,null))
    }

    @Test fun aMissingTimetableCanRetryBeforeDepartureWithoutRetryingEveryScan() {
        fun next(time:Long,misses:Int,interval:Long) {
            val seen=SeenCalendarFlight(source.copy(time=t+time),"",t,emptyChecks=misses)
            assertTrue(seen.waitForSchedule(t))
            assertTrue(seen.waitForSchedule(t+interval-1))
            assertFalse(seen.waitForSchedule(t+interval))
            assertFalse(seen.waitForSchedule(t-1))
        }
        next(2*HOUR,0,DAY)
        next(2*HOUR,1,12*MINUTE)
        next(2*HOUR,2,12*MINUTE)
        next(2*HOUR,3,30*MINUTE)
        val batched=SeenCalendarFlight(source.copy(time=t+2*HOUR),"",t,emptyChecks=1)
        assertFalse(batched.waitForSchedule(t+13*MINUTE+57_000))
        next(8*HOUR,1,HOUR)
        next(2*DAY,1,3*HOUR)
        next(5*DAY,1,6*HOUR)
        next(12*DAY,1,DAY)
        next(-2*DAY,1,DAY)
        // A day-long wait must shorten as the departure approaches.
        val urgent=SeenCalendarFlight(source.copy(time=t+4*HOUR),"",t,emptyChecks=1)
        assertFalse(urgent.waitForSchedule(t+HOUR))
    }

    @Test fun aNewNetworkOnlyRecoversConnectionAndGatewayFailures() {
        val transient=setOf(AccessProblem.Reason.OFFLINE,AccessProblem.Reason.DNS,AccessProblem.Reason.ROUTE)
        for(reason in AccessProblem.Reason.entries)
            assertEquals(reason.name,reason in transient,AccessProblem(reason).retryCalendarOnHandoff())
        for(code in listOf(400,403,429,500,501,502,503,504))
            assertEquals(code in 502..504,AccessProblem(AccessProblem.Reason.SERVICE,code).retryCalendarOnHandoff())
    }

    @Test fun onlyImminentUnpublishedDeparturesRequestAnExtraCheck() {
        val row=SeenCalendarFlight(source.copy(time=t+2*HOUR),"",t,emptyChecks=1,issue=BookingIssue.MISSING)
        assertEquals(t+12*MINUTE,row.urgentCheck(t))
        assertEquals(t+12*MINUTE,row.urgentCheck(t+8*MINUTE))
        assertEquals(t+12*MINUTE,row.copy(emptyChecks=2).urgentCheck(t))
        assertNull(row.urgentCheck(t+12*MINUTE))
        assertEquals(t+12*MINUTE,row.urgentCheck(t+22*MINUTE,offline=true))
        assertNull(row.urgentCheck(row.source.time,offline=true))
        assertNull(row.copy(emptyChecks=3).urgentCheck(t+20*MINUTE,offline=true))
        assertNull(row.urgentCheck(t-1))
        assertNull(row.copy(emptyChecks=3).urgentCheck(t))
        assertNull(row.copy(emptyChecks=0).urgentCheck(t))
        assertNull(row.copy(flightId="saved").urgentCheck(t))
        for(issue in BookingIssue.entries)if(issue!=BookingIssue.MISSING)
            assertNull(row.copy(issue=issue).urgentCheck(t))
        for(offset in listOf(-MINUTE,12*MINUTE,4*HOUR,DAY))
            assertNull(row.copy(source=source.copy(time=t+offset)).urgentCheck(t))
    }

    @Test fun aWithdrawnBookingIsRetryableBeforeAndAfterTheScanSaves(){
        val draft=PendingChange(FlightEdit(owner,flight,ChangeKind.ADD,calendarSource=source),false,t)
        val primary=SeenCalendarFlight(source,flight.id,t)
        val other=primary.copy(source=source.copy(calendar=base.copy(id=2)))
        val prior=primary.copy(source=source.copy(eventId=8))
        val initial=CalendarJournal(owner,seen=listOf(prior))
        val next=initial.copy(seen=listOf(prior,primary,other))
        val queue=listOf(draft)
        // The writer can abort before the scan's last commit.
        val early=BookingScan()
        assertEquals(initial,early.release(initial,draft))
        assertEquals(initial,early.saving(initial,next,emptyList()))
        // Or the process can restart while several calendar links point
        // at the same durable draft. Restore only those provisional links.
        val stored=BookingScan().saving(initial,next,queue)
        assertTrue(stored.seen.takeLast(2).all{it.pendingOperation==draft.operation})
        assertEquals(prior,stored.seen.first())
        val copy=Json.decodeFromString<CalendarJournal>(Json.encodeToString(stored))
        val later=BookingScan()
        assertEquals(initial,later.release(copy,draft))
        assertEquals(initial,later.saving(copy,copy,emptyList()))
        assertEquals(next,BookingScan().saving(initial,next,emptyList()))
    }
    @Test fun confirmedOrAttemptedCalendarAddsKeepTheirOriginalDismissal(){
        val draft=PendingChange(FlightEdit(owner,flight,ChangeKind.ADD,calendarSource=source),false,t)
        val snapshot=CalendarJournal(owner,seen=listOf(SeenCalendarFlight(source,flight.id,t)))
        val json=Json.encodeToString(snapshot)
        assertFalse(json.contains("pendingOperation"))
        val old=Json.decodeFromString<CalendarJournal>(json)
        val pass=BookingScan()
        assertEquals(old,pass.release(old,draft.copy(attempted=true)))
        assertEquals(old,pass.saving(old,old,emptyList()))
        val provisional=pass.saving(CalendarJournal(owner),old,listOf(draft))
        assertEquals(old,pass.saving(provisional,provisional,emptyList()))
    }

    @Test fun calendarPreviewCountsTripsAcrossAccountsAndPreservesExistingScopes() {
        fun detected(id:Long,code:String,time:Long,account:CalendarRef=base)=checkNotNull(detector.detect(
            event.copy(id=id,calendar=account,title="Flight to Miami ($code)",
                location="Seattle-Tacoma International Airport SEA",start=time,end=time+5*HOUR)))
        val duplicate=base.copy(id=22,account="second@example.invalid")
        val rows=listOf(detected(1,"AA 2142",t),detected(2,"AA 2142",t,duplicate),
            detected(3,"DL 0022",t+DAY),detected(4,"DL 22",t+DAY,duplicate),
            detected(5,"AS 11",t-2*DAY),
            requireNotNull(detector.detect(event.copy(title="AA2142",location=""))))
        val lib=Library(cloud=Snapshot(accountId=owner,flights=listOf(
            flight.copy(user=owner,recordId="saved"),
            flight.copy(id="guest",carrier="AS",number="11",user="friend",dep=flight.dep.copy(gateTime=Times(t-2*DAY)))
        )))
        val result=importPreview(rows,lib,t+3*HOUR)
        assertEquals(2,result.total(false))
        assertEquals(3,result.total(true))
        assertEquals(1,result.saved(true))
        assertEquals(1,result.saved(false))
        val after=importPreview(rows,lib,t+7*HOUR)
        assertEquals(1,after.total(false))
        assertEquals(0,after.saved(false))
        assertEquals(1,after.saved(true))
        val old=CalendarConfig(setOf(base),importFlights=true)
        val json=Json.encodeToString(old)
        assertFalse(json.contains("includePastImports"))
        assertTrue(Json.decodeFromString<CalendarConfig>(json).includePastImports)
        val upcoming=old.copy(includePastImports=false)
        assertEquals(upcoming,Json.decodeFromString<CalendarConfig>(Json.encodeToString(upcoming)))
    }

    @Test fun automaticMailBookingsKeepTheirDepartureDayAtTheOrigin(){
        val lines=listOf("AA","AS","DL","WN","EI").map{Carrier("fixture-$it",it,"Airline $it")}
        val check=CalendarDetector(index,lines)
        for((i,carrier) in lines.withIndex()){
            val number=301+i
            val booking=event.copy(title="Flight to Miami (${carrier.code} $number)",
                location="Seattle-Tacoma International Airport SEA",
                notes="Use your email to see details of this reservation.",zone="Asia/Tokyo")
            val found=checkNotNull(check.detect(booking))
            assertEquals("${carrier.code} $number",found.source.flightCode)
            assertTrue(found.automatic)
            assertEquals(LocalDate.parse("2026-12-18"),found.day)
            assertEquals("SEA",found.source.from)
            val actual=flight.copy(carrier=carrier.code,number=number.toString())
            assertTrue(found.matches(actual))
            assertFalse(found.matches(actual.copy(dep=actual.dep.copy(gateTime=Times(t+DAY)))))
        }
    }

    @Test fun airlineTypographyKeepsTheSameBookingAndFilters() {
        // A restored event can use a different separator from the invitation.
        // The identity must stay stable across those edits and process death.
        for(separator in listOf("\u00a0","\u2007","\u2009","\u202f","\u2010","\u2011","\u2013","\u2060")) {
            val value=event.copy(title="Flight AA"+separator+"2142 · SEA\u202f→\u202fMIA")
            val row=checkNotNull(detector.detect(value)){"Failed for U+"+separator.first().code.toString(16)}
            assertEquals(source,row.source)
            assertTrue(row.automatic && row.matches(flight))
            assertEquals(LocalDate.parse("2026-12-18"),row.day)
        }
        val inNotes=event.copy(title="Flight to Miami",location="Seattle (SEA)",notes="Flight AA\u202f2142")
        assertEquals("AA 2142",detector.detect(inNotes)!!.source.flightCode)
        assertEquals("AA 2142",detector.detect(event.copy(title="American\u00a0Airlines\u00a0Flight\u00a0#2142"))!!.source.flightCode)
        assertNull(detector.detect(event.copy(title="Airport\u00a0transfer AA\u00a02142")))
        assertNull(detector.detect(event.copy(title="Check\u2011in opens for flight AA 2142")))
        assertNull(detector.detect(event.copy(title="Flight · Gate\u00a0B612")))
        assertNull(detector.detect(event.copy(title="Flight AA 2142 / DL\u201125 SEA-MIA")))
    }

    @Test fun aSingleFlightNumberCannotDisambiguateAnItineraryWithMultipleLegs() {
        for(route in listOf("SEA–MIA–LAX","SEA → MIA → SEA","SEA-MIA/LAX","SEA to MIA to LAX"))
            assertNull(route,detector.detect(event.copy(title="Flight AA 2142 · $route")))
        assertNotNull(detector.detect(event.copy(location="KSEA → KMIA")))
    }

    @Test fun theOwnersResponseIsIndependentOfTheAirlinesCancellationStatus() {
        assertNull(detector.detect(event.copy(declined=true)))
        assertTrue(detector.detect(event.copy(attendees=true))!!.matches(flight))
    }

    @Test fun fourLetterAirportsAndAliasesUseTheOriginDay() {
        val mixed=detector.detect(event.copy(title="AA 2142 · ksea → KMIA",location="SEA-MIA"))!!
        assertTrue(mixed.matches(flight))
        assertEquals("SEA",mixed.source.from)
        assertEquals("MIA",mixed.source.to)
        assertEquals(LocalDate.parse("2026-12-18"),mixed.day)
        assertEquals("SEA",detector.detect(event.copy(title="Flight AA 2142",location="ksea"))!!.source.from)
        val regional=detector.detect(event.copy(title="Flight DL 25 · EDFE to EGTR"))!!
        assertEquals("EDFE",regional.source.from)
        assertEquals("EGTR",regional.source.to)
        assertEquals(LocalDate.parse("2026-12-19"),regional.day)
    }

    @Test fun originDateAndMultipleWrittenFormats() {
        val outbound=detector.detect(event)!!
        assertEquals(LocalDate.parse("2026-12-18"),outbound.day)
        assertEquals(listOf(outbound.day),outbound.possibleDays())
        assertTrue(outbound.matches(flight))
        assertFalse(outbound.matches(flight.copy(dep=flight.dep.copy(airport=index["SFO"]!!))))
        assertFalse(outbound.matches(flight.copy(dep=flight.dep.copy(gateTime=Times(t+DAY)))))
        for(title in listOf("AA2142 SEA-MIA","Flight AA 2142","AA 2142 • SEA to MIA","American Airlines 2142",
            "Flight to Miami (AA 2142)","✈ AA2142 · Seattle (SEA) → Miami (MIA)")) {
            val candidate=detector.detect(event.copy(title=title,location="SEA"))!!
            assertEquals(title,"AA 2142",candidate.source.flightCode)
            assertTrue(title,candidate.matches(flight))
        }
        assertTrue(detector.detect(event.copy(title="AS1212 SEA-MIA"))!!.matches(flight))
        assertEquals("B6 120",detector.detect(event.copy(title="B6-120 JFK / LAX"))!!.source.flightCode)
        assertEquals("U2 8841",detector.detect(event.copy(title="Flight U2 8841"))!!.source.flightCode)
        assertEquals("AA 2142",detector.detect(event.copy(title="Flight to Miami",notes="Boarding details. AA2142"))!!.source.flightCode)
        for(title in listOf("flight aa2142 sea-mia","Flight AAL 2142", "Flight AA 2142 at 7", "AA2142 SEA-MIA · Gate B612")) {
            val row=detector.detect(event.copy(title=title,location="sea"))!!
            assertEquals(title,"AA 2142",row.source.flightCode)
            assertTrue(title,row.automatic)
        }
        assertFalse(detector.detect(event.copy(title="AA2142",location=""))!!.automatic)
        assertNull(detector.detect(event.copy(title="Flight · Gate B612")))
        assertNull(detector.detect(event.copy(title="Flight simulation AA 2142")))
        val abroad=event.copy(title="AA2142",location="SEA",zone="Asia/Tokyo")
        assertEquals(outbound.day,detector.detect(abroad)!!.day)
        val ref=Json.encodeToString(source)
        assertFalse(ref.contains("PNR123"))
        assertFalse(ref.contains("Seattle"))
    }
    @Test fun ordinaryCalendarEntriesAndAmbiguousLegsAreIgnored() {
        for(title in listOf("AA 123 hotel", "AA 2142 shuttle", "Flight canceled AA2142", "Meeting DL 3",
            "Discussion AA 16", "Party with the team", "Flight ZZ 35", "AA2142 SEA-MIA DL100 MIA-LAX",
            "Flight AA 2142 / AA 1562", "Check-in opens AA 2142", "AA0000 airport")) {
            assertNull(title,detector.detect(event.copy(title=title)))
        }
        assertNull(detector.detect(event.copy(repeating=true)))
        assertNull(detector.detect(event.copy(canceled=true)))
        assertNull(detector.detect(event.copy(allDay=true)))
        assertNull(detector.detect(event.copy(marker=AIRFRAME_EVENT+"abc")))
        assertNull(detector.detect(event.copy(app="dev.airframe.personal")))
        assertNull(detector.detect(event.copy(end=t-1)))
    }
    @Test fun calendarActivityShowsTheVerifiedSaveAfterRestartAndRespectsSourceAndOwner() {
        val cfg=CalendarConfig(sources=setOf(base),importFlights=true)
        val row=flight.copy(user=owner,recordId="membership")
        val empty=Snapshot(accountId=owner)
        val queued=Library(cloud=empty).enqueue(FlightEdit(owner,flight,ChangeKind.ADD,calendarSource=source),t)
        val sent=queued.copy(pendingChanges=queued.pendingChanges.map{it.copy(attempted=true)})
        val snap=empty.copy(flights=listOf(row),refreshedAt=t+42_000)
        assertNull(queued.latestCalendarImport(cfg))
        assertNull(sent.latestCalendarImport(cfg))
        assertNull(queued.merge(snap).latestCalendarImport(cfg))
        val saved=sent.merge(snap)
        val expected=ConfirmedImport(row,t+42_000)
        assertEquals(expected,saved.latestCalendarImport(cfg))
        val restored=Json.decodeFromString(Library.serializer(),Json.encodeToString(saved))
        val later=restored.merge(snap.copy(refreshedAt=t+DAY))
        assertEquals(expected,later.latestCalendarImport(cfg))
        assertNull(later.latestCalendarImport(cfg.copy(sources=setOf(base.copy(account="other")))))
        assertNull(later.latestCalendarImport(cfg.copy(importFlights=false)))
        assertNull(later.copy(cloud=snap.copy(accountId="different")).latestCalendarImport(cfg))
        assertNull(later.merge(snap.copy(flights=listOf(row.copy(recordId="new")))).latestCalendarImport(cfg))
        assertNull(later.merge(empty).latestCalendarImport(cfg))
        val legacy=CalendarReceipt(source,row.id,row.recordId,row.originalStart)
        val json=Json.encodeToString(legacy)
        assertFalse(json.contains("confirmedAt"))
        val old=Json.decodeFromString(CalendarReceipt.serializer(),json)
        assertNull(later.copy(calendarReceipts=listOf(old)).latestCalendarImport(cfg))
        assertTrue(old.canRemove(row,owner))
    }

    @Test fun onlyVerifiedReceiptForANewLegAllowsRemoval() {
        val blank=Snapshot(accountId=owner)
        val before=Library(cloud=blank)
        val row=flight.copy(user=owner,recordId="membership")
        val snapshot=blank.copy(flights=listOf(row))
        val draft=before.enqueue(FlightEdit(owner,flight,ChangeKind.ADD,calendarSource=source),t)
        assertTrue(draft.merge(snapshot).calendarReceipts.isEmpty())
        val sent=draft.copy(pendingChanges=draft.pendingChanges.map{it.copy(attempted=true)})
        val result=sent.merge(snapshot)
        val receipt=result.calendarReceipts.single()
        assertTrue(receipt.canRemove(row,owner))
        for(changed in listOf(row.copy(recordId="new"),row.copy(mine=false),row.copy(user="different"),
            row.copy(archived=true),row.copy(ticket=Ticket(note="not empty")),row.copy(leaveAt=t)))
            assertFalse(receipt.canRemove(changed,owner))
        assertEquals(emptyList<CalendarReceipt>(),result.merge(blank).calendarReceipts)
        assertEquals(emptyList<CalendarReceipt>(),result.clearAccount().calendarReceipts)
        assertTrue(result.merge(snapshot.copy(flights=listOf(row.copy(recordId="new")))).calendarReceipts.isEmpty())
        assertTrue(FlightEdit(owner,row,ChangeKind.REMOVE,calendarDeletion=receipt).needsWrite(snapshot))
        assertTrue(runCatching{FlightEdit(owner,row,ChangeKind.REMOVE,calendarDeletion=receipt)
            .needsWrite(snapshot.copy(flights=listOf(row.copy(ticket=Ticket(seat="9A")))))}.isFailure)
    }
    @Test fun rosterSetsTravelReasonOnceAfterAcknowledgementOnly() {
        for(duty in listOf("Crew duty","Flight duty","Deadhead","Dead-heading","Crew pairing")) {
            assertTrue(duty,detector.detect(event.copy(title=duty+" · "+event.title))!!.source.crew)
        }
        for(t in listOf("Meet our crew on board", "Crew", "You will meet the captain")) {
            assertFalse(detector.detect(event.copy(notes=t))!!.source.crew)
        }
        val roster=detector.detect(event.copy(notes="Private\nRole: First Officer\nMore notes"))!!.source
        assertTrue(roster.crew)
        val empty=Snapshot(accountId=owner)
        val added=flight.copy(user=owner,recordId="membership")
        val snap=empty.copy(flights=listOf(added))
        val ticket=Ticket(reason=2)
        val draft=Library(cloud=empty).enqueue(FlightEdit(owner,flight,ChangeKind.ADD,calendarSource=roster),t)
        assertTrue(draft.merge(snap).pendingChanges.isEmpty())
        val sent=draft.copy(pendingChanges=draft.pendingChanges.map{it.copy(attempted=true)})
        val result=sent.merge(snap)
        val update=result.pendingChanges.single().edit
        assertTrue(update.needsWrite(snap))
        assertEquals(roster,update.calendarSource)
        assertEquals(ticket,update.ticket)
        assertEquals(2,PreparedEdit.plan(update,snap,t)!!.message!!.changesList.single().ticketInfoAction.flightReason)
        val confirmed=result.merge(snap.copy(flights=listOf(added.copy(ticket=ticket))))
        assertTrue(confirmed.pendingChanges.isEmpty())
        assertTrue(confirmed.merge(snap).pendingChanges.isEmpty())
        val revised=snap.copy(flights=listOf(added.copy(ticket=Ticket(note="Private"))))
        assertTrue(sent.merge(revised).pendingChanges.isEmpty())
        assertTrue(runCatching{update.needsWrite(revised)}.isFailure)
        val override=result.enqueue(FlightEdit(owner,result.visible.single(),ChangeKind.TICKET,Ticket(seat="3F")),t)
        assertNull(override.pendingChanges.single().edit.calendarSource)
        assertEquals(Ticket(seat="3F"),override.pendingChanges.single().edit.ticket)
    }

    @Test fun appointmentsRespectAvailabilityAndPrivacy() {
        val f=flight.copy(ticket=Ticket(booking="BOOKING",seat="32E",note="personal"))
        assertFalse(f.appointment(false)!!.body.contains("BOOKING"))
        val personal=f.appointment(true)!!
        assertTrue(personal.body.contains("32E"))
        assertTrue(personal.body.contains("BOOKING"))
        assertFalse(personal.body.contains("personal"))
        assertFalse(personal.free)
        assertEquals("America/Los_Angeles",personal.startZone)
        assertEquals("America/New_York",personal.endZone)
        val shared=f.copy(mine=false,owner="Friend").appointment(true)!!
        assertTrue(shared.title.startsWith("Friend"))
        assertTrue(shared.free)
        assertFalse(shared.body.contains("32E"))
        assertFalse(shared.body.contains("BOOKING"))
        val actual=event.copy(location=personal.location,notes=personal.body,title=personal.title,
            zone=personal.startZone,endZone=personal.endZone)
        assertFalse(personal.sameDetails(actual.copy(zone="UTC")))
        assertFalse(personal.sameDetails(actual.copy(attendees=true)))
        assertTrue(personal.sameDetails(actual))
        assertFalse(personal.sameDetails(actual.copy(notes=actual.notes+" my change")))
        assertFalse(personal.sameDetails(actual.copy(title="edited")))
        assertNull(f.copy(cancelled=true).appointment(true))
    }
}
