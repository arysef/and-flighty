package dev.airframe

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Ordinary runs reopen an isolated database. tools/check-offline.sh splits this
 * into two instrumentation processes on a radio-disabled emulator. */
@RunWith(AndroidJUnit4::class)
class OfflineTripDeviceTest {
    @get:Rule val ui=createComposeRule()
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val root="http://127.0.0.1:1/".toHttpUrl()
    private fun make(store:Cache)=Repository(app,store,
        {index->FlightService(index,root,"ws://127.0.0.1:1/ws")},null,PublicPositions(root))

    @Test fun confirmedLandingRestoresOnlyConsentBoundSegmentsAndCanBeCleared() {
        Assume.assumeTrue(app.packageName=="dev.airframe.personal.debug" && android.os.Build.HARDWARE=="ranchu")
        val args=InstrumentationRegistry.getArguments()
        val stage=args.getString("coldStart")?:"both"
        val id=if(stage=="both")UUID.randomUUID().toString() else "restart"
        val db="track-landing-$id.db"
        val owner="history-test-owner"
        val current=System.currentTimeMillis()
        if(stage!="read"){
            val ix=AirportIndex(app.assets.open("airports.tsv"))
            val off=current-36*HOUR
            val f=Flight("past","ZX","2142","Sample Air",
                Stop(ix["SFO"]!!,Times(off-18*MINUTE),Times(actual=off)),
                Stop(ix["JFK"]!!,Times(off+333*MINUTE,actual=off+334*MINUTE),
                    Times(actual=off+321*MINUTE)),user=owner,callsign="SMP2142")
            val carriers=listOf(Carrier("line","ZX","Sample Air","SMP"))
            val lib=Library(Snapshot(listOf(f),current,owner,carriers=carriers))
            val leg=CommercialTrack.landed(f,carriers,current)!!
            val points=((19..111)+(176..302)).map{i->
                val point=greatCircle(leg.from,leg.to,i/321.0)
                val bend=1.5*kotlin.math.sin(2*Math.PI*i/321)
                PlaneFix(point.copy(lat=point.lat+bend),off+i*MINUTE,442.0,31000,88.0)
            }
            // Reopening after landing with new ticket data and the previous active cache
            // must archive once, even if we had no connection for the final descent.
            Cache(app,db).use{cache->
                cache.saveConnection("synthetic-local",lib,Settings(sample=false,publicPositions=true,
                    keepFlightTracks=true,airfieldImagery=false))
                cache.saveTrails(FlightTrails(owner,listOf(RetainedTrail(leg.identity,points))))
            }
            val prepare=make(Cache(app,db))
            runBlocking{
                try{prepare.start();prepare.waitReady()}
                finally{prepare.close()}
            }
            Cache(app,db).use{cache->
                assertTrue(cache.trails().rows.isEmpty())
                assertNotNull(cache.savedTracks().fileFor(owner,leg))
            }
            if(stage=="write")return
        }
        val storage=Cache(app,db)
        val repo=make(storage)
        try{
            repo.start()
            runBlocking{repo.waitReady()}
            val initial=repo.ui.value
            if(stage=="read")assertFalse(initial.online)
            val flight=initial.library.visible.single()
            val leg=CommercialTrack.landed(flight,initial.library.cloud.carriers,current)!!
            val slot=storage.savedTracks().fileFor(owner,leg)!!
            assertEquals(218*MINUTE,runBlocking{repo.savedTrack(leg)}!!.observedMillis)
            val requested=androidx.compose.runtime.mutableStateOf<String?>(flight.key)
            ui.setContent{AirApp(repo,repo.ui.collectAsState().value,requested.value){requested.value=null}}
            val title="Saved track · 3h 38m"
            ui.waitUntil(8000){ui.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText(title).assertIsDisplayed()
            ui.onNodeWithContentDescription("Open full screen map").performClick()
            ui.waitUntil(6000){ui.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithContentDescription("Locate aircraft").assertDoesNotExist()
            if(args.getString("render")=="yes"){
                android.os.SystemClock.sleep(720)
                val bitmap=requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
                val dir=java.io.File(app.cacheDir,"route-samples").apply{mkdirs()}
                java.io.File(dir,"saved-route.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                bitmap.recycle()
            }
            ui.onNodeWithText(title).performClick()
            ui.onNodeWithText("Saved flight track").assertIsDisplayed()
            ui.onNodeWithText("220 observations",substring=true).assertExists()
            ui.onNodeWithText("Done").performClick()
            runBlocking{repo.settings{it.copy(keepFlightTracks=false)}}
            ui.onNodeWithText(title).assertDoesNotExist()
            assertTrue(storage.savedTracks().index.isEmpty())
            assertNull(storage.savedTrack(slot))
            assertNull(runBlocking{repo.savedTrack(leg)})
        }finally{
            runBlocking{repo.close()}
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
        }
    }

    @Test fun savedPositionSurvivesRestartAndNeverMasqueradesAsLive() {
        Assume.assumeTrue(app.packageName=="dev.airframe.personal.debug" && android.os.Build.HARDWARE=="ranchu")
        val stage=InstrumentationRegistry.getArguments().getString("coldStart")?:"both"
        val id=if(stage=="both")UUID.randomUUID().toString() else "restart"
        val db="flight-trails-$id.db"
        val time=System.currentTimeMillis()
        if(stage!="read") {
            val index=AirportIndex(app.assets.open("airports.tsv"))
            val owner="example-owner"
            val f=Flight("example","ZX","2142","Sample Air",
                Stop(index["SEA"]!!,Times(time-141*MINUTE),Times(actual=time-130*MINUTE)),
                Stop(index["MIA"]!!,Times(time+180*MINUTE),terminal="D",gate="12"),
                user=owner,callsign="SMP2142",ticket=Ticket(seat="12A"))
            val port=Airport("ZQYW","Sampletown","Test Range","NL",Point(52.45,4.5),"Europe/Amsterdam",
                id="supplemental",icao="ZQYW")
            val book=Library(Snapshot(listOf(f),time,owner,carriers=listOf(Carrier("line","ZX","Sample Air","SMP")),
                airportIds=mapOf(port.code to port.id),additionalAirports=mapOf(port.code to port)))
            val key=CommercialTrack.forFlight(f,book.cloud.carriers,time)!!
            val a=PlaneFix(Point(43.31,-100.6),time-4*MINUTE,545.0,31000,121.0)
            val b=a.copy(point=Point(43.25,-100.5),time=time-3*MINUTE)
            val history=Observations().include(a).include(b)
            val tracks=FlightTrails().including(book,key,history,time)
            assertEquals(2,tracks.rows.single().samples.size)
            Cache(app,db).use{storage->
                storage.saveConnection("synthetic-offline",book,
                    Settings(sample=false,publicPositions=true,airfieldImagery=false))
                storage.saveTrails(tracks)
            }
            if(stage=="write")return
        }
        val storage=Cache(app,db)
        val repo=make(storage)
        try {
            repo.start()
            runBlocking {repo.waitReady()}
            val s=repo.ui.value
            if(stage=="read")assertFalse("Emulator must be offline",s.online)
            assertEquals("ZQYW",repo.index.search("Sampletown").first().code)
            assertEquals("Europe/Amsterdam",repo.index["ZQYW"]!!.zoneName)
            val flight=s.library.visible.single()
            val key=CommercialTrack.forFlight(flight,s.library.cloud.carriers,time)!!
            val trail=repo.positionsFor(key,true,time)
            assertEquals(2,trail.samples.size)
            assertNull(trail.fresh(time))
            val track=PositionDisplay(key,true,trail,null,time).observedArc(flight,40)!!
            assertTrue(track.estimated)
            assertTrue(track.index>track.last)
            ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
            ui.onNodeWithText("Estimated position").assertIsDisplayed().performClick()
            ui.onNodeWithText("Last observation",substring=true).assertExists()
            ui.onNodeWithText("43.2500°",substring=true).assertExists()
            ui.onNodeWithText("Done").performClick()
            ui.onNodeWithText("ZX 2142").performClick()
            ui.onNodeWithContentDescription("Close flight").assertIsDisplayed()
            runBlocking {repo.settings{it.copy(publicPositions=false)}}
            assertTrue(storage.trails().rows.isEmpty())
            runBlocking {repo.disconnect()}
            assertNull(repo.index["ZQYW"])
        } finally {
            runBlocking{repo.close()}
            app.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
        }
    }
}
