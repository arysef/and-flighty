package dev.airframe

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Optional public imagery smoke check. Uses a generated display state with no
 * account and two public airport maps. No changes to the phone's preferences. */
@RunWith(AndroidJUnit4::class)
class FieldImageryDeviceTest {
    @get:Rule val ui=createComposeRule()
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val app get()=instrumentation.targetContext.applicationContext
    private fun shot(name:String){
        if(InstrumentationRegistry.getArguments().getString("render")!="yes")return
        ui.waitForIdle()
        SystemClock.sleep(460)
        val capture=requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try{
            val folder=File(app.cacheDir,"route-samples").apply{mkdirs()}
            File(folder,name+".png").outputStream().use{capture.compress(Bitmap.CompressFormat.PNG,95,it)}
        }finally{capture.recycle()}
    }

    private fun jpeg(blue:Boolean,missing:Boolean=false):ByteArray{
        val image=Bitmap.createBitmap(1024,1024,Bitmap.Config.ARGB_8888)
        return try {
            image.eraseColor(if(blue)0xff3b78da.toInt() else 0xffe1533b.toInt())
            val c=android.graphics.Canvas(image)
            c.drawRect(0f,0f,275f,465f,android.graphics.Paint().apply{color=0xff27ad69.toInt()})
            if(missing)c.drawRect(300f,300f,800f,800f,android.graphics.Paint().apply{color=android.graphics.Color.WHITE})
            val out=java.io.ByteArrayOutputStream()
            assertTrue(image.compress(Bitmap.CompressFormat.JPEG,93,out))
            out.toByteArray()
        } finally{image.recycle()}
    }

    @Test fun incompleteOrBlankRefinementKeepsTheOriginalAndTheEdgeFadeNeverMutatesIt() {
        val folder=File(app.cacheDir,"photo-test-"+UUID.randomUUID())
        val original=jpeg(true)
        val good=jpeg(false)
        val hole=jpeg(false,true)
        val source=PhotoSource{s,detail->
            if(!detail) original else when(s.x){
                1->good.copyOf(good.size*2/3)
                2->hole
                else->good+ByteArray(153)
            }
        }
        val store=AirportImagery(app,source,folder)
        try{runBlocking{
            for(i in 1..2){
                val sq=AirfieldSquare(i,0,896)
                val quick=checkNotNull(store.fetch(sq,true))
                assertNull(store.refine(sq))
                assertSame(quick,store.peek(sq))
                val cached=checkNotNull(AirportImagery(app,source,folder).fetch(sq,false))
                assertFalse(cached.detailed)
                assertTrue(quick.image.sameAs(cached.image))
            }
            val photo=checkNotNull(store.refine(AirfieldSquare(3,0,896)))
            val overlay=checkNotNull(photo.apronDetail()).image
            assertEquals(0,overlay.getPixel(0,200) ushr 24)
            assertTrue(overlay.getPixel(32,200) ushr 24 in 1..254)
            assertEquals(photo.image.getPixel(400,300),overlay.getPixel(400,300))
            assertEquals(255,photo.image.getPixel(0,200) ushr 24)
        }}finally{folder.deleteRecursively()}
    }

    @Test fun missingWindowNeverInheritsAPreviousSurvey() {
        val loader=GateSurveys(app.assets)
        val key=SurveyWindow("BOS",158716,193906)
        runBlocking{
            val pair=awaitAll(async{loader.read(key)},async{loader.read(key)})
            val first=checkNotNull(pair.first())
            assertSame(first,pair.last())
            assertEquals(1792,first.bitmap.width)
            assertEquals(2304,first.bitmap.height)
            val absent=key.copy(x=0)
            assertNull(loader.read(absent))
            assertNull(loader.peek(absent))
            assertSame(first,loader.peek(key))
        }
    }

    @Test fun localSurveyWorksWithoutDownloadsAndRespectsThePhotoSwitch() {
        Assume.assumeTrue(Build.HARDWARE=="ranchu" && app.packageName=="dev.airframe.personal.debug")
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        Assume.assumeTrue(!repo.ui.value.connected && repo.ui.value.settings.sample && !repo.imagery.lowMemory)
        val t=System.currentTimeMillis()
        val f=MotionTrips(repo,Equipment()).leg(814,"LGAORD",t+3*HOUR,number=814)
        val trip=f.copy(dep=f.dep.copy(terminal="C",gate="80"))
        val library=Library(local=listOf(trip),cloud=Snapshot(accountId="sample",refreshedAt=t))
        val settings=mutableStateOf(Settings(sample=false,airfieldImagery=false,publicTraffic=false,publicPositions=false))
        ui.setContent{AirApp(repo,DisplayState(ready=true,connected=true,online=false,
            settings=settings.value,library=library),null){}}
        ui.onNodeWithText("AA 814").performClick()
        val gate=ui.onNodeWithContentDescription("gate 80",substring=true)
        ui.waitUntil(6000){gate.isDisplayed()}
        ui.onNodeWithContentDescription("Open full screen map").performClick()
        val zoom=ui.onNodeWithContentDescription("Zoom in")
        ui.waitUntil(5000){zoom.isDisplayed()}
        repeat(2){zoom.performClick();ui.waitForIdle()}
        val local=ui.onNodeWithText("NYC OTI",substring=true)
        local.assertDoesNotExist()
        ui.runOnIdle{settings.value=settings.value.copy(airfieldImagery=true)}
        ui.waitUntil(6000){local.isDisplayed()}
        shot("survey-LGA-close")
        ui.onRoot().performTouchInput{repeat(2){swipe(percentOffset(.89f,.44f),percentOffset(.09f,.44f),500)}}
        ui.waitForIdle()
        local.assertDoesNotExist()
        ui.onNodeWithContentDescription("Recenter airport").performClick()
        ui.waitForIdle()
        repeat(2){zoom.performClick();ui.waitForIdle()}
        ui.waitUntil(6000){local.isDisplayed()}
        ui.runOnIdle{settings.value=settings.value.copy(airfieldImagery=false)}
        local.assertDoesNotExist()
        gate.assertIsDisplayed()
    }

    @Test fun slowRefinementNeverHoldsTheOfflinePreviewOrRestoresAClearedImage() {
        val folder=File(app.cacheDir,"photo-test-"+UUID.randomUUID())
        val preview=jpeg(false)
        val fine=jpeg(true)
        val square=AirfieldSquare(-8214752,4960480,896)
        val entered=CompletableDeferred<Unit>()
        val gate=CompletableDeferred<Unit>()
        val count=AtomicInteger()
        val source=PhotoSource {_,detail->
            count.incrementAndGet()
            if(!detail)preview else {entered.complete(Unit);gate.await();fine}
        }
        val store=AirportImagery(app,source,folder)
        try{runBlocking{
            assertNull(store.fetch(square,false))
            val before=checkNotNull(store.fetch(square,true))
            val job=async{store.refine(square)}
            withTimeout(4000){entered.await()}
            val whileFetching=withTimeout(2000){store.fetch(square,false)}
            assertSame(before,whileFetching)
            store.clear()
            gate.complete(Unit)
            assertNull(job.await())
            assertNull(store.peek(square))
            assertNull(AirportImagery(app,source,folder).fetch(square,false))
            assertEquals(2,count.get())
        }}finally{folder.deleteRecursively()}
    }

    @Test fun closeUpKeepsTheSharperCopyAcrossRestartAndRetriesAreBounded() {
        val folder=File(app.cacheDir,"photo-test-"+UUID.randomUUID())
        val preview=jpeg(false)
        val fine=jpeg(true)
        val square=AirfieldSquare(-13181280,4020800,896)
        val count=AtomicInteger()
        val source=PhotoSource { area,detail->
            count.incrementAndGet()
            if(!detail)preview else if(area==square)fine else byteArrayOf(0,1)
        }
        val store=AirportImagery(app,source,folder)
        try{runBlocking{
            val before=checkNotNull(store.fetch(square,true))
            val refined=awaitAll(async{store.refine(square)},async{store.refine(square)})
            assertSame(refined.first(),refined.last())
            val loaded=checkNotNull(AirportImagery(app,source,folder).fetch(square,false))
            assertTrue(loaded.detailed && loaded.image.sameAs(refined.first()!!.image))
            assertFalse(loaded.image.sameAs(before.image))
            assertEquals(2,count.get())
            assertNull(store.refine(square.copy(side=14336)))
            val other=square.copy(x=square.x+224)
            val cached=store.fetch(other,true)
            repeat(3){assertNull(store.refine(other))}
            assertSame(cached,store.fetch(other,false))
            assertEquals(4,count.get())
            val route=square.copy(side=114688)
            assertNotNull(store.fetch(route,true,persist=false))
            assertNull(AirportImagery(app,source,folder).fetch(route,false))
            assertEquals(5,count.get())
        }}finally{folder.deleteRecursively()}
    }

    @Test fun missingCoastalBlocksRevealTheBaseMapButKeepSmallWhiteFeatures(){
        val folder=File(app.cacheDir,"photo-test-"+UUID.randomUUID())
        // The actual coastal JPEG had uniform 253 gray instead of 255.
        // Keep an isolated white stand and a narrow runway stripe.
        val tile=Bitmap.createBitmap(1024,1024,Bitmap.Config.ARGB_8888)
        val encoded=try{
            tile.eraseColor(0xff27485f.toInt())
            val c=android.graphics.Canvas(tile)
            val fill=android.graphics.Paint().apply{color=0xfffdfdfd.toInt()}
            c.drawRect(459f,541f,1024f,1024f,fill)
            c.drawRect(80f,80f,88f,88f,fill)
            c.drawRect(192f,64f,200f,720f,fill)
            fill.color=android.graphics.Color.WHITE
            c.drawRect(800f,32f,1024f,200f,fill)
            val bytes=java.io.ByteArrayOutputStream()
            assertTrue(tile.compress(Bitmap.CompressFormat.JPEG,97,bytes))
            bytes.toByteArray()
        }finally{tile.recycle()}
        val square=AirfieldSquare(-8228864,4960256,114688)
        val source=PhotoSource{_,_->encoded}
        fun verify(image:Bitmap){
            fun alpha(x:Int,y:Int)=android.graphics.Color.alpha(image.getPixel(x,y))
            assertEquals("Near-white rectangle concealed the water",0,alpha(690,870))
            assertEquals(0,alpha(982,82))
            assertEquals("Partial coastal block left a white ledge",0,alpha(461,740))
            assertTrue("Fade into the underlying ocean",alpha(453,740) in 1..254)
            assertEquals(255,alpha(83,83))
            assertEquals(255,alpha(195,201))
            assertEquals(255,alpha(315,715))
        }
        try{runBlocking{
            verify(checkNotNull(AirportImagery(app,source,folder).fetch(square,true)).image)
            verify(checkNotNull(AirportImagery(app,source,folder).fetch(square,false)).image)
        }}finally{folder.deleteRecursively()}
    }

    @Test fun weatherAndAirportChoicesRemainSeparateOnTheConnectedPreview(){
        Assume.assumeTrue(Build.HARDWARE=="ranchu" && app.packageName=="dev.airframe.personal.debug")
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        Assume.assumeTrue(repo.ui.value.settings.sample && !repo.ui.value.connected)
        val t=System.currentTimeMillis()
        val trips=MotionTrips(repo,Equipment())
        val stored=trips.calendar().visible.single{it.code=="AA 3"}
        val prior=trips.leg(829,"BOSJFK",t-2*HOUR,number=42)
        val leg=Inbound(prior.id,prior.code,prior.dep,prior.arr.copy(terminal="8",gate="3"))
        val trip=stored.copy(inbound=listOf(leg))
        val display=DisplayState(ready=true,connected=true,online=false,
            settings=Settings(sample=false,airfieldImagery=false,publicTraffic=false,publicPositions=false),
            library=Library(local=listOf(trip),cloud=Snapshot(accountId="sample",refreshedAt=t)))
        val original=repo.ui.value.library
        Assume.assumeTrue(original.cloud.accountId=="sample")
        try{
            runBlocking{repo.modify{display.library}}
            ui.setContent{AirApp(repo,display,null){}}
            ui.onNodeWithText("AA 3").performClick()
            fun verify(){
                val weather=ui.onNodeWithContentDescription("Weather layers")
                val select=ui.onNodeWithText("Route")
                val icon=weather.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val route=select.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue("Weather $icon covers Route $route",!icon.overlaps(route))
                weather.performClick()
                ui.onNodeWithText("Weather Layers").assertIsDisplayed()
                ui.onNodeWithContentDescription("Close weather layers").performClick()
                select.performClick()
                select.assertIsSelected()
            }
            verify()
            ui.onNodeWithTag("detail-scroll").performScrollToNode(hasText("AA 42",substring=true))
            ui.onNodeWithText("AA 42",substring=true).performScrollTo()
            ui.onNodeWithText("AA 42",substring=true).performClick()
            shot("connected-preview")
            val offline=ui.onNodeWithContentDescription("About offline mode").assertIsDisplayed()
            val credit=ui.onNodeWithText("OpenStreetMap",substring=true).assertIsDisplayed()
            val badge=offline.fetchSemanticsNode().boundsInRoot
            val attribution=credit.fetchSemanticsNode().boundsInRoot
            assertFalse("Offline $badge covers attribution $attribution",badge.overlaps(attribution))
            verify()
            ui.onNodeWithText("My flight").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Follow").assertIsDisplayed()
            ui.onNodeWithTag("detail-scroll").performScrollToNode(hasText("Arrived"))
            ui.onAllNodesWithText("Arrived").assertCountEquals(1)
            ui.onNodeWithText("At JFK · ",substring=true).performScrollTo().assertIsDisplayed()
        }finally{runBlocking{repo.modify{original}}}
    }

    // Optional, reproducible offline comparison. Supply the same 896 and 1792
    // metre USGS exports to the debug emulator for each version under test.
    @Test fun compareCachedAirportZoom() {
        val args=InstrumentationRegistry.getArguments()
        val code=args.getString("profileAirport")
        Assume.assumeTrue(code in listOf("BOS","JFK","DAL","LAX") &&
            Build.HARDWARE=="ranchu" && app.packageName=="dev.airframe.personal.debug")
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        Assume.assumeTrue(!repo.ui.value.connected && repo.ui.value.settings.sample)
        val t=System.currentTimeMillis()
        val (terminal,gate)=when(code){
            "BOS"->"B" to "B33"
            "JFK"->"8" to "1"
            "DAL"->"1" to "18"
            else->"B" to "154"
        }
        val f=MotionTrips(repo,Equipment()).leg(712,code+"ORD",t+4*HOUR,number=712)
        val trip=f.copy(dep=f.dep.copy(terminal=terminal,gate=gate))
        runBlocking{
            val field=checkNotNull(repo.atlas.load(trip.from,null)).forAssignment(terminal,gate)
            val camera=field.camera(terminal,gate)
            assertNotNull(field.findGate(terminal,gate))
            for(side in listOf(896,1792)){
                val s=checkNotNull(AirfieldSquare.forField(field,camera.center,side*.65))
                val folder=File(app.cacheDir,"airfield-v2").apply{mkdirs()}
                val path=File(app.cacheDir,"photo-fixture/$code-$side.jpg")
                path.copyTo(File(folder,"fine_"+s.filename),overwrite=true)
                assertTrue(checkNotNull(repo.imagery.fetch(s,false)).detailed)
            }
        }
        val library=Library(local=listOf(trip),cloud=Snapshot(accountId="sample",refreshedAt=t))
        val settings=Settings(sample=false,airfieldImagery=true,publicTraffic=false,publicPositions=false)
        ui.setContent{AirApp(repo,DisplayState(ready=true,connected=true,online=false,
            settings=settings,library=library),null){}}
        ui.onNodeWithText("AA 712").performClick()
        val map=ui.onNodeWithContentDescription("gate "+gate,substring=true)
        ui.waitUntil(6000){map.isDisplayed()}
        shot("survey-$code-preview")
        ui.onNodeWithContentDescription("Open full screen map").performClick()
        val zoom=ui.onNodeWithContentDescription("Zoom in")
        ui.waitUntil(5000){zoom.isDisplayed()}
        shot("survey-$code-open")
        if(ui.recordDepartureGestures())return
        repeat(2){zoom.performClick();ui.waitForIdle()}
        if(code=="BOS" || code=="JFK"){
            val local=ui.onNodeWithText(if(code=="BOS")"MassGIS" else "NYC OTI",substring=true)
            ui.waitUntil(6000){local.isDisplayed()}
            ui.waitForIdle()
        }
        shot("survey-$code-close")
        ui.onNodeWithContentDescription("Recenter airport").performClick()
        ui.waitForIdle()
        ui.onNode(hasStateDescription("Following gate")).assertIsDisplayed()
        ui.onNodeWithContentDescription("Close airport map").performClick()
        ui.waitUntil(6000){map.isDisplayed()}
    }

    @Test fun aerialPhotosReopenFromDiskAtTwoTerminals(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("publicPhotos")=="USGS" &&
            Build.HARDWARE=="ranchu" && app.packageName=="dev.airframe.personal.debug")
        val repo=app.repository()
        runBlocking {repo.waitReady()}
        Assume.assumeTrue(!repo.ui.value.connected && repo.ui.value.settings.sample && repo.ui.value.online)
        val now=System.currentTimeMillis()
        val sample=MotionTrips(repo,Equipment()).calendar()
        val flight=sample.visible.single{it.code=="AA 3"}
        val trip=flight.copy(arr=flight.arr.copy(gate="154",terminal="B"))
        val library=Library(local=listOf(trip),cloud=Snapshot(accountId="sample",refreshedAt=now))
        val settings=Settings(sample=false,airfieldImagery=true,publicTraffic=false,publicPositions=false)
        val online=mutableStateOf(true)
        // Exercise the real image decoder and disk path independently of the app UI.
        val original=AirportImagery(app)
        val afterRestart=AirportImagery(app)
        val goals=listOf(trip.dep,trip.arr)
        runBlocking {
            val requests=goals.map{stop->async {

                val site=checkNotNull(repo.atlas.load(stop.airport,null))
                val camera=site.camera(stop.terminal,stop.gate)
                val square=checkNotNull(AirfieldSquare.forField(site,camera.center,camera.span))
                val photo=original.fetch(square,true)
                assertNotNull("No photo at "+stop.airport.code+" ("+square.side+" m)",photo)
                val detailed=checkNotNull(original.refine(square)){"No detailed photo for "+stop.airport.code}
                val offline=checkNotNull(afterRestart.fetch(square,false))
                assertTrue("Photo differs after disk reload",offline.detailed && detailed.image.sameAs(offline.image))
                val current=checkNotNull(repo.imagery.fetch(square,false))
                if(!current.detailed)checkNotNull(repo.imagery.refine(square))
            }}
            requests.awaitAll()
        }
        ui.setContent {
            AirApp(repo,DisplayState(ready=true,settings=settings,connected=false,online=online.value,
                library=library),null){}
        }
        ui.onNodeWithText("AA 3").performClick()
        ui.onNodeWithTag("detail-status").assertIsDisplayed()
        fun verify(code:String){
            ui.waitUntil(9500){ui.onAllNodesWithText("USGS",substring=true).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("USGS",substring=true).assertIsDisplayed()
            shot("photo-"+code)
        }
        verify("JFK")
        ui.runOnIdle{online.value=false}
        ui.onNodeWithText("LAX").performClick()
        verify("LAX")
        ui.onNodeWithText("JFK").performClick()
        verify("JFK-return")
    }
}
