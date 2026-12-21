package dev.airframe

import android.app.Application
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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AircraftDeviceTest {
    @get:Rule val ui=createComposeRule()
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val owner=UUID.randomUUID().toString()
    private val flightId=UUID.randomUUID().toString()
    private val time=System.currentTimeMillis()
    private fun at(offset:Long)=Timestamp.newBuilder().setSeconds((time+offset)/1000)

    private fun render(name:String) {
        if(InstrumentationRegistry.getArguments().getString("render")!="yes" ||
            android.os.Build.HARDWARE!="ranchu")return
        ui.waitForIdle()
        android.os.SystemClock.sleep(570L)
        val frame=requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val dir=java.io.File(app.cacheDir,"route-samples").apply{mkdirs()}
        java.io.File(dir,"$name.png").outputStream().use{frame.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
        frame.recycle()
    }

    @Test fun regionalAirportNameKeepsItsSideAndNeverCoversPlaneOrControls(){
        val bitmap=android.graphics.Bitmap.createBitmap(394,420,android.graphics.Bitmap.Config.ARGB_8888)
        try{
            val canvas=android.graphics.Canvas(bitmap)
            val painter=AirportBadgePainter()
            val airport=Airport("LAX","Los Angeles","Los Angeles International","US",Point(33.94,-118.41),"America/Los_Angeles")
            val plane=android.graphics.RectF(172f,185f,220f,233f)
            val header=android.graphics.RectF(0f,0f,394f,179f)
            val busy=mutableListOf(plane,header)
            fun draw(x:Float=196f)=painter.draw(canvas,airport,x,209f,1f,394f,420f,busy,
                false,true,regional=true,coveringPlane=true)
            assertTrue(draw())
            val first=busy[2]
            assertTrue(first.width()>80 && first.top>plane.bottom)
            assertEquals("The aircraft occupies the dot",0,bitmap.getPixel(196,209))
            busy.clear()
            busy.add(plane)
            assertTrue(draw(197f))
            assertEquals(first.top,busy[1].top,.01f)
            assertFalse("A partial marker at the edge",draw(1f))
            busy.add(android.graphics.RectF(0f,0f,394f,420f))
            assertFalse("No safe label slot",draw())
        }finally{bitmap.recycle()}
    }

    @Test fun touchdownDuringTheOpeningZoomRetainsGeographyAndChangesStatusImmediately() {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT>=33 &&
            app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        val stage=AtomicInteger()
        withRegionalFlight(app,landing=stage){repo,photo,_,_,leaked->
            ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
            ui.waitForIdle()
            val heading=hasStateDescription("Zooming to arrival airport")
            val live=if(photo)"Aircraft on overhead imagery" else "Aircraft on regional map"
            ui.mainClock.autoAdvance=false
            try {
                ui.onNodeWithText("AA 3").performClick()
                ui.mainClock.advanceTimeBy(695)
                ui.onNodeWithContentDescription(live).assertExists()
                ui.onNodeWithTag("regional-ready").assertDoesNotExist()
                ui.onNodeWithText("Landing now").assertExists()
                stage.set(1)
                assertTrue(runBlocking{repo.refresh(true)})
                ui.mainClock.advanceTimeBy(170)
                ui.onNodeWithText("Taxiing to gate").assertIsDisplayed()
                ui.onNodeWithContentDescription(live).assertDoesNotExist()
                ui.onNode(heading).assertExists()
                ui.mainClock.advanceTimeBy(1210)
                ui.onNode(heading).assertIsDisplayed()
            }finally{ui.mainClock.autoAdvance=true}
            ui.waitForIdle()
            val taxi=hasStateDescription("Following taxiing aircraft")
            ui.waitUntil(6800){ui.onAllNodes(taxi).fetchSemanticsNodes().isNotEmpty()}
            ui.onNode(taxi).assertIsDisplayed()
            ui.onNode(heading).assertDoesNotExist()
            assertEquals(0,leaked.get())
        }
    }

    @Test fun airborneObservationTransfersToConfirmedTaxiThenWaitsForTheGate(){
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        val stage=AtomicInteger()
        withRegionalFlight(app,landing=stage){repo,photo,_,_,leaked->
            ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
            ui.onNodeWithText("AA 3").performClick()
            val type=if(photo)"Aircraft on overhead imagery" else "Aircraft on regional map"
            ui.waitUntil(15000){ui.onAllNodesWithContentDescription(type).fetchSemanticsNodes().isNotEmpty()}
            ui.waitUntil(15000){ui.onNodeWithTag("regional-ready").isDisplayed()}
            ui.mainClock.advanceTimeByFrame()
            ui.waitForIdle()
            render("landing-air")
            fun update(next:Int,phase:Phase){
                stage.set(next)
                assertTrue(runBlocking{repo.refresh(true)})
                assertEquals(phase,repo.ui.value.library.visible.single().phase(System.currentTimeMillis()))
            }
            val closing=hasStateDescription("Zooming to arrival airport")
            ui.mainClock.autoAdvance=false
            try{
                update(1,Phase.TAXI_IN)
                ui.mainClock.advanceTimeBy(112)
                ui.onNode(closing).assertIsDisplayed()
                ui.mainClock.advanceTimeBy(456)
                ui.onNode(closing).assertIsDisplayed()
                render("landing-transfer")
            }finally{ui.mainClock.autoAdvance=true}
            ui.waitForIdle()
            ui.onNode(closing).assertDoesNotExist()
            val taxi=hasStateDescription("Following taxiing aircraft")
            ui.waitUntil(6800){ui.onAllNodes(taxi).fetchSemanticsNodes().isNotEmpty()}
            ui.onNode(taxi).assertIsDisplayed()
            ui.onNodeWithContentDescription(type).assertDoesNotExist()
            ui.onNodeWithText("T4C2").assertExists()
            render("landing-ground")
            update(2,Phase.TAXI_IN)
            ui.waitForIdle()
            ui.onNode(closing).assertDoesNotExist()
            ui.onNodeWithText("Last estimate",substring=true).assertExists()
            ui.onNodeWithText("overdue",substring=true).assertExists()
            render("landing-late")
            update(3,Phase.ARRIVED)
            ui.waitForIdle()
            ui.onNode(closing).assertDoesNotExist()
            ui.onNode(taxi).assertDoesNotExist()
            ui.onNodeWithText("Last estimate",substring=true).assertDoesNotExist()
            ui.onNodeWithText("overdue",substring=true).assertDoesNotExist()
            ui.onNodeWithContentDescription("Close flight").assertIsDisplayed()
            render("landing-in")
            assertEquals(0,leaked.get())
        }
    }

    @Test fun cityTextCanMoveAcrossItsDotButNeverCoversAnAircraftOrTheRoute() {
        val frame=android.graphics.Bitmap.createBitmap(420,620,android.graphics.Bitmap.Config.ARGB_8888)
        try {
            val map=android.graphics.Canvas(frame)
            val paint=AerialLabels()
            val names=listOf(AerialPlace(170f,130f,"Springfield",200_000),
                AerialPlace(260f,180f,"Blocked",170_000),AerialPlace(50f,20f,"Header",122_000),
                AerialPlace(248f,420f,"Princeton",31_000),AerialPlace(320f,355f,"Trenton",89_000),
                AerialPlace(255f,274f,"Over the route",8000),AerialPlace(567f,200f,"Outside",95000))
            fun frame(dx:Float):List<android.graphics.RectF>{
                val reserved=previewObstacles(420f,620f,1f,30f)
                reserved.add(android.graphics.RectF(180f,103f,317f,200f))
                reserved.reserveSegment(120f,274f,392f,274f,420f,620f,1f)
                val n=reserved.size
                paint.draw(map,names,dx,0f,1f,420f,620f,1f,1f,reserved)
                val result=reserved.drop(n)
                assertEquals(3,result.size)
                for(i in n until reserved.size) {
                    val label=reserved[i]
                    assertTrue(label.left>0f && label.right<=420f && label.top>0f && label.bottom<620f)
                    assertFalse(reserved.take(i).any{android.graphics.RectF.intersects(label,it)})
                }
                assertTrue(result.first().left<100f)
                return result
            }
            val before=frame(0f)
            val after=frame(1f)
            for((a,b) in before.zip(after)){
                assertEquals(1f,b.left-a.left,.01f)
                assertEquals(a.top,b.top,.01f)
            }
        } finally {frame.recycle()}
    }

    @Test fun inFlightTrafficIsSparseAndClearsThePassengerRoute() {
        val frame=android.graphics.Bitmap.createBitmap(400,620,android.graphics.Bitmap.Config.ARGB_8888)
        val empty=android.graphics.Bitmap.createBitmap(20,20,android.graphics.Bitmap.Config.ARGB_8888)
        try {
            val canvas=android.graphics.Canvas(frame)
            canvas.drawColor(android.graphics.Color.MAGENTA)
            val all=android.graphics.RectF(0f,0f,400f,620f)
            paintRegion(canvas,null,200f,300f,1f,1f,empty,all,android.graphics.Paint())
            assertNotEquals(android.graphics.Color.MAGENTA,frame.getPixel(303,140))
            val pos=Point(40.2,-74.65)
            val center=pos.mercator()
            val primary=PlaneFix(pos,time,425.0,31000,262.0)
            fun at(n:Int,x:Int,y:Int)=TrafficPoint("SMP"+n,"B738",primary.copy(
                point=WorldPoint(center.x+x-200,center.y+160-y).geographic()),false,
                journey=TrafficJourney("FLL","EWR","UA",likely=true))
            val points=buildList {
                add(at(1,220,45))
                add(at(2,374,125))
                add(at(3,170,160))
                add(at(4,290,105))
                add(at(5,115,210))
                for(i in 0 until 100)add(at(i+10,28+(i%7)*53,112+(i/7)*34))
            }
            val layer=TrafficLayer(TrafficArea.around(primary,time)!!,points,null,null,true,true,false,time,{},{})
            val painter=TrafficPainter()
            fun paint(h:Float) {
                val areas=previewObstacles(400f,h,1f,27f)
                areas.reserveSegment(-90000f,160f,9600f,160f,400f,h,1f)
                val initial=areas.size
                assertTrue(initial<=6)
                painter.draw(canvas,1f,400f,h,layer,center,200f,160f,1f,areas,compact=true)
                assertTrue(painter.drawnCount in 2..(if(h>500)4 else 3))
                assertTrue(painter.labelCount in 1..(if(h>500)3 else 2))
                for(i in initial until areas.size)for(j in 0 until i) {
                    assertFalse("collision ${areas[i]} ${areas[j]}",android.graphics.RectF.intersects(areas[i],areas[j]))
                }
                assertNull(painter.hit(220f,45f,1f,layer))
                assertNull(painter.hit(374f,125f,1f,layer))
                assertEquals(points[3],painter.hit(290f,105f,1f,layer))
                val label=areas[initial+1]
                assertTrue(label.width()>47f)
                assertEquals(points[3],painter.hit(label.centerX(),label.centerY(),1f,layer))
            }
            paint(330f)
            paint(620f)
            paint(330f)
        }finally{empty.recycle();frame.recycle()}
    }

    @Test fun trafficTapsFollowOnlyTheVisibleSymbolsAndTheirLabels() {
        val frame=android.graphics.Bitmap.createBitmap(400,400,android.graphics.Bitmap.Config.ARGB_8888)
        try {
            val c=android.graphics.Canvas(frame)
            val pen=TrafficPainter()
            val location=Point(44.0,-100.0)
            val fix=PlaneFix(location,time,425.0,31000,75.0)
            val one=TrafficPoint("SMP450","A319",fix,false,"N001")
            val two=TrafficPoint("SMP2142","B737",fix,false,"N002")
            val layer=TrafficLayer(TrafficArea.around(fix,time)!!,listOf(one,two),null,null,
                true,true,false,time,{},{})
            fun draw(data:TrafficLayer?,reserved:List<android.graphics.RectF> = emptyList()) {
                pen.draw(c,1f,400f,400f,data,location.mercator(),150f,210f,1f,reserved.toMutableList())
            }
            draw(layer,listOf(android.graphics.RectF(80f,120f,225f,300f)))
            assertNull(pen.hit(150f,210f,1f,layer))
            draw(layer)
            assertEquals(one,pen.hit(150f,210f,1f,layer))
            assertNull(pen.hit(150f,210f,1f,layer.copy(points=listOf(one.copy(tail="N999")))))
            val selected=layer.copy(selected=two)
            draw(selected)
            assertEquals(two,pen.hit(150f,210f,1f,selected))
            assertEquals(two,pen.hit(150f,241f,1f,selected))
            assertNull(pen.hit(150f,241f,1f,selected.copy(enabled=false)))
            draw(null)
            assertNull(pen.hit(150f,210f,1f,selected))
        } finally {frame.recycle()}
    }

    @Test fun airportTrafficEnrichesOnlyVisibleOptedInObservationsAndReusesTheBoardPair() {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        val jfk=RemoteAirport.newBuilder().setId("at-jfk").setIata("JFK")
        val line=RemoteAirline.newBuilder().setIata("AA").setIcao("AAL").setId("line").setName("American Airlines")
        fun flight(number:Int,from:String,to:String,start:Long,end:Long):RemoteFlight {
            fun port(code:String)=if(code=="JFK")jfk else RemoteAirport.newBuilder().setIata(code)
            return RemoteFlight.newBuilder().setId(if(number==3)flightId else "demo-$number")
                .setAirline(line).setFlightNumber(number.toString()).setCallsign("AAL$number")
                .setDeparture(RemoteFlightDeparture.newBuilder().setAirport(port(from)).setTerminal("8").setGate("1")
                    .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(at(start*MINUTE))))
                .setArrival(RemoteFlightArrival.newBuilder().setScheduledAirport(port(to))
                    .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(at(end*MINUTE)))).build()
        }
        val own=flight(3,"JFK","LAX",54,433)
        val data=SyncResponseProto.newBuilder()
            .addData(SyncResponseData.newBuilder().setRemoteUser(RemoteUser.newBuilder().setId(owner)))
            .addData(SyncResponseData.newBuilder().setRemoteAirline(line))
            .addData(SyncResponseData.newBuilder().setRemoteAirport(jfk))
            .addData(SyncResponseData.newBuilder().setRemoteUserFlight(
                RemoteUserFlight.newBuilder().setUserId(owner).setId(flightId).setIsMine(true).setFlight(own)))
            .build().toByteArray()
        val boards=AtomicInteger(0)
        val observed=AtomicInteger(0)
        val unexpected=AtomicInteger(0)
        fun board(vararg flights:RemoteFlight):MockResponse {
            boards.incrementAndGet()
            val bytes=RemoteAirportBoardResponseProto.newBuilder().setToday(
                RemoteAirportBoardResponseProtoDay.newBuilder().addAllFlights(flights.toList())).build().toByteArray()
            return MockResponse().setBody(Buffer().write(bytes))
        }
        val server=MockWebServer()
        server.dispatcher=object:Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse {
                val path=request.path.orEmpty()
                return when {
                    path=="/v1/sync/full" -> MockResponse().setBody(Buffer().write(data))
                    path=="/v1/airport-board/at-jfk/DEPARTURE" -> board(own,flight(74,"JFK","BOS",10,88))
                    path=="/v1/airport-board/at-jfk/ARRIVAL" -> board(flight(259,"CLT","JFK",-120,8))
                    path.startsWith("/v2/point/")->{
                        observed.incrementAndGet()
                        if(request.getHeader("Authorization")!=null || request.getHeader("Cookie")!=null ||
                            !path.endsWith("/9"))unexpected.incrementAndGet()
                        MockResponse().setBody("""{"now":${System.currentTimeMillis()},"ac":[
                          {"flight":"AAL3 ","type":"adsb_icao","t":"A321","lat":40.64762,"lon":-73.79548,"gs":0,"alt_baro":"ground","true_heading":213,"seen_pos":2},
                          {"flight":"AAL74","type":"adsb_icao","t":"B738","lat":40.64598,"lon":-73.79338,"gs":13,"alt_baro":"ground","track":29,"seen_pos":3},
                          {"flight":"AAL259","type":"adsb_icao","t":"A319","lat":40.64732,"lon":-73.79301,"gs":6,"alt_baro":"ground","track":143,"seen_pos":3},
                          {"flight":"AAL88","type":"adsb_icao","t":"A359","lat":40.64601,"lon":-73.79671,"gs":9,"alt_baro":"ground","track":40,"seen_pos":8}
                        ]}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"),0)
        val db="field-traffic-"+UUID.randomUUID()+".db"
        val root=server.url("/").newBuilder().host("127.0.0.1").build()
        val repo=Repository(app,Cache(app,db),{index->FlightService(index,root,"ws://127.0.0.1:${server.port}/ws")},null,PublicPositions(root))
        try {
            repo.start()
            runBlocking {repo.waitReady();repo.connect("synthetic-session",owner);repo.settings{it.copy(airfieldImagery=false,onlineImagery=false)}}
            val port=repo.index["JFK"]!!
            ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
            ui.onNodeWithText("AA 3").performClick()
            ui.onNode(hasText("1") and hasContentDescription("Gate")).performScrollTo().performClick()
            ui.waitUntil(6000){ui.onAllNodesWithText("Traffic").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("Traffic").performClick()
            assertEquals(0,boards.get())
            assertEquals(0,observed.get())
            ui.onNodeWithText("Show on this map").performClick()
            ui.waitUntil(12500){repo.trafficLabelCache(port,System.currentTimeMillis())!=null}
            ui.onNodeWithText("4 nearby").assertIsDisplayed()
            render("field-labels")
            ui.onNodeWithText("4 nearby").performClick()
            ui.onNodeWithText("CLT → JFK").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("JFK → BOS").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("JFK → LAX").performScrollTo().assertIsDisplayed()
            render("field-list")
            ui.onNodeWithText("CLT → JFK").performScrollTo().performClick()
            ui.onNodeWithText("AAL259 · CLT–JFK").assertIsDisplayed()
            render("field-selected")
            ui.onNodeWithContentDescription("Clear aircraft selection").performClick()
            runBlocking{assertNotNull(repo.trafficLabels(port))}
            assertEquals(2,boards.get())
            assertEquals(1,observed.get())
            assertEquals(0,unexpected.get())
            ui.onNodeWithText("4 nearby").performClick()
            ui.onNodeWithText("Hide on this map").performClick()
            ui.onNodeWithText("Traffic").assertIsDisplayed()
            assertFalse(repo.ui.value.settings.publicTraffic)
            runBlocking{repo.settings{it.copy(sample=true)}}
            assertNull(repo.trafficLabelCache(port,System.currentTimeMillis()))
            assertEquals(2,boards.get())
        }finally{
            runBlocking{repo.close()}
            server.shutdown()
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
        }
    }

    @Test fun countsAndCooldownSurviveReopenWithoutAnyFlightFields() {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        val key="map-limits-"+UUID.randomUUID()
        val storage=app.getSharedPreferences(key,android.content.Context.MODE_PRIVATE)
        val context=object:android.content.ContextWrapper(app){
            override fun getSharedPreferences(name:String?,mode:Int)=storage
        }
        try {
            val first=ObservationQuota(MapRequestCounts(context))
            assertTrue(first.reserve(time))
            first.pause(time+10*MINUTE)
            val reopened=ObservationQuota(MapRequestCounts(context))
            assertFalse(reopened.reserve(time+9*MINUTE))
            assertTrue(reopened.reserve(time+11*MINUTE))
            assertEquals(setOf("used","day","resume"),storage.all.keys)
            assertTrue(storage.all.values.all{it is Number})
            assertEquals(if(time/DAY==(time+11*MINUTE)/DAY)2 else 1,storage.getInt("used",-1))
        } finally {app.deleteSharedPreferences(key)}
    }

    /** The only networks here are loopback and, on explicit request, a fixed
     * public USGS square near Trenton. No passenger or account data is used. */
    @Test fun airborneMapFollowsTheFlightEvenWithNearbyAircraftAndPhotographyOff() {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        withRegionalFlight(app) {repo,_,areas,_,leaked->
            runBlocking{repo.settings{it.copy(publicTraffic=false,airfieldImagery=false)}}
            ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
            ui.onNodeWithText("AA 3").performClick()
            val regional=ui.onNodeWithContentDescription("Aircraft on regional map")
            regional.assertIsDisplayed()
            ui.onNodeWithContentDescription("Show route").performClick()
            regional.assertDoesNotExist()
            ui.onNodeWithContentDescription("Locate aircraft").performClick()
            regional.assertIsDisplayed()
            ui.onNodeWithText("19,940 FT",substring=true).assertIsDisplayed()
            render("regional-solo")
            assertEquals(0,areas.get())
            assertEquals(0,leaked.get())
        }
    }

    private fun openAirborneMap(repo:Repository):androidx.activity.OnBackPressedDispatcher {
        runBlocking{repo.settings{it.copy(publicTraffic=false,airfieldImagery=false,dragUpToZoomIn=true)}}
        lateinit var back:androidx.activity.OnBackPressedDispatcher
        ui.setContent {
            back=checkNotNull(androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            AirApp(repo,repo.ui.collectAsState().value,null){}
        }
        ui.onNodeWithText("AA 3").performClick()
        ui.waitUntil(15000){ui.onNodeWithTag("regional-ready").isDisplayed()}
        ui.onNodeWithContentDescription("Aircraft on regional map").assertIsDisplayed()
        return back
    }

    private fun zoomOutOfAircraftPreview(sheetY:Float) {
        // The second contact owns the drag even as it crosses the flight card.
        ui.onRoot().performTouchInput {
            val p=Offset(width*.43f,sheetY*.48f)
            click(p)
            advanceEventTime(84)
            down(p)
            advanceEventTime(105)
            for(i in 1..30)moveTo(p+Offset(0f,(height*.94f-p.y)*i/30f),16)
            up()
        }
        ui.mainClock.advanceTimeBy(420)
    }

    /** Only this opt-in run loads public satellite tiles. The flight, account
     * and aircraft observations all come from the loopback fixture. */
    @Test fun satelliteDetailAdvancesOverWalesAndKeepsTheAtlanticRoute() {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("satellite")=="yes")
        withRegionalFlight(app,wales=true) {repo,_,areas,_,leaked->
            runBlocking{repo.settings{it.copy(publicTraffic=false,airfieldImagery=false,onlineImagery=true,
                mapLabels=true,dragUpToZoomIn=true)}}
            ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
            ui.onNodeWithText("AA 100").performClick()
            ui.waitUntil(15_000){ui.onNodeWithTag("regional-ready").isDisplayed()}
            ui.onNodeWithText("32,982 FT",substring=true).assertIsDisplayed()
            val close=ui.onNodeWithContentDescription("Close flight")
            fun sheetY()=close.fetchSemanticsNode().boundsInRoot.center.y
            val top=sheetY()
            ui.onRoot().performTouchInput{swipe(Offset(width*.33f,top),percentOffset(.33f,.88f),566)}
            val low=sheetY()
            assertTrue(low>top)

            // Check the loaded image level, not just the requested camera scale.
            val ready=ui.onAllNodesWithTag("satellite-ready",useUnmergedTree=true)
            fun awaitLevel(above:Int=-1):Int {
                var level=-1
                ui.waitUntil(30_000){
                    val active=ready.fetchSemanticsNodes().singleOrNull()
                    level=active?.config?.get(SatelliteZoom) ?: -1
                    level>above
                }
                ui.onNodeWithTag("satellite-ready",useUnmergedTree=true).assertIsDisplayed()
                return level
            }
            val first=awaitLevel()
            render("satellite-wales")
            // Optional real-time window for external Android gestures and
            // screenrecord. A fixed timeout also closes a disconnected run.
            if(InstrumentationRegistry.getArguments().getString("satelliteMotion")=="yes"){
                InstrumentationRegistry.getInstrumentation().sendStatus(2,android.os.Bundle().apply {
                    putString("motion","WalesReady")
                })
                // The test clock otherwise stops during adb input. Advance it
                // with wall time so Compose can mount the globe and run Locate.
                val start=android.os.SystemClock.uptimeMillis()
                var tick=0L
                while(tick<21_000) {
                    val elapsed=android.os.SystemClock.uptimeMillis()-start
                    if(elapsed>=tick+16) {
                        val step=(elapsed-tick)/16*16
                        ui.mainClock.advanceTimeBy(step)
                        tick+=step
                    }
                    android.os.SystemClock.sleep(5)
                }
                assertEquals(0,leaked.get())
                return@withRegionalFlight
            }
            ui.onRoot().performTouchInput {
                val p=Offset(width*.5f,low*.47f)
                click(p)
                advanceEventTime(84)
                down(p)
                advanceEventTime(105)
                for(i in 1..30)moveTo(p+Offset(0f,(height*.075f-p.y)*i/30f),16)
                up()
            }
            assertTrue(awaitLevel(first)>first)
            assertEquals(low,sheetY(),2f)
            render("satellite-wales-detail")
            // Move out past the local image while still close enough for
            // the shader to require an online rather than planetary scale.
            ui.onRoot().performTouchInput {
                val pivot=Offset(width*.5f,low*.47f)
                down(0,pivot-Offset(width*.34f,0f))
                down(1,pivot+Offset(width*.34f,0f))
                for(i in 1..28) {
                    val r=Offset(width*(.34f-.30f*i/28f),0f)
                    updatePointerTo(0,pivot-r)
                    updatePointerTo(1,pivot+r)
                    move(16)
                }
                up(1)
                up(0)
            }
            ui.onNodeWithTag("aircraft-exploring").assertIsDisplayed()
            assertTrue(awaitLevel()<first)
            render("satellite-wales-region")
            repeat(3){zoomOutOfAircraftPreview(low)}
            ui.onNodeWithContentDescription("Route from JFK to LHR").assertIsDisplayed()
            ui.onNodeWithTag("aircraft-exploring").assertIsDisplayed()
            assertEquals(low,sheetY(),2f)
            render("satellite-wales-globe")

            // Return to the loaded region before disabling imagery. A missing
            // layer on the distant globe alone would not verify this setting.
            ui.onNodeWithContentDescription("Locate aircraft").performClick()
            awaitLevel()
            runBlocking{repo.settings{it.copy(onlineImagery=false)}}
            ui.waitUntil(5000){ready.fetchSemanticsNodes().isEmpty()}
            ready.assertCountEquals(0)
            ui.onNodeWithContentDescription("Aircraft on regional map").assertIsDisplayed()
            assertEquals(0,areas.get())
            assertEquals(0,leaked.get())
        }
    }

    @Test fun aircraftPreviewKeepsExplorationThroughReceptionLossAndRecovery() {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        // This exercises the real clock and polling interval. Run with -e reception yes.
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("reception")=="yes")
        withRegionalFlight(app,firstLag=72_000L) {repo,_,_,requests,leaked->
            openAirborneMap(repo)
            val route=ui.onNodeWithContentDescription("Route from JFK to LAX")
            val exploring=ui.onNodeWithTag("aircraft-exploring")
            val locate=ui.onNodeWithContentDescription("Locate aircraft")
            zoomOutOfAircraftPreview(ui.onNodeWithContentDescription("Close flight").fetchSemanticsNode().boundsInRoot.center.y)
            route.assertIsDisplayed()
            exploring.assertIsDisplayed()
            locate.assertIsDisplayed()
            ui.waitUntil(38_000){ui.onNodeWithText("Estimated position").isDisplayed()}
            route.assertIsDisplayed()
            exploring.assertIsDisplayed()
            locate.assertDoesNotExist()
            ui.waitUntil(60_000){locate.isDisplayed()}
            assertTrue(requests.get()>=2)
            route.assertIsDisplayed()
            exploring.assertIsDisplayed()
            locate.performClick()
            ui.onNodeWithContentDescription("Aircraft on regional map").assertIsDisplayed()
            exploring.assertDoesNotExist()
            assertEquals(0,leaked.get())
        }
    }

    @Test fun oneHandZoomOutKeepsTheLiveRouteWhenOpeningAndClosingTheLoweredPreview() {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        withRegionalFlight(app) {repo,_,_,_,leaked->
            val back=openAirborneMap(repo)
            val close=ui.onNodeWithContentDescription("Close flight")
            val expand=ui.onNodeWithContentDescription("Open full screen map")
            val full=ui.onNodeWithContentDescription("Close map")
            val route=ui.onNodeWithContentDescription("Route from JFK to LAX")
            fun sheetY()=close.fetchSemanticsNode().boundsInRoot.center.y
            val top=sheetY()
            ui.onRoot().performTouchInput{swipe(Offset(width*.33f,top),percentOffset(.33f,.88f),566)}
            val low=sheetY()
            assertTrue(low>top)
            zoomOutOfAircraftPreview(low)
            full.assertDoesNotExist()
            assertEquals(low,sheetY(),2f)
            route.assertIsDisplayed()
            render("aircraft-route-preview")
            expand.performClick()
            full.assertIsDisplayed()
            route.assertIsDisplayed()
            ui.runOnIdle{back.onBackPressed()}
            full.assertDoesNotExist()
            assertEquals(low,sheetY(),2f)
            route.assertIsDisplayed()
            ui.onNodeWithContentDescription("Locate aircraft").performClick()
            ui.onNodeWithContentDescription("Aircraft on regional map").assertIsDisplayed()
            assertEquals(low,sheetY(),2f)
            assertEquals(0,leaked.get())
        }
    }

    @Test fun expandedAircraftMapPinchesOutToAPannableRouteAndRelocates() {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        withRegionalFlight(app) {repo,_,_,_,leaked->
            openAirborneMap(repo)
            ui.onNodeWithContentDescription("Open full screen map").performClick()
            val full=ui.onNodeWithContentDescription("Close map")
            val regional=ui.onNodeWithContentDescription("Aircraft on regional map")
            val route=ui.onNodeWithContentDescription("Route from JFK to LAX")
            full.assertIsDisplayed()
            regional.assertIsDisplayed()
            // Cross the edge of the regional imagery and keep going to globe scale.
            repeat(3) {
                ui.onRoot().performTouchInput {
                    val pivot=percentOffset(.5f,.45f)
                    down(0,pivot-Offset(width*.32f,0f))
                    down(1,pivot+Offset(width*.32f,0f))
                    for(i in 1..26) {
                        val radius=Offset(width*(.32f-.27f*i/26f),0f)
                        updatePointerTo(0,pivot-radius)
                        updatePointerTo(1,pivot+radius)
                        move(16)
                    }
                    up(1)
                    up(0)
                }
                ui.waitForIdle()
            }
            regional.assertDoesNotExist()
            route.assertIsDisplayed()
            render("aircraft-route-world")
            val before=mapSample(.28f,.36f)
            ui.onRoot().performTouchInput{swipe(percentOffset(.31f,.45f),percentOffset(.68f,.45f),531)}
            ui.waitForIdle()
            route.assertIsDisplayed()
            assertTrue("Dragging should move the globe",patchDifference(before,mapSample(.28f,.36f))>3f)
            render("aircraft-route-pan")
            ui.onNodeWithContentDescription("Locate aircraft").performClick()
            regional.assertIsDisplayed()
            route.assertDoesNotExist()
            full.assertIsDisplayed()
            assertEquals(0,leaked.get())
        }
    }

    @Test fun regionalMapKeepsAFullListBehindTheSmallLabels() {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        withRegionalFlight(app) {repo,photo,areas,requests,leaked->
            ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
            ui.onNodeWithText("AA 3").performClick()
            ui.waitUntil(7500){areas.get()==1}
            ui.onNodeWithText("Arrives at gate 46m early").assertIsDisplayed()
            val type=if(photo)"Aircraft on overhead imagery" else "Aircraft on regional map"
            ui.waitUntil(if(photo)24000 else 5000){
                ui.onAllNodesWithContentDescription(type).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("19,940 FT",substring=true).assertIsDisplayed()
            render("regional-detail")
            val close=ui.onNodeWithContentDescription("Close flight")
            val top=close.fetchSemanticsNode().boundsInRoot.center.y
            ui.onRoot().performTouchInput{
                swipe(androidx.compose.ui.geometry.Offset(width*.33f,top),
                    androidx.compose.ui.geometry.Offset(width*.33f,height*.88f),566)
            }
            ui.waitForIdle()
            assertTrue(close.fetchSemanticsNode().boundsInRoot.center.y>top)
            val summary=ui.onNodeWithTag("detail-status").fetchSemanticsNode().boundsInRoot
            val actions=ui.onNodeWithTag("detail-actions").fetchSemanticsNode().boundsInRoot
            render("regional-pull")
            assertFalse("Flight status $summary under $actions",summary.overlaps(actions))
            ui.onNodeWithContentDescription("Open full screen map").performClick()
            ui.onNodeWithText("31 nearby").assertIsDisplayed()
            render("regional-expanded")
            ui.onNodeWithText("31 nearby").performClick()
            ui.onNodeWithTag("traffic-list").performScrollToNode(hasText("Likely · FLL → EWR"))
            render("regional-list")
            ui.onNodeWithText("Likely · FLL → EWR").performScrollTo().performClick()
            ui.onNodeWithText("UAL1309 · FLL–EWR").assertIsDisplayed()
            ui.onNodeWithText("Likely route",substring=true).assertIsDisplayed()
            render("regional-focus")
            ui.onNodeWithContentDescription("Clear aircraft selection").performClick()
            assertEquals(0,leaked.get())
            assertEquals(1,requests.get())
            assertEquals(1,areas.get())
            ui.onNodeWithContentDescription("Close map").performClick()
            ui.onNodeWithContentDescription("Show route").performClick()
            ui.onNodeWithText("LAX").performClick()
            ui.waitUntil(6000){ui.onAllNodesWithText("Gate 43 · Stand shown").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithContentDescription("Open full screen map").performClick()
            ui.onNodeWithText("Gate 43 · Aircraft stand shown").assertIsDisplayed()
            ui.onNodeWithContentDescription("aircraft stand 43, boarding gate location unavailable",substring=true)
                .assertIsDisplayed()
            ui.onNode(hasStateDescription("Following gate")).assertDoesNotExist()
            ui.onNodeWithText("Official LAX map").assertIsDisplayed().assertHasClickAction()
            render("regional-terminal")
        }
    }

    @Test fun trafficSheetTakesBackAndDragBeforeTheExpandedMapOrLoweredFlight() {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        withRegionalFlight(app) {repo,_,areas,requests,leaked->
            lateinit var back:androidx.activity.OnBackPressedDispatcher
            ui.setContent {
                back=checkNotNull(androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                AirApp(repo,repo.ui.collectAsState().value,null){}
            }
            ui.onNodeWithText("AA 3").performClick()
            val map=ui.onNodeWithContentDescription("Open full screen map")
            val close=ui.onNodeWithContentDescription("Close flight")
            val full=ui.onNodeWithContentDescription("Close map")
            val nearby=ui.onNodeWithText("31 nearby")
            val list=ui.onNodeWithTag("traffic-list")
            val sheet=ui.onNodeWithTag("traffic-sheet")
            fun backOnce(){
                ui.runOnIdle{back.onBackPressed()}
                ui.waitForIdle()
            }
            ui.waitUntil(8000){areas.get()==1}
            val up=close.fetchSemanticsNode().boundsInRoot.center.y
            ui.onRoot().performTouchInput {
                down(androidx.compose.ui.geometry.Offset(width*.32f,up))
                for(i in 1..22)moveTo(androidx.compose.ui.geometry.Offset(width*.32f,up+(height*.95f-up)*i/22f),22)
            }
            // Check at full tension as well as at rest. A steady screenshot
            // after release used to miss text passing under the action bar.
            val topStatus=ui.onNodeWithTag("detail-status").fetchSemanticsNode().boundsInRoot
            val bar=ui.onNodeWithTag("detail-actions").fetchSemanticsNode().boundsInRoot
            assertFalse("Pulled status $topStatus under $bar",topStatus.overlaps(bar))
            ui.onRoot().performTouchInput{up()}
            val down=close.fetchSemanticsNode().boundsInRoot.center.y
            assertTrue(down>up)
            map.performClick()
            nearby.performClick()
            list.assertIsDisplayed()
            full.assertDoesNotExist()
            // A small pull should spring back into the list.
            val original=sheet.fetchSemanticsNode().boundsInRoot.top
            sheet.performTouchInput{swipe(percentOffset(.4f,.014f),percentOffset(.4f,.075f),420)}
            assertEquals(original,sheet.fetchSemanticsNode().boundsInRoot.top,2f)
            backOnce()
            sheet.assertDoesNotExist()
            full.assertIsDisplayed()
            nearby.performClick()
            list.performTouchInput{swipe(percentOffset(.5f,.12f),percentOffset(.5f,.78f),476)}
            sheet.assertDoesNotExist()
            full.assertIsDisplayed()
            nearby.performClick()
            sheet.performTouchInput{swipe(percentOffset(.4f,.014f),percentOffset(.4f,.54f),489)}
            sheet.assertDoesNotExist()
            full.assertIsDisplayed()
            nearby.performClick()
            ui.onNodeWithText("Hide on this map").performClick()
            ui.onNodeWithContentDescription("Show flight route").performClick()
            ui.onNodeWithContentDescription("Locate aircraft").performClick()
            nearby.assertDoesNotExist()
            ui.onNodeWithText("Traffic").performClick()
            ui.onNodeWithText("Show on this map").performClick()
            nearby.assertIsDisplayed()
            backOnce()
            full.assertDoesNotExist()
            assertEquals(down,close.fetchSemanticsNode().boundsInRoot.center.y,2f)
            backOnce()
            assertEquals(up,close.fetchSemanticsNode().boundsInRoot.center.y,2f)
            assertEquals(0,leaked.get())
            assertEquals(1,requests.get())
            assertEquals(1,areas.get())
        }
    }

    @Test fun taxiPreviewReacquiresAfterAPanAndDropsLiveGuidanceOffline() {
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        withRegionalFlight(app,ground=true) {repo,_,areas,requests,leaked->
            val online=androidx.compose.runtime.mutableStateOf(true)
            ui.setContent{AirApp(repo,repo.ui.collectAsState().value.copy(online=online.value),null){}}
            ui.onNodeWithText("AA 3").performClick()
            val follow=hasContentDescription("Follow taxiing aircraft")
            val tracked=hasStateDescription("Following taxiing aircraft")
            ui.waitUntil(7000){ui.onAllNodes(follow).fetchSemanticsNodes().isNotEmpty()}
            ui.onNode(tracked).assertIsDisplayed()
            ui.onNodeWithText("14 MPH",substring=true).assertIsDisplayed()
            render("taxi-follow")
            ui.onNode(tracked).performTouchInput{swipeLeft()}
            ui.onNode(hasStateDescription("Exploring airport")).assertIsDisplayed()
            ui.onNode(follow).performClick()
            ui.onNode(tracked).assertIsDisplayed()
            ui.onNodeWithContentDescription("Open full screen map").performClick()
            ui.onNodeWithContentDescription("Find taxiing aircraft").performClick()
            ui.onNodeWithText("AAL3 · A321").assertIsDisplayed()
            ui.onNodeWithText("Taxiing",substring=true).assertIsDisplayed()
            render("taxi-locate")
            ui.onNodeWithContentDescription("Clear aircraft selection").performClick()
            ui.onNodeWithContentDescription("Close airport map").performClick()
            ui.onNode(follow).assertIsDisplayed()
            ui.runOnIdle{online.value=false}
            ui.onNode(follow).assertDoesNotExist()
            ui.onNode(tracked).assertDoesNotExist()
            ui.onNodeWithText("14 MPH",substring=true).assertDoesNotExist()
            render("taxi-lost")
            ui.runOnIdle{online.value=true}
            ui.waitUntil(4500){ui.onAllNodes(follow).fetchSemanticsNodes().isNotEmpty()}
            assertEquals(1,areas.get())
            assertEquals(0,requests.get())
            assertEquals(0,leaked.get())
        }
    }

    @Test fun mapUsesOnlyConsentedFreshDataAndExplainsEstimates() {
        Assume.assumeTrue(app.packageName.endsWith(".debug"))
        val line=RemoteAirline.newBuilder().setIata("ZX").setIcao("SMP").setId("line").setName("Sample Air")
        val f=RemoteFlight.newBuilder().setId(flightId).setAirline(line).setFlightNumber("2142")
            .setCallsign("SMP2142").setDeparture(RemoteFlightDeparture.newBuilder()
                .setAirport(RemoteAirport.newBuilder().setIata("SEA"))
                .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(at(-143*MINUTE))
                    .setGateActual(at(-140*MINUTE)).setRunwayActual(at(-130*MINUTE))))
            .setArrival(RemoteFlightArrival.newBuilder().setScheduledAirport(RemoteAirport.newBuilder().setIata("MIA"))
                .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(at(205*MINUTE))
                    .setGateEstimated(at(174*MINUTE)).setRunwayEstimated(at(166*MINUTE)))).build()
        val s=SyncResponseProto.newBuilder().addData(SyncResponseData.newBuilder()
            .setRemoteUser(RemoteUser.newBuilder().setId(owner))).addData(SyncResponseData.newBuilder()
                .setRemoteAirline(line)).addData(SyncResponseData.newBuilder().setRemoteUserFlight(
                    RemoteUserFlight.newBuilder().setUserId(owner).setId(flightId).setIsMine(true).setFlight(f)))
            .build().toByteArray()
        val requests=AtomicInteger(0)
        val trafficRequests=AtomicInteger(0)
        val db="track-"+UUID.randomUUID()+".db"
        val server=MockWebServer()
        server.dispatcher=object:Dispatcher(){
            override fun dispatch(req:RecordedRequest)=when(req.path) {
                "/v1/sync/full" -> MockResponse().setBody(Buffer().write(s))
                "/v2/callsign/SMP2142" -> {
                    requests.incrementAndGet()
                    if(req.getHeader("Authorization")!=null || req.getHeader("Cookie")!=null)MockResponse().setResponseCode(403)
                    else MockResponse().setBody("""{"now":${System.currentTimeMillis()},"ac":[{"flight":"SMP2142 ",
                      "type":"adsb_icao","lat":43.32,"lon":-100.5,"gs":541.1,"alt_baro":30950,
                      "track":121.16,"seen_pos":0.374}]}""")
                }
                "/v2/point/43.25/-100.50/60" -> {
                    trafficRequests.incrementAndGet()
                    if(req.getHeader("Authorization")!=null || req.getHeader("Cookie")!=null)MockResponse().setResponseCode(403)
                    else MockResponse().setBody("""{"now":${System.currentTimeMillis()},"ac":[
                      {"flight":"SMP2142 ","type":"adsb_icao","lat":43.32,"lon":-100.5,"gs":541.1,"alt_baro":30950,"track":121.16,"seen_pos":0.374},
                      {"flight":"SMP422","type":"adsb_icao","t":"A21N","lat":43.618,"lon":-100.41,"gs":416,"alt_baro":35000,"track":235,"seen_pos":0.42},
                      {"flight":"SMP631","type":"adsb_icao","t":"B38M","lat":42.96,"lon":-100.81,"gs":433,"alt_baro":34400,"track":21.5,"seen_pos":5},
                      {"flight":"SMP200","type":"adsb_icao","t":"A359","lat":43.19,"lon":-100.11,"gs":433,"alt_baro":39000,"track":93,"seen_pos":7},
                      {"flight":"UNQ403","type":"adsb_icao","lat":43.15,"lon":-100.41,"gs":310,"alt_baro":18000,"track":126,"seen_pos":4}
                      ]}""")
                }
                else->MockResponse().setResponseCode(404)
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"),0)
        val root=server.url("/").newBuilder().host("127.0.0.1").build()
        val storage=Cache(app,db)
        fun newRepository(cache:Cache)=Repository(app,cache,{index->FlightService(index,root,"ws://127.0.0.1:${server.port}/ws")},null,PublicPositions(root))
        val repo=newRepository(storage)
        try {
            repo.start()
            runBlocking{
                repo.waitReady()
                repo.connect("synthetic-session",owner)
                repo.settings{it.copy(airfieldImagery=false,onlineImagery=false)}
            }
            ui.setContent {AirApp(repo,repo.ui.collectAsState().value,null) {}}
            ui.onNodeWithText("Estimated · Live map").assertIsDisplayed()
            ui.onNodeWithText("ZX 2142").performClick()
            ui.onNodeWithText("Arrives at gate 31m early").assertIsDisplayed()
            assertEquals(0,requests.get())
            ui.onNodeWithText("Estimated · Live map").performClick()
            ui.onNodeWithText("Use for this flight").performClick()
            ui.waitUntil(7500){ui.onAllNodesWithText("30,950 FT",substring=true).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("623 MPH",substring=true).assertIsDisplayed()
            ui.onNodeWithContentDescription("Open full screen map").performClick()
            ui.onNodeWithText("30,950 FT",substring=true).assertIsDisplayed()
            ui.onNodeWithContentDescription("Aircraft on regional map").assertIsDisplayed()
            ui.onNodeWithContentDescription("Show flight route").performClick()
            ui.onNodeWithContentDescription("Locate aircraft").performClick()
            ui.onNodeWithContentDescription("Aircraft on regional map").assertIsDisplayed()
            ui.onNodeWithText("Traffic").performClick()
            ui.onNodeWithText("Nearby aircraft").assertIsDisplayed()
            assertEquals(0,trafficRequests.get())
            ui.onNodeWithText("Show on this map").performClick()
            ui.waitUntil(7000){ui.onAllNodesWithText("3 nearby").fetchSemanticsNodes().isNotEmpty()}
            render("nearby")
            ui.onNodeWithText("3 nearby").performClick()
            ui.onNodeWithText("SMP422",substring=true).assertIsDisplayed().performClick()
            ui.onNodeWithText("35,000 ft",substring=true).assertIsDisplayed()
            render("nearby-selected")
            ui.onNodeWithContentDescription("Clear aircraft selection").performClick()
            ui.onNodeWithText("3 nearby").performClick()
            ui.onNodeWithText("Hide on this map").performClick()
            ui.onNodeWithText("Traffic").assertIsDisplayed()
            assertFalse(repo.ui.value.settings.publicTraffic)
            assertEquals(1,trafficRequests.get())
            ui.onNodeWithContentDescription("Show flight route").performClick()
            ui.onNodeWithContentDescription("Close map").performClick()
            ui.onNodeWithContentDescription("Close flight").performClick()
            ui.onNodeWithText("30,950 FT",substring=true).assertIsDisplayed()
            assertEquals(1,requests.get())
            assertFalse(repo.ui.value.settings.publicPositions)
            ui.onNodeWithText("adsb.lol ·",substring=true).performClick()
            ui.onNodeWithText("Use estimates").performClick()
            ui.onNodeWithText("Estimated · Live map").assertExists()
            ui.onAllNodesWithText("30,950 FT",substring=true).assertCountEquals(0)
            assertTrue(storage.trails().rows.isEmpty())
            runBlocking {repo.settings{it.copy(publicPositions=true)}}
            ui.waitUntil(7000){ui.onAllNodesWithText("30,950 FT",substring=true).fetchSemanticsNodes().isNotEmpty()}
            val saved=storage.trails().rows.single()
            assertEquals(flightId,saved.identity.flightId)
            assertEquals(1,saved.samples.size)
            assertEquals(2,requests.get())
            // A new repository gets only the encrypted SQLite database. It may not
            // contact the public feed when opening an existing map offline.
            val second=newRepository(Cache(app,db))
            runBlocking {
                try {
                    second.start()
                    second.waitReady()
                    val library=second.ui.value.library
                    val track=CommercialTrack.forFlight(library.visible.single(),library.cloud.carriers,time)!!
                    assertEquals(saved.samples,second.positionsFor(track,true,time).samples)
                    assertTrue(second.positionsFor(track,false,time).samples.isEmpty())
                    assertNull(second.positionsFor(track,true,time+2*MINUTE).fresh(time+2*MINUTE))
                    assertTrue(second.positionsFor(track.copy(tail="SWAPPED"),true,time).samples.isEmpty())
                    assertEquals(saved.samples,second.updatePositions(track,true).samples)
                    assertEquals(2,requests.get())
                } finally {second.close()}
                repo.settings{it.copy(publicPositions=false)}
            }
            ui.onNodeWithText("Estimated · Live map").assertExists()
            assertTrue(storage.trails().rows.isEmpty())
        } finally {
            runBlocking{repo.close()}
            server.shutdown()
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
        }
    }
}

/** A loopback feed with 31 nearby aircraft, or a single flight over Wales. */
internal fun withRegionalFlight(app:Application,ground:Boolean=false,landing:AtomicInteger?=null,firstLag:Long=0,
    wales:Boolean=false,run:(Repository,Boolean,AtomicInteger,AtomicInteger,AtomicInteger)->Unit) {
    val owner=UUID.randomUUID().toString()
    val flightId=UUID.randomUUID().toString()
    val time=System.currentTimeMillis()
    fun at(offset:Long)=Timestamp.newBuilder().setSeconds((time+offset)/1000)
    val arguments=InstrumentationRegistry.getArguments()
    val mode=arguments.getString("regionalPhoto").takeUnless{wales}
    val photo=!ground && mode in setOf("USGS","warm","cache")
    val db="region-map-"+UUID.randomUUID()+".db"
    val server=MockWebServer()
    fun carrier(iata:String,icao:String,name:String)=RemoteAirline.newBuilder()
        .setIata(iata).setIcao(icao).setId("line-"+iata).setName(name).build()
    val line=carrier("AA","AAL","American Airlines")
    val lines=listOf(line,carrier("UA","UAL","United Airlines"),
        carrier("DL","DAL","Delta Air Lines"),carrier("B6","JBU","JetBlue"))
    val number=if(wales)"100" else "3"
    val departure=RemoteFlightSchedule.newBuilder().apply {
        if(wales)setGateOriginal(at(-383*MINUTE)).setGateActual(at(-325*MINUTE)).setRunwayActual(at(-312*MINUTE))
        else {
            setGateOriginal(at(-16*MINUTE)).setGateActual(at(if(ground)-8*MINUTE else -26*MINUTE))
            if(ground)setRunwayEstimated(at(9*MINUTE)) else setRunwayActual(at(-12*MINUTE))
        }
    }
    val arrival=RemoteFlightSchedule.newBuilder().apply {
        if(wales)setGateOriginal(at(60*MINUTE)).setGateEstimated(at(52*MINUTE)).setRunwayEstimated(at(44*MINUTE))
        else setGateOriginal(at(375*MINUTE)).setGateEstimated(at(329*MINUTE)).setRunwayEstimated(at(322*MINUTE))
    }
    val f=RemoteFlight.newBuilder().setId(flightId).setAirline(line).setFlightNumber(number)
        .setCallsign("AAL$number").setDeparture(RemoteFlightDeparture.newBuilder()
            .setAirport(RemoteAirport.newBuilder().setIata("JFK")).setTerminal("8").setGate(if(wales)"6" else "1")
            .setSchedule(departure))
        .setArrival(RemoteFlightArrival.newBuilder().setScheduledAirport(RemoteAirport.newBuilder().setIata(if(wales)"LHR" else "LAX"))
            .setTerminal(if(wales)"3" else "4").setGate(if(wales)"325" else "43").setSchedule(arrival)).build()
    val snapshot=SyncResponseProto.newBuilder().addData(SyncResponseData.newBuilder()
        .setRemoteUser(RemoteUser.newBuilder().setId(owner)))
    for(c in lines)snapshot.addData(SyncResponseData.newBuilder().setRemoteAirline(c))
    // Advance a single flight through full account snapshots. Supply a
    // very overdue estimate before the real gate report to test both clocks.
    fun report():ByteArray {
        val step=landing?.get()
        val live=if(step==null)f else f.toBuilder().apply {
            setDeparture(f.departure.toBuilder().setSchedule(f.departure.schedule.toBuilder().setGateOriginal(at(-334*MINUTE)).setGateActual(at(-344*MINUTE))
                .setRunwayActual(at(-324*MINUTE))))
            setArrival(f.arrival.toBuilder().setBaggageBelt("T4C2").setSchedule(
                f.arrival.schedule.toBuilder().setGateOriginal(at(59*MINUTE))
                .setGateEstimated(at((if(step==2)-7 else 6)*MINUTE))
                .setRunwayEstimated(at(60_000L)).apply{
                    if(step>=1)setRunwayActual(at(-11*MINUTE))
                    if(step>=3)setGateActual(at(-MINUTE))
                }))
        }.build()
        return snapshot.clone().addData(SyncResponseData.newBuilder().setRemoteUserFlight(
            RemoteUserFlight.newBuilder().setUserId(owner).setId(flightId).setIsMine(true).setFlight(live)))
            .build().toByteArray()
    }
    fun row(call:String,lat:Double,lon:Double,heading:Double) =
        """{"flight":"$call","type":"adsb_icao","lat":$lat,"lon":$lon,"gs":384.0,"alt_baro":19940,"track":$heading,"seen_pos":0.3}"""
    val main=if(wales)"""{"flight":"AAL100","type":"adsb_icao","lat":51.95,"lon":-4.0,"gs":505.7,"alt_baro":32982,"track":101.0,"seen_pos":0.3}"""
        else if(landing==null)row("AAL3",40.23,-74.65,258.0)
        else """{"flight":"AAL3","type":"adsb_icao","lat":33.9398,"lon":-118.36,"gs":147.0,"alt_baro":220,"track":251.0,"seen_pos":0.3}"""
    val others=buildList {
        add(row("UAL1309",40.319,-74.807,30.0))
        add(row("DAL1998",40.148,-74.538,32.0))
        add(row("JBU1055",40.369,-74.536,215.0))
        for(i in 1..28)add(row("SKW"+(600+i),40.023+(i/7)*.093,-74.9+i%7*.09,17.0+i*9))
    }
    val requests=AtomicInteger(0)
    val areas=AtomicInteger(0)
    val leaked=AtomicInteger(0)
    server.dispatcher=object:Dispatcher(){
        override fun dispatch(req:RecordedRequest):MockResponse {
            if(req.path?.startsWith("/v2/")==true &&
                (req.getHeader("Authorization")!=null || req.getHeader("Cookie")!=null))leaked.incrementAndGet()
            return when(req.path) {
                "/v1/sync/full" -> MockResponse().setBody(Buffer().write(report()))
                "/v2/point/34.00/-118.25/60","/v2/point/34/-118.25/60"->{
                    areas.incrementAndGet()
                    MockResponse().setBody("""{"now":${System.currentTimeMillis()},"ac":[$main]}""")
                }
                "/v2/point/33.94/-118.41/9" -> {
                    areas.incrementAndGet()
                    MockResponse().setBody("""{"now":${System.currentTimeMillis()},"ac":[
                        {"flight":"AAL3","type":"adsb_icao","t":"A321","lat":33.9372,"lon":-118.4014,"gs":14,"alt_baro":"ground","track":250,"seen_pos":1}
                    ]}""")
                }
                "/v2/callsign/AAL$number" -> {
                    val lag=if(requests.incrementAndGet()==1)firstLag else 0L
                    MockResponse().setBody("""{"now":${System.currentTimeMillis()-lag},"ac":[$main]}""")
                }
                "/v2/point/40.64/-73.78/9" -> {
                    if(!ground)return MockResponse().setResponseCode(404)
                    areas.incrementAndGet()
                    MockResponse().setBody("""{"now":${System.currentTimeMillis()},"ac":[
                        {"flight":"AAL3","type":"adsb_icao","t":"A321","lat":40.6449,"lon":-73.7935,"gs":12,"alt_baro":"ground","track":90,"seen_pos":1},
                        {"flight":"UAL11","type":"adsb_icao","t":"B738","lat":40.6460,"lon":-73.7921,"gs":8,"alt_baro":"ground","track":124,"seen_pos":2}
                    ]}""")
                }
                "/v2/point/40.25/-74.75/60" -> {
                    areas.incrementAndGet()
                    MockResponse().setBody("""{"now":${System.currentTimeMillis()},"ac":[$main,${others.joinToString(",")}]}""")
                }
                else->MockResponse().setResponseCode(404)
            }
        }
    }
    server.start(InetAddress.getByName("127.0.0.1"),0)
    val root=server.url("/").newBuilder().host("127.0.0.1").build()
    val repo=Repository(app,Cache(app,db),{idx->FlightService(idx,root,"ws://127.0.0.1:${server.port}/ws")},null,PublicPositions(root),
        satelliteTiles=if(wales)SatelliteTiles() else null)
    try {
        repo.start()
        runBlocking {
            repo.waitReady()
            assertEquals("FLL" to "EWR",repo.trafficRoutes?.lookup("UAL1309"))
            repo.connect("synthetic-session",owner)
            // A traffic permission change clears cached public observations.
            // Start the reception test with the same settings as the preview.
            repo.settings{it.copy(airfieldImagery=photo,publicPositions=true,publicTraffic=!wales && firstLag==0L,onlineImagery=false,
                appearance=arguments.getString("theme")?:"System")}
            if(mode=="warm" || mode=="cache") {
                val tile=regionalSquare(if(landing==null)Point(40.23,-74.65) else Point(33.9398,-118.36))!!
                assertNotNull("Regional sample image missing",repo.imagery.fetch(tile,mode=="warm"))
            }
            val lib=repo.ui.value.library
            if (ground) {
                val flight=lib.visible.single()
                val target=requireNotNull(flight.taxiTarget(flight.from,lib.cloud.carriers,time))
                for(i in 3 downTo 1) {
                    val fix=PlaneFix(Point(40.6449,-73.7935-.0011*i),time-20_000L*i,12.0,null,90.0)
                    repo.positions.observeTaxi(target,TrafficPoint("AAL3","A321",fix,true))
                }
                return@runBlocking
            }
            val identity=CommercialTrack.forFlight(lib.visible.single(),lib.cloud.carriers,time)!!
            val last=Observations((4 downTo 1).map{i->
                if(wales)PlaneFix(Point(51.95,-4.0).along(281.0,15.6*i),time-(i*MINUTE+2100),505.7,32982,101.0)
                else if(landing!=null)PlaneFix(Point(33.9398+i*.007,-118.36+i*.054),
                    time-firstLag-(i*MINUTE+2100),166.0,400+i*470,251.0)
                else PlaneFix(Point(40.23+i*.019,-74.65+i*.106),time-firstLag-(i*MINUTE+2100),378.0,19000,258.0)
            })
            assertEquals(5,repo.positions.update(identity,last).samples.size)
        }
        run(repo,photo,areas,requests,leaked)
    }finally{
        runBlocking{repo.close()}
        server.shutdown()
        app.deleteDatabase(db)
        KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
    }
}
