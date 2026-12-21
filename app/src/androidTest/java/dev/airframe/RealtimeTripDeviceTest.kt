package dev.airframe

import android.app.Application
import android.graphics.Rect
import android.os.*
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.airframe.wire.Wire.*
import java.net.InetAddress
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/**
 * Normal Android choreographer and wall-clock network delays. No Compose test clock.
 * The gate survey timing test has its own explicit debug-only switch.
 * Other scenarios target only an AVD with the debug APK and -e realtime yes.
 */
@RunWith(AndroidJUnit4::class)
class RealtimeTripDeviceTest {
    private val inst get()=InstrumentationRegistry.getInstrumentation()
    private val app get()=inst.targetContext.applicationContext as Application
    private val automation get()=inst.uiAutomation
    private val phase=AtomicReference("start")
    private val start=SystemClock.uptimeMillis()
    private val durations=ConcurrentHashMap<String,ConcurrentLinkedQueue<Long>>()
    private val late=ConcurrentLinkedQueue<String>()
    private val listener=Window.OnFrameMetricsAvailableListener{_,metrics,_->
        val key=phase.get()
        val elapsed=metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        durations.getOrPut(key){ConcurrentLinkedQueue()}.add(elapsed/1000L)
        if(Build.VERSION.SDK_INT>=31 && elapsed>metrics.getMetric(FrameMetrics.DEADLINE)){
            fun ms(which:Int)=metrics.getMetric(which)/1_000_000L
            late.add("$key total=${elapsed/1_000_000L} budget=${ms(FrameMetrics.DEADLINE)} "+
                "wait=${ms(FrameMetrics.UNKNOWN_DELAY_DURATION)} input=${ms(FrameMetrics.INPUT_HANDLING_DURATION)} "+
                "animate=${ms(FrameMetrics.ANIMATION_DURATION)} measure=${ms(FrameMetrics.LAYOUT_MEASURE_DURATION)} "+
                "draw=${ms(FrameMetrics.DRAW_DURATION)} sync=${ms(FrameMetrics.SYNC_DURATION)} "+
                "issue=${ms(FrameMetrics.COMMAND_ISSUE_DURATION)} gpu=${ms(FrameMetrics.GPU_DURATION)}")
        }
    }
    private fun mark(key:String){
        android.util.Log.i("TravelTiming","$key ${SystemClock.uptimeMillis()-start} ms")
        phase.set(key)
    }
    private fun waitFor(description:String,done:()->Boolean) {
        val until=SystemClock.uptimeMillis()+6800
        while(!done()) {
            if(SystemClock.uptimeMillis()>until)fail("Timed out at $description")
            SystemClock.sleep(55)
        }
    }
    private fun visibleItem(key:String):AccessibilityNodeInfo? {
        fun find(n:AccessibilityNodeInfo?):AccessibilityNodeInfo?{
            if(n==null || n.packageName?.toString()!=app.packageName)return null
            if(n.isVisibleToUser && (n.viewIdResourceName==key || n.text?.toString()==key ||
                n.contentDescription?.toString()==key))return n
            for(i in 0 until n.childCount)find(n.getChild(i))?.let{return it}
            return null
        }
        // A popup can leave the old tree cached for several frames.
        if(Build.VERSION.SDK_INT>=33)automation.clearCache()
        return find(automation.rootInActiveWindow)
    }
    private fun locate(key:String):AccessibilityNodeInfo {
        var result:AccessibilityNodeInfo?=null
        waitFor(key){
            result=visibleItem(key)
            result!=null
        }
        return requireNotNull(result)
    }
    private fun tap(key:String,label:String,pause:Long=670){
        locate(key)
        SystemClock.sleep(pause)
        val rect=Rect().also{locate(key).getBoundsInScreen(it)}
        assertFalse(rect.isEmpty)
        mark(label)
        val t=SystemClock.uptimeMillis()
        for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){
            val e=MotionEvent.obtain(t,SystemClock.uptimeMillis(),action,rect.exactCenterX(),rect.exactCenterY(),0)
            e.source=InputDevice.SOURCE_TOUCHSCREEN
            try{assertTrue(automation.injectInputEvent(e,true))}finally{e.recycle()}
            if(action==MotionEvent.ACTION_DOWN)SystemClock.sleep(65)
        }
    }
    /** Dedicated, offline debug install only. Needs two identical local
     * federal exports, no phone permissions and no connected account. */
    @Test fun gateSurveyFrameTiming(){
        val args=InstrumentationRegistry.getArguments()
        Assume.assumeTrue(args.getString("phonePhoto")=="yes" &&
            app.packageName=="dev.airframe.personal.debug" && Build.VERSION.SDK_INT>=31)
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        Assume.assumeTrue(!repo.ui.value.connected && repo.ui.value.settings.sample)
        val t=System.currentTimeMillis()
        val f=MotionTrips(repo,Equipment()).leg(712,"JFKORD",t+4*HOUR,number=712)
        val trip=f.copy(dep=f.dep.copy(terminal="8",gate="1"))
        runBlocking{
            val field=checkNotNull(repo.atlas.load(trip.from,null)).forAssignment("8","1")
            val camera=field.camera("8","1")
            assertNotNull(field.findGate("8","1"))
            for(side in listOf(896,1792)){
                val square=checkNotNull(AirfieldSquare.forField(field,camera.center,side*.65))
                val folder=java.io.File(app.cacheDir,"airfield-v2").apply{mkdirs()}
                val path=java.io.File(app.cacheDir,"photo-fixture/JFK-$side.jpg")
                path.copyTo(java.io.File(folder,"fine_"+square.filename),overwrite=true)
                assertTrue(checkNotNull(repo.imagery.fetch(square,false)).detailed)
            }
        }
        val state=DisplayState(ready=true,connected=true,online=false,
            settings=Settings(sample=false,airfieldImagery=true,publicTraffic=false,publicPositions=false),
            library=Library(local=listOf(trip),cloud=Snapshot(accountId="sample",refreshedAt=t)))
        val thread=HandlerThread("survey-frame-time").apply{start()}
        try{
            ActivityScenario.launch(ComponentActivity::class.java).use { activity->
                activity.onActivity{host->
                    host.enableEdgeToEdge()
                    host.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))
                    host.setContent {AirApp(repo,state,trip.key){}}
                }
                tap("Open full screen map","open",1150)
                for(i in 1..3){
                    tap("Zoom in","zoom-$i",760)
                    tap("Zoom in","detail-$i",730)
                    SystemClock.sleep(860)
                    if(i==1) {
                        if(Build.VERSION.SDK_INT>=33)automation.clearCache()
                        val screen=checkNotNull(automation.rootInActiveWindow)
                        assertEquals(app.packageName,screen.packageName.toString())
                        fun surveyCredit(n:AccessibilityNodeInfo?):Boolean {
                            if(n==null)return false
                            if(n.text?.contains("NYC OTI")==true && n.isVisibleToUser)return true
                            return (0 until n.childCount).any{surveyCredit(n.getChild(it))}
                        }
                        val high=surveyCredit(screen)
                        inst.sendStatus(2,Bundle().apply{putString("survey",high.toString())})
                        if(args.getString("expectSurvey")=="yes")assertTrue("Missing visible survey credit",high)
                    }
                    tap("Recenter airport","recenter-$i",90)
                }
                SystemClock.sleep(720)
                phase.set("end")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
                for((name,samples) in durations.toSortedMap()){
                    if(name=="start" || name=="end")continue
                    val a=samples.sorted()
                    fun p(q:Double)=a[((a.size-1)*q).toInt()]
                    val missed=late.count{it.startsWith(name+" ")}
                    inst.sendStatus(2,Bundle().apply{putString("sample","$name ${a.size} ${p(.50)} ${p(.95)} ${a.last()} $missed")})
                }
                assertTrue(durations.keys.containsAll(listOf("detail-1","detail-2","detail-3")))
            }
        }finally{thread.quitSafely()}
    }

    private fun checkEmulator() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("realtime")=="yes" &&
            app.packageName=="dev.airframe.personal.debug" && Build.HARDWARE=="ranchu")
        val vm=ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("getprop ro.kernel.qemu"))
            .bufferedReader().use{it.readText().trim()}
        Assume.assumeTrue(vm=="1")
    }
    @Test fun realTimeChanges() = changeJourney(false)
    @Test fun realTimePreviewRemoval() = changeJourney(true)

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    private fun changeJourney(preview:Boolean) {
        checkEmulator()
        val owner=UUID.randomUUID().toString()
        val id=UUID.randomUUID().toString()
        val db="realtime-$owner.db"
        val time=System.currentTimeMillis()
        val line=RemoteAirline.newBuilder().setIata("AA").setName("American Airlines").setId("line").build()
        fun port(s:String)=RemoteAirport.newBuilder().setIata(s).setId("port-$s")
        fun schedule(t:Long)=RemoteFlightSchedule.newBuilder().setGateOriginal(stamp(time+t))
        val leg=RemoteFlight.newBuilder().setId(id).setAirline(line).setFlightNumber("3")
            .setDeparture(RemoteFlightDeparture.newBuilder().setAirport(port("JFK")).setSchedule(schedule(9*HOUR)))
            .setArrival(RemoteFlightArrival.newBuilder().setScheduledAirport(port("LAX")).setSchedule(schedule(15*HOUR)))
            .build()
        val status=AtomicInteger(0)
        val update=CountDownLatch(1)
        val readback=CountDownLatch(1)
        val change=CountDownLatch(1)
        val finish=CountDownLatch(1)
        val mock=MockWebServer()
        mock.dispatcher=object:Dispatcher() {
            override fun dispatch(request:RecordedRequest):MockResponse {
                fun ok(bytes:ByteArray)=MockResponse().setBody(Buffer().write(bytes))
                return when(request.path){
                    "/v1/search"->ok(SearchResponseProto.newBuilder().setResponse(
                        SearchResponseProtoResponse.newBuilder().addFlights(leg)).build().toByteArray())
                    "/v1/flight/$id/subscribe?is_passenger=true"->{
                        assertTrue(status.compareAndSet(0,1))
                        update.countDown()
                        readback.await(20,TimeUnit.SECONDS)
                        status.set(2)
                        MockResponse()
                    }
                    "/v1/sync/full"->if(request.bodySize>0) {
                        val message=SyncRequestProto.parseFrom(request.body.readByteArray()).changesList.single()
                        when {
                            message.hasFlightUnsetMineAction() && status.compareAndSet(2,3)->MockResponse()
                            message.hasFlightDeleteAction() && status.compareAndSet(if(preview)2 else 3,4)->{
                                change.countDown()
                                finish.await(12,TimeUnit.SECONDS)
                                status.set(5)
                                MockResponse()
                            }
                            else->MockResponse().setResponseCode(400)
                        }
                    } else {
                        val snapshot=SyncResponseProto.newBuilder()
                            .addData(SyncResponseData.newBuilder().setRemoteUser(RemoteUser.newBuilder().setId(owner)))
                            .addData(SyncResponseData.newBuilder().setRemoteAirline(line))
                        if(status.get() in 2..4)snapshot.addData(SyncResponseData.newBuilder()
                            .setRemoteUserFlight(RemoteUserFlight.newBuilder().setFlight(leg)
                                .setId("account-membership").setUserId(owner).setIsMine(status.get()==2)))
                        ok(snapshot.build().toByteArray())
                    }
                    else->MockResponse().setResponseCode(404)
                }
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"),0)
        val root=mock.url("/").newBuilder().host("127.0.0.1").build()
        val repo=Repository(app,Cache(app,db),{index->FlightService(index,root,"ws://127.0.0.1:${mock.port}/ws")},null)
        val thread=HandlerThread("frame-durations").apply{start()}
        try {
            repo.start()
            runBlocking {
                repo.waitReady()
                repo.connect("synthetic-journey",owner)
                val mode=InstrumentationRegistry.getArguments().getString("theme")?:"Dark"
                repo.settings{it.copy(appearance=mode)}
            }
            ActivityScenario.launch(ComponentActivity::class.java).use { activity->
                activity.onActivity{host->
                    host.enableEdgeToEdge()
                    host.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    host.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))
                    host.setContent {
                        Box(Modifier.semantics{testTagsAsResourceId=true}){
                            AirApp(repo,repo.ui.collectAsState().value,null){}
                        }
                    }
                }
                tap("Search","search",1010)
                locate("search-input")
                SystemClock.sleep(680)
                mark("type")
                val args=Bundle().apply{
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"AA3")
                }
                assertTrue(locate("search-input").performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args))
                tap("Detected flight number","dates")
                tap("Today","result")
                if(preview) {
                    tap("Preview AA 3","preview")
                    tap("My flight","savePreview",910)
                    assertTrue(update.await(6,TimeUnit.SECONDS))
                    // A confirmed local edit can be opened again from Home
                    // before the mock service has accepted the subscription.
                    tap("Close flight","closePreview",930)
                    tap("AA 3","reopenSaved",1060)
                    tap("Flight menu","menu",950)
                    tap("Remove from Flighty","confirm")
                    tap("Remove","delete",850)
                } else {
                    tap("result-$id","add")
                    assertTrue(update.await(6,TimeUnit.SECONDS))
                    tap("flight-receipt","menu",1090)
                    tap("Move to Friends","move")
                    waitFor("move"){repo.ui.value.library.visible.singleOrNull()?.mine==false}
                    tap("flight-receipt","second",1010)
                    tap("Remove flight","confirm")
                    tap("Remove","delete",850)
                }
                waitFor("project deletion"){repo.ui.value.library.visible.isEmpty()}
                assertEquals(1,status.get())
                readback.countDown()
                assertTrue(change.await(5,TimeUnit.SECONDS))
                tap("Search","search-again",800)
                locate("search-input")
                assertEquals(4,status.get())
                finish.countDown()
                waitFor("verified"){status.get()==5 && repo.ui.value.library.pendingChanges.isEmpty()}
                assertTrue(repo.ui.value.library.cloud.flights.isEmpty())
                SystemClock.sleep(920)
                mark("done")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        } finally {
            readback.countDown()
            finish.countDown()
            thread.quitSafely()
            runBlocking{repo.close()}
            mock.shutdown()
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
            report()
        }
    }

    private fun recordDrag(x:Float,from:Float,to:Float,duration:Long) =
        gesture(x,from,x,to,duration)

    private fun gesture(x:Float,from:Float,endX:Float,to:Float,duration:Long,linear:Boolean=false) {
        val size=app.resources.displayMetrics
        val start=SystemClock.uptimeMillis()
        var action=MotionEvent.ACTION_DOWN
        while(true) {
            val t=SystemClock.uptimeMillis()
            val part=((t-start).toFloat()/duration).coerceIn(0f,1f)
            val p=if(linear)part else part*part*(3-2*part)
            val pos=from+(to-from)*p
            if(part>=1f)action=MotionEvent.ACTION_UP
            val event=MotionEvent.obtain(start,t,action,size.widthPixels*(x+(endX-x)*p),size.heightPixels*pos,0)
            event.source=InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(automation.injectInputEvent(event,false)) } finally {event.recycle()}
            if(action==MotionEvent.ACTION_UP)return
            action=MotionEvent.ACTION_MOVE
            SystemClock.sleep(10)
        }
    }

    // The AGSL texture can disappear under an offscreen graphics layer while
    // the route and its accessibility nodes stay intact. Sample the rendered
    // geography of the known JFK–LAX fixture between the status bar and card.
    private fun assertEarth(step:String) {
        if(Build.VERSION.SDK_INT<33)return
        val shot=requireNotNull(automation.takeScreenshot())
        var samples=0
        var shaded=0
        try {
            for(y in shot.height/9 until shot.height*29/100 step 5)
                for(x in shot.width/6 until shot.width*4/5 step 5){
                    val color=shot.getPixel(x,y)
                    val r=(color shr 16) and 255
                    val g=(color shr 8) and 255
                    val b=color and 255
                    if(r+g+b>48 && maxOf(r,g,b)<223 && maxOf(r,g,b)-minOf(r,g,b)>5)shaded++
                    samples++
                }
        }finally{shot.recycle()}
        val percent=if(samples==0)0 else shaded*100/samples
        android.util.Log.i("GlobePixels","$step $percent%")
        assertTrue("No visible Earth on $step ($percent% of the map shaded)",percent>=24)
    }

    /** Explicit opt-in. A synthetic account uses the public airport photos
     * while the displayed client runs in offline mode throughout the visit. */
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun globeToPhotographedGatesWithCachedImages(){
        checkEmulator()
        val mode=InstrumentationRegistry.getArguments().getString("publicPhotos")
        Assume.assumeTrue(mode=="USGS" || mode=="cache")
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val state=repo.ui.value
        Assume.assumeTrue(!state.connected && state.settings.sample && state.library.cloud.accountId=="sample"
            && !repo.imagery.lowMemory && Build.VERSION.SDK_INT>=33)
        val calendar=MotionTrips(repo,state.library.visible.first().equipment).calendar()
        val flight=calendar.visible.single{it.code=="AA 3"}
        val trip=flight.copy(arr=flight.arr.copy(gate="154",terminal="B"))
        val sample=calendar.add(trip)
        val display=DisplayState(ready=true,connected=true,online=false,library=sample,
            settings=Settings(sample=false,airfieldImagery=true,publicTraffic=false,publicPositions=false))
        val web=mode=="USGS"
        runBlocking {
            val store=repo.imagery
            for(stop in listOf(trip.dep,trip.arr)){
                val field=checkNotNull(repo.atlas.load(stop.airport,null))
                val camera=field.camera(stop.terminal,stop.gate)
                val square=checkNotNull(AirfieldSquare.forField(field,camera.center,camera.span))
                val photo=checkNotNull(store.fetch(square,web)){"No base image for "+stop.airport.code}
                if(!photo.detailed && web)store.refine(square)
                if(stop==trip.dep){
                    val levels=field.approachFrames(camera).mapNotNull{store.fetch(it,web)?.square?.side}
                    assertTrue("Missing approach photos $levels",1_835_008 in levels && levels.any{it in 6_000..24_000})
                }
            }
        }
        val thread=HandlerThread("photo-durations").apply{start()}
        fun titleY():Float{
            val icon=Rect().also{locate("Close flight").getBoundsInScreen(it)}
            return icon.exactCenterY()/app.resources.displayMetrics.heightPixels
        }
        try{
            runBlocking{repo.modify{sample}}
            ActivityScenario.launch(ComponentActivity::class.java).use{activity->
                activity.onActivity{host->
                    host.enableEdgeToEdge()
                    host.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))
                    host.setContent {
                        Box(Modifier.semantics{testTagsAsResourceId=true}){ AirApp(repo,display,null){} }
                    }
                }
                tap("AA 3","approach",1200)
                locate("Close flight")
                SystemClock.sleep(2950)
                locate("Find me at JFK")
                locate("airfield-photo-credit")
                val start=titleY()
                mark("pullPhoto")
                recordDrag(.38f,start,.82f,622)
                SystemClock.sleep(700)
                val down=titleY()
                assertTrue("Flight panel $start to $down",down>start+.12f)
                tap("LAX","photoArrival",320)
                locate("Find me at LAX")
                SystemClock.sleep(830)
                locate("airfield-photo-credit")
                tap("JFK","photoDeparture",375)
                locate("Find me at JFK")
                SystemClock.sleep(940)
                locate("airfield-photo-credit")
                mark("raisePhoto")
                recordDrag(.36f,down,start-.02f,552)
                SystemClock.sleep(610)
                assertEquals("Restore starting height",start,titleY(),.03f)
                tap("Route","photoRoute",355)
                SystemClock.sleep(1180)
                assertEarth("from gate")
                tap("Close flight","photoClose",180)
                locate("AA 3")
                SystemClock.sleep(850)
                mark("finishPhoto")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        }finally{
            thread.quitSafely()
            runBlocking{repo.modify{state.library}}
            report()
        }
    }

    @Test fun realFlightAndAirportMaps(){
        checkEmulator()
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val state=repo.ui.value
        Assume.assumeTrue(!state.connected && state.settings.sample && state.library.cloud.accountId=="sample")
        val calendar=MotionTrips(repo,state.library.visible.first().equipment).calendar()
        val thread=HandlerThread("detail-durations").apply{start()}
        fun titleY():Float{
            val icon=Rect().also{locate("Close flight").getBoundsInScreen(it)}
            return icon.exactCenterY()/app.resources.displayMetrics.heightPixels
        }
        try{
            runBlocking{repo.modify{calendar}}
            ActivityScenario.launch(FlightsActivity::class.java).use{activity->
                activity.onActivity{it.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))}
                tap("AA 3","openFlight",1180)
                locate("Close flight")
                SystemClock.sleep(1420)
                assertEarth("first map")
                val start=titleY()
                mark("pullFlight")
                recordDrag(.38f,start,.812f,624)
                SystemClock.sleep(650)
                val down=titleY()
                assertTrue("Flight panel $start to $down",down>start+.13f)
                tap("JFK","departureMap",190)
                tap("Open full screen map","expandField",1030)
                tap("Zoom in","fieldCloser",800)
                tap("Recenter airport","fieldReset",815)
                tap("Close airport map","returnFlight",810)
                locate("Close flight")
                SystemClock.sleep(755)
                assertEquals("Restore lowered flight",down,titleY(),.027f)
                tap("LAX","arrivalMap",125)
                tap("Route","routeMap",880)
                SystemClock.sleep(980)
                assertEarth("return to map")
                mark("raiseFlight")
                recordDrag(.36f,down,start-.02f,535)
                SystemClock.sleep(650)
                assertEquals("Restore starting height",start,titleY(),.035f)
                tap("Close flight","closeFlight",200)
                locate("AA 3")
                SystemClock.sleep(950)
                mark("finishFlight")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        }finally{
            thread.quitSafely()
            runBlocking{repo.modify{state.library}}
            report()
        }
    }

    @Test fun realTimeFriends() {
        checkEmulator()
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val state=repo.ui.value
        Assume.assumeTrue(!state.connected && state.settings.sample && state.library.cloud.accountId=="sample")
        val trips=MotionTrips(repo,state.library.visible.first().equipment)
        val t=System.currentTimeMillis()
        val alex=TravelFriend("a","Alex","Alex Chen",true,false)
        val zoe=TravelFriend("z","Zoe","Zoe Flynn",true,false)
        fun shared(f:Flight,p:TravelFriend)=f.copy(mine=false,sharedTraveler=true,user=p.id,owner=p.first)
        val dates=trips.calendar()
        val first=shared(trips.leg(220,"SFOJFK",t-HOUR,number=851),zoe)
        val other=shared(trips.leg(221,"JFKLAX",t+2*DAY,number=853),alex)
        val lib=dates.copy(local=listOfNotNull(dates.local.firstOrNull(),first,other),
            cloud=dates.cloud.copy(friends=listOf(alex,zoe)))
        val thread=HandlerThread("friend-durations").apply{start()}
        val size=app.resources.displayMetrics
        fun center(key:String)=Rect().also{locate(key).getBoundsInScreen(it)}
        fun holdEveryone(step:String) {
            SystemClock.sleep(950)
            val at=center("Everyone")
            mark(step)
            recordDrag(at.exactCenterX()/size.widthPixels,at.exactCenterY()/size.heightPixels,
                at.exactCenterY()/size.heightPixels,689)
            locate("Jump to Friend")
        }
        try {
            runBlocking {
                repo.modify{lib}
                repo.settings{it.copy(appearance="Dark",mapStyle="Globe",mapLabels=true,mapRoutes=true,showMeInFriends=false)}
            }
            ActivityScenario.launch(FlightsActivity::class.java).use{activity->
                activity.onActivity{it.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))}
                tap("Friends","openFriends",1210)
                locate("AA 851")
                locate("Today")
                SystemClock.sleep(1340)
                val top=center("Customize Friends").exactCenterY()/size.heightPixels
                mark("lowerFriends")
                recordDrag(.36f,top,.84f,628)
                SystemClock.sleep(680)
                mark("panFriends")
                gesture(.419f,.224f,.553f,.265f,545)
                SystemClock.sleep(880)
                val p=shownPortrait(requireNotNull(automation.takeScreenshot()),size.density,.42f)
                SystemClock.sleep(220)
                mark("touchPortrait")
                recordDrag(p.x/size.widthPixels,p.y/size.heightPixels,p.y/size.heightPixels,63)
                locate("AA 851")
                SystemClock.sleep(920)
                assertEquals(top,center("Customize Friends").exactCenterY()/size.heightPixels,.04f)
                tap("Everyone","showEveryone",425)
                holdEveryone("holdEveryone")
                tap("Alex Chen","findAlex",930)
                locate("AA 853")
                holdEveryone("returnToPicker")
                tap("Reorder Friends","beginOrder",725)
                SystemClock.sleep(705)
                val source=center("Reorder Zoe Flynn")
                val to=center("Reorder Alex Chen")
                mark("raiseZoe")
                recordDrag(source.exactCenterX()/size.widthPixels,source.exactCenterY()/size.heightPixels,
                    (to.exactCenterY()-to.height()*.44f)/size.heightPixels,715)
                tap("Done","keepOrder",743)
                waitFor("save order"){repo.ui.value.library.friendOrder.firstOrNull()==zoe.id}
                locate("AA 853")
                SystemClock.sleep(960)
                mark("finishFriends")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        }finally{
            thread.quitSafely()
            runBlocking{repo.modify{state.library};repo.settings{state.settings}}
            report()
        }
    }

    @Test fun realArrivalAndGateChange() {
        checkEmulator()
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val state=repo.ui.value
        Assume.assumeTrue(!state.connected && state.settings.sample && state.library.cloud.accountId=="sample")
        val now=System.currentTimeMillis()
        val flights=MotionTrips(repo,state.library.visible.first().equipment)
        val taxi=flights.leg(199,"JFKLAX",now-387*MINUTE,number=3)
        val parked=taxi.copy(arr=taxi.arr.copy(gateTime=taxi.arr.gateTime.copy(actual=now)))
        val claim=parked.copy(belt="3")
        val hop=flights.leg(202,"LAXSFO",now+24*MINUTE,number=171)
        val next=hop.copy(dep=hop.dep.copy(terminal="TB",gate="154",boarding="Boarding"))
        val changed=next.copy(dep=next.dep.copy(gate="156"))
        val thread=HandlerThread("arrival-durations").apply{start()}
        fun update(phase:String,flight:Flight) {
            mark(phase)
            runBlocking{repo.modify{it.add(flight)}}
        }
        try {
            val trips=flights.calendar().copy(local=listOf(taxi,next))
            runBlocking{repo.modify{trips}}
            ActivityScenario.launch(FlightsActivity::class.java).use{activity->
                activity.onActivity{it.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))}
                locate("AA 3")
                SystemClock.sleep(1150)
                update("atGate",parked)
                locate("Arrived")
                SystemClock.sleep(1120)
                update("claim",claim)
                SystemClock.sleep(1120)
                val bounds=Rect().also{locate("AA 3").getBoundsInScreen(it)}
                val y=bounds.exactCenterY()/app.resources.displayMetrics.heightPixels
                mark("swipeArrival")
                gesture(.86f,y,.24f,y,425)
                tap("Archive flight","archive",710)
                waitFor("archive"){repo.ui.value.library.visible.any{it.key==claim.key && it.archived}}
                assertEquals(1,LogBook(repo.ui.value.library.visible,0,System.currentTimeMillis()).count)
                tap("AA 171","openOnward",1160)
                tap("LAX","chooseTerminal",820)
                tap("Open full screen map","showTerminal",720)
                locate("Close airport map")
                locate("Gate 154 · Approximate location")
                SystemClock.sleep(900)
                update("reassign",changed)
                locate("Gate changed from 154 to 156")
                locate("Gate 156 · Approximate location")
                tap("Close airport map","returnOnward",1340)
                locate("Close flight")
                SystemClock.sleep(810)
                update("lastCall",changed.copy(dep=changed.dep.copy(boarding="Last call",
                    boardingUpdated=System.currentTimeMillis()-MINUTE)))
                locate("Last call")
                tap("Close flight","comeHome",1200)
                locate("AA 171")
                SystemClock.sleep(1150)
                mark("arrivalDone")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        }finally{
            thread.quitSafely()
            runBlocking{repo.modify{state.library}}
            report()
        }
    }

    @Test fun firstTapAfterRaisingTheListOpensTheFlight() {
        checkEmulator()
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val state=repo.ui.value
        Assume.assumeTrue(!state.connected && state.settings.sample && state.library.cloud.accountId=="sample")
        val size=app.resources.displayMetrics
        fun card():Float {
            val rect=Rect().also{locate("AA 16").getBoundsInScreen(it)}
            return rect.exactCenterY()/size.heightPixels
        }
        try {
            runBlocking{repo.modify{Sample.library(repo.index,System.currentTimeMillis())}}
            ActivityScenario.launch(FlightsActivity::class.java).use{
                locate("AA 16")
                SystemClock.sleep(900)
                val top=card().coerceAtMost(.67f)
                mark("lowerThroughList")
                gesture(.46f,top,.47f,.883f,376,linear=true)
                SystemClock.sleep(650)
                val lower=card()
                assertTrue("Expected more map after pull $top -> $lower",lower>top+.07f)
                // A human lift is rarely pixel-perfect. Pass the original stop
                // by about 30dp with momentum and then tap the first flight.
                val y=minOf(.79f,lower)
                mark("raiseThroughList")
                gesture(.48f,y,.48f,y-(lower-top)-.042f,335,linear=true)
                SystemClock.sleep(435)
                val point=card()
                android.util.Log.i("TravelPull","card $top, lowered $lower, raised $point")
                assertEquals("Fling went beyond the map stop",top,point,.023f)
                mark("openWithoutSecondTap")
                gesture(.57f,top,.57f,top,60)
                locate("Close flight")
                SystemClock.sleep(900)
                mark("openedFirstTry")
            }
        }finally{
            runBlocking{repo.modify{state.library}}
        }
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun realTimePassport() {
        checkEmulator()
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val state=repo.ui.value
        Assume.assumeTrue(!state.connected && state.settings.sample && state.library.cloud.accountId=="sample")
        val calendar=MotionTrips(repo,state.library.visible.first().equipment).worldwide()
        val book=LogBook(calendar.visible,0,System.currentTimeMillis())
        val latest=book.flights.maxOf{it.travelDate.year}
        val summary="Passport map, ${book.stats.airports.size} airports, ${book.countries.size} countries"
        val detail=InstrumentationRegistry.getArguments().getString("printZoom")=="yes"
        val thread=HandlerThread("passport-durations").apply{start()}
        try {
            val settings=state.settings.copy(appearance="Dark")
            val display=state.copy(library=calendar,settings=if(detail)
                settings.copy(mapStyle="Night",dragUpToZoomIn=true) else settings)
            ActivityScenario.launch(ComponentActivity::class.java).use{activity->
                activity.onActivity{host->
                    host.enableEdgeToEdge()
                    host.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))
                    host.setContent{
                        Box(Modifier.semantics{testTagsAsResourceId=true}){
                            AirApp(repo,display,null){}
                        }
                    }
                }
                locate("AA 3")
                tap("Passport","openBook",1320)
                locate("passport-list")
                SystemClock.sleep(1575)
                mark("scrollBook")
                recordDrag(.32f,.794f,.282f,711)
                tap("flight-stats-card","openStatistics",940)
                locate(summary)
                if(detail) {
                    SystemClock.sleep(1430)
                    val rect=Rect().also{locate(summary).getBoundsInScreen(it)}
                    val m=app.resources.displayMetrics
                    fun y(v:Float)=(rect.top+rect.height()*v)/m.heightPixels
                    fun zoom(step:String,x:Float,up:Float) {
                        mark(step)
                        val at=y(.435f)
                        gesture(x,at,x,at,54)
                        SystemClock.sleep(84)
                        gesture(x,at,x,at-up*m.density/m.heightPixels,697)
                        SystemClock.sleep(645)
                        locate("Fit passport map")
                        val next=Rect().also{locate(summary).getBoundsInScreen(it)}
                        assertEquals("Zoom moved the report",rect,next)
                    }
                    zoom("printZoom",.238f,137f)
                    zoom("printDetail",.257f,150f)
                    mark("printPan")
                    gesture(.645f,y(.54f),.39f,y(.39f),685)
                    SystemClock.sleep(636)
                    zoom("printOut",.48f,-85f)
                } else {
                    tap(latest.toString(),"pickYear",1730)
                    tap((latest-1).toString(),"olderYear",1350)
                    tap("ALL-TIME","allYears",1440)
                }
                tap(summary,"expandAtlas",if(detail)670 else 1310)
                tap("Close map","backToBook",1380)
                if(detail) tap("Fit passport map","fitPrint",1190)
                tap("Close report","dismissBook",1150)
                locate("flight-stats-card")
                SystemClock.sleep(1040)
                mark("finishBook")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        }finally {
            thread.quitSafely()
            report()
        }
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun realPastFlightSearch() {
        checkEmulator()
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val state=repo.ui.value
        Assume.assumeTrue(!state.connected && state.settings.sample && state.library.cloud.accountId=="sample")
        val calendar=MotionTrips(repo,state.library.visible.first().equipment).calendar()
        val mode=InstrumentationRegistry.getArguments().getString("theme")?:"Dark"
        val thread=HandlerThread("history-durations").apply{start()}
        val screen=app.resources.displayMetrics
        val height=screen.heightPixels
        fun bounds(key:String)=Rect().also{locate(key).getBoundsInScreen(it)}
        try {
            val display=state.copy(library=calendar,settings=state.settings.copy(appearance=mode))
            ActivityScenario.launch(ComponentActivity::class.java).use{activity->
                activity.onActivity{host->
                    host.enableEdgeToEdge()
                    host.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    host.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))
                    host.setContent{
                        Box(Modifier.semantics{testTagsAsResourceId=true}){AirApp(repo,display,null){}}
                    }
                }
                tap("Passport","historyBook",1230)
                locate("passport-list")
                SystemClock.sleep(1140)
                val action="Search saved flights"
                mark("reachHistory")
                for(i in 0 until 6) {
                    val hit=visibleItem(action)
                    if(hit!=null && Rect().also{hit.getBoundsInScreen(it)}.centerY()<height*.76f)break
                    recordDrag(.54f,.77f,if(i==0).246f else if(hit==null).396f else .58f,525)
                    SystemClock.sleep(480)
                }
                val source=bounds(action)
                tap(action,"startHistory",605)
                locate("history-query")
                SystemClock.sleep(1050)
                mark("numberMatch")
                val set=Bundle().apply{
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"AA400")
                }
                assertTrue(locate("history-query").performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,set))
                locate("1 FLIGHT")
                tap("Flight search filters","showHistoryFilters",1090)
                locate("Full flight cards")
                tap("Flight search filters","hideHistoryFilters",1050)
                locate("1 FLIGHT")
                SystemClock.sleep(915)
                val handle=bounds("history-handle")
                val y=(handle.top+.1f*handle.height())/height
                mark("pullHistory")
                recordDrag(.49f,y,y+.452f,635)
                locate(action)
                SystemClock.sleep(958)
                assertEquals(source.centerY().toFloat(),bounds(action).centerY().toFloat(),2f)
                mark("finishHistory")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        } finally {
            thread.quitSafely()
            report()
        }
    }

    /** Actual pointer swipes and touch targets under the normal Android clock,
     * including the second window used by the system sheet. No export occurs. */
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun realTimeAnnual() {
        checkEmulator()
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val state=repo.ui.value
        Assume.assumeTrue(!state.connected && state.settings.sample && state.library.cloud.accountId=="sample")
        val calendar=MotionTrips(repo,state.library.visible.first().equipment).worldwide()
        val thread=HandlerThread("year-durations").apply{start()}
        val size=app.resources.displayMetrics
        val preview="Passport preview. Drag to move or pinch to resize. Double tap to reset."
        try {
            val display=state.copy(library=calendar,settings=state.settings.copy(appearance="Dark"))
            ActivityScenario.launch(ComponentActivity::class.java).use{activity->
                activity.onActivity{host->
                    host.enableEdgeToEdge()
                    host.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))
                    host.setContent{
                        Box(Modifier.semantics{testTagsAsResourceId=true}){
                            AirApp(repo,display,null){}
                        }
                    }
                }
                locate("AA 3")
                tap("Passport","annualBook",1140)
                tap("annual-cover-link","openAnnual",1315)
                locate("review-page-0")
                SystemClock.sleep(1120)
                mark("turnPage")
                gesture(.841f,.51f,.146f,.50f,630)
                locate("review-page-1")
                tap("Turn lights off","ultraviolet",985)
                tap("Next page","worldMap",1150)
                SystemClock.sleep(1170)
                val r=Rect().also{locate("review-page-2").getBoundsInScreen(it)}
                mark("holdPage")
                recordDrag(r.exactCenterX()/size.widthPixels,r.exactCenterY()/size.heightPixels,
                    r.exactCenterY()/size.heightPixels,721)
                locate(preview)
                tap("Stamp","showStamp",935)
                tap("Square","makeSquare",805)
                SystemClock.sleep(821)
                val tile=Rect().also{locate(preview).getBoundsInScreen(it)}
                val w=size.widthPixels.toFloat();val h=size.heightPixels.toFloat()
                mark("moveStamp")
                gesture((tile.exactCenterX()+tile.width()*.18f)/w,tile.exactCenterY()/h,
                    (tile.exactCenterX()+tile.width()*.096f)/w,(tile.exactCenterY()+tile.height()*.056f)/h,647)
                tap("Cutout","cutOut",575)
                locate("Transparent PNG")
                tap("Close sharing","closeEditor",802)
                locate("review-page-2")
                tap("Close report","returnPassport",738)
                locate("annual-cover-link")
                SystemClock.sleep(887)
                mark("finishAnnual")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        }finally{
            thread.quitSafely()
            report()
        }
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun realTimeCalendar() {
        checkEmulator()
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val state=repo.ui.value
        Assume.assumeTrue(!state.connected && state.settings.sample && state.library.cloud.accountId=="sample")
        val library=MotionTrips(repo,state.library.visible.first().equipment).calendar()
        val current=library.local.single{it.code=="AA 3"}
        val month=java.time.YearMonth.now()
        val mode=InstrumentationRegistry.getArguments().getString("theme")?:"Dark"
        val thread=HandlerThread("calendar-durations").apply{start()}
        try {
            val display=state.copy(library=library,settings=state.settings.copy(appearance=mode))
            ActivityScenario.launch(ComponentActivity::class.java).use{activity->
                activity.onActivity{host->
                    host.enableEdgeToEdge()
                    host.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    host.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))
                    host.setContent{
                        Box(Modifier.semantics{testTagsAsResourceId=true}){AirApp(repo,display,null){}}
                    }
                }
                tap("Search","findNumber",1270)
                locate("search-input")
                SystemClock.sleep(670)
                mark("enterNumber")
                val args=Bundle().apply{
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"AA3")
                }
                assertTrue(locate("search-input").performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args))
                tap("Detected flight number","askDate",540)
                tap("Pick from Calendar","openCalendar",720)
                tap("calendar-$month","openYears",1050)
                tap((month.year-1).toString(),"priorYear",710)
                locate("calendar-"+month.minusYears(1))
                SystemClock.sleep(635)
                mark("scrollDates")
                recordDrag(.38f,.773f,.378f,512)
                tap("Today","jumpToday",1100)
                tap("departure-"+current.travelDate,"pickDate",930)
                locate("result-"+current.id)
                tap("Previous step","changeDate",940)
                tap("Pick from Calendar","calendarAgain",680)
                locate("departure-"+current.travelDate)
                SystemClock.sleep(780)
                mark("dismissCalendar")
                recordDrag(.32f,.112f,.72f,583)
                locate("trips-list")
                SystemClock.sleep(682)
                mark("finishDates")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        }finally {
            thread.quitSafely()
            report()
        }
    }

    @Test fun realOneHandZoom()=oneHandZoom(false)
    @Test fun realFlightZoom()=oneHandZoom(true)

    private fun oneHandZoom(inFlight:Boolean) {
        checkEmulator()
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val state=repo.ui.value
        Assume.assumeTrue(!state.connected && state.settings.sample && state.library.cloud.accountId=="sample")
        val calendar=MotionTrips(repo,state.library.visible.first().equipment).calendar()
        val comparison=InstrumentationRegistry.getArguments().getString("compareZoom")=="yes"
        val empty=comparison && InstrumentationRegistry.getArguments().getString("emptyEarth")=="yes"
        // A time-independent replay of the signed JFK to London recording.
        val atlantic=!inFlight && InstrumentationRegistry.getArguments().getString("atlantic")=="yes"
        val anchor=when{atlantic->"AA 100";empty->"Share My Flights";else->"AA 3"}
        val thread=HandlerThread("thumb-durations").apply{start()}
        fun touch(x:Float,y:Float,duration:Long=52)=gesture(x,y,x,y,duration)
        fun zoom(y:Float,dy:Float,back:Boolean=false,column:Float=.459f) {
            val screen=app.resources.displayMetrics
            val x=screen.widthPixels*column
            touch(column,y)
            SystemClock.sleep(81)
            val start=SystemClock.uptimeMillis()
            fun emit(action:Int,progress:Float){
                val event=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,x+3f*progress,
                    y*screen.heightPixels+dy*progress*screen.density,0)
                event.source=InputDevice.SOURCE_TOUCHSCREEN
                try{assertTrue(automation.injectInputEvent(event,false))}finally{event.recycle()}
            }
            emit(MotionEvent.ACTION_DOWN,0f)
            SystemClock.sleep(105)
            fun travel(reverse:Boolean){
                val from=SystemClock.uptimeMillis()
                while(true){
                    val delta=((SystemClock.uptimeMillis()-from)/690f).coerceIn(0f,1f)
                    val p=delta*delta*(3-2*delta)
                    emit(MotionEvent.ACTION_MOVE,if(reverse)1-p else p)
                    if(delta==1f)return
                    SystemClock.sleep(10)
                }
            }
            travel(false)
            if(back){SystemClock.sleep(135);travel(true)}
            emit(MotionEvent.ACTION_UP,if(back)0f else 1f)
        }
        try {
            runBlocking{
                repo.modify{when {
                    atlantic->Sample.library(repo.index,System.currentTimeMillis()).let { lib ->
                        lib.copy(cloud=lib.cloud.copy(flights=lib.cloud.flights.filterNot{it.id=="coast"}))
                    }
                    empty->calendar.copy(local=calendar.local.drop(1))
                    inFlight->calendar.copy(local=calendar.local.mapIndexed{i,f->
                        if(i==0)f.copy(dep=f.dep.copy(gate="1",terminal="8")) else f
                    })
                    else->calendar
                }}
                val lighting=when {
                    InstrumentationRegistry.getArguments().getString("deepZoom")=="yes" -> "Day"
                    atlantic -> "Night"
                    comparison -> InstrumentationRegistry.getArguments().getString("mapLight")
                        ?.takeIf{it=="Day" || it=="Night"} ?: "Globe"
                    else -> "Globe"
                }
                repo.settings{it.copy(appearance="Dark",mapStyle=lighting,
                    mapLabels=true,mapRoutes=true,dragUpToZoomIn=true)}
            }
            ActivityScenario.launch(FlightsActivity::class.java).use{activity->
                activity.onActivity{it.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))}
                locate(anchor)
                SystemClock.sleep(1450)
                val card=Rect().also{locate(anchor).getBoundsInScreen(it)}
                if(atlantic){
                    fun cityZoom(x:Float,y:Float,to:Float,ms:Long){
                        touch(x,y)
                        SystemClock.sleep(71)
                        gesture(x,y,x,to,ms,linear=true)
                        SystemClock.sleep(994)
                        val latest=Rect().also{locate(anchor).getBoundsInScreen(it)}
                        assertEquals(card.top,latest.top)
                    }
                    mark("first")
                    cityZoom(.785f,.251f,.080f,672)
                    cityZoom(.776f,.241f,.072f,626)
                    cityZoom(.785f,.183f,.36f,656)
                    mark("openAtlantic")
                    touch(.515f,.279f)
                    locate("Close map")
                    SystemClock.sleep(615)
                    touch(.52f,.39f)
                    SystemClock.sleep(78)
                    touch(.52f,.39f)
                    SystemClock.sleep(950)
                    mark("backAtlantic")
                    automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                    SystemClock.sleep(1550)
                    val restored=Rect().also{locate(anchor).getBoundsInScreen(it)}
                    assertEquals(card.top,restored.top)
                    mark("done")
                    activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
                    return@use
                }
                if(inFlight) {
                    fun handle():Float {
                        val rect=Rect().also{locate("Close flight").getBoundsInScreen(it)}
                        return rect.exactCenterY()/app.resources.displayMetrics.heightPixels
                    }
                    tap("AA 3","openLeg",285)
                    locate("Close flight")
                    SystemClock.sleep(1085)
                    val high=handle()
                    mark("lowerLeg")
                    recordDrag(.37f,high,.83f,576)
                    SystemClock.sleep(719)
                    val low=handle()
                    assertTrue("Flight list should move down",low>high+.13f)
                    mark("zoomLeg")
                    zoom(.351f,-148f,column=.452f)
                    SystemClock.sleep(680)
                    assertEquals(low,handle(),.007f)
                    mark("expandLeg")
                    touch(.46f,.27f)
                    locate("Close map")
                    SystemClock.sleep(858)
                    mark("panLeg")
                    gesture(.62f,.43f,.375f,.46f,600L)
                    SystemClock.sleep(704)
                    mark("fitLeg")
                    touch(.481f,.41f)
                    SystemClock.sleep(89)
                    touch(.481f,.41f)
                    tap("Close map","restoreLeg",974)
                    locate("Close flight")
                    SystemClock.sleep(773)
                    assertEquals(low,handle(),.007f)
                    tap("JFK","openPreview",179)
                    SystemClock.sleep(1042)
                    mark("zoomGate")
                    zoom(.347f,-140f,column=.455f)
                    SystemClock.sleep(662)
                    assertEquals(low,handle(),.007f)
                    tap("Open full screen map","expandGate",155)
                    tap("Recenter airport","fitGate",1133)
                    tap("Close airport map","restoreGate",1008)
                    locate("Close flight")
                    SystemClock.sleep(828)
                    assertEquals(low,handle(),.007f)
                    mark("done")
                    activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
                    if(InstrumentationRegistry.getArguments().getString("linger")=="yes")SystemClock.sleep(1120)
                    return@use
                }
                // Optional real-time sequence for a synchronized comparison.
                // Same four normalized swipes and intervals as the phone trace.
                if(comparison) {
                    var origin=SystemClock.uptimeMillis()
                    fun replay(ms:Long,x:Float,y:Float,to:Float) {
                        SystemClock.sleep((origin+ms-SystemClock.uptimeMillis()).coerceAtLeast(0))
                        touch(x,y)
                        SystemClock.sleep(85)
                        gesture(x,y,x,to,423L,linear=true)
                        SystemClock.sleep(471)
                        assertEarth("stationary panel")
                        val latest=Rect().also{locate(anchor).getBoundsInScreen(it)}
                        assertEquals(card.top,latest.top)
                    }
                    if(empty && InstrumentationRegistry.getArguments().getString("leadIn")=="yes"){
                        // The paired phone was already panned after this
                        // earlier pair. Recreate the same starting action.
                        replay(0,.52f,.32f,.17f)
                        replay(1830,.52f,.23f,.36f)
                        SystemClock.sleep(980)
                        origin=SystemClock.uptimeMillis()
                    }
                    mark("upOne")
                    replay(0,.48f,.307f,.16f)
                    replay(3270,.48f,.307f,.17f)
                    replay(6670,.46f,.178f,.318f)
                    replay(10040,.46f,.178f,.332f)
                    SystemClock.sleep(990)
                    mark("done")
                    activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
                    return@use
                }
                if(InstrumentationRegistry.getArguments().getString("deepZoom")=="yes"){
                    mark("reachRegion")
                    for(i in 0..2){
                        if(i==1)mark("reachHills")
                        if(i==2)mark("reachTowns")
                        zoom(.277f,-185f,column=.32f)
                        SystemClock.sleep(1110)
                        val panel=Rect().also{locate(anchor).getBoundsInScreen(it)}
                        assertEquals("Opening the map on gesture $i",card.top,panel.top)
                    }
                    mark("dragTowns")
                    gesture(.355f,.26f,.759f,.29f,730L)
                    SystemClock.sleep(1190)
                    mark("expandTowns")
                    touch(.405f,.26f)
                    locate("Close map")
                    SystemClock.sleep(1110)
                    mark("panOverRidge")
                    gesture(.76f,.5f,.24f,.4f,825L)
                    SystemClock.sleep(1140)
                    mark("leaveTowns")
                    zoom(.45f,209f)
                    SystemClock.sleep(744)
                    mark("returnFit")
                    touch(.469f,.417f)
                    SystemClock.sleep(97)
                    touch(.469f,.417f)
                    SystemClock.sleep(795)
                    tap("Close map","restoreTowns",1075)
                    val restored=Rect().also{locate(anchor).getBoundsInScreen(it)}
                    assertEquals(card.top,restored.top)
                    mark("done")
                    activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
                    // Leave the restored preview visible in screen recordings.
                    if(InstrumentationRegistry.getArguments().getString("linger")=="yes")SystemClock.sleep(1170)
                    return@use
                }
                val capture=InstrumentationRegistry.getArguments().getString("transferZoom")=="yes"
                val y=.239f
                mark("holdZoom")
                zoom(y,-125f,true)
                SystemClock.sleep(460)
                assertEarth("globe after reversing")
                val after=Rect().also{locate("AA 3").getBoundsInScreen(it)}
                assertEquals(card.top,after.top)
                mark("lowerForZoom")
                recordDrag(.36f,.471f,.836f,460)
                SystemClock.sleep(690)
                mark("pullZoom")
                zoom(.394f,-142f)
                SystemClock.sleep(315)
                if(!capture)zoom(.394f,142f)
                SystemClock.sleep(396)
                locate("My Flights")
                mark("expandOnce")
                touch(.45f,.275f)
                locate("Close map")
                SystemClock.sleep(560)
                mark("fullZoom")
                if(capture) {
                    zoom(.53f,-119f)
                    SystemClock.sleep(495)
                    mark("resetRoute")
                    touch(.449f,.417f)
                    SystemClock.sleep(94)
                    touch(.449f,.417f)
                    SystemClock.sleep(895)
                }else zoom(.381f,-152f,true)
                tap("Close map","closeFull",if(capture)1232 else 485)
                tap("Passport","atlas",670)
                locate("All-Time")
                SystemClock.sleep(1240)
                mark("passportZoom")
                zoom(.278f,-136f,true)
                SystemClock.sleep(550)
                locate("All-Time")
                mark("done")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        }finally {
            thread.quitSafely()
            runBlocking{repo.modify{state.library};repo.settings{state.settings}}
            report()
        }
    }

    @Test fun realGlobeTravel() {
        checkEmulator()
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val state=repo.ui.value
        Assume.assumeTrue(!state.connected && state.settings.sample && state.library.cloud.accountId=="sample")
        val calendar=MotionTrips(repo,state.library.visible.first().equipment).calendar()
        val thread=HandlerThread("globe-durations").apply{start()}
        try {
            runBlocking{repo.modify{calendar}}
            ActivityScenario.launch(FlightsActivity::class.java).use{activity->
                activity.onActivity{it.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))}
                locate("AA 3")
                SystemClock.sleep(1180)
                mark("lower")
                recordDrag(.26f,.49f,.827f,537)
                SystemClock.sleep(850)
                mark("raise")
                recordDrag(.28f,.73f,.475f,548)
                SystemClock.sleep(925)
                tap("Passport","book",420)
                tap("My Flights","home",2060)
                tap("Passport","second",1860)
                tap("My Flights","rapid",326)
                locate("AA 3")
                SystemClock.sleep(1460)
                mark("done")
                activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        } finally {
            thread.quitSafely()
            runBlocking{repo.modify{state.library}}
            report()
        }
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun realTimeRegionalFlight() {
        checkEmulator()
        val thread=HandlerThread("regional-frame-durations").apply{start()}
        try {
            withRegionalFlight(app){repo,photo,areas,requests,leaked->
                ActivityScenario.launch(ComponentActivity::class.java).use { activity->
                    activity.onActivity{host->
                        host.enableEdgeToEdge()
                        host.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))
                        host.setContent{
                            Box(Modifier.semantics{testTagsAsResourceId=true}){
                                AirApp(repo,repo.ui.collectAsState().value,null){}
                            }
                        }
                    }
                    tap("AA 3","regionalFlight",1150)
                    waitFor("regional aircraft"){areas.get()>0}
                    locate("Arrives at gate 46m early")
                    val height=app.resources.displayMetrics.heightPixels
                    fun top()=Rect().also{locate("Close flight").getBoundsInScreen(it)}.exactCenterY()/height
                    SystemClock.sleep(if(photo)2150 else 1440)
                    val start=top()
                    mark("regionalPull")
                    recordDrag(.36f,start,.90f,732)
                    SystemClock.sleep(780)
                    val low=top()
                    assertTrue("Flight did not lower",low>start+.09f)
                    mark("regionalRaise")
                    recordDrag(.36f,low,start-.01f,682)
                    SystemClock.sleep(760)
                    assertEquals(start,top(),.035f)
                    tap("Open full screen map","regionalOpen",430)
                    tap("31 nearby","regionalList",1110)
                    tap("UAL1309","regionalLocate",1200)
                    locate("Clear aircraft selection")
                    tap("Clear aircraft selection","regionalClear",1520)
                    tap("Close map","regionalClose",920)
                    tap("Close flight","regionalReturn",1140)
                    locate("AA 3")
                    SystemClock.sleep(870)
                    assertEquals(0,leaked.get())
                    assertEquals(1,requests.get())
                    assertEquals(1,areas.get())
                    mark("finishRegional")
                    activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
                }
            }
        } finally {
            thread.quitSafely()
            report()
        }
    }

    @Test fun realTimeLanding()=landingJourney(false)
    @Test fun realTimeLandingDuringOpen()=landingJourney(true)

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    private fun landingJourney(early:Boolean) {
        checkEmulator()
        val thread=HandlerThread("landing-durations").apply{start()}
        val stage=AtomicInteger()
        try{
            withRegionalFlight(app,landing=stage){repo,photo,_,_,leaked->
                ActivityScenario.launch(ComponentActivity::class.java).use {activity->
                    activity.onActivity{host->
                        host.enableEdgeToEdge()
                        host.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))
                        host.setContent{
                            Box(Modifier.semantics{testTagsAsResourceId=true}){
                                AirApp(repo,repo.ui.collectAsState().value,null){}
                            }
                        }
                    }
                    fun advance(step:Int,phase:Phase){
                        stage.set(step)
                        assertTrue(runBlocking{repo.refresh(true)})
                        assertEquals(phase,repo.ui.value.library.visible.single().phase(System.currentTimeMillis()))
                    }
                    tap("AA 3","airborne",1120)
                    // The regional layer is invisible during the first part of
                    // the flight. Looking it up before contact would wait until
                    // the outgoing Earth was already gone.
                    if(early)SystemClock.sleep(775) else {
                        locate(if(photo)"Aircraft on overhead imagery" else "Aircraft on regional map")
                        locate("Landing now")
                        locate("regional-ready")
                        SystemClock.sleep(1020)
                    }
                    mark("wheelContact")
                    advance(1,Phase.TAXI_IN)
                    locate("Taxiing to gate")
                    SystemClock.sleep(2270)
                    mark("gatePending")
                    advance(2,Phase.TAXI_IN)
                    locate("Awaiting gate arrival")
                    SystemClock.sleep(1590)
                    mark("gateConfirmed")
                    advance(3,Phase.ARRIVED)
                    locate("Baggage claim T4C2")
                    SystemClock.sleep(1800)
                    tap("Close flight","backFromArrival",410)
                    locate("AA 3")
                    SystemClock.sleep(680)
                    assertEquals(0,leaked.get())
                    mark("finishLanding")
                    activity.onActivity{it.window.removeOnFrameMetricsAvailableListener(listener)}
                }
            }
        }finally{
            thread.quitSafely()
            report()
        }
    }

    private fun report() {
            for(line in late) android.util.Log.i("TravelLate",line)
            for((key,samples) in durations) {
                val values=samples.sorted()
                if(values.isNotEmpty())android.util.Log.i("TravelTiming",
                    "$key n=${values.size} p95=${values[((values.size-1)*.95).toInt()]} max=${values.last()} us")
            }
    }
}
