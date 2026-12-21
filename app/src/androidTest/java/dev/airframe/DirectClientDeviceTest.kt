package dev.airframe

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.compose.runtime.collectAsState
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
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.ByteString
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DirectClientDeviceTest {
    @get:Rule val ui = createComposeRule()
    private val owner = "integration-customer"
    private val session = "test-only-synthetic-account"
    private val now = System.currentTimeMillis() / 1000

    private fun stamp(seconds: Long) = Timestamp.newBuilder().setSeconds(now + seconds).build()

    private fun airport(code: String) =
        RemoteAirport.newBuilder().setIata(code).setId("port-" + code)

    private fun snapshot(gate:String,other:Boolean=false):MockResponse {
        val flight =
            RemoteFlight.newBuilder()
                .setId("future")
                .setFlightNumber("201")
                .setAirline(
                    RemoteAirline.newBuilder()
                        .setName("Test airline")
                        .setIata("ZZ")
                        .setId("synthetic")
                )
                .setDeparture(
                    RemoteFlightDeparture.newBuilder()
                        .setAirport(airport("JFK"))
                        .setGate(gate)
                        .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(stamp(3600)))
                )
                .setArrival(
                    RemoteFlightArrival.newBuilder()
                        .setScheduledAirport(airport("LHR"))
                        .setSchedule(
                            RemoteFlightSchedule.newBuilder().setGateOriginal(stamp(30000))
                        )
                )
        val account =
            SyncResponseProto.newBuilder()
                .addData(
                    SyncResponseData.newBuilder()
                        .setRemoteUser(RemoteUser.newBuilder().setId(owner))
                )
                .addData(
                    SyncResponseData.newBuilder()
                        .setRemoteUserFlight(
                            RemoteUserFlight.newBuilder()
                                .setUserId(owner)
                                .setIsMine(true)
                                .setId("membership")
                                .setFlight(flight)
                        )
                )
                .apply {
                    if(other) {
                        val second=flight.clone().setId("other").setFlightNumber("300")
                            .setDeparture(flight.departure.toBuilder().setGate("STAYS")
                                .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(stamp(3*86400))))
                            .setArrival(flight.arrival.toBuilder()
                                .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(stamp(3*86400+30_000))))
                        addData(SyncResponseData.newBuilder().setRemoteUserFlight(
                            RemoteUserFlight.newBuilder().setId("m2").setUserId(owner).setIsMine(true).setFlight(second)))
                        addData(SyncResponseData.newBuilder().setRemoteTicket(RemoteTicket.newBuilder()
                            .setUserId(owner).setSeatNumber("7A").setFlightId("future")))
                    }
                }
                .build()
        return MockResponse().setBody(Buffer().write(account.toByteArray()))
    }

    private fun withRepository(atlasFile:java.io.File?=null,tiles:SatelliteTiles?=null,
        filedRoutes:FiledRouteSource=AeroApi,block:(Repository,MockWebServer,Cache)->Unit){
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        Assume.assumeTrue(app.packageName.endsWith(".debug"))
        val db="integration-"+UUID.randomUUID()+".db"
        val server=MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"),0)
        val host=server.url("/").newBuilder().host("127.0.0.1").build()
        val cache=Cache(app,db)
        val repo=Repository(app,cache,{ index -> FlightService(index,host,"ws://127.0.0.1:${server.port}/ws") },null,
            atlasFactory={if(atlasFile!=null)AirportAtlas(it,atlasFile) else AirportAtlas(it)},satelliteTiles=tiles,filedRoutes=filedRoutes)
        try{
            repo.start()
            runBlocking{repo.waitReady()}
            assumeOnline(repo)
            block(repo,server,cache)
        }finally{
            runBlocking{repo.close()}
            server.shutdown()
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-"+db)
        }
    }
    private fun assumeOnline(repo:Repository)=assertTrue("Enable networking for the loopback test.",repo.ui.value.online)
    @Test fun failedAccountReadCanRefreshOneTripWithoutAffectingOthers()=withRepository { repo,server,cache ->
        fun down()=MockResponse().setResponseCode(503)
        server.enqueue(snapshot("A1",true))
        server.enqueue(down())
        server.enqueue(snapshot("B21"))
        server.enqueue(down())
        server.enqueue(snapshot("C8",true))
        runBlocking {
            repo.connect(session,"")
            val stamp=repo.ui.value.library.cloud.refreshedAt
            assertFalse(repo.refresh())
            val result=repo.ui.value
            val saved=cache.library(false)!!
            assertEquals(2,saved.visible.size)
            val flight=saved.cloud.own("future")!!
            assertEquals("7A",flight.ticket.seat)
            assertEquals("B21",flight.dep.gate)
            assertEquals("STAYS",saved.cloud.own("other")!!.dep.gate)
            assertEquals(stamp,saved.cloud.refreshedAt)
            assertTrue(flight.checkedAt>stamp)
            assertFalse(result.stale(flight,flight.checkedAt))
            assertTrue(result.stale(saved.cloud.own("other")!!,flight.checkedAt))
            assertTrue(result.issue.orEmpty().contains("ZZ 201"))
            assertTrue(result.timingNote(flight,flight.checkedAt).orEmpty().contains("Flight checked"))
            assertTrue(result.copy(online=false).timingNote(flight,flight.checkedAt).orEmpty().contains("Offline Mode"))
            assertFalse(repo.refresh())
            assertEquals(4,server.requestCount)
            assertTrue(repo.refresh())
            assertNull(repo.ui.value.issue)
            assertEquals("C8",repo.ui.value.library.cloud.own("future")!!.dep.gate)
        }
        assertEquals(listOf("/v1/sync/full","/v1/sync/full","/v1/sync/content/flight/future",
            "/v1/sync/full","/v1/sync/full"),List(5){server.takeRequest(2,TimeUnit.SECONDS)?.path})
    }
    private fun withAtlas(wrongSchema:Boolean=false,pause:java.util.concurrent.CountDownLatch?=null,
                          block:suspend (Repository,MockWebServer,AirportAtlas,java.io.File)->Unit) {
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val dir=java.io.File(app.cacheDir,"atlas-"+UUID.randomUUID()).apply{mkdirs()}
        val source=java.io.File(dir,"test.db")
        val incoming=java.io.File(dir,"incoming.db")
        try{
            withRepository(source){repo,server,_->
                if(pause!=null)server.dispatcher=object:QueueDispatcher(){
                    override fun dispatch(request:RecordedRequest):MockResponse {
                        if(request.path=="/atlas.bin")pause.await(18,TimeUnit.SECONDS)
                        return super.dispatch(request)
                    }
                }
                val gate=AtlasGate.newBuilder().setName("1")
                    .setCenter(RemoteLocation.newBuilder().setLatitude(40.65).setLongitude(-73.78))
                val data=AtlasAirport.newBuilder()
                    .addTerminals(AtlasTerminal.newBuilder().setName("Terminal 8").addGates(gate)).build()
                android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(incoming,null).use{db->
                    db.execSQL("CREATE TABLE airport(id TEXT PRIMARY KEY,blob BLOB)")
                    db.execSQL("INSERT INTO airport(id,blob) VALUES(?,?)",arrayOf("port-JFK",data.toByteArray()))
                }
                if(wrongSchema){
                    incoming.copyTo(source)
                    check(source.setLastModified(1000))
                    android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(incoming,null).use{
                        it.execSQL("ALTER TABLE airport RENAME TO future_table")
                    }
                }
                val catalog=GetStaticAssetsResponse.newBuilder().addAssets(
                    StaticAssetProto.newBuilder().setKind(3).setCreated(stamp(0))
                        .setDownloadUrl(server.url("/atlas.bin").newBuilder().host("127.0.0.1").build().toString())).build()
                server.enqueue(snapshot("1"))
                server.enqueue(MockResponse().setBody(Buffer().write(catalog.toByteArray())))
                server.enqueue(MockResponse().setBody(Buffer().write(incoming.readBytes()))
                    .setBodyDelay(if(wrongSchema || pause!=null)0L else 2700L,TimeUnit.MILLISECONDS))
                try{
                    runBlocking {repo.connect(session,"");block(repo,server,repo.atlas,source)}
                }finally{pause?.countDown()}
            }
        }finally{dir.deleteRecursively()}
    }

    @Test fun filedRoutePreviewIsExplicitTemporaryAndIndependentOfSync() {
        Assume.assumeTrue(Build.HARDWARE=="ranchu")
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val aero=MockWebServer()
        aero.start(InetAddress.getByName("127.0.0.1"),0)
        val base=aero.url("/aeroapi/").newBuilder().host("127.0.0.1").build()
        try {
            withRepository(filedRoutes=AeroRouteClient(base)){repo,server,_->
                server.enqueue(snapshot("A1"))
                server.enqueue(MockResponse().setResponseCode(404))
                val departure=(now+16*3600)*1000
                val schedule=java.time.Instant.ofEpochMilli(departure).toString()
                val flight=MotionTrips(repo,Equipment()).leg(1542,"BOSDAL",departure,"WN",1542)
                    .copy(user=owner,airline="Southwest",mine=false).let{
                        it.copy(dep=it.dep.copy(terminal="B",gate="B33"),arr=it.arr.copy(terminal="1",gate="18"))
                    }
                runBlocking{
                    repo.connect(session,"")
                    repo.settings{it.copy(mapStyle="Day",mapRoutes=true,onlineImagery=false,airfieldImagery=false)}
                    repo.modify{it.copy(cloud=it.cloud.copy(flights=listOf(flight),
                        carriers=listOf(Carrier("sw","WN","Southwest","SWA"))))}
                }
                fun shot(name:String) {
                    if(InstrumentationRegistry.getArguments().getString("render")!="yes")return
                    ui.waitForIdle()
                    android.os.SystemClock.sleep(450)
                    val bitmap=requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
                    val dir=java.io.File(app.cacheDir,"route-samples").apply{mkdirs()}
                    java.io.File(dir,"plan-$name.png").outputStream().use{
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,95,it)
                    }
                    bitmap.recycle()
                }
                fun click(label:String) {
                    val item=ui.onNodeWithText(label)
                    ui.waitUntil(5000){item.isDisplayed()}
                    item.performClick()
                }
                fun menu(label:String) {
                    ui.onNodeWithContentDescription("Flight menu").performClick()
                    click(label)
                }
                fun filed()=ui.onNodeWithText(PLAN_LABEL,substring=true)
                fun preview() {
                    menu("Load filed route")
                    ui.onNode(hasSetTextAction()).performTextInput("test-only-key")
                    click("Load route")
                    ui.waitUntil(5000){filed().isDisplayed()}
                }
                fun enqueuePlan(){
                    aero.enqueue(MockResponse().setBody("""{"num_pages":1,"links":null,"flights":[{
                        "ident_icao":"SWA1542","fa_flight_id":"SWA1542-test","scheduled_out":"$schedule",
                        "origin":{"code_iata":"BOS"},"destination":{"code_iata":"DAL"},
                        "cancelled":false,"position_only":false,"diverted":false,"blocked":false,
                        "actual_out":null,"actual_off":null}]}"""))
                    // Deliberately synthetic turns. No recorded plan or real passenger record.
                    val points=listOf(42.1 to -71.6,41.85 to -74.1,39.6 to -79.5,38.8 to -86.4,
                        34.4 to -93.0,33.0 to -95.5,33.2 to -96.5)
                    aero.enqueue(MockResponse().setBody(points.joinToString(",", """{"fixes":[""",""" ]}"""){
                        """{"type":"Waypoint","latitude":${it.first},"longitude":${it.second}}"""
                    }))
                }
                ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
                click("Friends")
                val row=hasText("WN 1542") and hasAnyAncestor(hasTestTag("trips-list"))
                ui.waitUntil(7000){ui.onAllNodes(row).fetchSemanticsNodes().isNotEmpty()}
                ui.onNode(row).performClick()
                click("Route")
                shot("default")
                menu("Load filed route")
                ui.onNodeWithText("Load route").assertIsNotEnabled()
                click("Cancel")
                assertEquals(0,aero.requestCount)
                aero.enqueue(MockResponse().setResponseCode(404))
                menu("Load filed route")
                ui.onNode(hasSetTextAction()).performTextInput("test-only-key")
                click("Load route")
                ui.waitUntil(5000){ui.onNodeWithText("no complete filed route",substring=true).isDisplayed()}
                click("Cancel")
                filed().assertDoesNotExist()
                assertEquals(1,aero.requestCount)
                enqueuePlan()
                preview()
                shot("globe")
                if(ui.recordDepartureGestures())return@withRepository
                ui.onNodeWithContentDescription("Open full screen map").performClick()
                ui.waitUntil(5000){ui.onNodeWithContentDescription("Close map").isDisplayed()}
                shot("expanded")
                ui.onRoot().performTouchInput{doubleClick(percentOffset(.46f,.43f))}
                ui.waitForIdle()
                filed().assertIsDisplayed()
                ui.onNodeWithContentDescription("Close map").performClick()
                ui.waitUntil(5000){ui.onNodeWithContentDescription("Flight menu").isDisplayed()}
                click("DAL")
                ui.waitForIdle()
                filed().assertDoesNotExist()
                ui.onNodeWithContentDescription("Open full screen map").performClick()
                val zoom=ui.onNodeWithContentDescription("Zoom out")
                ui.waitUntil(5000){zoom.isDisplayed()}
                repeat(13){zoom.performClick();ui.waitForIdle()}
                ui.onNodeWithTag("field-route").assertIsDisplayed()
                filed().assertIsDisplayed()
                shot("gate-zoom")
                ui.onNodeWithContentDescription("Recenter airport").performClick()
                ui.waitForIdle()
                filed().assertDoesNotExist()
                ui.onNodeWithContentDescription("Close airport map").performClick()
                click("Route")
                filed().assertIsDisplayed()
                runBlocking{repo.settings{it.copy(mapStyle="Flat")}}
                ui.waitForIdle()
                filed().assertIsDisplayed()
                shot("flat")
                assertEquals(3,aero.requestCount)
                assertEquals(flight,repo.ui.value.library.cloud.flights.single())
                menu("Remove route preview")
                filed().assertDoesNotExist()
                enqueuePlan()
                preview()
                runBlocking{repo.modify{lib->lib.copy(cloud=lib.cloud.copy(flights=listOf(
                    flight.copy(updates=listOf(Update(System.currentTimeMillis(),"plan","Flight plan filed"))))))}}
                ui.waitUntil(5000){ui.onAllNodesWithText(PLAN_LABEL,substring=true).fetchSemanticsNodes().isEmpty()}
                assertEquals(5,aero.requestCount)
                assertTrue(repo.ui.value.library.pendingChanges.isEmpty())
            }
        } finally {aero.shutdown()}
    }

    @Test fun departureOpensAtGateAndZoomsThroughOnlineTerrainToBothAirports() {
        Assume.assumeTrue(Build.HARDWARE=="ranchu" &&
            InstrumentationRegistry.getArguments().getString("satellite")=="yes")
        // A synthetic connected account enables the automatic airport
        // preview. Only the public satellite tiles use the network.
        withRepository(tiles=SatelliteTiles()){repo,server,_->
            server.enqueue(snapshot("1"))
            server.enqueue(MockResponse().setResponseCode(404))
            runBlocking {
                repo.connect(session,"")
                repo.settings{it.copy(mapStyle="Day",airfieldImagery=false,onlineImagery=true,
                    mapRoutes=true,dragUpToZoomIn=true)}
            }
            ui.setContent {AirApp(repo,repo.ui.collectAsState().value,null) {}}
            val row=hasText("ZZ 201") and hasAnyAncestor(hasTestTag("trips-list"))
            ui.waitUntil(6000){ui.onAllNodes(row).fetchSemanticsNodes().isNotEmpty()}
            ui.onNode(row).performClick()
            val gate=ui.onNodeWithContentDescription("gate 1",substring=true)
            ui.waitUntil(7500){gate.isDisplayed()}
            val close=ui.onNodeWithContentDescription("Close flight")
            if(InstrumentationRegistry.getArguments().getString("gateMotion")=="yes") {
                val y=close.fetchSemanticsNode().boundsInRoot.center.y
                ui.onRoot().performTouchInput{swipe(Offset(width*.32f,y),percentOffset(.32f,.88f),510)}
                ui.waitForIdle()
                if(ui.recordDepartureGestures())return@withRepository
            }
            val top=close.fetchSemanticsNode().boundsInRoot.top
            fun zoomOut() {
                ui.onRoot().performTouchInput {
                    val p=Offset(width*.5f,top*.5f)
                    click(p)
                    advanceEventTime(84)
                    down(p)
                    advanceEventTime(105)
                    for(i in 1..30)moveTo(p+Offset(0f,1220f)*i.toFloat()/30f,16)
                    up()
                }
                ui.mainClock.advanceTimeBy(410)
            }
            repeat(2){zoomOut()}
            val route=ui.onNodeWithTag("field-route")
            route.assert(hasContentDescription("Route from JFK to LHR")).assertIsDisplayed()
            val terrain=ui.onAllNodes(SemanticsMatcher.keyIsDefined(SatelliteZoom),useUnmergedTree=true)
            ui.waitUntil(30_000){terrain.fetchSemanticsNodes().any{it.config[SatelliteZoom]>=8}}
            repeat(4){zoomOut()}
            val pose=route.fetchSemanticsNode().config[FieldRoutePose]
            assertTrue(pose.r<pose.width*.75f)
            for(code in listOf("JFK","LHR")) {
                val point=checkNotNull(repo.index[code]?.pos).vector()
                assertTrue(Basis(pose.center).forward.dot(point)>0f)
            }
            ui.onNodeWithContentDescription("Recenter airport").performClick()
            ui.waitUntil(5000){gate.isDisplayed()}
            route.assertDoesNotExist()
            assertEquals(top,close.fetchSemanticsNode().boundsInRoot.top,2f)
        }
    }

    @Test fun terminalDownloadSurvivesPageChangesWithoutStealingTheCamera() {
        val pause=java.util.concurrent.CountDownLatch(1)
        withAtlas(pause=pause){repo,server,_,_->
            repo.settings{it.copy(airfieldImagery=false)}
            ui.setContent {AirApp(repo,repo.ui.collectAsState().value,null) {}}
            val row=hasText("ZZ 201") and hasAnyAncestor(hasTestTag("trips-list"))
            ui.waitUntil(6000){server.requestCount>=3 && ui.onAllNodes(row).fetchSemanticsNodes().isNotEmpty()}
            ui.onNode(row).performClick()
            ui.onNode(hasText("1") and hasContentDescription("Gate")).performScrollTo().performClick()
            val zoom=hasContentDescription("Zoom in")
            ui.waitUntil(5000){ui.onAllNodes(zoom).fetchSemanticsNodes().isNotEmpty()}
            ui.onNode(zoom).performClick()
            ui.onNode(hasStateDescription("Exploring airport")).assertIsDisplayed()
            ui.onNodeWithText("Gate 1 · Approximate location").assertIsDisplayed()
            ui.onNodeWithText("© OpenStreetMap",substring=true).assertIsDisplayed()
            pause.countDown()
            ui.waitUntil(6000){ui.onAllNodesWithText("Gate 1 · Departure").fetchSemanticsNodes().isNotEmpty()}
            ui.onNode(hasStateDescription("Exploring airport")).assertIsDisplayed()
            ui.onNodeWithText("© OpenStreetMap",substring=true).assertDoesNotExist()
            ui.onNodeWithContentDescription("Recenter airport").performClick()
            ui.onNode(hasStateDescription("Following gate")).assertIsDisplayed()
            assertEquals(3,server.requestCount)
            assertEquals(listOf("/v1/sync/full","/v1/static_assets","/atlas.bin"),
                List(3){server.takeRequest(1,TimeUnit.SECONDS)?.path})
        }
    }

    @Test fun builtInMapIsReadyWhileTerminalDataIsStillLoading()=withAtlas {repo,server,atlas,_->
        val field=repo.index["JFK"]!!
        kotlinx.coroutines.coroutineScope {
            val fetch=async(Dispatchers.IO){atlas.refresh(repo)}
            withTimeout(5000){while(server.requestCount<3)delay(10)}
            val t=android.os.SystemClock.elapsedRealtime()
            val bundled=withTimeout(1300){requireNotNull(atlas.load(field,"port-JFK"))}
            val ms=android.os.SystemClock.elapsedRealtime()-t
            assertFalse(fetch.isCompleted)
            assertNotNull(bundled.diagram)
            assertNotNull(bundled.communityEdition)
            val initial=requireNotNull(bundled.findGate("8","1"))
            android.util.Log.i("AtlasTest","JFK fallback ready in "+ms+" ms")
            assertTrue(fetch.await())
            val later=requireNotNull(atlas.load(field,"port-JFK"))
            assertEquals("1",later.findGate("8","1")?.gate?.label)
            assertNull(later.communityEdition)
            assertNotEquals(initial.gate.position,later.findGate("8","1")?.gate?.position)
            assertNotNull(later.diagram)
            assertEquals(3,server.requestCount)
        }
    }

    @Test fun clearingTheAccountCannotResurrectAStalledTerminalDownload()=withAtlas {repo,server,atlas,source->
        kotlinx.coroutines.coroutineScope {
            val fetch=async(Dispatchers.IO){atlas.refresh(repo)}
            withTimeout(5000){while(server.requestCount<3)delay(10)}
            withTimeout(1300){atlas.clear()}
            assertFalse(fetch.isCompleted)
            assertFalse(fetch.await())
            assertFalse(source.exists())
            val form=requireNotNull(atlas.load(requireNotNull(repo.index["JFK"]),"port-JFK"))
            assertNotNull(form.diagram)
            assertNotNull(form.communityEdition)
            assertNotNull(form.findGate("8","1"))
        }
    }

    @Test fun aNewSchemaCannotOverwriteGoodTerminalData()=withAtlas(true) {repo,_,atlas,source->
        val old=source.readBytes()
        assertFalse(atlas.refresh(repo,true))
        assertArrayEquals(old,source.readBytes())
        val field=requireNotNull(atlas.load(requireNotNull(repo.index["JFK"]),"port-JFK"))
        assertEquals("1",field.findGate("8","1")?.gate?.label)
        assertNotNull(field.diagram)
    }

    @Test fun switchingAwayFromStalledWifiChecksTheNewGateImmediately()=withRepository {repo,server,cache->
        fun socket()=MockResponse().withWebSocketUpgrade(object:WebSocketListener(){})
        val requests=java.util.concurrent.CopyOnWriteArrayList<String>()
        server.dispatcher=object:QueueDispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse{
                requests.add(request.path.orEmpty())
                return super.dispatch(request)
            }
        }
        server.enqueue(snapshot("B3"))
        server.enqueue(socket())
        server.enqueue(snapshot("CANCELLED_READ").setBodyDelay(4,TimeUnit.SECONDS))
        server.enqueue(snapshot("D42"))
        server.enqueue(socket())
        runBlocking{repo.connect(session,"")}
        repo.foreground(true)
        ui.waitUntil(5000){repo.ui.value.listening}
        repo.pathChanged(PathChange.HANDOFF)
        ui.waitUntil(4500){server.requestCount==3 && repo.ui.value.syncing}
        val whenChanged=android.os.SystemClock.elapsedRealtime()
        repo.pathChanged(PathChange.HANDOFF)
        try{
            ui.waitUntil(2500){repo.ui.value.listening && repo.ui.value.library.visible.single().dep.gate=="D42"}
        }catch(t:Throwable){
            throw AssertionError("Order "+requests+" gate="+repo.ui.value.library.visible.single().dep.gate+
                " socket="+repo.ui.value.listening+" busy="+repo.ui.value.syncing+" issue="+repo.ui.value.issue,t)
        }
        val elapsed=android.os.SystemClock.elapsedRealtime()-whenChanged
        android.util.Log.i("FlightRouteTest","Recovered after "+elapsed+" ms on replacement route")
        assertNull(repo.ui.value.issue)
        assertEquals("D42",cache.library(false)!!.visible.single().dep.gate)
        assertEquals(listOf("/v1/sync/full","/ws","/v1/sync/full","/v1/sync/full","/ws"),
            List(5){server.takeRequest(1,TimeUnit.SECONDS)?.path})
        repo.foreground(false)
    }
    @Test fun handoffReopensTheSocketAndReadsImmediatelyWhileHonoringBackoff()=withRepository { repo,server,cache ->
        fun socket()=MockResponse().withWebSocketUpgrade(object:WebSocketListener(){})
        server.enqueue(snapshot("B3"))
        server.enqueue(socket())
        server.enqueue(snapshot("C13"))
        server.enqueue(socket())
        server.enqueue(MockResponse().setResponseCode(429))
        runBlocking{repo.connect(session,"")}
        repo.foreground(true)
        ui.waitUntil(5000){repo.ui.value.listening}
        assertEquals("B3",repo.ui.value.library.visible.single().dep.gate)
        repo.pathChanged(PathChange.HANDOFF)
        assertTrue(repo.ui.value.online)
        ui.waitUntil(5000){repo.ui.value.listening && repo.ui.value.library.visible.single().dep.gate=="C13"}
        assertEquals("C13",cache.library(false)!!.visible.single().dep.gate)
        runBlocking{assertFalse(repo.refresh())}
        assertEquals(AccessProblem.Reason.LIMITED.text,repo.ui.value.issue)
        repo.pathChanged(PathChange.HANDOFF)
        ui.waitUntil(5000){!repo.ui.value.listening}
        runBlocking{assertFalse(repo.refresh())}
        assertEquals(5,server.requestCount)
        assertEquals(listOf("/v1/sync/full","/ws","/v1/sync/full","/ws","/v1/sync/full"),
            List(5){server.takeRequest(2,TimeUnit.SECONDS)?.path})
        repo.foreground(false)
    }

    @Test
    fun syncSocketGateAlertDuplicateExpiredSessionAndLocalData() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as Application
        Assume.assumeTrue(app.packageName.endsWith(".debug"))
        if (Build.VERSION.SDK_INT >= 33)
            instrumentation.uiAutomation.grantRuntimePermission(
                app.packageName,
                "android.permission.POST_NOTIFICATIONS",
            )
        val db = "integration-" + UUID.randomUUID() + ".db"
        val server = MockWebServer()
        // A missing airport atlas triggers a separate request. Keep it on its
        // own route and verify that an outage there cannot break live updates.
        val maps = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : QueueDispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path == "/v1/static_assets") {
                    maps.incrementAndGet()
                    MockResponse().setResponseCode(503)
                } else super.dispatch(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val host = server.url("/").newBuilder().host("127.0.0.1").build()
        val cache = Cache(app, db)
        val repo =
            Repository(
                app,
                cache,
                { index -> FlightService(index, host, "ws://127.0.0.1:${server.port}/ws") },
                null,
            )
        val notices = app.getSystemService(NotificationManager::class.java)
        fun alerts() = notices.activeNotifications.filter { it.tag == "changes" }
        try {
            repo.start()
            runBlocking { repo.waitReady() }
            assertTrue(
                "Enable the emulator network before this loopback test.",
                repo.ui.value.online,
            )
            server.enqueue(snapshot("B2"))
            server.enqueue(
                MockResponse()
                    .withWebSocketUpgrade(
                        object : WebSocketListener() {
                            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                                val msg =
                                    FlightyWebsocketsClientMessage.parseFrom(bytes.toByteArray())
                                if (msg.registerSession.tokensList != listOf(session)) return
                                val signal =
                                    FlightyWebsocketsServerMessage.newBuilder()
                                        .setRequestSync(
                                            FlightyWebsocketsServerMessageRequestSync
                                                .getDefaultInstance()
                                        )
                                        .build()
                                repeat(3) {
                                    webSocket.send(
                                        Buffer().write(signal.toByteArray()).readByteString()
                                    )
                                }
                            }

                            override fun onClosing(
                                webSocket: WebSocket,
                                code: Int,
                                reason: String,
                            ) {
                                webSocket.close(1000, null)
                            }
                        }
                    )
            )
            server.enqueue(snapshot("B8"))
            server.enqueue(snapshot("B8"))
            server.enqueue(MockResponse().setResponseCode(401))
            runBlocking {
                repo.connect(session, "")
                repo.settings { it.copy(alerts = true) }
            }
            assertTrue(repo.ui.value.connected)
            assertEquals("B2", cache.library(false)!!.visible.single().dep.gate)
            ui.setContent { AirApp(repo, repo.ui.collectAsState().value, null) {} }
            ui.onNodeWithText("ZZ 201").assertIsDisplayed()
            ui.onNodeWithText("B2").assertIsDisplayed()
            repo.foreground(true)
            ui.waitUntil(24000) { repo.ui.value.library.visible.single().dep.gate == "B8" }
            ui.onNodeWithText("B8").assertIsDisplayed()
            assertEquals("B8", cache.library(false)!!.visible.single().dep.gate)
            ui.waitUntil(5000) { alerts().size == 1 }
            val notice = alerts().single()
            assertEquals(
                "JFK gate update",
                notice.notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    .toString()
                    .substringAfter(" · "),
            )
            assertEquals(
                "Gate B8",
                notice.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
            )
            assertEquals(3, server.requestCount - maps.get())
            runBlocking {
                assertTrue(repo.refresh())
                assertEquals(notice.postTime, alerts().single().postTime)
                assertFalse(repo.refresh())
                assertEquals(AccessProblem.Reason.SESSION.text, repo.ui.value.issue)
                assertFalse(repo.refresh())
            }
            assertEquals(5, server.requestCount - maps.get())
            assertEquals("B8", cache.library(false)!!.visible.single().dep.gate)
            ui.onNodeWithText("B8").assertIsDisplayed()
            val requests=List(server.requestCount) { requireNotNull(server.takeRequest(2,TimeUnit.SECONDS)) }
            assertEquals(listOf("/v1/sync/full","/ws","/v1/sync/full","/v1/sync/full","/v1/sync/full"),
                requests.map {it.path}.filterNot {it=="/v1/static_assets"})
            assertTrue(maps.get() in 0..1)
            for(req in requests)assertEquals(0L,req.bodySize)
            repo.foreground(false)
            runBlocking {
                val port = repo.index
                val local =
                    manualFlight(
                        "AA 53",
                        port["JFK"]!!,
                        port["LAX"]!!,
                        now * 1000,
                        now * 1000 + 6 * HOUR,
                    )
                repo.modify { it.add(local) }
                repo.disconnect()
                assertEquals(listOf(local), cache.library(false)!!.visible)
                assertNull(cache.credential())
            }
            ui.waitUntil(5000) { alerts().isEmpty() }
        } finally {
            runBlocking { repo.close() }
            server.shutdown()
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore")
                .apply { load(null) }
                .deleteEntry("airframe-private-v1-" + db)
        }
    }
}
