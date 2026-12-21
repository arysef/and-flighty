package dev.airframe

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.protobuf.Timestamp
import dev.airframe.wire.Wire.*
import java.net.InetAddress
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackgroundSaveDeviceTest {
    @get:Rule val ui = createComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val id = UUID.randomUUID().toString()
    private val owner = UUID.randomUUID().toString()
    private val fake = "synthetic-integration-session"
    private val epoch = System.currentTimeMillis()/1000
    private fun at(seconds:Long) = Timestamp.newBuilder().setSeconds(epoch+seconds)
    private val flight = RemoteFlight.newBuilder().setId(id).setFlightNumber("413")
        .setAirline(RemoteAirline.newBuilder().setIata("ZX").setName("Test flight").setId("line"))
        .setDeparture(RemoteFlightDeparture.newBuilder().setAirport(RemoteAirport.newBuilder().setIata("JFK"))
            .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(at(3200))))
        .setArrival(RemoteFlightArrival.newBuilder().setScheduledAirport(RemoteAirport.newBuilder().setIata("LHR"))
            .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(at(31300)))).build()
    private fun snapshot(registered:Boolean,mine:Boolean=true,trip:RemoteFlight=flight): SyncResponseProto {
        val s = SyncResponseProto.newBuilder().addData(
            SyncResponseData.newBuilder().setRemoteUser(RemoteUser.newBuilder().setId(owner)))
        s.addData(SyncResponseData.newBuilder().setRemoteAirline(flight.airline))
        if (registered) s.addData(SyncResponseData.newBuilder().setRemoteUserFlight(
            RemoteUserFlight.newBuilder().setFlight(trip).setId(id).setIsMine(mine).setUserId(owner)))
        return s.build()
    }

    @Test fun addAndRemoveStayUsableDuringSlowResponses() = checkRapidChanges(false)
    @Test fun receiptCanMoveAndRemoveBeforeTheAddIsConfirmed() = checkRapidChanges(true)

    @Test fun movingWhileTheDisplayIsOneRevisionBehindKeepsTheNewActions() =
        checkRapidChanges(move=true,holdDisplay=true)

    @Test fun confirmationStaysValidWhenAddFinishesWhileItIsOpen() =
        checkRapidChanges(true,duringReview=true)

    private fun checkRapidChanges(move:Boolean,holdDisplay:Boolean=false,duringReview:Boolean=false) {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        val db="blocked-trip-"+UUID.randomUUID()+".db"
        val server=MockWebServer()
        val add=CountDownLatch(1)
        val remove=CountDownLatch(1)
        val accepted=CountDownLatch(1)
        val removed=CountDownLatch(1)
        val member=java.util.concurrent.atomic.AtomicBoolean(false)
        val passenger=java.util.concurrent.atomic.AtomicBoolean(true)
        val operations=java.util.concurrent.CopyOnWriteArrayList<String>()
        server.dispatcher=object:Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse=when {
                request.path=="/v1/search"->MockResponse().setBody(Buffer().write(SearchResponseProto.newBuilder()
                    .setResponse(SearchResponseProtoResponse.newBuilder().addFlights(flight)).build().toByteArray()))
                request.path=="/v1/flight/$id/subscribe?is_passenger=true"->{
                    operations+="add"
                    add.countDown()
                    accepted.await(25,TimeUnit.SECONDS)
                    member.set(true)
                    MockResponse()
                }
                request.path=="/v1/sync/full" && request.bodySize==0L ->{
                    val page=snapshot(member.get(),passenger.get()).toBuilder()
                    if(member.get()){
                        val item=page.getData(2)
                        page.setData(2,item.toBuilder().setRemoteUserFlight(item.remoteUserFlight.toBuilder()
                            .setId("membership-verified")))
                    }
                    MockResponse().setBody(Buffer().write(page.build().toByteArray()))
                }
                request.path=="/v1/sync/full" ->{
                    val update=SyncRequestProto.parseFrom(request.body.readByteArray()).changesList.single()
                    if(move && update.hasFlightUnsetMineAction() && update.flightUnsetMineAction.flightId==id) {
                        operations+="follow"
                        passenger.set(false)
                        MockResponse()
                    } else if(!update.hasFlightDeleteAction() || update.flightDeleteAction.flightId!=id) {
                        operations+="unexpected"
                        MockResponse().setResponseCode(400)
                    } else {
                        operations+="remove"
                        remove.countDown()
                        removed.await(25,TimeUnit.SECONDS)
                        member.set(false)
                        MockResponse()
                    }
                }
                else->MockResponse().setResponseCode(404)
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"),0)
        val host=server.url("/").newBuilder().host("127.0.0.1").build()
        val repo=Repository(app,Cache(app,db),{index->FlightService(index,host,"ws://127.0.0.1:${server.port}/ws")},null)
        fun noWaiting(){
            for(word in listOf("Saving","Loading","Syncing","Pending change","Check or send"))
                ui.onAllNodesWithText(word,substring=true,ignoreCase=true).assertCountEquals(0)
            ui.onAllNodes(SemanticsMatcher.keyIsDefined(
                androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo)).assertCountEquals(0)
        }
        try{
            repo.start()
            runBlocking{repo.waitReady();repo.connect(fake,owner)}
            val previous=mutableStateOf<DisplayState?>(null)
            ui.setContent{
                val latest=repo.ui.collectAsState().value
                AirApp(repo,previous.value?:latest,null){}
            }
            val root=ui.onRoot()
            fun panel():Float=ui.onNodeWithTag("trips-list").fetchSemanticsNode().boundsInRoot.top /
                root.fetchSemanticsNode().boundsInRoot.height
            val normal=panel()
            if(move) {
                root.performTouchInput {
                    swipe(androidx.compose.ui.geometry.Offset(width*.28f,height*(normal+.065f)),
                        androidx.compose.ui.geometry.Offset(width*.29f,height*.875f),513)
                }
                assertTrue("Sheet did not lower",panel()>normal+.12f)
                shot("lower")
            }
            ui.onNodeWithContentDescription("Search").performClick()
            ui.onNodeWithTag("search-input").performTextInput("ZX413")
            ui.onNodeWithText("Detected flight number").performClick()
            ui.onNodeWithText("Today").performClick()
            ui.waitUntil(5000){ui.onAllNodesWithTag("result-$id").fetchSemanticsNodes().isNotEmpty()}
            shot("result")
            ui.onNodeWithTag("result-$id").performClick()
            assertTrue(add.await(6,TimeUnit.SECONDS))
            if(move) {
                // Retiring a stalled homepage read must never retire a sent
                // subscription, even if the user changes it again before ack.
                repo.pathChanged(PathChange.HANDOFF)
                assertTrue(repo.ui.value.library.pendingChanges.single().attempted)
            }
            ui.onNodeWithText("ZX 413").assertIsDisplayed()
            noWaiting()
            shot("added")
            assertEquals("Adding while lowered should reveal the trip",normal,panel(),.036f)
            ui.onNodeWithTag("flight-receipt").assert(hasText("Added to My Flights"))
            if(move) {
                ui.onNodeWithTag("flight-receipt").performClick()
                shot("receipt-menu")
                ui.onNodeWithContentDescription("Dismiss flight options").performTouchInput{
                    click(androidx.compose.ui.geometry.Offset(width*.05f,height*.22f))
                }
                ui.onNodeWithText("Move to Friends").assertDoesNotExist()
                ui.onNodeWithTag("flight-receipt").assertIsDisplayed().performClick()
                ui.onNodeWithText("Move to Friends").assertIsDisplayed()
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                ui.onNodeWithText("Move to Friends").assertDoesNotExist()
                ui.onNodeWithTag("flight-receipt").assertIsDisplayed().performClick()
                // The confirmation should stay put as long as its actions are open.
                ui.mainClock.advanceTimeBy(5000)
                if(holdDisplay)ui.runOnIdle{previous.value=repo.ui.value}
                ui.onNodeWithText("Move to Friends").assertIsDisplayed().performClick()
                ui.waitUntil(5000){repo.ui.value.library.visible.singleOrNull()?.mine==false}
                if(holdDisplay){
                    // The destination and its receipt can compose before the
                    // latest database revision is collected by the activity.
                    ui.waitForIdle()
                    ui.mainClock.advanceTimeBy(440)
                    ui.runOnIdle{previous.value=null}
                }
                ui.waitUntil(5000) { ui.onAllNodesWithText("Moved to Friends’ Flights").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("ZX 413").assertIsDisplayed()
                assertFalse(repo.ui.value.library.visible.single().mine)
                noWaiting()
                shot("moved")
                if(!holdDisplay && !duringReview)repeat(3){step->
                    ui.onNodeWithTag("flight-receipt").performClick()
                    ui.onNodeWithText("Remove flight").performClick()
                    ui.onNodeWithText("Remove").assertIsEnabled()
                    ui.mainClock.advanceTimeBy(5000)
                    when(step) {
                        0->ui.onNodeWithText("Cancel").performClick()
                        1->InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                        else->ui.onNodeWithContentDescription("Dismiss flight options").performTouchInput {
                            click(androidx.compose.ui.geometry.Offset(width*.05f,height*.22f))
                        }
                    }
                    ui.onNodeWithText("Remove").assertDoesNotExist()
                    ui.onNodeWithText("ZX 413").assertIsDisplayed()
                    assertFalse(repo.ui.value.library.pendingChanges.any{it.edit.kind==ChangeKind.REMOVE})
                }
                ui.onNodeWithTag("flight-receipt").performClick()
            } else {
                ui.onNodeWithText("ZX 413").performClick()
                ui.onNodeWithContentDescription("Close flight").assertIsDisplayed()
                noWaiting()
                shot("added-detail")
                ui.onNodeWithContentDescription("Close flight").performClick()
                ui.onNodeWithTag("flight-receipt").assertDoesNotExist()
                ui.onNodeWithText("ZX 413").performTouchInput {longClick()}
            }
            assertFalse(member.get())
            ui.onNodeWithText("Remove flight").performClick()
            shot("remove-dialog")
            if(duringReview) {
                accepted.countDown()
                ui.waitUntil(8000){repo.ui.value.library.pendingChanges.isEmpty()}
                assertEquals("membership-verified",repo.ui.value.library.visible.single().recordId)
                assertTrue(member.get())
                ui.onNodeWithText("Remove").assertIsDisplayed()
            }
            ui.onNodeWithText("Remove").performClick()
            if(!move) ui.onNodeWithText("Let’s Fly Somewhere").assertIsDisplayed()
            else ui.onNodeWithTag("flight-receipt").assertDoesNotExist()
            noWaiting()
            assertEquals(duringReview,member.get())
            accepted.countDown()
            assertTrue(remove.await(6,TimeUnit.SECONDS))
            if(move)repo.pathChanged(PathChange.HANDOFF)
            assertTrue(member.get())
            ui.onNodeWithText("ZX 413").assertDoesNotExist()
            noWaiting()
            shot("removed")
            ui.onNodeWithContentDescription("Search").performClick()
            ui.onNodeWithTag("search-input").assertExists()
            removed.countDown()
            ui.waitUntil(8000){repo.ui.value.library.pendingChanges.isEmpty()}
            assertTrue(repo.ui.value.library.cloud.flights.isEmpty())
            assertFalse(member.get())
            assertEquals(if(move)listOf("add","follow","remove")else listOf("add","remove"),operations)
        }finally{
            accepted.countDown();removed.countDown()
            runBlocking{repo.close()}
            server.shutdown()
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-"+db)
        }
    }

    @Test fun searchSelectsOwnerByTabAndAddsExactlyOnceWhileTheNetworkWaits()=saveFromSearch(null)
    @Test fun savingPreviewKeepsOneVisibleDetailAndClosesToMyFlights()=saveFromSearch(true)
    @Test fun followingPreviewKeepsOneVisibleDetailAndClosesToFriends()=saveFromSearch(false)

    @Test fun savingPastPreviewReturnsToPassport()=saveFromSearch(true,past=true)

    @Test fun addingZoomedPreviewKeepsMapStillThroughConfirmation()=saveFromSearch(true,inspect="Route")
    @Test fun followingZoomedPreviewKeepsRouteStillThroughConfirmation()=saveFromSearch(false,inspect="Route")
    @Test fun followingZoomedPreviewKeepsAirportStillThroughConfirmation()=saveFromSearch(false,inspect="JFK")

    private val render=InstrumentationRegistry.getArguments().getString("render")=="yes"
    private fun shot(name:String) {
        if(!render)return
        ui.waitForIdle()
        android.os.SystemClock.sleep(370)
        val bitmap=requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val path=java.io.File(app.cacheDir,"route-samples").apply{mkdirs()}
        java.io.File(path,name+".png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,95,it)}
        bitmap.recycle()
    }

    private fun zoomBeforeSave(target:String):IntArray {
        ui.onNodeWithText(target).performClick()
        ui.waitForIdle()
        android.os.SystemClock.sleep(810)
        val y=ui.onNodeWithContentDescription("Close flight").fetchSemanticsNode().boundsInRoot.center.y
        ui.onNodeWithText("Last known times",substring=true).assertDoesNotExist()
        val initial=mapSample(.092f,.132f)
        ui.onRoot().performTouchInput {
            val p=Offset(width*.43f,y*.562f)
            click(p)
            advanceEventTime(92)
            down(p)
            for(i in 1..28)moveTo(p-Offset(0f,y*.385f*i/28f),16)
            up()
        }
        ui.waitForIdle()
        android.os.SystemClock.sleep(580)
        ui.onNodeWithContentDescription("Close map").assertDoesNotExist()
        val moved=mapSample(.092f,.132f)
        val travel=patchDifference(initial,moved)
        assertTrue("$target should zoom ($travel)",travel>4f)
        shot("preview-$target-before")
        return moved
    }

    private fun saveFromSearch(previewOwner:Boolean?,past:Boolean=false,inspect:String?=null) {
        if(inspect!=null) Assume.assumeTrue(android.os.Build.HARDWARE=="ranchu")
        val result=if(!past)flight else flight.toBuilder()
            .setDeparture(flight.departure.toBuilder().setSchedule(RemoteFlightSchedule.newBuilder()
                .setGateOriginal(at(-201600)).setGateActual(at(-201600))))
            .setArrival(flight.arrival.toBuilder().setSchedule(RemoteFlightSchedule.newBuilder()
                .setGateOriginal(at(-173500)).setGateActual(at(-173500)))).build()
        val mine=previewOwner==true
        Assume.assumeTrue(app.packageName.endsWith(".debug"))
        val db="add-list-"+UUID.randomUUID()+".db"
        val server=MockWebServer()
        val sent=CountDownLatch(1)
        val wait=CountDownLatch(1)
        val changes=java.util.concurrent.atomic.AtomicInteger()
        val followed=java.util.concurrent.atomic.AtomicBoolean(false)
        server.dispatcher=object:Dispatcher() {
            override fun dispatch(request:RecordedRequest):MockResponse=when(request.path) {
                "/v1/search"->MockResponse().setBody(Buffer().write(SearchResponseProto.newBuilder()
                    .setResponse(SearchResponseProtoResponse.newBuilder().addFlights(result))
                    .build().toByteArray()))
                "/v1/flight/$id/subscribe?is_passenger=$mine"->{
                    changes.incrementAndGet()
                    sent.countDown()
                    wait.await(30,TimeUnit.SECONDS)
                    followed.set(true)
                    MockResponse()
                }
                "/v1/sync/full"->MockResponse().setBody(Buffer().write(snapshot(followed.get(),mine,result).toByteArray()))
                else->MockResponse().setResponseCode(404)
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"),0)
        val host=server.url("/").newBuilder().host("127.0.0.1").build()
        val repo=Repository(app,Cache(app,db),{index->FlightService(index,host,"ws://127.0.0.1:${server.port}/ws")},null)
        fun lookup() {
            ui.onNodeWithContentDescription("Search").performClick()
            ui.onNodeWithTag("search-input").performTextInput("ZX413")
            ui.onNodeWithText("Detected flight number").performClick()
            ui.onNodeWithText("Today").performClick()
            ui.waitUntil(5000){ui.onAllNodesWithTag("result-$id").fetchSemanticsNodes().isNotEmpty()}
        }
        try {
            repo.start()
            runBlocking{
                repo.waitReady()
                repo.connect(fake,owner)
                // The camera is the subject of the pixel test. A background
                // photo sharpening in place can change the same pixels.
                if(inspect!=null)repo.settings{it.copy(airfieldImagery=false)}
            }
            ui.setContent { AirApp(repo,repo.ui.collectAsState().value,null) {} }
            if(previewOwner!=null){
                // Start in the opposite list. Adding from a nested preview
                // removes Search beneath a detail that is still on screen.
                if(mine)ui.onNodeWithText("Friends").performClick()
                lookup()
                ui.onNodeWithContentDescription("Preview ZX 413").performClick()
                val zoomed=inspect?.let{zoomBeforeSave(it)}
                fun stayedPut(step:String) {
                    if(zoomed==null)return
                    ui.waitForIdle()
                    android.os.SystemClock.sleep(492)
                    ui.onNodeWithText(inspect!!).assertIsSelected()
                    val drift=patchDifference(zoomed,mapSample(.092f,.132f))
                    shot("preview-$inspect-"+step.substringBefore(' '))
                    assertTrue("$inspect moved on $step ($drift)",drift<3f)
                }
                ui.onNodeWithText(if(mine)"My flight" else "Follow").performClick()
                assertTrue(sent.await(8,TimeUnit.SECONDS))
                ui.waitUntil(4000){repo.ui.value.library.visible.singleOrNull()?.mine==mine}
                ui.waitForIdle()
                ui.onAllNodesWithContentDescription("Close flight").assertCountEquals(1)
                ui.onNodeWithText("My flight").assertDoesNotExist()
                ui.onNodeWithText("Follow").assertDoesNotExist()
                assertFalse(followed.get())
                stayedPut("local save")
                wait.countDown()
                ui.waitUntil(8000){repo.ui.value.library.pendingChanges.isEmpty()}
                assertEquals(mine,repo.ui.value.library.cloud.flights.single().mine)
                stayedPut("server confirmation")
                ui.onNodeWithContentDescription("Close flight").performClick()
                ui.onNodeWithTag(when{
                    past->"passport-list"
                    mine->"trips-list"
                    else->"friend-filter"
                }).assertIsDisplayed()
                val row=if(past)"ZX 413  JFK → LHR" else "ZX 413"
                if(past)ui.onNodeWithTag("passport-list").performScrollToNode(hasText(row))
                ui.onNodeWithTag("search-destination").assertDoesNotExist()
                ui.onNodeWithText(row).assertIsDisplayed()
                assertEquals(1,changes.get())
                return
            }
            ui.onNodeWithText("Friends").performClick()
            lookup()
            val dest=ui.onNodeWithTag("search-destination")
            dest.assert(hasText("Friends’ Flights",substring=true)).performClick()
            ui.onNode(hasText("My Flights") and hasAnyAncestor(isPopup())).performClick()
            dest.assert(hasText("My Flights",substring=true)).performClick()
            ui.onNode(hasText("Friends’ Flights") and hasAnyAncestor(isPopup())).performClick()
            ui.onNodeWithContentDescription("Preview ZX 413").performClick()
            ui.onNodeWithContentDescription("Close flight").performClick()
            ui.waitUntil(5000){ui.onAllNodesWithTag("result-$id").fetchSemanticsNodes().isNotEmpty()}
            assertEquals(0,changes.get())
            dest.assert(hasText("Friends’ Flights",substring=true))
            ui.onNodeWithTag("result-$id").performClick()
            assertTrue(sent.await(8,TimeUnit.SECONDS))
            ui.waitUntil(5000){ui.onAllNodesWithTag("friend-filter").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithTag("search-destination").assertDoesNotExist()
            ui.onNodeWithText("ZX 413").assertIsDisplayed()
            assertFalse(repo.ui.value.library.visible.single().mine)
            assertFalse(followed.get())
            wait.countDown()
            ui.waitUntil(8000){repo.ui.value.library.pendingChanges.isEmpty()}
            assertFalse(repo.ui.value.library.cloud.flights.single().mine)
            lookup()
            ui.onNodeWithText("Following").assertExists()
            ui.onNodeWithTag("result-$id").performClick()
            ui.onNodeWithContentDescription("Close flight").assertExists()
            assertEquals(1,changes.get())
        } finally {
            wait.countDown()
            runBlocking{repo.close()}
            server.shutdown()
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
        }
    }

    /** Only a disposable AVD can enter this test. Explicitly restore both radios in finally. */
    @Test fun airplaneModeKeepsGatesAndPendingMovesAcrossReopen() {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.VERSION.SDK_INT>=31 &&
            android.os.Build.HARDWARE=="ranchu")
        fun shell(cmd:String):String {
            val file=InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
            return android.os.ParcelFileDescriptor.AutoCloseInputStream(file).bufferedReader().use{it.readText().trim()}
        }
        Assume.assumeTrue(shell("getprop ro.kernel.qemu")=="1" && shell("cmd connectivity airplane-mode")=="disabled")
        val wifi=shell("settings get global wifi_on")
        val cellular=shell("settings get global mobile_data")
        Assume.assumeTrue(wifi=="1" && cellular=="1")
        val db="plane-"+UUID.randomUUID()+".db"
        val server=MockWebServer()
        val changes=java.util.concurrent.atomic.AtomicInteger()
        val following=java.util.concurrent.atomic.AtomicBoolean(false)
        val gate=java.util.concurrent.atomic.AtomicReference("C11")
        server.dispatcher=object:Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse {
                if(request.path!="/v1/sync/full")return MockResponse().setResponseCode(404)
                if(request.bodySize>0L) {
                    val item=SyncRequestProto.parseFrom(request.body.readByteArray()).changesList.single()
                    if(!item.hasFlightUnsetMineAction() || item.flightUnsetMineAction.flightId!=id)
                        return MockResponse().setResponseCode(400)
                    changes.incrementAndGet()
                    following.set(true)
                }
                val snap=snapshot(true,!following.get()).toBuilder()
                val i=snap.dataList.indexOfFirst{it.hasRemoteUserFlight()}
                val member=snap.getData(i).remoteUserFlight.toBuilder()
                member.setFlight(flight.toBuilder().setDeparture(flight.departure.toBuilder().setGate(gate.get())))
                snap.setData(i,SyncResponseData.newBuilder().setRemoteUserFlight(member))
                return MockResponse().setBody(Buffer().write(snap.build().toByteArray()))
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"),0)
        val root=server.url("/").newBuilder().host("127.0.0.1").build()
        fun open()=Repository(app,Cache(app,db),{index->FlightService(index,root,"ws://127.0.0.1:${server.port}/ws")},null)
        val session=androidx.compose.runtime.mutableStateOf<Repository?>(null)
        var repo=open()
        var restore=false
        fun reconnect() {
            shell("cmd connectivity airplane-mode disable")
            shell("svc wifi enable")
            shell("svc data enable")
        }
        try {
            repo.start()
            runBlocking{repo.waitReady();repo.connect(fake,owner)}
            session.value=repo
            ui.setContent {
                val current=session.value
                if(current!=null)androidx.compose.runtime.key(current){
                    AirApp(current,current.ui.collectAsState().value,null){}
                }
            }
            ui.onNodeWithText("ZX 413").performClick()
            ui.onNodeWithText("C11").assertIsDisplayed()
            restore=true
            shell("cmd connectivity airplane-mode enable")
            shell("svc wifi disable")
            shell("svc data disable")
            assertEquals("enabled",shell("cmd connectivity airplane-mode"))
            ui.waitUntil(18000){!repo.ui.value.online}
            ui.onNodeWithText("Offline").assertIsDisplayed().performClick()
            ui.onNodeWithText("Offline Mode").assertIsDisplayed()
            ui.onNodeWithText("Done").performClick()
            ui.onNodeWithText("C11").assertIsDisplayed()
            val original=repo.ui.value.library.cloud.own(id)!!
            runBlocking{repo.enqueue(FlightEdit(owner,original,ChangeKind.FOLLOWING))}
            assertFalse(repo.ui.value.library.visible.single().mine)
            assertEquals(0,changes.get())
            ui.onNodeWithContentDescription("Close flight").performClick()
            ui.onNodeWithText("Friends").assertExists()
            ui.runOnIdle{session.value=null}
            ui.waitForIdle()
            runBlocking{repo.close()}
            repo=open()
            repo.start()
            runBlocking{repo.waitReady()}
            assertFalse(repo.ui.value.online)
            assertFalse(repo.ui.value.library.visible.single().mine)
            assertEquals("C11",repo.ui.value.library.visible.single().dep.gate)
            assertEquals(1,repo.ui.value.library.pendingChanges.size)
            assertEquals(0,changes.get())
            ui.runOnIdle{session.value=repo}
            ui.onNodeWithText("Friends").performClick()
            ui.onNodeWithText("ZX 413").performClick()
            ui.onNodeWithText("C11").assertIsDisplayed()
            ui.onNodeWithText("Offline").assertIsDisplayed()
            gate.set("C16")
            reconnect()
            ui.waitUntil(25000){repo.ui.value.online && repo.ui.value.library.pendingChanges.isEmpty()}
            ui.onAllNodesWithText("Offline").assertCountEquals(0)
            ui.onNodeWithText("C16").assertIsDisplayed()
            assertEquals(1,changes.get())
            assertTrue(following.get())
            assertFalse(repo.ui.value.library.cloud.own(id)!!.mine)
            assertEquals("disabled",shell("cmd connectivity airplane-mode"))
            assertEquals(wifi,shell("settings get global wifi_on"))
            assertEquals(cellular,shell("settings get global mobile_data"))
            restore=false
        } finally {
            if(restore)reconnect()
            runBlocking{repo.close()}
            server.shutdown()
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
        }
    }

    @Test fun favoriteRoundTripWaitsForVerificationAndNeverResubmits() {
        Assume.assumeTrue(app.packageName.endsWith(".debug"))
        val db="star-"+UUID.randomUUID()+".db"
        val server=MockWebServer()
        val sent=CountDownLatch(1)
        val wait=CountDownLatch(1)
        val favorite=java.util.concurrent.atomic.AtomicInteger(-1)
        val changes=java.util.concurrent.atomic.AtomicInteger(0)
        val airport=RemoteAirport.newBuilder().setIata("JFK").setId("port").build()
        server.dispatcher=object:Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse {
                if(request.path!="/v1/sync/full")return MockResponse().setResponseCode(400)
                if(request.bodySize>0){
                    val m=SyncRequestProto.parseFrom(request.body.readByteArray()).changesList.single()
                    changes.incrementAndGet()
                    when {
                        m.hasCreateFavoriteAirportAction() && m.createFavoriteAirportAction.airportId=="port" -> {
                            sent.countDown()
                            wait.await(12,TimeUnit.SECONDS)
                            favorite.set(m.createFavoriteAirportAction.notifications)
                        }
                        m.hasUpdateFavoriteAirportAction() && m.updateFavoriteAirportAction.airportId=="port"->
                            favorite.set(m.updateFavoriteAirportAction.notifications)
                        m.hasDeleteFavoriteAirportAction() && m.deleteFavoriteAirportAction.airportId=="port"->favorite.set(-1)
                        else->return MockResponse().setResponseCode(400)
                    }
                    return MockResponse()
                }
                val s=snapshot(false).toBuilder().addData(SyncResponseData.newBuilder().setRemoteAirport(airport))
                if(favorite.get()>=0)s.addData(SyncResponseData.newBuilder().setRemoteFavoriteAirport(
                    RemoteFavoriteAirport.newBuilder().setId("record").setAirport(airport).setNotifications(favorite.get())))
                return MockResponse().setBody(Buffer().write(s.build().toByteArray()))
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"),0)
        val host=server.url("/").newBuilder().host("127.0.0.1").build()
        fun make()=Repository(app,Cache(app,db),{index->FlightService(index,host,"ws://127.0.0.1:${server.port}/ws")},null)
        val repo=make()
        try {
            repo.start()
            runBlocking{repo.waitReady();repo.connect(fake,owner);repo.toggleAirport("JFK")}
            assertTrue(sent.await(8,TimeUnit.SECONDS))
            assertTrue("JFK" in repo.ui.value.library.starred)
            assertFalse("JFK" in repo.ui.value.library.cloud.stars)
            val receipt=Cache(app,db).use{it.library(false)!!}
            assertTrue(receipt.airportEdits.single().attempted)
            wait.countDown()
            ui.waitUntil(8000){repo.ui.value.library.airportEdits.isEmpty() && !repo.ui.value.saving}
            assertEquals(1,repo.ui.value.library.cloud.stars["JFK"]?.notifications)
            Cache(app,db).use{it.saveLibrary(receipt,false)}
            val restarted=make()
            try {
                restarted.start()
                runBlocking{restarted.waitReady();restarted.processOutbox()}
                assertTrue(restarted.ui.value.library.airportEdits.isEmpty())
                assertEquals(1,changes.get())
                runBlocking{restarted.toggleAirport("JFK",true);restarted.processOutbox()}
                assertEquals(0,restarted.ui.value.library.cloud.stars["JFK"]?.notifications)
                runBlocking{restarted.toggleAirport("JFK");restarted.processOutbox()}
                assertTrue(restarted.ui.value.library.starred.isEmpty())
                assertTrue(restarted.ui.value.library.airportEdits.isEmpty())
                assertEquals(-1,favorite.get())
                assertEquals(3,changes.get())
            } finally {runBlocking{restarted.close()}}
        } finally {
            wait.countDown()
            runBlocking{repo.close()}
            server.shutdown()
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
        }
    }

    @Test fun remainsUsableWhileServerIsWaitingAndReceiptsOnlyReadAfterRestart() {
        Assume.assumeTrue(app.packageName.endsWith(".debug"))
        val db = "bg-" + UUID.randomUUID() + ".db"
        val server = MockWebServer()
        val submitted = CountDownLatch(1)
        val response = CountDownLatch(1)
        val received = java.util.concurrent.atomic.AtomicInteger()
        val registered = java.util.concurrent.atomic.AtomicBoolean(false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/v1/flight/$id/subscribe?is_passenger=true" -> {
                    received.incrementAndGet()
                    submitted.countDown()
                    response.await(20,TimeUnit.SECONDS)
                    registered.set(true)
                    MockResponse()
                }
                request.path=="/v1/sync/full" && request.bodySize==0L ->
                    MockResponse().setBody(Buffer().write(snapshot(registered.get()).toByteArray()))
                else -> MockResponse().setResponseCode(400)
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"),0)
        val host = server.url("/").newBuilder().host("127.0.0.1").build()
        fun make() = Repository(app,Cache(app,db),{ index ->
            FlightService(index,host,"ws://127.0.0.1:${server.port}/ws")
        },null)
        val repo = make()
        try {
            repo.start()
            runBlocking { repo.waitReady(); repo.connect(fake,owner) }
            ui.setContent { AirApp(repo,repo.ui.collectAsState().value,null) {} }
            val original = FlightMapping(repo.index).flight(flight)!!
            val edit = FlightEdit(owner,original,ChangeKind.ADD)
            val before = System.nanoTime()
            runBlocking { kotlinx.coroutines.withTimeout(2500) { repo.enqueue(edit) } }
            val localMs = (System.nanoTime()-before)/1_000_000
            assertTrue(submitted.await(6,TimeUnit.SECONDS))
            ui.waitUntil(5000) { ui.onAllNodesWithText("ZX 413",substring=true).fetchSemanticsNodes().isNotEmpty() }
            assertFalse(registered.get())
            assertEquals(1,received.get())
            assertTrue(repo.ui.value.library.cloud.flights.isEmpty())
            assertEquals(id,repo.ui.value.library.visible.single().id)
            ui.onAllNodesWithText("Saving",substring=true).assertCountEquals(0)
            ui.onAllNodesWithText("ZX 413",substring=true).onFirst().performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("Close flight").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("Close flight").performClick()
            assertFalse(registered.get())
            val persisted = Cache(app,db).use { it.library(false)!! }
            assertTrue(persisted.pendingChanges.single().attempted)
            assertEquals(id,persisted.visible.single().id)
            assertTrue(persisted.cloud.flights.isEmpty())
            response.countDown()
            ui.waitUntil(9000) { repo.ui.value.library.pendingChanges.isEmpty() }
            assertEquals(id,repo.ui.value.library.cloud.flights.single().id)
            assertEquals(1,received.get())
            Cache(app,db).use { it.saveLibrary(persisted,false) }
            val recovered = make()
            try {
                recovered.start()
                runBlocking {
                    recovered.waitReady()
                    assertTrue(recovered.processOutbox())
                }
                assertEquals(1,received.get())
                assertTrue(recovered.ui.value.library.pendingChanges.isEmpty())
                assertEquals(id,recovered.ui.value.library.cloud.flights.single().id)
                println("Local journal committed in $localMs ms while the web response was blocked")
            } finally { runBlocking { recovered.close() } }
        } finally {
            response.countDown()
            runBlocking { repo.close() }
            server.shutdown()
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("airframe-private-v1-$db")
        }
    }
}
