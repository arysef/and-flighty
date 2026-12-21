package dev.airframe

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.ContentUris
import android.content.ContentValues
import android.provider.CalendarContract
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.google.protobuf.Timestamp
import dev.airframe.wire.Wire.*
import java.net.InetAddress
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Disposable local calendars and a loopback service. Never request a real user's calendar access. */
@RunWith(AndroidJUnit4::class)
class CalendarDeviceTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    private val inst get()=InstrumentationRegistry.getInstrumentation()
    private val app get()=inst.targetContext.applicationContext as Application
    private val resolver get()=app.contentResolver
    private val store by lazy { DeviceCalendars(app) }
    private val id=UUID.randomUUID().toString()
    private val owner=UUID.randomUUID().toString()
    private val membership=UUID.randomUUID().toString()
    private val account="airframe-$owner@example.invalid"
    private val localUrl=Calendars.CONTENT_URI.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER,"true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME,account)
        .appendQueryParameter(Calendars.ACCOUNT_TYPE,CalendarContract.ACCOUNT_TYPE_LOCAL).build()
    private val created=mutableListOf<Long>()
    private val epoch=System.currentTimeMillis()/1000
    private val start=(epoch+2*DAY/1000)*1000
    private val end=start+7*HOUR
    private fun stamp(ms:Long)=Timestamp.newBuilder().setSeconds(ms/1000)
    private val route=RemoteFlight.newBuilder().setId(id).setFlightNumber("413")
        .setAirline(RemoteAirline.newBuilder().setIata("ZX").setName("Test Airways").setId("zx"))
        .setDeparture(RemoteFlightDeparture.newBuilder().setAirport(RemoteAirport.newBuilder().setIata("JFK"))
            .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(stamp(start))))
        .setArrival(RemoteFlightArrival.newBuilder().setScheduledAirport(RemoteAirport.newBuilder().setIata("LHR"))
            .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(stamp(end)))).build()
    private fun cal(name:String):CalendarRef {
        val item=checkNotNull(resolver.insert(localUrl,ContentValues().apply{
            put(Calendars.ACCOUNT_NAME,account)
            put(Calendars.ACCOUNT_TYPE,CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(Calendars.OWNER_ACCOUNT,account)
            put(Calendars.NAME,name)
            put(Calendars.CALENDAR_DISPLAY_NAME,name)
            put(Calendars.CALENDAR_ACCESS_LEVEL,Calendars.CAL_ACCESS_OWNER)
            put(Calendars.CALENDAR_COLOR,0xff1c84ff.toInt())
            put(Calendars.VISIBLE,1)
            put(Calendars.SYNC_EVENTS,1)
            put(Calendars.CALENDAR_TIME_ZONE,"America/New_York")
        }))
        val k=ContentUris.parseId(item)
        created+=k
        return store.lists().single{it.ref.id==k && it.ref.account==account && it.writable}.ref
    }
    private fun source(c:CalendarRef,title:String="Flight ZX 413 · JFK → LHR"):Long {
        check(c.account==account && c.id in created)
        val uri=checkNotNull(resolver.insert(Events.CONTENT_URI,ContentValues().apply{
            put(Events.CALENDAR_ID,c.id)
            put(Events.TITLE,title)
            put(Events.EVENT_LOCATION,"John F. Kennedy International Airport JFK")
            put(Events.DESCRIPTION,"Unrelated private text")
            put(Events.DTSTART,start)
            put(Events.DTEND,end)
            put(Events.EVENT_TIMEZONE,"America/New_York")
            put(Events.STATUS,Events.STATUS_CONFIRMED)
        }))
        return ContentUris.parseId(uri)
    }
    private fun row(n:Long)=ContentUris.withAppendedId(Events.CONTENT_URI,n)
    @Before fun setUp(){
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        val fd=inst.uiAutomation.executeShellCommand("getprop ro.kernel.qemu")
        Assume.assumeTrue(android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use{it.readText().trim()}=="1")
        for(p in listOf(Manifest.permission.READ_CALENDAR,Manifest.permission.WRITE_CALENDAR))
            inst.uiAutomation.grantRuntimePermission(app.packageName,p)
        assertTrue(store.canWrite())
    }
    @After fun clean(){
        if(created.isEmpty())return
        for(k in created)resolver.delete(ContentUris.withAppendedId(localUrl,k),null,null)
        assertFalse(store.lists().any{it.ref.account==account})
    }

    @Test fun realProviderPreservesEditsAndOtherCalendars()=runBlocking {
        val c=cal("Airframe synthetic")
        val n=source(c)
        val note=FlightAppointment("ZX 413 · JFK → LHR","JFK","Gate A3\nUpdated by Airframe",
            start,end,"America/New_York","Europe/London",false)
        val marker=AIRFRAME_EVENT+UUID.randomUUID().toString()
        val key=store.insert(c,marker,note)
        fun verified(x:DeviceEvent)=x.id==key && x.marker==marker && x.app==app.packageName
        val both=store.events(c,true)
        assertEquals(2,both.size)
        assertEquals(2,store.events(c,true,end).size)
        assertEquals("Only the app export should remain",key,store.events(c,true,end+1).single().id)
        assertFalse(store.replace(both.single{it.id==n},null))
        val own=store.events(c,false).single()
        assertTrue(verified(own))
        assertTrue(note.sameDetails(own))
        val change=note.copy(body="Gate C11\nUpdated by Airframe",start=start+MINUTE,end=end+MINUTE,free=true)
        assertTrue("atomic update",store.replace(own,change))
        assertFalse(store.replace(own,null))
        val current=store.events(c,false).single()
        assertTrue(verified(current))
        assertTrue(change.sameDetails(current))
        assertEquals(1,resolver.update(row(key),ContentValues().apply{put(Events.DESCRIPTION,"My edits")},null,null))
        assertFalse(store.replace(current,note))
        assertFalse(store.replace(current,null))
        assertEquals("My edits",store.events(c,false).single().notes)
        assertTrue(store.replace(store.events(c,false).single(),null))
        assertEquals(n,store.events(c,true).single().id)
    }

    @Test fun allDayPlaceholdersCannotAddOrRemoveATrip()=runBlocking<Unit> {
        val calendar=cal("Airframe placeholder")
        val key=source(calendar,"Flight to London (ZX 413)")
        val link=CalendarSource(calendar,key,"ZX413",start,"JFK","LHR")
        assertEquals(key,store.source(link)?.id)
        val date=start / DAY * DAY
        assertEquals(1,resolver.update(row(key),ContentValues().apply{
            put(Events.ALL_DAY,1)
            put(Events.DTSTART,date)
            put(Events.DTEND,date+DAY)
            put(Events.EVENT_TIMEZONE,"UTC")
            put(Events.EVENT_END_TIMEZONE,"UTC")
        },null,null))
        // A temporary all-day placeholder can later acquire departure times.
        // It must neither match midnight service nor unlink the existing trip.
        assertTrue(store.events(calendar,true).isEmpty())
        assertNull(store.source(link))
        assertFalse(store.stillMissing(link))
        assertEquals(1,resolver.update(row(key),ContentValues().apply{
            put(Events.ALL_DAY,0)
            put(Events.DTSTART,start)
            put(Events.DTEND,end)
            put(Events.EVENT_TIMEZONE,"America/New_York")
            put(Events.EVENT_END_TIMEZONE,"Europe/London")
        },null,null))
        assertEquals(start,store.events(calendar,true).single().start)
        assertEquals("Europe/London",store.source(link)?.endZone)
        assertFalse(store.stillMissing(link))
    }

    @Test fun aDeclinedInvitationCannotStartAnImportOrDeleteAnExistingTrip()=runBlocking<Unit> {
        val calendar=cal("Airframe invitation")
        val key=source(calendar,"Flight to London (ZX\u202f413)")
        val link=CalendarSource(calendar,key,"ZX 413",start,"JFK","")
        val detector=CalendarDetector(AirportIndex(app.assets.open("airports.tsv")),listOf(Carrier("zx","ZX","Test Airways")))
        fun respond(email:String,status:Int)=checkNotNull(resolver.insert(Attendees.CONTENT_URI,
            ContentValues().apply{
                put(Attendees.EVENT_ID,key)
                put(Attendees.ATTENDEE_EMAIL,email)
                put(Attendees.ATTENDEE_TYPE,Attendees.TYPE_REQUIRED)
                put(Attendees.ATTENDEE_RELATIONSHIP,Attendees.RELATIONSHIP_ATTENDEE)
                put(Attendees.ATTENDEE_STATUS,status)
            }))
        respond("another@example.invalid",Attendees.ATTENDEE_STATUS_DECLINED)
        assertEquals(link,detector.detect(checkNotNull(store.source(link)))?.source)
        val ownerUri=respond(account,Attendees.ATTENDEE_STATUS_DECLINED)
        val declined=store.events(calendar,true).single()
        assertTrue(declined.declined)
        assertFalse(declined.canceled)
        assertNull(detector.detect(declined))
        assertNull(detector.detect(checkNotNull(store.source(link))))
        assertFalse(store.stillMissing(link))
        assertEquals(1,resolver.update(ownerUri,ContentValues().apply{
            put(Attendees.ATTENDEE_STATUS,Attendees.ATTENDEE_STATUS_ACCEPTED)
        },null,null))
        assertEquals(link,detector.detect(checkNotNull(store.source(link)))?.source)
    }

    @Test fun imminentChecksKeepOneWakeAndReleaseItWhenNoLongerNeeded()=runBlocking<Unit> {
        val repo=app.repository()
        repo.waitReady()
        val scheduler=checkNotNull(repo.timetableRetry)
        fun pending()=PendingIntent.getBroadcast(app,0,Intent(app,TimetableAlarm::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_NO_CREATE)
        assertNull(pending())
        val due=System.currentTimeMillis()+12*MINUTE
        try {
            scheduler.request(due+MINUTE)
            val first=checkNotNull(pending())
            assertEquals(app.packageName,first.creatorPackage)
            scheduler.request(due)
            scheduler.request(due)
            assertEquals("Only one inexact wake",first,pending())
            scheduler.request(null)
            assertNull(pending())
            scheduler.request(due+12*MINUTE)
            assertNotNull(pending())
            scheduler.disable()
            assertNull(pending())
        }finally{
            scheduler.request(null)
        }
    }

    @Test fun losingCoverageWhenTheLookupIsDueKeepsTheBookingEligible()=
        exerciseCalendar(false,missingSchedule=true,offlineAtRetry=true)

    @Test fun withdrawingABookingWhileItsTimetableIsEmptyClearsThePlannedRetry()=
        exerciseCalendar(false,missingSchedule=true,withdrawWaiting=true)

    @Test fun settingsExplainLostReadAccessAndKeepTheSelectedCalendar()=
        exerciseCalendar(false,rights=true)

    @Test fun groupedBookingWithoutTwoClocksStaysInReview()=
        exerciseCalendar(picker=false,grouped=true,review=true)

    @Test fun editsToAnItineraryAreCheckedAgainBeforeSavingALeg()=
        exerciseCalendar(picker=false,grouped=true)

    @Test fun providerThroughQueueIntoCloudAndBack()=exerciseCalendar(picker=false)
    @Test fun bookingPreviewAndAutomaticImportUseOnlySelectedCalendar()=exerciseCalendar(picker=true)
    @Test fun bookingWithdrawnBeforeTheWriteCanReturnButRemovedTripsStayRemoved() =
        exerciseCalendar(picker=false,withdraw=true)

    @Test fun anUrgentBookingIsFoundAtTheNextCheckWhenTheTimetableArrivesLate()=
        exerciseCalendar(picker=false,missingSchedule=true)
    @Test fun twoCalendarCopiesCannotTurnUnclearSchedulesIntoAutomaticAdds()=
        exerciseCalendar(picker=false,ambiguous=true)

    private enum class Handoff { AFTER, DURING, WITHDRAWN, LIMITED, SAME_PATH, BUSY }
    @Test fun aColdCalendarRescanHonorsAServiceLimit()=exerciseCalendar(false,handoff=Handoff.BUSY)
    @Test fun temporaryLookupFailureDoesNotCauseBackToBackQueries()=exerciseCalendar(false,handoff=Handoff.SAME_PATH)
    @Test fun switchedNetworksRecoverAnUnchangedBooking()=exerciseCalendar(false,handoff=Handoff.AFTER)
    @Test fun switchingBeforeTheOldLookupFailsStillFindsTheBooking()=exerciseCalendar(false,handoff=Handoff.DURING)
    @Test fun aVanishedBookingIsNotSentOnTheNewNetwork()=exerciseCalendar(false,handoff=Handoff.WITHDRAWN)
    @Test fun changingNetworksCannotOverrideARateLimit()=exerciseCalendar(false,handoff=Handoff.LIMITED)

    @Test fun reviewExplainsPendingSchedulesAndOpensTheCorrectDayAcrossTimeZones()=
        exerciseCalendar(picker=false,review=true)

    private fun shot(name:String) {
        if(InstrumentationRegistry.getArguments().getString("render")!="yes")return
        ui.waitForIdle()
        android.os.SystemClock.sleep(385)
        val bitmap=requireNotNull(inst.uiAutomation.takeScreenshot())
        val dir=java.io.File(app.cacheDir,"route-samples").apply{mkdirs()}
        java.io.File(dir,"$name.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,95,it)}
        bitmap.recycle()
    }
    private fun exerciseCalendar(picker:Boolean,withdraw:Boolean=false,
                                 missingSchedule:Boolean=false,ambiguous:Boolean=false,review:Boolean=false,
                                 handoff:Handoff?=null,withdrawWaiting:Boolean=false,
                                 offlineAtRetry:Boolean=false,grouped:Boolean=false,rights:Boolean=false)=runBlocking<Unit>{
        val c=cal(if(picker)"Travel" else "Test source")
        val out=cal(if(picker)"Work" else "Test export")
        val foreign=source(out,"Meeting")
        val original=source(c,"Flight to London (ZX 413)")
        val db="calendar-"+UUID.randomUUID()+".db"
        val server=MockWebServer()
        val adds=AtomicInteger()
        val removes=AtomicInteger()
        val crewUpdates=AtomicInteger()
        val isCrew=AtomicBoolean(false)
        val searches=AtomicInteger()
        val published=AtomicBoolean(!missingSchedule)
        val unclear=AtomicBoolean(ambiguous || review)
        val chosenDay=AtomicReference<String?>(null)
        val otherId=UUID.randomUUID().toString()
        val saved=AtomicBoolean(false)
        val gate=AtomicReference("C11")
        val seat=AtomicReference("")
        val onSearch=AtomicReference<(() -> Unit)?>(null)
        val onAccountRead=AtomicReference<(() -> Unit)?>(null)
        fun snapshot():ByteArray {
            val result=SyncResponseProto.newBuilder()
                .addData(SyncResponseData.newBuilder().setRemoteUser(RemoteUser.newBuilder().setId(owner)))
                .addData(SyncResponseData.newBuilder().setRemoteAirline(route.airline))
            if(saved.get()){
                val membershipRow=RemoteUserFlight.newBuilder()
                    .setFlight(route.toBuilder().setDeparture(route.departure.toBuilder().setGate(gate.get())))
                    .setId(membership).setIsMine(true).setUserId(owner)
                if(seat.get().isNotBlank() || isCrew.get())result.addData(SyncResponseData.newBuilder()
                    .setRemoteTicket(RemoteTicket.newBuilder().setFlightId(id).setUserId(owner).setSeatNumber(seat.get()).apply{
                        if(isCrew.get())setFlightReason(2)
                    }))
                result.addData(SyncResponseData.newBuilder().setRemoteUserFlight(membershipRow))
            }
            return result.build().toByteArray()
        }
        server.dispatcher=object:Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse {
                if(request.path=="/v1/sync/full"){
                    if(request.bodySize==0L)onAccountRead.getAndSet(null)?.invoke()
                    if(request.bodySize>0L) {
                        val edit=SyncRequestProto.parseFrom(request.body.readByteArray()).changesList.single()
                        if(edit.hasTicketInfoAction() && edit.ticketInfoAction.flightId==id &&
                            edit.ticketInfoAction.flightReason==2 && saved.get()) {
                            crewUpdates.incrementAndGet()
                            isCrew.set(true)
                            return MockResponse().setBody(Buffer().write(snapshot()))
                        }
                        if(!edit.hasFlightDeleteAction() || edit.flightDeleteAction.flightId!=id)
                            return MockResponse().setResponseCode(400)
                        removes.incrementAndGet()
                        saved.set(false)
                    }
                    return MockResponse().setBody(Buffer().write(snapshot()))
                }
                if(request.path=="/v1/search"){
                    searches.incrementAndGet()
                    val query=SearchRequestProto.parseFrom(request.body.readByteArray())
                    val number=query.flightNumberSearch.flightNumber
                    if(number=="818")chosenDay.set(query.departureDate)
                    onSearch.getAndSet(null)?.invoke()
                    if(handoff!=null && searches.get()==1)
                        return MockResponse().setResponseCode(if(handoff==Handoff.LIMITED || handoff==Handoff.BUSY)429 else 503)
                    return MockResponse().setBody(Buffer().write(SearchResponseProto.newBuilder()
                        .setResponse(SearchResponseProtoResponse.newBuilder().apply {
                            if(published.get() && number!="769" && number!="818")addFlights(route)
                            if(unclear.get() && number=="413")addFlights(route.toBuilder().setId(otherId))
                        }).build().toByteArray()))
                }
                if(request.path=="/v1/flight/$id/subscribe?is_passenger=true"){
                    adds.incrementAndGet()
                    saved.set(true)
                    return MockResponse()
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"),0)
        val host=server.url("/").newBuilder().host("127.0.0.1").build()
        // The external calendar probe revokes the actual Android permission.
        // Here the activity must stay alive so we can verify its visible state.
        val read=AtomicBoolean(!rights)
        val write=AtomicBoolean(!rights)
        val access=if(rights)object:CalendarStore by store {
            override fun canRead()=read.get() && store.canRead()
            override fun canWrite()=read.get() && write.get() && store.canWrite()
        }else store
        val repo=Repository(app,Cache(app,db),{ix->FlightService(ix,host,"ws://127.0.0.1:${server.port}/ws")},null,provider=access)
        var now=epoch*1000
        val sync=CalendarSync(repo,access){now}
        suspend fun tick(){
            sync.sync()
            assertNull(sync.status.value.error)
            withTimeout(9000){while(repo.ui.value.library.pendingChanges.isNotEmpty())delay(35)}
        }
        val cfg=CalendarConfig(setOf(c),true,true,out,true)
        try{
            repo.start()
            repo.waitReady()
            repo.connect("synthetic-test-user",owner)
            if(rights) {
                val selected=CalendarConfig(sources=setOf(c),importFlights=true,includePastImports=false)
                repo.settings{it.copy(appearance="Dark",calendars=selected)}
                val scenario=ui.activityRule.scenario
                fun resume(allowRead:Boolean,allowWrite:Boolean){
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                    read.set(allowRead)
                    write.set(allowWrite)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    ui.waitForIdle()
                }
                scenario.onActivity{it.enableEdgeToEdge()}
                ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
                ui.onNodeWithContentDescription("Profile").performClick()
                ui.onNodeWithText("Settings").performClick()
                ui.onNodeWithText("Calendar Sync").performScrollTo()
                fun status(label:String) {
                    val layouts=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                    ui.onNodeWithText(label,useUnmergedTree=true).assertIsDisplayed()
                        .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) {
                            assertTrue(it(layouts))
                        }
                    assertTrue(label,layouts.isNotEmpty() && layouts.all { layout->
                        !layout.didOverflowHeight && !layout.isLineEllipsized(0) &&
                            layout.getLineEnd(layout.lineCount-1)==label.length
                    })
                }
                status("Paused")
                shot("access-settings")
                resume(true,false)
                ui.onNodeWithText("Paused").assertDoesNotExist()
                val both=selected.copy(exportFlights=true,target=out)
                repo.settings{it.copy(calendars=both)}
                ui.waitUntil(5500){ui.onAllNodesWithText("Read only").fetchSemanticsNodes().isNotEmpty()}
                status("Read only")
                repo.settings{it.copy(calendars=selected)}
                resume(false,false)
                status("Paused")
                ui.onNodeWithText("Calendar Sync").performClick()
                ui.onNodeWithText("Open Android Settings").performScrollTo().assertHasClickAction()
                shot("access-paused")
                ui.onNodeWithText("Import Flights").performScrollTo().assertIsOn()
                resume(true,false)
                ui.waitUntil(5500){ui.onAllNodesWithText("Test source").fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithText("Open Android Settings").assertDoesNotExist()
                ui.onNodeWithText("Import Flights").assertIsOn()
                ui.onNodeWithText("Test source").performScrollTo().assertIsDisplayed()
                shot("access-restored")
                assertEquals(selected,repo.ui.value.settings.calendars)
                repo.settings{it.copy(calendars=both)}
                ui.waitUntil(5500){ui.onAllNodesWithText("Export is paused.",substring=true).fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithText("Open Android Settings").performScrollTo().assertHasClickAction()
                ui.onNodeWithText("Import Flights").assertIsOn()
                resume(true,true)
                ui.onNodeWithText("Open Android Settings").assertDoesNotExist()
                assertEquals(both,repo.ui.value.settings.calendars)
                assertEquals(0,searches.get())
                assertEquals(0,adds.get())
                return@runBlocking
            }
            if(grouped){
                fun local(at:Long,zone:String)=java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.of(zone))
                    .format(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm",java.util.Locale.US))
                val one="ZX 413 JFK-LHR "+local(start,"America/New_York")
                val other="ZX 418 LHR-CDG"
                val two=other+" "+local(end+2*HOUR,"Europe/London")
                fun complete(timed:Boolean) {
                    check(resolver.update(row(original),ContentValues().apply{
                        put(Events.TITLE,"Connecting flights")
                        put(Events.DTSTART,start-5*MINUTE)
                        put(Events.DTEND,end+4*HOUR)
                        put(Events.DESCRIPTION,one+"\n"+if(timed)two else other)
                    },null,null)==1)
                }
                complete(false)
                repo.settings{it.copy(appearance="Dark",
                    calendars=CalendarConfig(sources=setOf(c),importFlights=true,includePastImports=false))}
                assertEquals(ImportPreview(0,0,0,0),sync.preview(setOf(c)))
                repo.calendars.sync()
                val items=repo.calendars.status.value.unmatched
                assertEquals(listOf("ZX 413","ZX 418"),items.map{it.code})
                assertEquals(listOf(1,2),items.map{it.leg?.number})
                assertEquals(listOf(true,false),items.map{it.leg?.hasTime})
                assertTrue(items.all{it.issue==BookingIssue.ITINERARY})
                assertEquals(0,searches.get())
                assertEquals(0,adds.get())
                if(review){
                    ui.activityRule.scenario.onActivity{it.enableEdgeToEdge()}
                    ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
                    ui.onNodeWithContentDescription("Profile").performClick()
                    ui.onNodeWithText("Settings").performClick()
                    ui.onNodeWithText("Calendar Sync").performScrollTo().performClick()
                    ui.onNodeWithText("Review possible flights").performScrollTo().performClick()
                    ui.onNodeWithText("Review flights").assertIsDisplayed()
                    val list=ui.onNodeWithTag("booking-review")
                    list.performScrollToNode(hasText("ZX 418 · LHR → CDG"))
                    ui.onNodeWithText("ZX 418 · LHR → CDG").assertIsDisplayed()
                    ui.onNodeWithText("Choose departure date").assertIsDisplayed()
                    ui.onNodeWithText("Leg 2 of 2").assertIsDisplayed()
                    shot("calendar-group-review")
                    ui.onNodeWithText("ZX 418 · LHR → CDG").performClick()
                    ui.waitUntil(5000){ui.onAllNodesWithTag("flight-calendar").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithTag("flight-calendar").assertIsDisplayed()
                    ui.onNodeWithText("Enter departure date").assertIsDisplayed()
                    shot("calendar-group-pick")
                    assertEquals(0,searches.get())
                    assertEquals(0,adds.get())
                    return@runBlocking
                }
                complete(true)
                // The provider has two readable lines followed by text
                // past the scan limit. Keep both in review, with no lookup.
                check(resolver.update(row(original),ContentValues().apply {
                    put(Events.DESCRIPTION,one+"\n"+two+"\n"+"x".repeat(EVENT_NOTES_LIMIT)+" cancelled")
                },null,null)==1)
                val clipped=store.events(c,true).single{it.id==original}
                assertEquals(EVENT_NOTES_LIMIT+1,clipped.notes.length)
                assertEquals(ImportPreview(0,0,0,0),sync.preview(setOf(c)))
                tick()
                assertEquals(2,sync.status.value.unmatched.size)
                assertEquals(0,searches.get())
                assertEquals(0,adds.get())
                complete(true)
                assertEquals(ImportPreview(2,0,0,0),sync.preview(setOf(c)))
                assertEquals(0,searches.get())
                // Remove one time after matching leg one. Even though that
                // leg did not change, the group is no longer unambiguous.
                onSearch.set{onAccountRead.set{complete(false)}}
                tick()
                assertNull(onAccountRead.get())
                assertEquals(0,adds.get())
                assertEquals(0,repo.ui.value.library.calendarReceipts.size)
                tick()
                assertEquals(0,adds.get())
                assertEquals(2,sync.status.value.unmatched.size)
                // The service fixture publishes only the first leg. The
                // second row must not reuse it or suppress the first save.
                complete(true)
                sync.sync(retry=true)
                withTimeout(12000){repo.ui.first{it.library.calendarReceipts.isNotEmpty()}}
                tick()
                assertEquals(1,adds.get())
                val receipt=repo.ui.value.library.calendarReceipts.single()
                assertEquals(original,receipt.source.eventId)
                assertTrue(receipt.source.grouped)
                assertEquals("ZX 413",receipt.source.flightCode)
                assertEquals(1,sync.status.value.linked)
                assertEquals("ZX 418",sync.status.value.unmatched.single().code)
                tick()
                assertEquals(1,adds.get())
                // Later deletion of an edited itinerary is not confirmation
                // that the original imported leg should also be removed.
                repo.settings{it.copy(calendars=it.calendars.copy(syncDeletions=true))}
                complete(false)
                tick()
                assertEquals(1,resolver.delete(row(original),null,null))
                tick()
                now+=16*MINUTE
                tick()
                assertEquals(1,repo.ui.value.library.calendarReceipts.size)
                assertEquals(0,removes.get())
                return@runBlocking
            }
            if(handoff!=null) {
                repo.settings{it.copy(calendars=CalendarConfig(sources=setOf(c),importFlights=true,includePastImports=false))}
                if(handoff==Handoff.SAME_PATH || handoff==Handoff.BUSY) {
                    val limited=handoff==Handoff.BUSY
                    sync.sync()
                    assertNotNull(sync.status.value.error)
                    val fresh=CalendarSync(repo,store){now}
                    if(limited)repo.pathChanged(PathChange.HANDOFF)
                    now+=30_000L
                    fresh.sync(retry=limited)
                    assertEquals("A second calendar signal must honor the pause",1,searches.get())
                    assertEquals(0,adds.get())
                    now+=if(limited)14*MINUTE else MINUTE
                    fresh.sync()
                    assertEquals(1,searches.get())
                    now+=31_000L
                    fresh.sync()
                    withTimeout(8500){repo.ui.first{it.library.calendarReceipts.isNotEmpty()}}
                    assertEquals(2,searches.get())
                    assertEquals(1,adds.get())
                    assertEquals(id,repo.ui.value.library.calendarReceipts.single().flightId)
                    return@runBlocking
                }
                if(handoff==Handoff.DURING)onSearch.set{repo.pathChanged(PathChange.HANDOFF)}
                val watcher=launch(Dispatchers.Default){sync.watch(app)}
                try {
                    val failed=withTimeout(8500){sync.status.first{!it.busy && it.error!=null}}
                    assertTrue(repo.ui.value.online)
                    assertEquals(1,searches.get())
                    assertEquals(0,adds.get())
                    if(handoff==Handoff.WITHDRAWN)resolver.delete(row(original),null,null)
                    if(handoff!=Handoff.DURING)repo.pathChanged(PathChange.HANDOFF)
                    if(handoff==Handoff.LIMITED || handoff==Handoff.WITHDRAWN) {
                        delay(2400)
                        if(handoff==Handoff.LIMITED)assertEquals(AccessProblem.Reason.LIMITED.text,failed.error)
                        assertEquals(1,searches.get())
                        assertEquals(0,adds.get())
                        assertTrue(repo.ui.value.library.calendarReceipts.isEmpty())
                    } else {
                        withTimeout(8500){repo.ui.first{it.library.calendarReceipts.isNotEmpty()}}
                        assertEquals(2,searches.get())
                        assertEquals(1,adds.get())
                        assertTrue(repo.ui.value.online)
                        assertNull(sync.status.value.error)
                        assertEquals(id,repo.ui.value.library.calendarReceipts.single().flightId)
                    }
                } finally {watcher.cancelAndJoin()}
                return@runBlocking
            }
            if(review){
                val first=java.time.Instant.ofEpochMilli(start)
                val here=first.atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                val elsewhere=listOf("Pacific/Honolulu","Pacific/Kiritimati").map(java.time.ZoneId::of)
                    .first{first.atZone(it).toLocalDate()!=here}
                val departure=first.atZone(elsewhere).toLocalDate()
                val bare=source(c,"ZX 818")
                check(resolver.update(row(bare),ContentValues().apply{
                    put(Events.EVENT_LOCATION,"")
                    put(Events.EVENT_TIMEZONE,elsewhere.id)
                },null,null)==1)
                source(c,"Flight to London (ZX 769)")
                source(c,"Flight to London (ZX 482)")
                source(out,"Flight to London (ZX 413)")
                val dark=InstrumentationRegistry.getArguments().getString("theme")=="Dark"
                repo.settings{it.copy(appearance=if(dark)"Dark" else "Light",
                    calendars=CalendarConfig(sources=setOf(c,out),importFlights=true,includePastImports=false))}
                repo.calendars.sync()
                val pending=repo.calendars.status.value
                assertNull(pending.error)
                assertEquals(setOf(BookingIssue.REVIEW,BookingIssue.MULTIPLE,BookingIssue.MISSING,
                    BookingIssue.TIME_OR_ROUTE),pending.unmatched.map{it.issue}.toSet())
                assertEquals(4,pending.unmatched.size)
                assertEquals(3,searches.get())
                assertEquals(0,adds.get())
                assertEquals(departure,pending.unmatched.single{it.code=="ZX 818"}.day)
                ui.activityRule.scenario.onActivity{it.enableEdgeToEdge()}
                ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
                ui.onNodeWithContentDescription("Profile").performClick()
                ui.onNodeWithText("Settings").performClick()
                ui.onNodeWithText("Calendar Sync").performScrollTo().performClick()
                ui.onNodeWithText("Review possible flights").performScrollTo().performClick()
                ui.onNodeWithText("Review flights").assertIsDisplayed()
                shot("calendar-review")
                val list=ui.onNodeWithTag("booking-review")
                for(reason in listOf("More than one flight matches.","No schedule yet.","Check the time and route.")){
                    list.performScrollToNode(hasText(reason,substring=true))
                    ui.onNodeWithText(reason,substring=true).assertIsDisplayed()
                }
                assertNull(chosenDay.get())
                list.performScrollToNode(hasText("ZX 818"))
                ui.onNodeWithText("ZX 818").performClick()
                ui.waitUntil(6000){chosenDay.get()!=null}
                assertEquals(departure.toString(),chosenDay.get())
                assertEquals(0,adds.get())
                assertEquals(0,repo.ui.value.library.calendarReceipts.size)
                return@runBlocking
            }
            if(missingSchedule || ambiguous){
                if(ambiguous)source(out,"Flight to London (ZX 413)")
                val sources=if(ambiguous)setOf(c,out) else setOf(c)
                repo.settings{it.copy(calendars=CalendarConfig(sources=sources,importFlights=true,includePastImports=false))}
                // The Android calendar is real. Only the clock passed to
                // this scanner and the service's schedule are simulated.
                now=start-95*MINUTE
                tick()
                assertEquals(0,adds.get())
                val unmatched=sync.status.value.unmatched.single()
                assertEquals(if(ambiguous)BookingIssue.MULTIPLE else BookingIssue.MISSING,unmatched.issue)
                assertEquals("ZX 413",unmatched.code)
                assertEquals(if(ambiguous)null else now+12*MINUTE,sync.status.value.nextCheck)
                assertEquals("One timetable query per number and day",1,searches.get())
                if(withdrawWaiting){
                    assertEquals(1,resolver.delete(row(original),null,null))
                    now+=MINUTE
                    tick()
                    assertNull(sync.status.value.nextCheck)
                    assertTrue(sync.status.value.unmatched.isEmpty())
                    published.set(true)
                    now+=20*MINUTE
                    tick()
                    sync.sync(retry=true)
                    assertNull(sync.status.value.nextCheck)
                    assertEquals(1,searches.get())
                    assertEquals(0,adds.get())
                    assertTrue(repo.ui.value.library.calendarReceipts.isEmpty())
                    return@runBlocking
                }
                published.set(true)
                unclear.set(false)
                now+=11*MINUTE
                tick()
                assertEquals(unmatched,sync.status.value.unmatched.single())
                assertEquals("An early rescan should reuse the first check",1,searches.get())
                assertEquals(0,adds.get())
                now+=2*MINUTE+57_000
                if(offlineAtRetry){
                    val eligible=checkNotNull(sync.status.value.nextCheck)
                    repo.pathChanged(PathChange.OFFLINE)
                    tick()
                    assertEquals(1,sync.status.value.waiting)
                    assertEquals(eligible,sync.status.value.nextCheck)
                    assertTrue(eligible<now)
                    assertEquals(1,searches.get())
                    assertEquals(0,adds.get())
                    repo.pathChanged(PathChange.ONLINE)
                }
                tick()
                if(ambiguous){
                    assertEquals("Several matches still need review",1,searches.get())
                    assertEquals(0,adds.get())
                    sync.sync(retry=true)
                    withTimeout(9000){while(repo.ui.value.library.pendingChanges.isNotEmpty())delay(35)}
                }
                assertEquals("The next eligible scan should retry",2,searches.get())
                assertNull(sync.status.value.nextCheck)
                assertEquals(1,adds.get())
                tick()
                assertEquals(1,sync.status.value.linked)
                assertEquals(1,repo.ui.value.library.calendarReceipts.size)
                assertEquals(2,searches.get())
                assertEquals(1,adds.get())
                return@runBlocking
            }
            if(withdraw){
                fun active(enabled:Boolean){
                    check(resolver.update(row(original),ContentValues().apply {
                        put(Events.STATUS,if(enabled)Events.STATUS_CONFIRMED else Events.STATUS_CANCELED)
                    },null,null)==1)
                }
                repo.settings{it.copy(calendars=CalendarConfig(sources=setOf(c),importFlights=true,includePastImports=false))}
                // Withdraw the timed booking after matching, during the
                // independent account read immediately before submission.
                onSearch.set{onAccountRead.set{active(false)}}
                tick()
                assertTrue("Preflight should observe a withdrawn booking",onAccountRead.get()==null)
                assertEquals(1,searches.get())
                assertEquals(0,adds.get())
                assertEquals(0,repo.ui.value.library.calendarReceipts.size)
                tick()
                assertEquals("Still withdrawn",0,adds.get())
                active(true)
                tick()
                assertEquals("The same event returned before any write",1,adds.get())
                assertEquals(1,repo.ui.value.library.calendarReceipts.size)
                tick()
                assertEquals(1,sync.status.value.linked)
                // An explicit removal on another device is a different case.
                saved.set(false)
                repo.refresh(true)
                assertNull(repo.ui.value.library.cloud.own(id))
                tick()
                sync.sync(retry=true)
                assertEquals("A removed flight must stay removed",1,adds.get())
                assertEquals(0,sync.status.value.linked)
                assertEquals(0,repo.ui.value.library.pendingChanges.size)
                return@runBlocking
            }
            if(picker) {
                ui.activityRule.scenario.onActivity{it.enableEdgeToEdge()}
                ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
                ui.onNodeWithContentDescription("Profile").performClick()
                ui.onNodeWithText("Settings").performClick()
                ui.onNodeWithText("Calendar Sync").performScrollTo().performClick()
                ui.onNodeWithText("Import Flights").assertIsOff().performScrollTo()
                shot("calendar-intro")
                ui.onNodeWithText("Import Flights").performClick()
                ui.waitUntil(6000){ui.onAllNodesWithText("Travel").fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithText("Start import").assertIsNotEnabled()
                ui.onNodeWithText("Travel").performClick()
                ui.waitUntil(6000){ui.onAllNodesWithText("1 flight recognized").fetchSemanticsNodes().isNotEmpty()}
                // Short screens and large text leave the history control
                // below the two calendars. A recycled item has no semantics
                // until we bring it into the visible part of the sheet.
                ui.onNodeWithTag("calendar-list").performScrollToNode(hasText("Include past flights"))
                val history=ui.onNodeWithText("Include past flights")
                history.assertIsDisplayed().assertIsOff().performClick()
                history.assertIsOn().performClick()
                history.assertIsOff()
                ui.onNodeWithText("1 flight recognized").assertIsDisplayed()
                ui.onNodeWithText("Confirmed matches will appear in My Flights.").assertIsDisplayed()
                ui.onNodeWithText("Start import").assertIsDisplayed()
                shot("calendar-preview")
                ui.onNodeWithText("Cancel").performClick()
                ui.waitForIdle()
                assertFalse(repo.ui.value.settings.calendars.active)
                assertEquals("Preview does not search",0,searches.get())
                assertEquals(0,adds.get())
                resolver.delete(row(original),null,null)
                source(out)
                val monitor=launch(Dispatchers.Default){repo.calendars.watch(app)}
                try {
                    ui.onNodeWithText("Import Flights").performClick()
                    ui.waitUntil(6000){ui.onAllNodesWithText("Travel").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithText("Travel").performClick()
                    ui.waitUntil(6000){ui.onAllNodesWithText("Ready for new bookings").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithText("Ready for new bookings").assertIsDisplayed()
                    ui.onNodeWithText("Start import").assertIsDisplayed()
                    shot("calendar-ready")
                    ui.onNodeWithText("Start import").assertIsEnabled().performClick()
                    ui.waitUntil(9000){repo.calendars.status.value.time>0L}
                    assertEquals(CalendarConfig(setOf(c),true,includePastImports=false),repo.ui.value.settings.calendars)
                    assertEquals("Unselected calendar is ignored",0,searches.get())
                    source(c,"Flight to London (ZX 413)")
                    ui.waitUntil(21000){repo.ui.value.library.calendarReceipts.size==1 &&
                        repo.ui.value.library.pendingChanges.isEmpty() && repo.calendars.status.value.linked==1}
                    assertEquals(1,searches.get())
                    assertEquals(1,adds.get())
                    assertEquals(0,removes.get())
                    ui.onNodeWithText("1 matched",substring=true).performScrollTo().assertIsDisplayed()
                    val confirmed=repo.ui.value.library.latestCalendarImport(repo.ui.value.settings.calendars)
                    assertTrue(confirmed!=null && confirmed.time>=epoch*1000)
                    ui.onNodeWithText("Last import · ZX 413").performScrollTo().assertIsDisplayed()
                    ui.onNodeWithText("JFK → LHR · ",substring=true).assertIsDisplayed()
                    shot("calendar-activity")
                    ui.onNodeWithText("Last import · ZX 413").performClick()
                    val close=ui.onNodeWithContentDescription("Close flight")
                    ui.waitUntil(5600){close.isDisplayed()}
                    ui.onNodeWithText("ZX 413",substring=true).assertExists()
                    close.performClick()
                    ui.waitUntil(5600){ui.onNodeWithText("Last import · ZX 413").isDisplayed()}
                    ui.onNodeWithText("Import Flights").performScrollTo().assertIsOn().performClick()
                    ui.waitUntil(5000){!repo.ui.value.settings.calendars.active}
                    ui.waitForIdle()
                    ui.onNodeWithText("Last import · ZX 413").assertDoesNotExist()
                }finally{monitor.cancelAndJoin()}
                return@runBlocking
            }
            assertEquals(ImportPreview(1,0,0,0),sync.preview(setOf(c)))
            now=end+DAY
            assertEquals(ImportPreview(0,1,0,0),sync.preview(setOf(c)))
            repo.settings{it.copy(calendars=cfg.copy(includePastImports=false,exportFlights=false))}
            tick()
            assertEquals("Upcoming-only excludes history",0,searches.get())
            assertEquals(0,adds.get())
            now=epoch*1000
            repo.settings{it.copy(calendars=cfg)}
            onSearch.set{resolver.delete(row(original),null,null)}
            tick()
            assertEquals(1,searches.get())
            assertEquals("calendar disappeared during lookup",0,adds.get())
            val key=source(c)
            val partial=cfg.copy(sources=setOf(c,c.copy(id=Long.MAX_VALUE)))
            repo.settings{it.copy(calendars=partial)}
            sync.sync()
            assertTrue(sync.status.value.error.orEmpty().contains("Other calendars are still checked"))
            withTimeout(9000){while(repo.ui.value.library.pendingChanges.isNotEmpty())delay(35)}
            assertEquals("Available calendar still imports",1,adds.get())
            assertEquals(1,repo.ui.value.library.calendarReceipts.size)
            assertTrue("No export on partial source list",store.events(out,false).isEmpty())
            repo.settings{it.copy(calendars=cfg)}
            val readOnly=CalendarSync(repo,object:CalendarStore by store {
                override fun canWrite()=false
            }){now}
            readOnly.sync()
            assertEquals(1,readOnly.status.value.linked)
            assertEquals("Allow calendar writes to resume export.",readOnly.status.value.error)
            assertTrue(store.events(out,false).isEmpty())
            val duplicate=source(c)
            tick()
            tick()
            assertEquals(1,adds.get())
            assertEquals(2,searches.get())
            assertEquals("One flight, even with duplicate events",1,sync.status.value.linked)
            assertEquals(ImportPreview(1,0,1,0),sync.preview(setOf(c)))
            val event=store.events(out,false).single()
            assertTrue(event.notes.contains("Gate C11"))
            gate.set("C16")
            repo.refresh(true)
            tick()
            val revised=store.events(out,false).single()
            assertEquals(event.id,revised.id)
            assertTrue(revised.notes.contains("Gate C16"))
            assertEquals(1,resolver.delete(row(key),null,null))
            tick()
            now+=16*MINUTE
            tick()
            assertEquals("other calendar event still refers to this flight",0,removes.get())
            resolver.delete(row(duplicate),null,null)
            repo.settings{it.copy(calendars=partial)}
            sync.sync()
            now+=16*MINUTE
            sync.sync()
            assertEquals("Never remove a flight while a source is unavailable",0,removes.get())
            repo.settings{it.copy(calendars=cfg.copy(syncDeletions=false))}
            tick()
            now+=16*MINUTE
            tick()
            assertEquals(0,removes.get())
            repo.settings{it.copy(calendars=cfg)}
            tick()
            now+=8*MINUTE
            tick()
            assertEquals(0,removes.get())
            seat.set("14F")
            repo.refresh(true)
            now+=8*MINUTE
            tick()
            assertEquals(0,removes.get())
            assertEquals(1,sync.status.value.conflicts)
            seat.set("")
            repo.refresh(true)
            tick()
            assertEquals(1,removes.get())
            tick()
            assertEquals(foreign,store.events(out,true).single().id)
            assertTrue(repo.ui.value.library.calendarReceipts.isEmpty())
            assertEquals(1,removes.get())
            val crew=source(c,"Crew duty · ZX 413 JFK → LHR")
            tick()
            assertEquals(2,adds.get())
            assertEquals(1,crewUpdates.get())
            assertTrue(repo.ui.value.library.cloud.own(id)!!.crewMode)
            isCrew.set(false)
            repo.refresh(true)
            tick()
            assertEquals("user cleared travel reason",1,crewUpdates.get())
            assertFalse(repo.ui.value.library.cloud.own(id)!!.crewMode)
            assertEquals(1,resolver.delete(row(crew),null,null))
        } finally {
            repo.close()
            server.shutdown()
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
        }
    }
}
